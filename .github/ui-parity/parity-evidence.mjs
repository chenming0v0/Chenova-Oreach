import fs from 'node:fs/promises';
import { PNG } from 'pngjs';
import { expect } from './evidence.mjs';
import { capture } from './interactions.mjs';

export async function openReference(context, size, scenario, theme, scene = 'devices', extra = {}) {
  const reference = await context.newPage();
  await reference.setViewportSize({ width: size.width, height: size.height });
  const query = new URLSearchParams({ platform: size.platform, theme, scenario, scene, ...extra });
  await reference.goto(`/reference/index.html?${query}`);
  await expect(reference.locator('body')).toHaveAttribute('data-reference-ready', 'true');
  return reference;
}

export async function referenceModal(reference, modal) {
  await reference.evaluate(value => window.MF.open(value), modal);
  await expect(reference.locator('.overlay .dialog').last()).toBeVisible();
}

export async function capturePair(page, reference, info, name, scene, scope = 'shared-app') {
  const screen = reference.locator('.screen');
  await reference.evaluate(() => document.fonts.ready);
  await expect.poll(() => screen.locator('img').evaluateAll(images => images.every(image => image.complete && image.naturalWidth > 0))).toBe(true);
  const app = await capture(page, info, `${name}-app`);
  const bytes = await screen.screenshot({ path: info.outputPath(`${name}-reference.png`), animations: 'disabled' });
  const ref = PNG.sync.read(bytes);
  expect([ref.width, ref.height]).toEqual([app.width, app.height]);
  const pair = new PNG({ width: app.width * 2, height: app.height });
  PNG.bitblt(ref, pair, 0, 0, ref.width, ref.height, 0, 0);
  PNG.bitblt(app, pair, 0, 0, app.width, app.height, ref.width, 0);
  await fs.writeFile(info.outputPath(`${name}-pair.png`), PNG.sync.write(pair));
  const difference = new PNG({ width: app.width, height: app.height });
  let total = 0;
  let changed = 0;
  for (let offset = 0; offset < app.data.length; offset += 4) {
    const distance = Math.abs(app.data[offset] - ref.data[offset]) +
      Math.abs(app.data[offset + 1] - ref.data[offset + 1]) +
      Math.abs(app.data[offset + 2] - ref.data[offset + 2]);
    total += distance;
    changed += Number(distance > 0);
    difference.data[offset] = Math.min(255, distance);
    difference.data[offset + 3] = 255;
  }
  await fs.writeFile(info.outputPath(`${name}-difference.png`), PNG.sync.write(difference));
  await fs.writeFile(info.outputPath(`${name}-reference.aria.yml`), await screen.ariaSnapshot());
  const metadata = JSON.parse(await fs.readFile(info.outputPath(`${name}-app.metadata.json`), 'utf8'));
  const source = await page.request.get('/reference/source-manifest.json').then(response => response.json());
  const referenceState = JSON.parse(await reference.locator('body').getAttribute('data-reference-state'));
  await fs.writeFile(info.outputPath(`${name}-comparison.json`), JSON.stringify({
    ...metadata, scene, scope, reference_entry: reference.url(), reference_source: source, reference_state: referenceState,
    app_image: `${name}-app.png`, reference_image: `${name}-reference.png`, difference_image: `${name}-difference.png`,
    pair_image: `${name}-pair.png`, pair_order: ['reference', 'implementation'],
    changed_pixels: changed, mean_absolute_rgb_error: total / (app.width * app.height * 3), verdict: 'review-required',
  }, null, 2));
}

import fs from 'node:fs/promises';
import { PNG } from 'pngjs';
import { test, expect } from './evidence.mjs';
import { boot, capture, navigate } from './interactions.mjs';
import { deviceSignature, expectedState } from './final-state.mjs';
import { scenes, themes, visualScenarios, visualSizes } from './visual-matrix.mjs';

function comparePixels(app, ref) {
  expect([ref.width, ref.height]).toEqual([app.width, app.height]);
  const diff = new PNG({ width: app.width, height: app.height });
  let total = 0;
  let changed = 0;
  for (let offset = 0; offset < app.data.length; offset += 4) {
    const distance = Math.abs(app.data[offset] - ref.data[offset]) +
      Math.abs(app.data[offset + 1] - ref.data[offset + 1]) +
      Math.abs(app.data[offset + 2] - ref.data[offset + 2]);
    total += distance;
    changed += Number(distance > 0);
    diff.data[offset] = Math.min(255, distance);
    diff.data[offset + 3] = 255;
  }
  return { diff, changed, mean: total / (app.width * app.height * 3) };
}

for (const size of visualSizes) for (const theme of themes) for (const scenario of visualScenarios) {
  for (const [scene, label] of Object.entries(scenes)) test(`${size.name} ${theme} ${scenario} ${scene}`, async ({ page, context }, info) => {
    await boot(page, size, scenario, theme);
    await navigate(page, label);
    const name = `${size.name}-${theme}-${scenario}-${scene}`;
    const app = await capture(page, info, `${name}-app`);
    const reference = await context.newPage();
    try {
      await reference.setViewportSize({ width: size.width, height: size.height });
      const query = new URLSearchParams({ platform: size.platform, theme, scenario, scene });
      await reference.goto(`/reference/index.html?${query}`);
      await expect(reference.locator('body')).toHaveAttribute('data-reference-ready', 'true');
      await reference.evaluate(() => document.fonts.ready);
      await expect.poll(() => reference.locator('img').evaluateAll(images => images.every(image => image.complete && image.naturalWidth > 0))).toBe(true);
      const referenceState = JSON.parse(await reference.locator('body').getAttribute('data-reference-state'));
      expect(referenceState).toMatchObject({ scenario, platform: size.platform, scene, available_route_count: 0 });
      expect(deviceSignature(referenceState.devices)).toEqual(deviceSignature(expectedState(scenario).devices));
      const screen = reference.locator('.screen');
      const bytes = await screen.screenshot({ path: info.outputPath(`${name}-reference.png`), animations: 'disabled' });
      const { diff, changed, mean } = comparePixels(app, PNG.sync.read(bytes));
      await fs.writeFile(info.outputPath(`${name}-difference.png`), PNG.sync.write(diff));
      await fs.writeFile(info.outputPath(`${name}-reference.aria.yml`), await screen.ariaSnapshot());
      const metadata = JSON.parse(await fs.readFile(info.outputPath(`${name}-app.metadata.json`), 'utf8'));
      const source = await page.request.get('/reference/source-manifest.json').then(response => response.json());
      await fs.writeFile(info.outputPath(`${name}-comparison.json`), JSON.stringify({
        ...metadata, scene, reference_entry: reference.url(), reference_source: source, reference_state: referenceState,
        app_image: `${name}-app.png`, reference_image: `${name}-reference.png`, difference_image: `${name}-difference.png`,
        changed_pixels: changed, mean_absolute_rgb_error: mean, verdict: 'review-required',
      }, null, 2));
    } finally {
      await reference.close();
    }
  });
}

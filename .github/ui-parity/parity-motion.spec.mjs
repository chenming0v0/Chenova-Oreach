import fs from 'node:fs/promises';
import { PNG } from 'pngjs';
import { test, expect, record, settleSemantics } from './evidence.mjs';
import { inspectGeometry } from './geometry.mjs';
import { boot, control, dtoCalls, navigate, reveal } from './interactions.mjs';
import { dialogPanel } from './semantic-locators.mjs';
import { openReference } from './parity-evidence.mjs';
import { visualSizes } from './visual-matrix.mjs';

const phone = visualSizes.find(({ name }) => name === 'phone');
const sample = { x: 12, y: 150, width: 12, height: 24 };

function lightness(bytes, region) {
  const image = PNG.sync.read(bytes);
  let sum = 0;
  for (let row = region.y; row < region.y + region.height; row++) {
    for (let column = region.x; column < region.x + region.width; column++) {
      const offset = 4 * (row * image.width + column);
      sum += (image.data[offset] * 0.2126 + image.data[offset + 1] * 0.7152 + image.data[offset + 2] * 0.0722);
    }
  }
  return Math.round(sum / (region.width * region.height) * 100) / 100;
}

async function captureMotion(page, info, name, point) {
  await page.bringToFront();
  const screen = await page.locator(page.url().includes('/reference/') ? '.screen' : '#app').boundingBox();
  expect(screen).not.toBeNull();
  const region = { ...sample, x: Math.round(screen.x) + sample.x, y: Math.round(screen.y) + sample.y };
  const initial = await page.screenshot({ path: info.outputPath(`${name}-before.png`) });
  const cdp = await page.context().newCDPSession(page);
  const frames = [];
  cdp.on('Page.screencastFrame', ({ data, metadata, sessionId }) => {
    void cdp.send('Page.screencastFrameAck', { sessionId }).catch(() => {});
    const millis = metadata.timestamp * 1000;
    if (!Number.isFinite(millis) || frames.length === 32 || millis - (frames.at(-1)?.millis ?? 0) < 28) return;
    frames.push({ millis, data });
  });
  await page.evaluate(() => {
    window.guideMotionClick = null;
    document.addEventListener('pointerup', event => {
      const target = event.composedPath().find(node => node instanceof Element && node.matches('button,canvas'));
      window.guideMotionClick = { millis: performance.timeOrigin + event.timeStamp, trusted: event.isTrusted,
        x: event.clientX, y: event.clientY, tag: target?.tagName, action: target?.dataset?.act };
    }, { once: true, capture: true, passive: true });
  });
  try {
    await cdp.send('Page.startScreencast', { format: 'png', everyNthFrame: 1 });
    await record(page, 'motion-click', { phase: name, point });
    await page.mouse.click(point.x, point.y);
    await page.waitForTimeout(1050);
  } finally {
    await cdp.send('Page.stopScreencast');
    await cdp.detach();
  }
  const click = await page.evaluate(() => window.guideMotionClick);
  expect(click).toMatchObject({ trusted: true });
  if (name.startsWith('app-')) expect(click.tag).toBe('CANVAS');
  else expect(click.action).toBe(name.endsWith('enter') ? 'guide-replay' : 'coach-skip');
  const samples = [];
  for (const { millis, data } of frames) {
    const relative = millis - click.millis;
    if (relative < -150 || relative > 1200) continue;
    const filename = `${name}-frame-${String(samples.length).padStart(2, '0')}.png`;
    const bytes = Buffer.from(data, 'base64');
    await fs.writeFile(info.outputPath(filename), bytes);
    samples.push({ filename, ms: Math.round(relative), luminance: lightness(bytes, region) });
  }
  const final = await page.screenshot({ path: info.outputPath(`${name}-after.png`) });
  return { click, region, samples, before: lightness(initial, region), after: lightness(final, region) };
}

async function locatorPoint(locator) {
  const box = await locator.boundingBox();
  expect(box).not.toBeNull();
  return { x: box.x + box.width / 2, y: box.y + box.height / 2 };
}

test('phone replays and skips the guide with timestamped live frames on both sides', async ({ page, context }, info) => {
  await boot(page, phone, 'signed-out', 'Light', { motion: 'live' });
  await navigate(page, '我的');
  const replay = await reveal(page, control(page, '新手引导'));
  expect(replay.point.canvasHit).toBe(true);
  const reference = await openReference(context, phone, 'signed-out', 'Light', 'mine');
  await reference.emulateMedia({ reducedMotion: 'no-preference' });
  await reference.evaluate(() => window.MF.actions['rv-motion']({ dataset: { key: 'on' } }));
  await reference.evaluate(() => document.fonts.ready);
  const referenceReplay = reference.locator('.screen [data-act="guide-replay"]');
  await referenceReplay.scrollIntoViewIfNeeded();

  const source = await page.request.get('/reference/source-manifest.json').then(response => response.json());
  const build = await page.request.get('/BUILD-INFO.json').then(response => response.json());
  const output = { oreach_commit: build.oreach_commit, run_id: build.run_id, run_attempt: build.run_attempt,
    shared_sources_sha256: build.shared_source_snapshot.sha256, scope: 'shared-guide-live', reference_source: source,
    reference_url: reference.url(), app_url: page.url(), viewport: page.viewportSize(), real_media_evidence: false,
    verdict: 'review-required', phases: {} };
  const phases = output.phases;
  try {
    phases.reference_enter = await captureMotion(reference, info, 'reference-enter', await locatorPoint(referenceReplay));
    const referenceSkip = reference.locator('#coach [data-act="coach-skip"]');
    await expect(reference.locator('#coach .coach-tip')).toContainText('从登录开始');
    phases.reference_exit = await captureMotion(reference, info, 'reference-exit', await locatorPoint(referenceSkip));
    await expect(reference.locator('.coach')).toHaveCount(0);

    phases.app_enter = await captureMotion(page, info, 'app-enter', replay.point);
    const guide = dialogPanel(page, '引导');
    await expect(guide.getByText('从登录开始', { exact: true })).toBeAttached();
    await settleSemantics(page);
    const skip = await control(page, '跳过', guide).evaluate(inspectGeometry);
    expect(skip.point.canvasHit).toBe(true);
    phases.app_exit = await captureMotion(page, info, 'app-exit', skip.point);
    await expect(guide).toHaveCount(0);
    await expect(page.getByText('还没有可控设备', { exact: true })).toBeAttached();
    expect((await dtoCalls(page)).filter(call => call.operation === 'connect' || call.request.method === 'POST')).toHaveLength(0);
  } finally {
    await fs.writeFile(info.outputPath('motion-evidence.json'), JSON.stringify(output, null, 2));
  }
});

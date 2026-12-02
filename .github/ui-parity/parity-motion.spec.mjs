import fs from 'node:fs/promises';
import { PNG } from 'pngjs';
import { test, expect, record, settleSemantics } from './evidence.mjs';
import { inspectGeometry } from './geometry.mjs';
import { boot, clickAction, clickSemantic, control, dtoCalls, navigate, reveal } from './interactions.mjs';
import { dialogPanel } from './semantic-locators.mjs';
import { capturePair, openReference } from './parity-evidence.mjs';
import { visualSizes } from './visual-matrix.mjs';

const phone = visualSizes.find(({ name }) => name === 'phone');
const landscape = visualSizes.find(({ name }) => name === 'landscape');
const guideSample = { x: 12, y: 150, width: 12, height: 24 };
const scanSample = { x: 185, y: 236, width: 20, height: 28 };
const toolbarSample = { x: 395, y: 18, width: 54, height: 24 };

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

async function captureMotion(page, info, name, point, { sample = guideSample, referenceAction, observeMs = 1050 } = {}) {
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
    if (!Number.isFinite(millis) || frames.length >= 64 || millis - (frames.at(-1)?.millis ?? 0) < 34) return;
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
    await page.waitForTimeout(observeMs);
  } finally {
    await cdp.send('Page.stopScreencast');
    await cdp.detach();
  }
  const click = await page.evaluate(() => window.guideMotionClick);
  expect(click).toMatchObject({ trusted: true });
  if (name.startsWith('app-')) expect(click.tag).toBe('CANVAS');
  else expect(click.action).toBe(referenceAction);
  const samples = [];
  for (const { millis, data } of frames) {
    const relative = millis - click.millis;
    if (relative < -150 || relative > observeMs + 150) continue;
    const filename = `${name}-frame-${String(samples.length).padStart(2, '0')}.png`;
    const bytes = Buffer.from(data, 'base64');
    await fs.writeFile(info.outputPath(filename), bytes);
    samples.push({ filename, ms: Math.round(relative), luminance: lightness(bytes, region) });
  }
  const final = await page.screenshot({ path: info.outputPath(`${name}-after.png`) });
  const afterMs = await page.evaluate(clickTime => Math.round(performance.timeOrigin + performance.now() - clickTime), click.millis);
  return { click, region, samples, before: lightness(initial, region), after: lightness(final, region), afterMs };
}

async function locatorPoint(locator) {
  const box = await locator.boundingBox();
  expect(box).not.toBeNull();
  return { x: box.x + box.width / 2, y: box.y + box.height / 2 };
}

async function canvasPoint(page, locator) {
  await settleSemantics(page);
  const { point } = await locator.evaluate(inspectGeometry);
  expect(point?.canvasHit).toBe(true);
  return point;
}

async function openLiveReference(context, size, scenario, theme, scene = 'devices') {
  const reference = await openReference(context, size, scenario, theme, scene, { motion: 'live' });
  await expect(reference.locator('.screen')).toHaveAttribute('data-motion', 'on');
  await reference.evaluate(() => document.fonts.ready);
  return reference;
}

async function motionEvidence(page, reference, scope) {
  const source = await page.request.get('/reference/source-manifest.json').then(response => response.json());
  const build = await page.request.get('/BUILD-INFO.json').then(response => response.json());
  return { oreach_commit: build.oreach_commit, run_id: build.run_id, run_attempt: build.run_attempt,
    shared_sources_sha256: build.shared_source_snapshot.sha256, scope, reference_source: source,
    reference_url: reference.url(), app_url: page.url(), viewport: page.viewportSize(), real_media_evidence: false,
    verdict: 'review-required', phases: {} };
}

function expectMotionFrames(phases) {
  for (const [phase, evidence] of Object.entries(phases)) {
    const frames = evidence.samples.filter(frame => frame.ms >= 0);
    expect(frames.length, `${phase}: 至少需要两张操作后的合成帧`).toBeGreaterThanOrEqual(2);
    expect(frames.at(-1).ms, `${phase}: 帧时间不能全部相同`).toBeGreaterThan(frames[0].ms);
  }
}

test('phone replays and skips the guide with timestamped live frames on both sides', async ({ page, context }, info) => {
  test.setTimeout(95_000);
  await boot(page, phone, 'signed-out', 'Light', { motion: 'live' });
  await navigate(page, '我的');
  const replay = await reveal(page, control(page, '新手引导'));
  expect(replay.point.canvasHit).toBe(true);
  const reference = await openLiveReference(context, phone, 'signed-out', 'Light', 'mine');
  const referenceReplay = reference.locator('.screen [data-act="guide-replay"]');
  await referenceReplay.scrollIntoViewIfNeeded();

  const output = await motionEvidence(page, reference, 'shared-guide-live');
  const phases = output.phases;
  try {
    phases.reference_enter = await captureMotion(reference, info, 'reference-enter', await locatorPoint(referenceReplay), { referenceAction: 'guide-replay' });
    const referenceSkip = reference.locator('#coach [data-act="coach-skip"]');
    await expect(reference.locator('#coach .coach-tip')).toContainText('从登录开始');
    phases.reference_exit = await captureMotion(reference, info, 'reference-exit', await locatorPoint(referenceSkip), { referenceAction: 'coach-skip' });
    await expect(reference.locator('.coach')).toHaveCount(0);

    phases.app_enter = await captureMotion(page, info, 'app-enter', replay.point, { observeMs: 1600 });
    const guide = dialogPanel(page, '引导');
    await expect(guide.getByText('从登录开始', { exact: true })).toBeAttached();
    const skip = await canvasPoint(page, control(page, '跳过', guide));
    phases.app_exit = await captureMotion(page, info, 'app-exit', skip);
    await expect(guide).toHaveCount(0);
    await expect(page.getByText('还没有可控设备', { exact: true })).toBeAttached();
    expect((await dtoCalls(page)).filter(call => call.operation === 'connect' || call.request.method === 'POST')).toHaveLength(0);
    expectMotionFrames(phases);
  } finally {
    await fs.writeFile(info.outputPath('motion-evidence.json'), JSON.stringify(output, null, 2));
  }
});

test('phone scans and rescans a synthetic code with live feedback', async ({ page, context }, info) => {
  test.setTimeout(95_000);
  await boot(page, phone, 'signed-out', 'Dark', { motion: 'live', fixture: 'scan-server' });
  await navigate(page, '我的');
  const scanner = await canvasPoint(page, page.getByRole('button', { name: '扫一扫', exact: true }));
  const reference = await openLiveReference(context, phone, 'signed-out', 'Dark', 'mine');
  await reference.evaluate(() => {
    window.MF.state.scanKind = 'server';
    window.MF.SAMPLE_CRED = { name: '演示服务器', url: 'https://new.preview.example.invalid', fp: 'A1'.repeat(32) };
  });
  const output = await motionEvidence(page, reference, 'synthetic-camera-live');
  const phases = output.phases;
  const options = { sample: scanSample, observeMs: 2450 };
  try {
    phases.reference_scan = await captureMotion(reference, info, 'reference-scan',
      await locatorPoint(reference.locator('.screen [data-act="scan"]')), { ...options, referenceAction: 'scan' });
    await expect(reference.locator('.scan.found .scan-sheet')).toContainText('扫到服务器登录码');
    phases.reference_rescan = await captureMotion(reference, info, 'reference-rescan',
      await locatorPoint(reference.locator('[data-act="scan-again"]')), { ...options, referenceAction: 'scan-again' });
    await expect(reference.locator('.scan.found .scan-sheet')).toContainText('扫到服务器登录码');

    phases.app_scan = await captureMotion(page, info, 'app-scan', scanner, options);
    const result = dialogPanel(page, '扫描结果');
    await expect(result.getByText('扫到服务器登录码', { exact: true })).toBeAttached();
    const rescan = await canvasPoint(page, control(page, '重新扫描', result));
    phases.app_rescan = await captureMotion(page, info, 'app-rescan', rescan, options);
    await expect(result.getByText('扫到服务器登录码', { exact: true })).toBeAttached();
    expect((await dtoCalls(page)).filter(call => call.operation === 'connect' || call.request.method === 'POST')).toHaveLength(0);
    expectMotionFrames(phases);
  } finally {
    await fs.writeFile(info.outputPath('motion-evidence.json'), JSON.stringify(output, null, 2));
  }
});

test('landscape collapses and reopens the keymap toolbar with live frames', async ({ page, context }, info) => {
  test.setTimeout(95_000);
  const runtimeErrors = [];
  page.on('pageerror', error => runtimeErrors.push(error.message));
  await page.setViewportSize({ width: landscape.width, height: landscape.height });
  const query = new URLSearchParams({ platform: landscape.platform, theme: 'Dark', scenario: 'success', framed: '1', motion: 'live', fixture: 'remote-ui', keymap: 'on' });
  await page.goto(`/app.html?${query}`);
  await expect(page.locator('body')).toHaveAttribute('data-preview-ready', 'true', { timeout: 60_000 });
  await expect(page.locator('body')).toHaveAttribute('data-preview-root', 'PhoneRemoteScreen');
  await clickSemantic(page, page.getByText('操作', { exact: true }).last(), false);
  await clickAction(page, '编辑键位');
  const reference = await openLiveReference(context, landscape, 'success', 'Dark');
  await reference.evaluate(() => {
    const mf = window.MF;
    mf.openSession({ name: '演示工作站', deviceId: 'official-workstation', path: { name: '演示线路', label: '官方', src: 'official' }, lat: null },
      { ui: { hideBar: 'never' } });
    mf.actions['km-toggle']();
  });
  await reference.locator('[data-act="ps-rail"][data-key="ops"]').click();
  await reference.locator('[data-act="km-edit"]').click();
  await reference.locator('.km-bar').evaluate(async bar => {
    await Promise.all(bar.getAnimations().map(animation => animation.finished));
  });
  const output = await motionEvidence(page, reference, 'keymap-toolbar-live');
  const phases = output.phases;
  const fold = reference.locator('[data-act="km-fold"]');
  const options = { sample: toolbarSample };
  try {
    phases.reference_collapse = await captureMotion(reference, info, 'reference-collapse', await locatorPoint(fold), { ...options, referenceAction: 'km-fold' });
    await expect(fold).toHaveAttribute('aria-label', '展开编辑条');
    phases.reference_expand = await captureMotion(reference, info, 'reference-expand', await locatorPoint(fold), { ...options, referenceAction: 'km-fold' });
    await expect(fold).toHaveAttribute('aria-label', '收起编辑条');

    const collapse = await canvasPoint(page, control(page, '收起编辑工具栏'));
    phases.app_collapse = await captureMotion(page, info, 'app-collapse', collapse, options);
    await expect(control(page, '组合键')).toHaveCount(0);
    await expect(page.locator('#boot')).toBeHidden();
    const expand = await canvasPoint(page, control(page, '展开编辑工具栏'));
    expect(collapse.y - expand.y).toBe(56);
    phases.app_expand = await captureMotion(page, info, 'app-expand', expand, options);
    await expect(control(page, '组合键')).toBeEnabled();
    await clickAction(page, '组合键');
    await reference.locator('.km-bar [data-act="km-pick"][data-p="combo"]').click();
    await expect(page.getByText('请添加', { exact: true })).toHaveCount(2);
    await expect(reference.getByText('请添加', { exact: true })).toHaveCount(2);
    await expect(page.locator('#boot')).toBeHidden();
    expect(runtimeErrors).toEqual([]);
    expect((await dtoCalls(page)).filter(call => call.operation === 'input' || call.operation === 'media')).toHaveLength(0);
    await capturePair(page, reference, info, 'landscape-keymap-combo-reopened', 'keymap-combo-reopened', 'remote-ui-no-media');
    for (const [phase, evidence] of Object.entries(phases)) {
      expect(Math.abs(evidence.after - evidence.before), `${phase} 的工具条区域应发生变化`).toBeGreaterThan(10);
      expect(evidence.afterMs, `${phase} 的末态截图应在真实点击后`).toBeGreaterThan(0);
    }
  } finally {
    await fs.writeFile(info.outputPath('motion-evidence.json'), JSON.stringify(output, null, 2));
  }
});

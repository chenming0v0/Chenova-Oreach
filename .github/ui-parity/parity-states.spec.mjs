import { test, expect, record, settleSemantics } from './evidence.mjs';
import { boot, capture, clickAction, clickSemantic, control, navigate, dtoCalls } from './interactions.mjs';
import { dialogPanel } from './semantic-locators.mjs';
import { capturePair, openReference } from './parity-evidence.mjs';
import { visualSizes } from './visual-matrix.mjs';

const phone = visualSizes.find(({ name }) => name === 'phone');
const desktop = visualSizes.find(({ name }) => name === 'desktop');
const landscape = visualSizes.find(({ name }) => name === 'landscape');

async function openScanner(page) {
  await clickSemantic(page, page.getByRole('button', { name: '扫一扫', exact: true }), false);
  await expect(page.getByText('扫一扫', { exact: true })).toBeAttached();
}

for (const fixture of ['scan-finder', 'scan-server']) test(`phone ${fixture}`, async ({ page, context }, info) => {
  await boot(page, phone, 'signed-out', 'Dark', { fixture });
  await navigate(page, '我的');
  const reference = await openReference(context, phone, 'signed-out', 'Dark', 'mine');
  await openScanner(page);
  const scanHint = page.getByText('将登录码放入框内', { exact: true });
  if (fixture === 'scan-finder') {
    await expect(scanHint).toBeAttached();
    await reference.evaluate(() => window.MF.open({ type: 'scan', found: null }));
    await expect(reference.locator('.scan-view')).toBeVisible();
  } else {
    await reference.evaluate(() => {
      window.MF.SAMPLE_CRED = { name: '演示服务器', url: 'https://new.preview.example.invalid', fp: 'A1'.repeat(32) };
      window.MF.actions.scan();
    });
    await expect(page.getByText('扫到服务器登录码', { exact: true })).toBeAttached();
    await expect(dialogPanel(page, '扫描结果')).toBeAttached();
    await expect(scanHint).toHaveCount(0);
    await expect(reference.locator('.scan-sheet')).toBeVisible();
  }
  await capturePair(page, reference, info, `phone-${fixture}`, fixture, 'synthetic-camera-input');
  expect((await dtoCalls(page)).filter(call => call.operation === 'backend' && call.request.method === 'POST')).toEqual([]);
  if (fixture === 'scan-server') {
    await clickAction(page, '添加服务器');
    await reference.locator('[data-act="scan-go"]').click();
    await expect(dialogPanel(page, '核对证书指纹')).toBeAttached();
    await expect(reference.getByText('核对证书指纹', { exact: true })).toBeVisible();
    await capturePair(page, reference, info, 'phone-scan-review-fingerprint', 'scan-review-fingerprint', 'synthetic-camera-input');
  }
});

test('phone previews and explicitly approves an official desktop QR request', async ({ page }, info) => {
  await boot(page, phone, 'success', 'Dark', { fixture: 'scan-desktop' });
  await navigate(page, '我的');
  await openScanner(page);
  const sheet = dialogPanel(page, '扫描结果');
  await expect(sheet.getByText('演示电脑', { exact: true })).toBeAttached();
  await expect(sheet.getByText(/核对码 090123/)).toBeAttached();
  await expect(sheet.getByText(/将登录为/)).toBeAttached();
  const approvals = async () => (await dtoCalls(page)).filter(call =>
    call.operation === 'backend' && call.request.path?.endsWith('/approve') && call.request.path.includes('/qr_login/'));
  expect(await approvals()).toHaveLength(0);
  await capture(page, info, 'phone-official-qr-preview');
  await clickAction(page, '确认登录');
  await expect.poll(async () => (await approvals()).length).toBe(1);
  const [approval] = await approvals();
  expect(approval.response.state).toBe('approved');
  expect(approval.request.body).toMatchObject({ verification_code: '090123' });
  await expect(sheet).toHaveCount(0);
});

for (const size of [phone, desktop]) test(`${size.name} first launch guide`, async ({ page, context }, info) => {
  await boot(page, size, 'signed-out', 'Dark', { guide: 'fresh' });
  const reference = await openReference(context, size, 'signed-out', 'Dark');
  await reference.evaluate(() => window.MF.guide.reset());
  const sequence = [];
  const referenceNext = reference.locator('#coach .coach-next');
  await expect(referenceNext).toBeVisible();
  await expect(control(page, '下一步')).toBeAttached();
  for (let step = 1; step <= 20; step++) {
    await settleSemantics(page);
    const last = control(page, '知道了');
    const next = control(page, '下一步');
    const action = await last.count() ? last : next;
    const appHasStep = await action.count() > 0;
    const referenceHasStep = await referenceNext.count() > 0;
    if (!appHasStep && !referenceHasStep) break;
    const name = `guide-${String(step).padStart(2, '0')}`;
    if (appHasStep) await expect(dialogPanel(page, '引导')).toBeAttached();
    await capturePair(page, reference, info, `${size.name}-${name}`, name, 'first-launch-guide');
    sequence.push({ step, implementation_step: appHasStep, reference_step: referenceHasStep });
    if (appHasStep) await clickSemantic(page, action, false);
    if (referenceHasStep) await referenceNext.click();
    await page.waitForTimeout(350);
  }
  await info.attach('guide-coverage', { body: JSON.stringify(sequence), contentType: 'application/json' });
  expect(sequence).toHaveLength(size.platform === 'android' ? 4 : 8);
  expect(sequence.every(step => step.implementation_step && step.reference_step)).toBe(true);
  await expect(control(page, '知道了')).toHaveCount(0);
  await expect(referenceNext).toHaveCount(0);
  await expect(dialogPanel(page, '登录')).toBeAttached();
  await expect(reference.locator('.overlay .dialog')).toBeVisible();
  await capturePair(page, reference, info, `${size.name}-guide-completed`, 'guide-completed', 'first-launch-guide');
  expect((await dtoCalls(page)).filter(call => call.operation === 'connect' || call.operation === 'backend' && call.request.method === 'POST')).toEqual([]);
});

async function bootRemoteComponents(page, size, { keymap = false, inputCase, windowControls = false } = {}) {
    await page.setViewportSize({ width: size.width, height: size.height });
    const query = new URLSearchParams({ platform: size.platform, theme: 'Dark', scenario: 'success', framed: '1', motion: 'still', fixture: 'remote-ui' });
    if (keymap) query.set('keymap', 'on');
    if (inputCase) query.set('input-case', inputCase);
    if (windowControls) query.set('window-controls', 'on');
    await page.goto(`/app.html?${query}`);
    await expect(page.locator('body')).toHaveAttribute('data-preview-ready', 'true', { timeout: 60_000 });
    await expect(page.locator('body')).toHaveAttribute('data-preview-root', size.platform === 'android' ? 'PhoneRemoteScreen' : 'RemoteWindow');
}

test('desktop remote window reports maximize and restore actions for the current state', async ({ page }, info) => {
  await bootRemoteComponents(page, desktop, { windowControls: true });
  const maximize = control(page, '最大化远控窗口');
  const restore = control(page, '还原远控窗口');
  await expect(maximize).toBeEnabled();
  await clickSemantic(page, maximize, false);
  await expect(restore).toBeEnabled();
  await expect(maximize).toHaveCount(0);
  await capture(page, info, 'desktop-remote-window-maximized');
  await clickSemantic(page, restore, false);
  await expect(maximize).toBeEnabled();
  await expect(restore).toHaveCount(0);
  await capture(page, info, 'desktop-remote-window-floating');
});

async function openRemoteComponents(page, reference, size, keymap = false) {
  await bootRemoteComponents(page, size, { keymap });
  await reference.evaluate(mapped => {
    window.MF.openSession({ name: '演示工作站', deviceId: 'official-workstation', path: { name: '演示线路', label: '官方', src: 'official' }, lat: null },
      mapped ? { ui: { hideBar: 'never' } } : {});
    if (mapped) window.MF.actions['km-toggle']();
  }, keymap);
}

for (const inputCase of ['text-rejected', 'text-accepted']) {
  test(`landscape synthetic receipt ${inputCase}`, async ({ page }, info) => {
    await bootRemoteComponents(page, landscape, { inputCase });
    await clickSemantic(page, page.getByText('键盘', { exact: true }).last(), false);
    await clickAction(page, '输入法');
    const field = page.getByRole('textbox');
    const draft = '演示草稿';
    await clickSemantic(page, field, false);
    await expect(page.locator('.compose-backing-field')).toBeFocused();
    await page.keyboard.insertText(draft);
    await expect(field).toHaveText(draft);
    const submit = page.getByRole('button', { name: '发送', exact: true });
    await expect(submit).toBeEnabled();
    await clickSemantic(page, submit, false);
    if (inputCase === 'text-rejected') {
      await expect(page.getByRole('button', { name: '发送中…', exact: true })).toBeDisabled();
      await expect(submit).toBeEnabled();
      await expect(field).toHaveText(draft);
    } else {
      await expect(submit).toBeDisabled();
      await expect(field).not.toHaveText(draft);
    }
    await capture(page, info, `landscape-component-${inputCase}`);
  });
}

for (const inputCase of ['mouse-buttons-only', 'wheel-only']) {
  test(`landscape synthetic capability ${inputCase}`, async ({ page }, info) => {
    await bootRemoteComponents(page, landscape, { inputCase });
    for (const label of ['鼠标左键', '鼠标右键', '向上滚动', '向下滚动']) {
      const button = page.getByRole('button', { name: label, exact: true });
      if (label.startsWith('鼠标') === (inputCase === 'mouse-buttons-only')) await expect(button).toBeEnabled();
      else await expect(button).toHaveCount(0);
    }
    await capture(page, info, `landscape-component-${inputCase}`);
  });
}

test('desktop remote components and control center', async ({ page, context }, info) => {
  const reference = await openReference(context, desktop, 'success', 'Dark');
  await openRemoteComponents(page, reference, desktop);
  await capturePair(page, reference, info, 'desktop-remote', 'remote', 'remote-ui-no-media');
  const center = page.getByText('控制中心', { exact: true }).last();
  const bareButtons = page.getByRole('button', { name: '', exact: true });
  const initialBareButtons = await bareButtons.count();
  await clickSemantic(page, center, false);
  await reference.locator('[data-pop="cc"]').click();
  await expect(control(page, '画质')).toBeAttached();
  await expect(bareButtons).toHaveCount(initialBareButtons);
  await capturePair(page, reference, info, 'desktop-remote-center', 'remote-center', 'remote-ui-no-media');
  for (const [section, label] of [
    ['route', '线路'], ['image', '画质'], ['window', '窗口'], ['volume', '声音'], ['shield', '安全'], ['cube', '工具'],
  ]) {
    await clickAction(page, label);
    const referenceItem = reference.locator(`[data-cc="${section}"]`);
    await referenceItem.hover();
    await expect(referenceItem.locator('.cc-sub')).toBeVisible();
    await capturePair(page, reference, info, `desktop-remote-center-${section}`, `remote-center-${section}`, 'remote-ui-no-media');
  }
  await record(page, 'key', { key: 'Escape', purpose: 'close-remote-control-center' });
  await page.keyboard.press('Escape');
  await expect(control(page, '画质')).toHaveCount(0);
  await clickSemantic(page, center, false);
  await expect(control(page, '画质')).toBeAttached();
  const outside = { x: 20, y: Math.floor(desktop.height / 2) };
  await record(page, 'click', { point: outside, purpose: 'close-remote-control-center-from-outside' });
  await page.mouse.click(outside.x, outside.y);
  await expect(control(page, '画质')).toHaveCount(0);
});

for (const [scene, caption, key] of [['operation', '操作', 'ops'], ['keyboard', '键盘', 'kb']]) {
  test(`landscape remote ${scene}`, async ({ page, context }, info) => {
    const reference = await openReference(context, landscape, 'success', 'Dark');
    await openRemoteComponents(page, reference, landscape);
    await capturePair(page, reference, info, `landscape-remote-${scene}-base`, 'remote', 'remote-ui-no-media');
    await clickSemantic(page, page.getByText(caption, { exact: true }).last(), false);
    await reference.locator(`[data-act="ps-rail"][data-key="${key}"]`).click();
    await expect(page.getByText(scene === 'operation' ? '退出远控' : '电脑键盘', { exact: true }).last()).toBeAttached();
    await capturePair(page, reference, info, `landscape-remote-${scene}`, `remote-${scene}`, 'remote-ui-no-media');
    if (scene === 'keyboard') {
      const pageTwo = control(page, '第 2 页');
      await expect(pageTwo).toBeAttached();
      const bounds = await pageTwo.boundingBox();
      expect(bounds).not.toBeNull();
      const point = { x: bounds.x + bounds.width / 2, y: bounds.y + bounds.height / 2 };
      expect(point.x).toBeGreaterThan(0);
      expect(point.x).toBeLessThan(landscape.width);
      expect(point.y).toBeGreaterThan(0);
      expect(point.y).toBeLessThan(landscape.height);
      await record(page, 'click', { point, bounds, purpose: 'remote-keyboard-page-two' });
      await page.mouse.click(point.x, point.y);
      await reference.locator('[data-act="ps-kpage"][data-i="1"]').click();
      await expect(page.getByText('F1', { exact: true })).toBeAttached();
      await capturePair(page, reference, info, 'landscape-remote-keyboard-pc-page-2', 'remote-keyboard-pc-page-2', 'remote-ui-no-media');
      for (const [tab, label] of [['ime', '输入法'], ['keys', '快捷键']]) {
        await clickAction(page, label);
        await reference.locator(`[data-act="ps-kbtab"][data-tab="${tab}"]`).click();
        await expect(reference.locator(`.ps-kb-body[data-tab="${tab}"]`)).toBeVisible();
        await capturePair(page, reference, info, `landscape-remote-keyboard-${tab}`, `remote-keyboard-${tab}`, 'remote-ui-no-media');
      }
    }
  });
}

const operationSubpages = [
  ['line', ['演示线路'], '线路'],
  ['display', ['显示'], '显示'],
  ['periph', ['外设'], '外设'],
  ['more', ['更多'], '更多'],
  ['pipset', ['更多', '小窗模式'], '小窗模式'],
  ['hidebar', ['更多', '自动隐藏工具栏'], '自动隐藏工具栏'],
  ['sys', ['系统快捷操作'], '系统快捷操作'],
];

for (const [subpage, labels, heading] of operationSubpages) test(`landscape operation ${subpage}`, async ({ page, context }, info) => {
  const reference = await openReference(context, landscape, 'success', 'Dark');
  await openRemoteComponents(page, reference, landscape);
  await clickSemantic(page, page.getByText('操作', { exact: true }).last(), false);
  await reference.locator('[data-act="ps-rail"][data-key="ops"]').click();
  if (subpage === 'display' || subpage === 'periph') {
    const point = { x: landscape.width - 205, y: Math.round(landscape.height * 0.65) };
    await record(page, 'wheel', { point, deltaY: 260, purpose: `remote-operation-${subpage}` });
    await page.mouse.move(point.x, point.y);
    await page.mouse.wheel(0, 260);
    await settleSemantics(page);
  }
  const parent = labels.length > 1 ? ['more', subpage] : [subpage];
  for (const [index, label] of labels.entries()) {
    await clickAction(page, label);
    await reference.locator(`.ps-pbody [data-act="ps-page"][data-page="${parent[index]}"]`).click();
  }
  await expect(page.getByText(heading, { exact: true }).last()).toBeAttached();
  await expect(reference.locator(`.ps-pbody[data-page="${subpage}"]`)).toBeVisible();
  await capturePair(page, reference, info, `landscape-remote-operation-${subpage}`, `remote-operation-${subpage}`, 'remote-ui-no-media');
});

test('landscape keymap editing', async ({ page, context }, info) => {
  const reference = await openReference(context, landscape, 'success', 'Dark');
  await openRemoteComponents(page, reference, landscape, true);
  await clickSemantic(page, page.getByText('操作', { exact: true }).last(), false);
  await reference.locator('[data-act="ps-rail"][data-key="ops"]').click();
  await clickAction(page, '编辑键位');
  await reference.locator('[data-act="km-edit"]').click();
  await capturePair(page, reference, info, 'landscape-keymap-edit', 'keymap-edit', 'remote-ui-no-media');
  await clickAction(page, '组合键');
  await reference.locator('[data-act="km-pick"][data-p="combo"]').click();
  await expect(page.getByText('请添加', { exact: true })).toHaveCount(2);
  await expect(reference.getByText('请添加', { exact: true })).toHaveCount(2);
  await capturePair(page, reference, info, 'landscape-keymap-combo-empty', 'keymap-combo-empty', 'remote-ui-no-media');
});

test('landscape keymap selects and deletes only the pressed key', async ({ page, context }, info) => {
  test.setTimeout(80_000);
  const reference = await openReference(context, landscape, 'success', 'Dark');
  await openRemoteComponents(page, reference, landscape, true);
  await clickSemantic(page, page.getByText('操作', { exact: true }).last(), false);
  await reference.locator('[data-act="ps-rail"][data-key="ops"]').click();
  await clickAction(page, '编辑键位');
  await reference.locator('[data-act="km-edit"]').click();

  const key = page.getByText('Ctrl', { exact: true });
  const referenceLayer = reference.locator('.km-layer.edit');
  const referenceKey = referenceLayer.getByText('Ctrl', { exact: true });
  await clickSemantic(page, key, false);
  await referenceKey.click();
  const removeKey = page.getByRole('button', { name: '删除', exact: true });
  const referenceRemove = referenceLayer.getByRole('button', { name: '删除', exact: true });
  await expect(removeKey).toBeEnabled();
  await expect(referenceRemove).toBeEnabled();
  await capturePair(page, reference, info, 'landscape-keymap-selected', 'keymap-selected', 'remote-ui-no-media');

  await clickSemantic(page, removeKey, false);
  await referenceRemove.click({ timeout: 10_000 });
  await expect(removeKey).toHaveCount(0);
  await expect(key).toHaveCount(0);
  await expect(referenceKey).toHaveCount(0);
  for (const neighbor of ['Esc', 'Alt', 'Enter']) {
    await expect(page.getByText(neighbor, { exact: true })).toBeAttached();
    await expect(referenceLayer.getByText(neighbor, { exact: true })).toBeAttached();
  }
  await capturePair(page, reference, info, 'landscape-keymap-deleted', 'keymap-deleted', 'remote-ui-no-media');
});

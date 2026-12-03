import { test, expect } from './evidence.mjs';
import { boot, clickAction, clickDialogAction, clickSemantic, navigate } from './interactions.mjs';
import { dialogPanel } from './semantic-locators.mjs';
import { capturePair, openReference, referenceModal } from './parity-evidence.mjs';
import { visualSizes } from './visual-matrix.mjs';

const desktop = visualSizes.find(({ name }) => name === 'desktop');
const phone = visualSizes.find(({ name }) => name === 'phone');

for (const size of [phone, desktop]) {
  test(`${size.name} modal exposes a dialog and only outside taps close it`, async ({ page }) => {
    await boot(page, size, 'signed-out');
    await clickAction(page, '去登录');
    const panel = dialogPanel(page, '登录');
    await expect(panel).toBeVisible();
    await expect(page.getByRole('dialog', { name: '登录', exact: true })).toHaveCount(1);
    await expect(page.getByRole('button', { name: /^登录 官方/ })).toHaveCount(0);
    const frame = await panel.boundingBox();
    expect(frame).toBeTruthy();
    expect(frame.x).toBeGreaterThan(2);
    await page.mouse.click(frame.x + 32, frame.y + 12);
    await expect(panel).toBeAttached();
    await page.mouse.click(Math.max(1, frame.x / 2), frame.y + frame.height / 2);
    await expect(panel).toHaveCount(0);
  });
}

test('desktop opens the first online device by default and keeps explicit navigation', async ({ page, context }, info) => {
  await boot(page, desktop, 'success');
  await expect(page.getByText('绑定了 1 个账号', { exact: true })).toBeAttached();
  const reference = await openReference(context, desktop, 'success', 'Dark');
  await reference.evaluate(() => {
    const mf = window.MF;
    mf.state.dview = null;
    mf.renderNav();
    mf.renderPage();
  });
  await expect(reference.locator('#page .dk-name')).toHaveText('演示工作站');
  await capturePair(page, reference, info, 'desktop-initial-device', 'initial-device');

  await clickAction(page, '更多工具');
  await reference.locator('#page [data-act="dk-more"]').click();
  await expect(dialogPanel(page, '更多工具')).toBeAttached();
  await expect(reference.locator('.overlay .dialog')).toBeVisible();
  await capturePair(page, reference, info, 'desktop-device-more-tools', 'device-more-tools');
  await clickDialogAction(page, '更多工具', '关闭');
  await navigate(page, '我的设备');
  await expect(page.getByText('绑定了 1 个账号', { exact: true })).toHaveCount(0);
  await expect(page.getByText('演示工作站', { exact: true }).last()).toBeAttached();
});

test('desktop settings secondary tabs', async ({ page, context }, info) => {
  await boot(page, desktop, 'success');
  await navigate(page, '我的');
  const reference = await openReference(context, desktop, 'success', 'Dark', 'mine');
  // 线路页放在最后，接着验证页内的直达按钮。
  for (const [tab, label, sentinel] of [
    ['safe', '安全', '防窥模式'], ['about', '关于', '开源与许可'], ['route', '线路', '默认线路'],
  ]) {
    await clickAction(page, label);
    const referenceTab = reference.locator(`[data-act="set-tab"][data-key="${tab}"]`);
    await referenceTab.click();
    await expect(referenceTab).toHaveClass('on');
    await expect(page.getByText(sentinel, { exact: true })).toBeAttached();
    await capturePair(page, reference, info, `desktop-settings-${tab}`, `settings-${tab}`);
  }
  await expect(page.getByText('此功能当前不可用，可查看自有服务器详情', { exact: true })).toBeAttached();
  await clickSemantic(page, page.getByRole('button', { name: '线路与登录', exact: true }));
  await expect(page.getByRole('heading', { name: '服务器', exact: true })).toBeAttached();
  await reference.locator('#page [data-act="dview"][data-view="servers"]').click();
  await expect(reference.getByRole('heading', { name: '服务器', exact: true })).toBeVisible();
});

for (const [scene, label] of [['settings', '设置'], ['licenses', '开源与许可']]) {
  test(`phone ${scene} dialogs`, async ({ page, context }, info) => {
    await boot(page, phone, 'success');
    await navigate(page, '我的');
    await clickAction(page, label);
    await expect(dialogPanel(page, label)).toBeAttached();
    const reference = await openReference(context, phone, 'success', 'Dark', 'mine');
    await referenceModal(reference, { type: scene });
    await capturePair(page, reference, info, `phone-${scene}-dialog`, `${scene}-dialog`);
    await clickDialogAction(page, label, '关闭');
    await expect(dialogPanel(page, label)).toHaveCount(0);
  });
}

for (const size of [phone, desktop]) {
  test(`${size.name} authenticated self-hosted server details`, async ({ page, context }, info) => {
    const name = '演示家庭服务器';
    await boot(page, size, 'success');
    await navigate(page, '服务器');
    await clickAction(page, name);
    const panel = dialogPanel(page, name);
    await expect(panel).toBeAttached();
    await expect.poll(() => panel.ariaSnapshot()).toMatch(/地址[\s\S]*https:\/\/home\.preview\.example\.invalid(?=[\s"']|$)/);
    await expect.poll(() => panel.ariaSnapshot()).toMatch(/官方转交[\s\S]*此功能暂不可用/);
    const reference = await openReference(context, size, 'success', 'Dark', 'servers');
    await referenceModal(reference, { type: 'server-detail', id: '1' });
    await capturePair(page, reference, info, `${size.name}-self-hosted-detail`, 'self-hosted-detail');
  });
}

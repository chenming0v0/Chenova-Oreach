import { test, expect } from './evidence.mjs';
import { boot, clickAction, clickSemantic, control, field, navigate, useForm } from './interactions.mjs';
import { readFinalState } from './final-state.mjs';
import { callsFor, openDevice, openRoute } from './flows.mjs';
import { dialogPanel } from './semantic-locators.mjs';
import { capturePair, openReference, referenceModal } from './parity-evidence.mjs';
import { visualSizes } from './visual-matrix.mjs';

const origin = 'https://new.preview.example.invalid';
const fingerprint = 'A1'.repeat(32);
const longServerName = 'oreach-gateway-multiregion-prod';
const longAuthority = `${longServerName}.remote-access.control-platform.east.example.invalid:8443`;
const longOrigin = `https://${longAuthority}`;

async function enterPublicField(page, label, value) {
  const input = field(page, label);
  await clickSemantic(page, input);
  const backing = page.locator('.compose-backing-field');
  await expect(backing).toBeFocused();
  await page.keyboard.insertText(value);
  await expect(input).toHaveText(value);
  await page.keyboard.press('Tab');
}

for (const size of visualSizes.filter(({ name }) => name === 'phone' || name === 'desktop')) {
  test(`${size.name} login picker`, async ({ page, context }, info) => {
    await boot(page, size, 'signed-out');
    const reference = await openReference(context, size, 'signed-out', 'Dark');
    await clickAction(page, '去登录');
    await expect(dialogPanel(page, '登录')).toBeAttached();
    await referenceModal(reference, { type: 'login-pick' });
    await capturePair(page, reference, info, `${size.name}-login-pick`, 'login-pick');
  });

  test(`${size.name} default route before choosing a target`, async ({ page, context }, info) => {
    await boot(page, size, 'success');
    await navigate(page, '服务器');
    const reference = await openReference(context, size, 'success', 'Dark', 'servers');
    await clickAction(page, '默认线路');
    const picker = dialogPanel(page, '默认线路');
    await expect(picker).toBeAttached();
    await expect(control(page, '自动选择')).toBeAttached();
    await expect(picker.getByText('演示家庭服务器', { exact: true })).toBeAttached();
    await expect(picker.getByText('暂无可用线路', { exact: true })).toBeAttached();
    await expect(control(page, '演示家庭服务器', picker)).toHaveCount(0);
    await reference.locator('.route-card').click();
    await expect(reference.getByText('自动选择', { exact: true })).toBeVisible();
    await capturePair(page, reference, info, `${size.name}-default-route`, 'default-route');
  });

  test(`${size.name} default retest measures servers after browsing a device`, async ({ page, context }, info) => {
    await boot(page, size, 'success');
    await openDevice(page);
    await expect.poll(async () => (await callsFor(page, 'routes')).length).toBeGreaterThan(0);
    if (size.platform === 'android') await clickAction(page, '返回');
    await navigate(page, '服务器');
    await clickAction(page, '默认线路');
    const measure = control(page, '重新测速');
    await expect(measure).toBeEnabled();
    const samples = async () => (await callsFor(page, 'backend')).filter(call => call.request.path === '/v0/capabilities');
    const previous = (await samples()).length;
    await clickSemantic(page, measure);
    await expect.poll(async () => (await samples()).length - previous).toBe(2);
    const measured = (await samples()).slice(previous);
    expect(new Set(measured.map(call => call.request.url)).size).toBe(2);
    expect(measured.every(call => call.response && call.request.method === 'GET')).toBe(true);
    await expect(measure).toBeEnabled();
    const routePanel = dialogPanel(page, '默认线路');
    await expect.poll(() => routePanel.ariaSnapshot()).toMatch(/服务器 HTTPS 测速[\s\S]*\d+(?:\.\d+)? ms/);
    expect(await routePanel.ariaSnapshot()).not.toMatch(/当前设备暂无可用线路|目标未在线等待连接/);
    expect(await callsFor(page, 'connect')).toHaveLength(0);
    const reference = await openReference(context, size, 'success', 'Dark', 'servers');
    await reference.locator('.route-card').click();
    await reference.locator('[data-act="remeasure"]').click();
    await expect(reference.getByRole('button', { name: '重新测速' })).toBeEnabled();
    await capturePair(page, reference, info, `${size.name}-default-route-measured`, 'default-route-measured', 'synthetic-server-https-timing');
  });

  test(`${size.name} official authenticated details`, async ({ page, context }, info) => {
    await boot(page, size, 'success');
    await navigate(page, '服务器');
    const reference = await openReference(context, size, 'success', 'Dark', 'servers');
    await clickAction(page, '官方服务器');
    await expect(dialogPanel(page, '官方服务器')).toBeAttached();
    await referenceModal(reference, { type: 'official-detail' });
    await capturePair(page, reference, info, `${size.name}-official-detail`, 'official-detail');
  });

  for (const [scene, label, modal, title] of [
    ['official-login', '官方服务器', { type: 'login-official', account: '', password: '' }, '登录官方服务器'],
    ['tailscale-login', 'Tailscale', { type: 'login-ts', key: '' }, '登录 Tailscale'],
    ['server-add', '添加服务器', { type: 'add-server', step: 1, url: '', fp: '', name: '', pwd: '' }, '添加服务器'],
  ]) test(`${size.name} ${scene}`, async ({ page, context }, info) => {
    const scenario = label === '添加服务器' ? 'empty' : 'signed-out';
    await boot(page, size, scenario);
    await navigate(page, '服务器');
    await clickSemantic(page, control(page, label).last());
    await expect(dialogPanel(page, title)).toBeAttached();
    const reference = await openReference(context, size, 'signed-out', 'Dark', 'servers');
    if (scenario === 'empty') await reference.evaluate(() => {
      window.MF.state.auth.servers = [];
      window.MF.renderPage();
    });
    await referenceModal(reference, modal);
    await capturePair(page, reference, info, `${size.name}-${scene}`, scene);
    if (scene === 'tailscale-login') {
      await clickAction(page, '使用 Auth Key');
      await expect(page.getByRole('textbox')).toHaveCount(1);
      await reference.evaluate(() => window.MF.update({ keyMode: true, key: '' }));
      await capturePair(page, reference, info, `${size.name}-tailscale-auth-key`, 'tailscale-auth-key');
      await context.route('https://login.tailscale.com/**', route => route.abort());
      await clickAction(page, '浏览器授权登录');
      await expect(dialogPanel(page, '等待授权')).toBeAttached();
      await reference.evaluate(() => window.MF.update({ waiting: true }));
      await capturePair(page, reference, info, `${size.name}-tailscale-awaiting-auth`, 'tailscale-awaiting-auth', 'synthetic-account-service');
    }
    if (scene === 'server-add') {
      const inputs = dialogPanel(page, title).getByRole('textbox').and(page.locator('div[contenteditable="true"]'));
      await clickAction(page, '高级选项');
      await expect(inputs).toHaveCount(size.platform === 'android' ? 4 : 3);
      await clickAction(page, '收起高级选项');
      await expect(inputs).toHaveCount(2);
      await useForm(page, title, ['服务器地址', '证书指纹（SHA-256）']);
      await enterPublicField(page, '服务器地址', origin);
      await enterPublicField(page, '证书指纹（SHA-256）', fingerprint);
      await clickAction(page, '下一步');
      await expect(dialogPanel(page, '核对证书指纹')).toBeAttached();
      await reference.evaluate(({ url, fp }) => window.MF.update({ step: 2, url, fp }), { url: origin, fp: fingerprint });
      await capturePair(page, reference, info, `${size.name}-server-fingerprint`, 'server-fingerprint');
      await clickAction(page, size.platform === 'android' ? '信任并保存' : '信任并继续');
      await expect(dialogPanel(page, '登录 new.preview.example.invalid')).toBeAttached();
      await reference.evaluate(() => window.MF.update({ step: 3, name: '', pwd: '' }));
      await capturePair(page, reference, info, `${size.name}-server-credentials`, 'server-credentials', 'synthetic-account-service');
    }
  });

  test(`${size.name} adds a long server address without a custom name`, async ({ page, context }, info) => {
    await boot(page, size, 'signed-out');
    await navigate(page, '服务器');
    await clickAction(page, '添加');
    await useForm(page, '添加服务器', ['服务器地址', '证书指纹（SHA-256）']);
    await enterPublicField(page, '服务器地址', longOrigin);
    await enterPublicField(page, '证书指纹（SHA-256）', fingerprint);
    await clickAction(page, '下一步');
    const review = dialogPanel(page, '核对证书指纹');
    await expect.poll(() => review.ariaSnapshot()).toContain(longAuthority);
    const reference = await openReference(context, size, 'signed-out', 'Dark', 'servers');
    await referenceModal(reference, { type: 'add-server', step: 2, url: longOrigin, fp: fingerprint });
    await capturePair(page, reference, info, `${size.name}-long-server-fingerprint`, 'long-server-fingerprint');
    await clickAction(page, size.platform === 'android' ? '信任并保存' : '信任并继续');
    const credentialsTitle = `登录 ${longAuthority}`;
    await expect(dialogPanel(page, credentialsTitle)).toBeAttached();
    if (size.platform === 'windows') {
      await clickAction(page, '高级选项');
      await useForm(page, credentialsTitle, ['账号', '密码', '服务器备注']);
      await expect(field(page, '服务器备注')).toHaveText(longServerName);
    }
  });

  test(`${size.name} account dialog never reveals saved credentials`, async ({ page, context }, info) => {
    await boot(page, size, 'password-visibility');
    await navigate(page, '我的');
    await expect(page.getByText(/账号密码|显示密码|隐藏密码/)).toHaveCount(0);
    if (size.platform === 'windows') {
      await clickAction(page, '账号');
      await clickAction(page, '我的账号');
    } else await clickAction(page, '官方演示账号');
    await expect(dialogPanel(page, '我的账号')).toBeAttached();
    await expect(page.getByText(/账号密码|显示密码|隐藏密码/)).toHaveCount(0);
    const reference = await openReference(context, size, 'success', 'Dark', 'mine');
    await referenceModal(reference, { type: 'account' });
    await capturePair(page, reference, info, `${size.name}-account`, 'account');
    await clickAction(page, '在「我的」页显示');
    await expect(control(page, '确定')).toBeAttached();
    await reference.locator('.dialog [data-act="display-pick"]').click();
    await expect(reference.getByRole('button', { name: '确定' })).toBeVisible();
    await capturePair(page, reference, info, `${size.name}-display-identity`, 'display-identity');
    const display = dialogPanel(page, '「我的」页显示');
    const selfHosted = '自有服务器 · 演示家庭服务器';
    await clickSemantic(page, control(page, selfHosted, display), true, undefined, true);
    await reference.getByRole('button', { name: selfHosted, exact: true }).click();
    await expect.poll(async () => (await readFinalState(page)).states.map(state => state.display_identity_id)).toEqual(['1', '1']);
    await clickSemantic(page, control(page, '确定', display));
    await reference.getByRole('button', { name: '确定', exact: true }).click();
    const account = dialogPanel(page, '我的账号');
    await expect.poll(() => account.ariaSnapshot()).toMatch(/演示家庭服务器[\s\S]{0,160}显示中/);
    await expect(reference.locator('.dialog .dlg-row').filter({ hasText: '演示家庭服务器' })
      .getByText('显示中', { exact: true })).toBeVisible();
    await expect(account.getByText(/账号密码|显示密码|隐藏密码/)).toHaveCount(0);
    await capturePair(page, reference, info, `${size.name}-display-identity-selected`, 'display-identity-selected');
  });

  for (const [device, id] of [['演示工作站', 'official-workstation'], ['演示手机', 'official-phone']]) {
    test(`${size.name} device ${id}`, async ({ page, context }, info) => {
      await boot(page, size, 'success');
      await openDevice(page, device);
      if (size.platform === 'android') await expect(page.getByRole('heading', { name: device, exact: true })).toBeAttached();
      const reference = await openReference(context, size, 'success', 'Dark');
      const referenceDevice = size.platform === 'windows'
        ? `#page [data-act="dview"][data-view="device:${id}"]`
        : `#page [data-act="open-device"][data-id="${id}"]`;
      await reference.locator(referenceDevice).click();
      await expect(reference.locator('#page').getByText(device, { exact: true }).first()).toBeVisible();
      await expect(reference.locator('.overlay .dialog')).toHaveCount(0);
      if (id === 'official-phone') {
        await expect.poll(() => page.locator('body').ariaSnapshot())
          .toMatch(/^- text: 离线$[\s\S]*目录记录为不接收远程协助/m);
      }
      await capturePair(page, reference, info, `${size.name}-device-${id}`, `device-${id}`);
      if (id === 'official-workstation') {
        if (size.platform === 'android') await expect(control(page, '连接')).toBeAttached();
        if (size.platform === 'windows') {
          await clickAction(page, '更多');
          await clickAction(page, '设备详情');
        } else await clickSemantic(page, page.getByRole('button', { name: '更多', exact: true }).first());
        await expect(control(page, '重命名')).toBeAttached();
        await referenceModal(reference, { type: 'device-info', id });
        await capturePair(page, reference, info, `${size.name}-device-info`, 'device-info');
        await clickAction(page, '完成', true);
        await reference.evaluate(() => window.MF.closeAll());
        await openRoute(page);
        await expect(dialogPanel(page, '远程控制 · 选择线路')).toBeAttached();
        await referenceModal(reference, { type: 'connect-route', id, mode: 'control', pick: null });
        await capturePair(page, reference, info, `${size.name}-device-route-unavailable`, 'device-route-unavailable');
      }
    });
  }
}

test('desktop notices and menu', async ({ page, context }, info) => {
  test.setTimeout(90_000);
  const size = visualSizes.find(({ name }) => name === 'desktop');
  await boot(page, size, 'success');
  await navigate(page, '我的设备');
  const reference = await openReference(context, size, 'success', 'Dark');
  const dismissMenus = async () => {
    const outsideX = Math.round(size.width / 2);
    const outsideY = size.height - 32;
    await page.mouse.click(outsideX, outsideY);
    await reference.mouse.click(outsideX, outsideY);
    await expect(reference.locator('.popover')).toHaveCount(0);
  };
  await clickAction(page, '通知');
  await reference.locator('[data-pop="notice"]').click();
  await expect(reference.locator('.popover')).toBeVisible();
  await expect(control(page, '远程协助请求')).toBeAttached();
  await capturePair(page, reference, info, 'desktop-notices', 'notices');
  await dismissMenus();
  await clickAction(page, '菜单');
  await reference.locator('[data-pop="menu"]').click();
  await expect(reference.locator('.popover')).toBeVisible();
  await expect(control(page, '新手引导')).toBeAttached();
  await capturePair(page, reference, info, 'desktop-menu', 'menu');
  await dismissMenus();
  await clickAction(page, '手机作副屏');
  await reference.locator('[data-pop="screen"]').click();
  await expect(control(page, '布局方向')).toBeAttached();
  await capturePair(page, reference, info, 'desktop-secondary-screen', 'secondary-screen');
});

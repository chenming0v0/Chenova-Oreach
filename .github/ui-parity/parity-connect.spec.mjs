import { test, expect } from './evidence.mjs';
import { boot, capture, clickAction, clickDialogAction, clickSemantic, control, dtoCalls, field, navigate, useForm } from './interactions.mjs';
import { readFinalState } from './final-state.mjs';
import { assertZeroMedia, authKey, callsFor, lastCall, openDevice, openRoute } from './flows.mjs';
import { dialogPanel, routeDialog } from './semantic-locators.mjs';
import { capturePair, openReference, referenceModal } from './parity-evidence.mjs';
import { visualSizes } from './visual-matrix.mjs';

const device = '演示 Tailnet 工作站';
const target = 'demo-tailnet-peer';
const scope = 'synthetic-tailnet-no-media';

async function connectTailnetFixture(page) {
  await navigate(page, '服务器');
  await clickAction(page, 'Tailscale');
  await clickAction(page, '使用 Auth Key');
  await useForm(page, '登录 Tailscale', ['Auth Key']);
  await page.bringToFront();
  const keyField = field(page, 'Auth Key');
  await clickSemantic(page, keyField);
  await expect(page.locator('.compose-backing-field')).toBeFocused();
  await page.keyboard.insertText(authKey);
  const mask = '•'.repeat(authKey.length);
  await expect.poll(async () => await keyField.textContent() === mask,
    { message: 'Auth Key 应已接收完整输入并遮蔽' }).toBe(true);
  await page.keyboard.press('Tab');
  await clickDialogAction(page, '登录 Tailscale', '登录', true);
  expect((await lastCall(page, 'tailscale', 'login_auth_key')).response.logged_in).toBe(true);
  await expect(dialogPanel(page, '登录 Tailscale')).toHaveCount(0);
}

for (const size of visualSizes.filter(({ name }) => name === 'phone' || name === 'desktop')) {
  test(`${size.name} shows a discovered candidate on the servers card without dialing`, async ({ page, context }, info) => {
    test.setTimeout(90_000);
    await boot(page, size, 'tailnet-media');
    await connectTailnetFixture(page);
    const reference = await openReference(context, size, 'signed-out', 'Dark', 'servers');
    await reference.evaluate(({ name, platform }) => {
      const mf = window.MF;
      mf.state.auth = mf.seed('ts');
      mf.lines = () => [{ id: 'ts-direct', src: 'ts', srcKey: 'ts', name, sub: 'WireGuard 加密', ok: true, base: null }];
      if (platform === 'windows') mf.setView('servers');
      else mf.setTab('servers');
    }, { name: device, platform: size.platform });
    await expect(reference.locator('.route-card .rc-name')).toHaveText(device);

    await openDevice(page, device);
    await expect.poll(async () => (await readFinalState(page)).states.filter(state =>
      state.route_target === target && state.dialable_line_count > 0).length).toBe(2);
    if (size.platform === 'android') await clickAction(page, '返回');
    await navigate(page, '服务器');
    await expect.poll(() => control(page, '默认线路').ariaSnapshot()).toContain(device);
    if (size.platform === 'windows') {
      const sidebar = control(page, '线路与登录');
      await expect.poll(() => sidebar.ariaSnapshot()).toContain('待测速');
      await expect.poll(() => sidebar.ariaSnapshot()).not.toContain('null ms');
    }
    await capturePair(page, reference, info, `${size.name}-default-route-nonempty`, 'default-route-nonempty', scope);
    expect(await callsFor(page, 'connect')).toHaveLength(0);
    assertZeroMedia(await dtoCalls(page));
  });

  test(`${size.name} Tailnet picker, waiting, failure and explicit retry`, async ({ page, context }, info) => {
    test.setTimeout(90_000);
    await boot(page, size, 'tailnet-media-expired');
    await connectTailnetFixture(page);
    await openDevice(page, device);
    const reference = await openReference(context, size, 'signed-out', 'Dark');
    await reference.evaluate(({ name, id }) => {
      const mf = window.MF;
      mf.state.auth = mf.seed('ts');
      mf.DEVICES = [{ name, id, did: id, os: 'win', online: true, shot: false, via: ['ts'] }];
      mf.lines = () => [{ id: 'demo-tailscale-fixture', src: 'ts', srcKey: 'ts', name, sub: 'WireGuard 加密', ok: true, base: null }];
      mf.renderShell();
      mf.setTab('devices');
    }, { name: device, id: target });
    const referenceDevice = size.platform === 'windows'
      ? `#page [data-act="dview"][data-view="device:${target}"]`
      : `#page [data-act="open-device"][data-id="${target}"]`;
    await reference.locator(referenceDevice).click();
    await expect(reference.locator('.overlay .dialog')).toHaveCount(0);
    await openRoute(page);
    const discovery = await lastCall(page, 'routes');
    const route = discovery.response.routes.find(candidate => candidate.source === 'tailscale' && candidate.available);
    expect(route?.target_device_id).toBe(target);
    const confirmRoute = control(page, '连接', routeDialog(page));
    await expect(confirmRoute).toBeEnabled();
    await referenceModal(reference, { type: 'connect-route', id: target, mode: 'control', pick: null });
    await capturePair(page, reference, info, `${size.name}-tailnet-picker`, 'tailnet-picker', scope);
    expect(await callsFor(page, 'connect')).toHaveLength(0);

    await clickSemantic(page, confirmRoute, true, undefined, true);
    const start = await lastCall(page, 'connect');
    expect(start.request).toMatchObject({ route_id: route.route_id, target_device_id: target, user_confirmed: true });
    await expect(dialogPanel(page, '正在连接')).toBeAttached();
    await reference.evaluate(({ name, id }) => {
      const mf = window.MF;
      mf.closeAll();
      mf.open({ type: 'connect', name, deviceId: id, mode: 'control', path: mf.pathOf(mf.lines()[0]), stage: 1 });
    }, { name: device, id: target });
    await capturePair(page, reference, info, `${size.name}-tailnet-awaiting`, 'tailnet-awaiting', scope);

    await expect.poll(() => callsFor(page, 'tailnet_media', 'get').then(calls => calls.some(({ response }) =>
      response?.state === 'expired' && response.error === 'authorization_expired')), { timeout: 30_000 }).toBe(true);
    const failure = dialogPanel(page, '连接失败');
    await expect(control(page, '重新查询线路', failure)).toBeEnabled();
    await reference.evaluate(() => window.MF.update({ fail: true }));
    await capturePair(page, reference, info, `${size.name}-tailnet-expired`, 'tailnet-expired', scope);
    await clickDialogAction(page, '连接失败', '重新查询线路');
    await expect(confirmRoute).toBeEnabled();
    const retryDiscovery = await lastCall(page, 'routes');
    const refreshedRoute = retryDiscovery.response.routes.find(candidate => candidate.source === 'tailscale' && candidate.available);
    expect(refreshedRoute?.target_device_id).toBe(target);
    expect(refreshedRoute.route_id).not.toBe(start.request.route_id);
    await reference.locator('[data-act="fail-switch"]').click();
    await capturePair(page, reference, info, `${size.name}-tailnet-reselect`, 'tailnet-reselect', scope);
    expect(await callsFor(page, 'connect')).toHaveLength(1);
    await clickSemantic(page, confirmRoute, true, undefined, true);
    await expect.poll(async () => (await callsFor(page, 'connect')).length).toBe(2);
    const retry = await lastCall(page, 'connect');
    expect(retry.request).toMatchObject({ route_id: refreshedRoute.route_id, target_device_id: target, user_confirmed: true });
    assertZeroMedia(await dtoCalls(page));
  });

  test(`${size.name} refuses expired candidates and cancels pending approval`, async ({ page }, info) => {
    test.setTimeout(125_000);
    await boot(page, size, 'tailnet-media');
    await connectTailnetFixture(page);
    await openDevice(page, device);
    await openRoute(page);
    const picker = routeDialog(page);
    const confirmRoute = control(page, '连接', picker);
    await expect(confirmRoute).toBeEnabled();
    await expect.poll(() => picker.ariaSnapshot()).toContain('可连接 · 30 秒内有效');
    const initial = (await lastCall(page, 'routes')).response.routes.find(candidate => candidate.source === 'tailscale' && candidate.available);
    expect(initial?.target_device_id).toBe(target);
    await capture(page, info, `${size.name}-candidate-valid`);
    await expect(picker.getByText('线路已过期，请重新查询', { exact: true })).toBeAttached({ timeout: 40_000 });
    await expect(confirmRoute).toBeDisabled();
    await expect.poll(() => picker.ariaSnapshot()).toMatch(/WireGuard 加密 · 连接路径待确认\s+已过期/);
    await expect.poll(() => picker.ariaSnapshot()).not.toContain('可连接 · 30 秒内有效');
    await clickSemantic(page, confirmRoute, false);
    expect(await callsFor(page, 'connect')).toHaveLength(0);
    await capture(page, info, `${size.name}-candidate-expired`);

    await clickSemantic(page, control(page, '重新查询', picker));
    await expect(confirmRoute).toBeEnabled();
    await expect.poll(() => picker.ariaSnapshot()).toContain('可连接 · 30 秒内有效');
    const renewed = (await lastCall(page, 'routes')).response.routes.find(candidate => candidate.source === 'tailscale' && candidate.available);
    expect(renewed?.route_id).not.toBe(initial.route_id);
    await expect.poll(() => picker.ariaSnapshot()).not.toContain('已过期');
    await capture(page, info, `${size.name}-candidate-renewed`);
    expect(await callsFor(page, 'connect')).toHaveLength(0);
    await clickSemantic(page, confirmRoute, true, undefined, true);
    const start = await lastCall(page, 'connect');
    expect(start.request).toMatchObject({ route_id: renewed.route_id, target_device_id: target, user_confirmed: true });
    await expect.poll(async () => (await callsFor(page, 'tailnet_media', 'get')).some(call =>
      call.request.session_id === start.response.session_id && call.response?.state === 'pending')).toBe(true);
    await clickDialogAction(page, '正在连接', '取消');
    await expect(dialogPanel(page, '正在连接')).toHaveCount(0);
    await expect.poll(async () => (await callsFor(page, 'tailnet_media', 'cancel')).some(call =>
      call.request.session_id === start.response.session_id && call.response?.state === 'cancelled')).toBe(true);
    expect(await callsFor(page, 'connect')).toHaveLength(1);
    await capture(page, info, `${size.name}-cancelled-pending-approval`);
    assertZeroMedia(await dtoCalls(page));
  });

  test(`${size.name} ignores a route result that arrives after cancelling the picker`, async ({ page }, info) => {
    test.setTimeout(100_000);
    await boot(page, size, 'tailnet-media', 'Dark', { 'route-delay': 'late' });
    await connectTailnetFixture(page);
    await openDevice(page, device);
    await openRoute(page);
    const picker = routeDialog(page);
    await expect(picker.getByText('正在查询可用线路…', { exact: true })).toBeAttached();
    await expect(control(page, '连接', picker)).toBeDisabled();
    await capture(page, info, `${size.name}-slow-route-before-cancel`);
    await clickDialogAction(page, '远程控制 · 选择线路', '取消');
    await expect(picker).toHaveCount(0);
    const lateDiscovery = async () => (await callsFor(page, 'routes')).find(call => call.request.target_device_id === target);
    expect(await lateDiscovery()).toBeUndefined();
    await expect.poll(async () => (await lateDiscovery())?.response?.routes.some(candidate => candidate.available), { timeout: 25_000 }).toBe(true);
    await expect.poll(async () => {
      const observed = (await readFinalState(page))?.states || [];
      return observed.length === 2 && observed.every(state => !state.routes_busy && state.route_target === null && state.dialable_line_count === 0);
    }).toBe(true);
    await expect(picker).toHaveCount(0);
    expect(await callsFor(page, 'connect')).toHaveLength(0);
    await capture(page, info, `${size.name}-slow-route-late-result`);
    assertZeroMedia(await dtoCalls(page));
  });
}

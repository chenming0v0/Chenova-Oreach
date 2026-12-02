import { test, expect } from './evidence.mjs';
import { control, dtoCalls } from './interactions.mjs';
import { readFinalState } from './final-state.mjs';

test('landscape loads a second device page at the scroll boundary', async ({ page }) => {
  await page.setViewportSize({ width: 844, height: 390 });
  await page.goto('/app.html?platform=android&scenario=parity-pagination&theme=Dark&framed=1&motion=still');
  await expect(page.locator('body')).toHaveAttribute('data-preview-ready', 'true', { timeout: 60_000 });
  await expect(control(page, '演示租约过期设备')).toBeAttached();
  const requests = async () => (await dtoCalls(page)).filter(call => call.operation === 'control_plane' && call.request.op === 'list' && call.request.cursor);
  expect(await requests()).toHaveLength(0);
  await page.mouse.move(422, 240);
  await page.mouse.wheel(0, 1700);
  await expect.poll(async () => (await requests()).map(call => [call.request.profile_id, call.request.cursor])).toEqual([['demo-official', 'demo page/2+']]);
  await expect.poll(async () => (await readFinalState(page))?.states?.map(state => state.phone_device_count)).toEqual([5, 5]);
  await expect(control(page, '演示平板')).toBeAttached();
  await expect(control(page, '加载更多设备')).toHaveCount(0);
});

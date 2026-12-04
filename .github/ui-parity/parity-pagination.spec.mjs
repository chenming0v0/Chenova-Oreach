import { test, expect, record, settleSemantics } from './evidence.mjs';
import { boot, control, dtoCalls } from './interactions.mjs';
import { readFinalState } from './final-state.mjs';
import { visualSizes } from './visual-matrix.mjs';

test('landscape loads a second device page at the scroll boundary', async ({ page }) => {
  const size = visualSizes.find(({ name }) => name === 'landscape');
  await boot(page, size, 'parity-pagination');
  const counts = async () => (await readFinalState(page))?.states?.map(state => state.phone_device_count);
  await expect.poll(counts).toEqual([4, 4]);
  await expect(control(page, '演示租约过期设备')).toBeAttached();
  const requests = async () => (await dtoCalls(page)).filter(call => call.operation === 'control_plane' && call.request.op === 'list' && call.request.cursor);
  expect(await requests()).toHaveLength(0);
  const point = { x: size.width / 2, y: Math.round(size.height * 0.58) };
  for (let attempt = 0; attempt < 8 && !(await requests()).length; attempt++) {
    await record(page, 'wheel', { point, deltaY: 480, purpose: 'device-list-pagination' });
    await page.mouse.move(point.x, point.y);
    await page.mouse.wheel(0, 480);
    await settleSemantics(page);
  }
  await expect.poll(async () => (await requests()).map(call => [call.request.profile_id, call.request.cursor])).toEqual([['demo-official', 'demo page/2+']]);
  await expect.poll(counts).toEqual([5, 5]);
  await expect(control(page, '演示平板')).toBeAttached();
  await expect(control(page, '加载更多设备')).toHaveCount(0);
  expect(await requests()).toHaveLength(1);
});

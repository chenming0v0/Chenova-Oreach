// SPDX-License-Identifier: AGPL-3.0-only
import { expect, record, test } from './evidence.mjs';
import { readFinalState } from './final-state.mjs';
import { boot, clickAction, clickDialogAction, navigate, reveal } from './interactions.mjs';
import { control, dialogPanel } from './semantic-locators.mjs';
import { visualSizes } from './visual-matrix.mjs';

async function clickServerActionsRow(page, panel, label) {
  const geometry = await reveal(page, control(page, label, panel));
  const frame = await panel.boundingBox();
  expect(frame).toBeTruthy();
  // 在弹窗右半侧的留白处点按，覆盖文字范围以外的点击区域。
  const x = frame.x + frame.width * 0.75;
  const { y } = geometry.point;
  expect(x).toBeGreaterThan(geometry.visible.x);
  expect(x).toBeLessThan(geometry.visible.x + geometry.visible.width);
  await record(page, 'server-actions-row-click', { label, x, y });
  await page.mouse.click(x, y);
}

async function accountSelection(page) {
  const { states } = await readFinalState(page);
  return states.map(state => ({
    slot: state.slot,
    profiles: state.profiles.map(profile => profile.id),
    identities: state.ordered_identity_ids,
    displayed: state.display_identity_id,
  }));
}

for (const size of visualSizes.filter(({ name }) => name === 'phone' || name === 'desktop')) {
  test(`${size.name} toggles self-hosted server actions across the row`, async ({ page }) => {
    const name = '演示家庭服务器';
    await boot(page, size, 'success');
    await navigate(page, '服务器');
    await clickAction(page, name);
    const panel = dialogPanel(page, name);
    await expect(panel).toBeAttached();
    const actions = size.name === 'phone'
      ? ['编辑地址与信任', '测量到服务器', '退出登录']
      : ['测量到服务器', '退出登录'];
    const before = await accountSelection(page);

    await clickServerActionsRow(page, panel, '其他操作');
    await expect(control(page, '收起其他操作', panel)).toHaveCount(1);
    for (const label of actions) await expect(control(page, label, panel)).toHaveCount(1);

    await clickServerActionsRow(page, panel, '收起其他操作');
    await expect(control(page, '其他操作', panel)).toHaveCount(1);
    for (const label of actions) await expect(control(page, label, panel)).toHaveCount(0);

    await clickDialogAction(page, name, '删除服务器');
    await expect(control(page, '确认删除', panel)).toHaveCount(1);
    expect(await accountSelection(page)).toEqual(before);
  });
}

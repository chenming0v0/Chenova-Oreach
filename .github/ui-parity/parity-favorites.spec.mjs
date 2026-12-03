import { test, expect } from './evidence.mjs';
import { boot, capture, clickAction, clickDialogAction, clickSemantic, control, dtoCalls, field, navigate, useForm } from './interactions.mjs';
import { inspectGeometry } from './geometry.mjs';
import { dialogPanel } from './semantic-locators.mjs';
import { visualSizes } from './visual-matrix.mjs';

const phone = visualSizes.find(({ name }) => name === 'phone');
const landscape = visualSizes.find(({ name }) => name === 'landscape');
const partnerField = '伙伴的设备 ID';
const partnerId = '6a'.repeat(32);
const alternateId = '7b'.repeat(32);
const partnerName = '演示伙伴设备';
const official = '官方演示服务';
const selfHosted = '演示家庭服务器';

async function openFavorites(page) {
  await clickAction(page, '收藏设备');
  const favorites = dialogPanel(page, '收藏设备');
  await expect(favorites).toBeAttached();
  return favorites;
}

async function enterPartnerId(page, id) {
  const input = field(page, partnerField);
  await clickSemantic(page, input);
  await expect(page.locator('.compose-backing-field')).toBeFocused();
  await page.keyboard.press('ControlOrMeta+A');
  await page.keyboard.insertText(id);
  await expect(input).toHaveText(id);
  await page.keyboard.press('Tab');
}

async function expectNoDiscoveryOrDial(page) {
  expect((await dtoCalls(page)).filter(call => ['routes', 'connect'].includes(call.operation))).toHaveLength(0);
}

test('phone cancels a draft and saves an existing favorite ID under a second account', async ({ page }, info) => {
  await boot(page, phone, 'success', 'Dark', { fixture: 'library' });
  await navigate(page, '远程协助');
  await useForm(page, partnerField, [partnerField]);
  await enterPartnerId(page, alternateId);
  const favorites = await openFavorites(page);
  const button = label => control(page, label, favorites);
  const remove = button('取消收藏');
  await expect(remove).toHaveCount(1);
  await expect(favorites.getByText('设备 ID · 7b7b7b7b…7b7b7b', { exact: true })).toBeAttached();
  await expect(button(official)).toHaveCount(0);
  await expect(button(selfHosted)).toHaveCount(0);
  await clickSemantic(page, button('收藏当前设备'));
  await expect(button(official)).toBeEnabled();
  await expect(button(selfHosted)).toBeEnabled();
  await expect(button('收藏')).toHaveCount(0);
  await clickSemantic(page, button(official));
  await clickSemantic(page, button('切换账号'));
  await clickSemantic(page, button(selfHosted));
  await expect(favorites.getByText(`收藏到：${selfHosted} · 家庭演示账号`, { exact: true })).toBeAttached();
  await clickSemantic(page, button('取消新增'));
  await expect(remove).toHaveCount(1);
  await expect(button(selfHosted)).toHaveCount(0);
  await expect(button('收藏当前设备')).toBeEnabled();
  await clickSemantic(page, button('关闭'));
  await expect(favorites).toHaveCount(0);

  await clickAction(page, '最近连接');
  const recent = dialogPanel(page, '最近连接');
  await clickSemantic(page, control(page, partnerName, recent));
  await expect(recent).toHaveCount(0);
  await expect(field(page, partnerField)).toHaveText(partnerId);

  await openFavorites(page);
  await clickSemantic(page, button('收藏到其他账号'));
  await expect(button(official)).toHaveCount(0);
  await expect(favorites.getByText('设备 ID · 6a6a6a6a…6a6a6a', { exact: true })).toBeAttached();
  await capture(page, info, 'phone-library-favorite-source');
  await clickSemantic(page, button(selfHosted));
  await clickSemantic(page, button('收藏'));
  await expect(remove).toHaveCount(2);
  await expect(button(partnerName)).toHaveAccessibleName(new RegExp(official));
  await expect(button(partnerId)).toHaveAccessibleName(new RegExp(selfHosted));
  await expect(button('收藏到其他账号')).toHaveCount(0);
  await expect(button('收藏当前设备')).toHaveCount(0);
  await clickSemantic(page, button('关闭'));
  await expect(favorites).toHaveCount(0);

  await enterPartnerId(page, alternateId);
  await openFavorites(page);
  await clickSemantic(page, button(partnerId));
  await expect(favorites).toHaveCount(0);
  await expect(field(page, partnerField)).toHaveText(partnerId);
  await expectNoDiscoveryOrDial(page);
});

test('phone fills recent and favorite IDs after sign-out and requires choosing a source', async ({ page }) => {
  await boot(page, phone, 'success', 'Dark', { fixture: 'library' });
  await navigate(page, '服务器');
  await clickAction(page, '官方服务器');
  await clickDialogAction(page, '官方服务器', '退出登录', true);
  await expect(control(page, '退出登录')).toHaveCount(0);
  await expect(control(page, '官方服务器')).toHaveAccessibleName(/未登录/);
  await navigate(page, '远程协助');
  await useForm(page, partnerField, [partnerField]);

  await clickAction(page, '最近连接');
  const recent = dialogPanel(page, '最近连接');
  await clickSemantic(page, control(page, partnerName, recent));
  await expect(recent).toHaveCount(0);
  await expect(field(page, partnerField)).toHaveText(partnerId);

  await enterPartnerId(page, alternateId);
  const favorites = await openFavorites(page);
  await clickSemantic(page, control(page, partnerName, favorites));
  await expect(favorites).toHaveCount(0);
  await expect(field(page, partnerField)).toHaveText(partnerId);

  await clickAction(page, '开始远控', true);
  const chooser = dialogPanel(page, '查找伙伴设备');
  const query = control(page, '查询线路', chooser);
  await expect(query).toBeDisabled();
  await clickSemantic(page, control(page, selfHosted, chooser));
  await expect(query).toBeEnabled();
  await expectNoDiscoveryOrDial(page);
});

test('landscape phone immediately saves and re-adds a favorite with one account', async ({ page }) => {
  await boot(page, landscape, 'self-only', 'Light');
  await navigate(page, '远程协助');
  for (const label of ['开始远控', '最近连接', '收藏设备']) {
    const geometry = await control(page, label).evaluate(inspectGeometry);
    expect(geometry.ready, `协助页首屏应能看到${label}`).toBe(true);
  }
  await useForm(page, partnerField, [partnerField]);
  await enterPartnerId(page, alternateId);
  const favorites = await openFavorites(page);
  const button = label => control(page, label, favorites);
  const empty = favorites.getByText('还没有收藏', { exact: true });
  const add = button('收藏当前设备');
  const remove = button('取消收藏');
  await expect(empty).toBeAttached();
  await expect(favorites.getByText('设备 ID · 7b7b7b7b…7b7b7b', { exact: true })).toBeAttached();
  await clickSemantic(page, add);
  await expect(remove).toHaveCount(1);
  await expect(add).toHaveCount(0);
  await clickSemantic(page, remove, true, undefined, true);
  await expect(empty).toBeAttached();
  await clickSemantic(page, add, true, undefined, true);
  await expect(remove).toHaveCount(1);
  await expect(add).toHaveCount(0);
  await clickSemantic(page, button('关闭'));
  await expect(favorites).toHaveCount(0);
  await expectNoDiscoveryOrDial(page);
});

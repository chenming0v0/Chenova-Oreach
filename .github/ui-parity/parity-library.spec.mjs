import { test, expect } from './evidence.mjs';
import { boot, clickAction, clickSemantic, control, navigate, reveal } from './interactions.mjs';
import { callsFor } from './flows.mjs';
import { dialogPanel } from './semantic-locators.mjs';
import { capturePair, openReference } from './parity-evidence.mjs';
import { visualSizes } from './visual-matrix.mjs';

const phone = visualSizes.find(({ name }) => name === 'phone');
const compact = visualSizes.find(({ name }) => name === 'compact');
const partnerName = '演示伙伴设备';
const partnerId = '6a'.repeat(32);
const alternateId = '7b'.repeat(32);
const referenceId = '246 813 579';
const alternateReferenceId = '135 792 468';
const scope = 'synthetic-device-library';

async function openLibrary(page, context, size) {
  await boot(page, size, 'success', 'Dark', { fixture: 'library' });
  await navigate(page, '远程协助');
  const reference = await openReference(context, size, 'success', 'Dark', 'assist');
  await reference.evaluate(({ partnerName, referenceId, alternateReferenceId }) => {
    const mf = window.MF;
    mf.state.recent = [
      { name: partnerName, id: referenceId, path: '官方服务器', when: '1 分钟前' },
      { name: '演示备用伙伴', id: alternateReferenceId, path: '官方服务器', when: '2 分钟前' },
    ];
    mf.state.favorites = [{ name: partnerName, id: referenceId }];
    mf.renderPage();
  }, { partnerName, referenceId, alternateReferenceId });
  return reference;
}

async function expectPartnerFilled(page, reference) {
  await expect(page.getByRole('textbox').and(page.locator('div[contenteditable="true"]'))).toHaveText(partnerId);
  await expect(reference.locator('input[data-bind="partnerId"]')).toHaveValue(referenceId);
  expect(await callsFor(page, 'connect')).toHaveLength(0);
}

test('phone fills the partner from nonempty recent and removes a favorite', async ({ page, context }, info) => {
  const reference = await openLibrary(page, context, phone);
  await clickAction(page, '最近连接');
  await reference.locator('[data-act="recent"]').click();
  const recent = dialogPanel(page, '最近连接');
  const entry = control(page, partnerName, recent);
  await expect(entry).toBeEnabled();
  await capturePair(page, reference, info, 'phone-library-recent', 'library-recent', scope);
  await clickSemantic(page, entry);
  await reference.locator('[data-act="recent-open"][data-i="0"]').click();
  await expect(recent).toHaveCount(0);
  await expectPartnerFilled(page, reference);

  await clickAction(page, '收藏设备');
  await reference.locator('[data-act="favorites"]').click();
  const favorites = dialogPanel(page, '收藏设备');
  const remove = control(page, '取消收藏', favorites);
  await expect(remove).toBeEnabled();
  await capturePair(page, reference, info, 'phone-library-favorites', 'library-favorites', scope);
  await clickSemantic(page, remove);
  await reference.getByRole('button', { name: '取消收藏', exact: true }).click();
  await expect(favorites.getByText('还没有收藏', { exact: true })).toBeAttached();
  await expect(reference.getByText('还没有收藏', { exact: true })).toBeVisible();
  await capturePair(page, reference, info, 'phone-library-favorites-empty', 'library-favorites-empty', scope);
  expect(await callsFor(page, 'connect')).toHaveLength(0);
});

test('compact desktop fills the partner, clears recent and removes a favorite', async ({ page, context }, info) => {
  const reference = await openLibrary(page, context, compact);
  const removeRecent = control(page, '删除');
  await expect(removeRecent).toHaveCount(2);
  // 先露出末条记录，滚动后首条删除按钮也能避开演示水印。
  await reveal(page, removeRecent.last());
  await reveal(page, removeRecent.first());
  await capturePair(page, reference, info, 'compact-library-recent', 'library-recent', scope);
  await clickSemantic(page, page.getByText(partnerId, { exact: true }), false);
  await reference.locator(`[data-act="chip-use"][data-id="${referenceId}"]`).click();
  await expectPartnerFilled(page, reference);

  await clickSemantic(page, removeRecent.first());
  await reference.locator(`[data-act="chip-del"][data-id="${referenceId}"]`).click();
  await expect(removeRecent).toHaveCount(1);
  await expect(page.getByText(alternateId, { exact: true })).toBeAttached();
  await clickSemantic(page, control(page, '清除记录'), false);
  await reference.locator('[data-act="recent-clear"]').click();
  await expect(removeRecent).toHaveCount(0);
  await capturePair(page, reference, info, 'compact-library-recent-empty', 'library-recent-empty', scope);

  await clickAction(page, '收藏设备');
  await reference.getByRole('button', { name: '收藏设备', exact: true }).click();
  await expect(page.getByText(partnerName, { exact: true })).toBeAttached();
  await expect(control(page, '取消收藏')).toBeEnabled();
  await capturePair(page, reference, info, 'compact-library-favorites', 'library-favorites', scope);
  await clickAction(page, '取消收藏');
  await reference.getByRole('button', { name: '取消收藏', exact: true }).click();
  await expect(page.getByText('还没有收藏设备', { exact: true })).toBeAttached();
  await expect(reference.getByText('还没有收藏设备', { exact: true })).toBeVisible();
  await capturePair(page, reference, info, 'compact-library-favorites-empty', 'library-favorites-empty', scope);
  expect(await callsFor(page, 'connect')).toHaveLength(0);
});

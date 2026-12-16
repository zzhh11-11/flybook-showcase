import { expect } from '@playwright/test';
import { calendarDay, fitsScreen, openHome, openResults, test } from './support';

test('H01 默认航线、出发日期及七天预订窗口', async ({ page }) => {
  const { date } = await openHome(page);
  await expect(date).toHaveValue(calendarDay(1));
  await expect(date).toHaveAttribute('min', calendarDay(0));
  await expect(date).toHaveAttribute('max', calendarDay(6));
  await fitsScreen(page);
});

test('H02 中文和机场代码均能选城，键盘提交保留查询条件', async ({ page }) => {
  const { from, to, submit, date } = await openHome(page);
  await from.fill('广州');
  await expect(page.getByRole('option').filter({ hasText: 'CAN' }).first()).toBeVisible();
  await from.press('Enter');
  await to.fill('PEK');
  await expect(page.getByRole('option').filter({ hasText: 'PEK' }).first()).toBeVisible();
  await to.press('Enter');
  await expect(from).toHaveValue('广州');
  await expect(to).toHaveValue('北京');
  const day = calendarDay(2);
  await date.fill(day);
  await submit.click();
  await expect(page).toHaveURL(
    (url) =>
      url.pathname === '/search' &&
      url.searchParams.get('from') === 'CAN' &&
      url.searchParams.get('to') === 'PEK' &&
      url.searchParams.get('date') === day
  );
});

test('H03 无效城市和同城查询都留在首页并给出错误提示', async ({ page }) => {
  const { from, submit } = await openHome(page);
  await from.fill('noplace');
  await from.press('Tab');
  await submit.click();
  const alert = page.locator('form [role="alert"]');
  await expect(alert).toBeVisible();
  await from.fill('SHA');
  await expect(page.getByRole('option').filter({ hasText: 'SHA' }).first()).toBeVisible();
  await from.press('Enter');
  await expect(from).toHaveValue('上海');
  await submit.click();
  await expect(alert).toBeVisible();
  await expect(page).toHaveURL((url) => url.pathname === '/');
});

test('H04 交换城市两次后城市和日期保持一致', async ({ page }) => {
  const { from, to, date } = await openHome(page);
  const swap = page.getByRole('button', { name: '交换出发地和目的地' });
  await swap.click();
  await expect(from).toHaveValue('上海');
  await expect(to).toHaveValue('北京');
  await swap.click();
  await expect(from).toHaveValue('北京');
  await expect(to).toHaveValue('上海');
  await expect(date).toHaveValue(calendarDay(1));
});

test('H05 首页报价跳转保留机场和日期，能查到相同航班', async ({ page }) => {
  await openHome(page);
  const offer = page.locator('a[aria-label*="立即预订"]').first();
  await expect(offer).toBeVisible();
  const target = new URL((await offer.getAttribute('href'))!, page.url());
  const number = (await offer.getAttribute('aria-label'))?.match(/\b[A-Z0-9]{2}\d{3,4}\b/)?.[0];
  expect(number).toBeTruthy();
  for (const key of ['from', 'to', 'date']) expect(target.searchParams.get(key)).toBeTruthy();
  await offer.click();
  await expect(page).toHaveURL(target.href);
  await expect(page.getByTestId('flight-card').filter({ hasText: number! }).first()).toBeVisible();
});

test('H06 按目的地查看上海的航线', async ({ page }) => {
  await openHome(page);
  await page.getByRole('button', { name: '按目的地查找' }).click();
  await page.locator('#offers button').filter({ hasText: 'SHA' }).first().click();
  await expect(page).toHaveURL(
    (url) => url.pathname === '/search' && url.searchParams.get('to') === 'SHA'
  );
});

test('S01 搜索结果中切换日期并展开、收起价格详情', async ({ page, request }) => {
  const { date, cards } = await openResults(page, request);
  const week = page.getByRole('region', { name: '七日票价' });
  const days = week.locator('button[aria-pressed]');
  await expect(days).toHaveCount(7);
  await expect(week.locator('[aria-pressed="true"]')).toHaveCount(1);
  await page.getByRole('button', { name: '展开价格趋势和日历' }).click();
  await page.getByRole('button', { name: '收起价格详情' }).click();
  const offset = date === calendarDay(1) ? 2 : 1;
  await days.nth(offset).click();
  await expect(page).toHaveURL((url) => url.searchParams.get('date') === calendarDay(offset));
  await expect(days.nth(offset)).toHaveAttribute('aria-pressed', 'true');
  await expect(cards.first()).toBeVisible();
});

test('S02 对比模式允许选择两班航班，取消后恢复', async ({ page, request }) => {
  const { cards } = await openResults(page, request);
  await page.getByRole('switch', { name: '对比模式' }).click();
  const action = page.getByRole('button', { name: /开始对比/ });
  const choices = cards.locator('input[type="checkbox"]:enabled');
  await expect(action).toBeDisabled();
  await choices.nth(0).check();
  await choices.nth(1).check();
  await expect(action).toBeEnabled();
  await choices.nth(1).uncheck();
  await expect(action).toBeDisabled();
});

for (const width of [390, 820]) {
  test('R' + width + ' 首页、搜索页及筛选面板适配 ' + width + ' 像素', async ({ page }) => {
    await page.setViewportSize({ width, height: 900 });
    const { to, submit } = await openHome(page);
    await to.click();
    await expect(to).toHaveAttribute('aria-expanded', 'true');
    await to.fill('CAN');
    await page.getByRole('option').filter({ hasText: 'CAN' }).first().click();
    await expect(to).toHaveValue('广州');
    await fitsScreen(page);
    // Exercise the chosen destination through the form, without reloading the app.
    const searchResponse = page.waitForResponse((response) => {
      const url = new URL(response.url());
      return (
        url.pathname === '/api/flights/search' &&
        url.searchParams.get('from') === 'PEK' &&
        url.searchParams.get('to') === 'CAN'
      );
    });
    await submit.click();
    const response = await searchResponse;
    expect(response.status(), '京广航班查询').toBe(200);
    await expect(page).toHaveURL((url) => url.searchParams.get('to') === 'CAN');
    await expect(page.getByTestId('flight-card').first()).toBeVisible();
    await fitsScreen(page);
    const toggle = page.locator('button[aria-controls="flight-filters"]');
    if (width === 390 || (await toggle.isVisible())) {
      await toggle.click();
      await expect(toggle).toHaveAttribute('aria-expanded', 'true');
      await expect(page.locator('#flight-filters')).toBeVisible();
      await fitsScreen(page);
      await toggle.click();
      await expect(toggle).toHaveAttribute('aria-expanded', 'false');
    } else {
      await expect(page.locator('#flight-filters')).toBeVisible();
    }
  });
}

test('R03 手机端访客可以从首页打开登录页，不提交账号', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await openHome(page);
  await page.locator('header').getByRole('button', { name: '登录' }).click();
  await expect(page).toHaveURL((url) => url.pathname === '/login');
  await expect(page.locator('input[type="password"]')).toBeVisible();
  await expect(page.locator('button[type="submit"]')).toBeVisible();
  await expect(page.locator('a[href*="oauth2/authorization"]')).toHaveCount(0);
  await expect(page.locator('a[href="/register"]').first()).toBeVisible();
  await fitsScreen(page);
});

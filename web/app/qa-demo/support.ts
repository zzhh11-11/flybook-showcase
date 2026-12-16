import { test as base, expect, type APIRequestContext, type Page } from '@playwright/test';

// Space public API calls, including requests issued together by a new page.
// Each read still goes to the live server. Never replay a failed operation.
let nextRead = 0;

async function paceRead() {
  const now = Date.now();
  const slot = Math.max(now, nextRead);
  nextRead = slot + 950;
  if (slot > now) await new Promise((resolve) => setTimeout(resolve, slot - now));
}

// Fresh browser context per case. Only read the local demo site.
export const test = base.extend({
  page: async ({ page, baseURL }, use) => {
    const errors: string[] = [];
    page.on('pageerror', (e) => errors.push(e.name));
    page.on('response', (response) => {
      const { pathname } = new URL(response.url());
      if (response.status() === 429 && pathname.startsWith('/api/')) {
        errors.push('航班接口限流 ' + pathname);
      }
    });
    await page.route('**/*', async (route) => {
      const request = route.request();
      if (
        new URL(request.url()).origin !== baseURL ||
        !['GET', 'HEAD'].includes(request.method())
      ) {
        return route.abort('blockedbyclient');
      }
      if (new URL(request.url()).pathname.startsWith('/api/')) {
        await paceRead();
        if (page.isClosed()) return;
      }
      return route.continue();
    });
    await use(page);
    expect(errors, '出现未捕获的脚本错误或接口限流').toEqual([]);
  },
});

export function calendarDay(offset: number): string {
  const today = new Intl.DateTimeFormat('sv-SE', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).format(new Date());
  const time = Date.parse(today + 'T00:00:00Z');
  return new Date(time + offset * 86400000).toISOString().slice(0, 10);
}

export async function getData(
  request: APIRequestContext,
  endpoint: string,
  params: Record<string, string | number>
) {
  await paceRead();
  const response = await request.get('/api/flights/' + endpoint, {
    params,
    maxRedirects: 0,
    timeout: 8_000,
  });
  expect(response.status(), endpoint + ' HTTP 状态').toBe(200);
  const result = await response.json();
  expect(result.code, endpoint + ' 业务状态').toBe(200);
  return result.data;
}

export interface Flight {
  id: number;
  flightNo: string;
  departureAirportCode: string;
  arrivalAirportCode: string;
  departureTime: string;
  arrivalTime: string;
  status: string;
  economySeats: number;
  economyPrice: number;
}

export interface FareDay {
  date: string;
  minPrice: number;
  availableFlights: number;
}

export async function getRows<T>(
  request: APIRequestContext,
  endpoint: string,
  params: Record<string, string | number>
) {
  const rows = await getData(request, endpoint, params);
  expect(Array.isArray(rows)).toBe(true);
  return rows as T[];
}

export async function search(request: APIRequestContext, date: string, page = 0, size = 100) {
  const data = await getData(request, 'search', { from: 'PEK', to: 'SHA', date, page, size });
  expect(Array.isArray(data.content)).toBe(true);
  return data as { content: Flight[]; total: number };
}

// Reuse the first available public schedule within this run. No files are persisted.
let sample: { date: string; rows: Flight[] } | undefined;
export async function nextFlightDay(request: APIRequestContext) {
  if (sample) return sample;
  for (const offset of [1, 2, 3]) {
    const date = calendarDay(offset);
    const rows = (await search(request, date)).content;
    if (rows.some((f) => f.economySeats > 0 && f.economyPrice > 0 && !/CANCEL/i.test(f.status))) {
      sample = { date, rows };
      return sample;
    }
  }
  throw new Error('未来三天未找到有余票的京沪航班，请先检查演示数据。');
}

export async function openHome(page: Page) {
  await page.goto('/', { waitUntil: 'domcontentloaded' });
  const from = page.locator('#home-search-from');
  const to = page.locator('#home-search-to');
  const date = page.locator('#home-search-date');
  await expect(from).toHaveValue('北京');
  await expect(to).toHaveValue('上海');
  return { from, to, date, submit: page.locator('form button[type="submit"]').first() };
}

export async function openResults(page: Page, request: APIRequestContext) {
  const { date } = await nextFlightDay(request);
  await page.goto('/search?from=PEK&to=SHA&date=' + date);
  const cards = page.getByTestId('flight-card');
  await expect(cards.first()).toBeVisible();
  return { date, cards };
}

export async function fitsScreen(page: Page) {
  await expect
    .poll(() => page.evaluate(() => document.documentElement.scrollWidth - innerWidth))
    .toBeLessThanOrEqual(1);
}

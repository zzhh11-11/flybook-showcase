import { test, expect } from '@playwright/test';
import {
  type Flight,
  type FareDay,
  calendarDay,
  getData,
  getRows,
  nextFlightDay,
  search,
} from './support';

test('F01 京沪查询返回匹配的机场、日期、票价与余票', async ({ request }) => {
  const { date, rows } = await nextFlightDay(request);
  expect(rows.length).toBeGreaterThan(0);
  for (const flight of rows) {
    expect(flight.departureAirportCode).toBe('PEK');
    expect(flight.arrivalAirportCode).toBe('SHA');
    expect(flight.departureTime.slice(0, 10)).toBe(date);
    expect(Date.parse(flight.arrivalTime)).toBeGreaterThan(Date.parse(flight.departureTime));
    expect(Number.isInteger(flight.economySeats)).toBe(true);
    expect(flight.economySeats).toBeGreaterThanOrEqual(0);
    expect(flight.economyPrice).toBeGreaterThan(0);
  }
});

test('F02 首页双向报价没有串线或重复', async ({ request }) => {
  const rows = await getRows<Flight>(request, 'deals', { routes: 'PEK-SHA,SHA-PEK' });
  expect(rows.map((f) => f.departureAirportCode + '-' + f.arrivalAirportCode).sort()).toEqual([
    'PEK-SHA',
    'SHA-PEK',
  ]);
  for (const row of rows) {
    expect(row.flightNo).toBeTruthy();
    expect(row.economyPrice).toBeGreaterThan(0);
  }
});

test('F03 价格日历按上海日期连续显示七天，最低价与搜索一致', async ({ request }) => {
  const { date, rows } = await nextFlightDay(request);
  const days = await getRows<FareDay>(request, 'price-calendar', {
    from: 'PEK',
    to: 'SHA',
    days: 6,
  });
  expect(days.map((d) => d.date)).toEqual(Array.from({ length: 7 }, (_, i) => calendarDay(i)));
  const day = days.find((d) => d.date === date);
  if (!day) throw new Error('日历缺少目标日期');
  expect(day.availableFlights).toBeGreaterThan(0);
  const available = rows.filter((f) => f.economySeats > 0 && !/CANCEL/i.test(f.status));
  expect(day.minPrice).toBe(Math.min(...available.map((f) => f.economyPrice)));
});

test('F04 分页不重复且总数一致', async ({ request }) => {
  const { date, rows } = await nextFlightDay(request);
  expect(rows.length, '分页回归至少需要两班航班').toBeGreaterThan(1);
  const one = await search(request, date, 0, 1);
  const two = await search(request, date, 1, 1);
  expect(one.total).toBe(two.total);
  expect(one.total).toBeGreaterThan(1);
  expect(one.content).toHaveLength(1);
  expect(two.content).toHaveLength(1);
  expect(one.content[0].id).not.toBe(two.content[0].id);
});

test('F05 航班详情与搜索结果的航班号、起降机场和时刻一致', async ({ request }) => {
  const { rows } = await nextFlightDay(request);
  const flight = rows.find((f) => f.economySeats > 0 && !/CANCEL/i.test(f.status));
  if (!flight) throw new Error('没有可核对详情的航班');
  const detail = await getData(request, 'detail/' + encodeURIComponent(String(flight.id)), {});
  expect(detail).toMatchObject({
    id: flight.id,
    flightNo: flight.flightNo,
    departureAirportCode: flight.departureAirportCode,
    arrivalAirportCode: flight.arrivalAirportCode,
    departureTime: flight.departureTime,
    arrivalTime: flight.arrivalTime,
  });
});

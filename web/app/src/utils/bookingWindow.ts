import dayjs, { type Dayjs } from 'dayjs';

/**
 * 可预订窗口（总天数，含今天）。
 *
 * DEPLOY：部署版把后端 `flight.sustainability.days-ahead` 从 14 降到 7。
 * 后端语义是「从今天起一共 N 天」——
 * FlightDataSustainabilityService 里是 `for (i = 0; i < daysAhead; i++) date = today.plusDays(i)`，
 * 所以 days-ahead=7 覆盖 today..today+6，最远能订到「今天 + 6 天」。
 *
 * 原版为 14。若要改回去：这里改成 14，并把
 * services/api-server/flight-app/src/main/resources/application.yml 的
 * flight.sustainability.days-ahead 一起改回 14。
 */
export const BOOKING_WINDOW_DAYS = 7;

/** 最远能提前多少天预订（= 窗口总天数 - 今天这一天）。 */
export const MAX_ADVANCE_BOOKING_DAYS = BOOKING_WINDOW_DAYS - 1;

/**
 * 价格日历查询天数。后端 `GET /api/flights/price-calendar?days=N`
 * 返回 today..today+N 共 N+1 格；传 6 就是 today..today+6 共 7 格，
 * 正好与可预订窗口一致，不会出现一片 "-" 灰格。
 */
export const PRICE_CALENDAR_DAYS = MAX_ADVANCE_BOOKING_DAYS;

/** 可预订窗口的最后一天（含）。 */
export function bookingWindowEnd(base: Dayjs = dayjs()): Dayjs {
  return base.startOf('day').add(MAX_ADVANCE_BOOKING_DAYS, 'day');
}

/**
 * antd DatePicker / RangePicker 的 `disabledDate`：
 * 禁用过去的日子，以及超出可预订窗口的日子。
 */
export function disabledOutsideBookingWindow(
  current?: Dayjs | null,
  base?: Dayjs
): boolean {
  if (!current) return false;
  const today = (base ?? dayjs()).startOf('day');
  const end = today.add(MAX_ADVANCE_BOOKING_DAYS, 'day');
  return current.isBefore(today, 'day') || current.isAfter(end, 'day');
}

/**
 * 把任意日期夹进可预订窗口，返回 `YYYY-MM-DD`。
 *
 * 用于 AI / 自然语言解析出来的日期：模型可能给出「下下周X」这类
 * 超出窗口的结果，直接拿去搜索只会得到空列表，夹到窗口内体验更好。
 * 无法解析时回落到明天（与各处的默认值一致）。
 */
export function clampToBookingWindow(value?: string | Date | null): string {
  const today = dayjs().startOf('day');
  const end = today.add(MAX_ADVANCE_BOOKING_DAYS, 'day');
  const parsed = value ? dayjs(value) : null;
  let target = parsed && parsed.isValid() ? parsed.startOf('day') : today.add(1, 'day');
  if (target.isBefore(today, 'day')) target = today;
  if (target.isAfter(end, 'day')) target = end;
  return target.format('YYYY-MM-DD');
}

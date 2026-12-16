import { clampToBookingWindow } from './bookingWindow';

export interface ToolAction {
  labelKey: string;
  target: string;
}

export interface ToolActionWithParams extends ToolAction {
  searchParams?: { from?: string; to?: string; date?: string };
  flightNo?: string;
}

interface ToolActionResult extends ToolActionWithParams {
  fallback?: boolean;
}

const EXACT_TOOL_ACTIONS: Record<string, ToolAction> = {
  search_flights: { labelKey: 'ai.actions.searchFlight', target: '/search' },
  searchflight: { labelKey: 'ai.actions.searchFlight', target: '/search' },
  searchflights: { labelKey: 'ai.actions.searchFlight', target: '/search' },
  searchflightroutes: { labelKey: 'ai.actions.searchFlight', target: '/search' },
  flight_search: { labelKey: 'ai.actions.searchFlight', target: '/search' },
  flightsearch: { labelKey: 'ai.actions.searchFlight', target: '/search' },

  get_flight_info: { labelKey: 'ai.actions.flightTracker', target: '/flight-tracker' },
  getflightinfo: { labelKey: 'ai.actions.flightTracker', target: '/flight-tracker' },
  flight_info: { labelKey: 'ai.actions.flightTracker', target: '/flight-tracker' },
  flightinfo: { labelKey: 'ai.actions.flightTracker', target: '/flight-tracker' },

  get_flight_status: { labelKey: 'ai.actions.flightStatus', target: '/flight-tracker' },
  getflightstatus: { labelKey: 'ai.actions.flightStatus', target: '/flight-tracker' },
  flight_status: { labelKey: 'ai.actions.flightStatus', target: '/flight-tracker' },
  flightstatus: { labelKey: 'ai.actions.flightStatus', target: '/flight-tracker' },

  get_order: { labelKey: 'ai.actions.myOrders', target: '/orders' },
  getorder: { labelKey: 'ai.actions.myOrders', target: '/orders' },
  get_my_orders: { labelKey: 'ai.actions.myOrders', target: '/orders' },
  getmyorders: { labelKey: 'ai.actions.myOrders', target: '/orders' },
  my_orders: { labelKey: 'ai.actions.myOrders', target: '/orders' },
  myorders: { labelKey: 'ai.actions.myOrders', target: '/orders' },
  queryorder: { labelKey: 'ai.actions.myOrders', target: '/orders' },

  create_order: { labelKey: 'ai.actions.bookFlight', target: '/search' },
  createorder: { labelKey: 'ai.actions.bookFlight', target: '/search' },
  booking: { labelKey: 'ai.actions.bookFlight', target: '/search' },

  support: { labelKey: 'ai.actions.customerService', target: '/ai-service' },
  customer_service: { labelKey: 'ai.actions.customerService', target: '/ai-service' },
  customerservice: { labelKey: 'ai.actions.customerService', target: '/ai-service' },
};

const CITY_CODE_MAP: Record<string, string> = {
  北京: 'PEK',
  PEK: 'PEK',
  上海: 'SHA',
  SHA: 'SHA',
  广州: 'CAN',
  CAN: 'CAN',
  深圳: 'SZX',
  SZX: 'SZX',
  成都: 'CTU',
  CTU: 'CTU',
  杭州: 'HGH',
  HGH: 'HGH',
  重庆: 'CKG',
  CKG: 'CKG',
  西安: 'XIY',
  XIY: 'XIY',
  昆明: 'KMG',
  KMG: 'KMG',
  三亚: 'SYX',
  SYX: 'SYX',
  武汉: 'WUH',
  WUH: 'WUH',
};

/**
 * Normalise a value that may be an IATA code ("pek") or a city name ("北京"/"北京市")
 * to an upper-case IATA code. Returns undefined when it cannot be resolved.
 */
function normalizeCityCode(value?: string): string | undefined {
  if (!value) return undefined;
  const v = value.trim();
  if (!v) return undefined;
  if (/^[A-Za-z]{3}$/.test(v)) return v.toUpperCase();
  if (CITY_CODE_MAP[v]) return CITY_CODE_MAP[v];
  for (const key of Object.keys(CITY_CODE_MAP)) {
    if (v.includes(key)) return CITY_CODE_MAP[key];
  }
  return undefined;
}

const WEEKDAY_MAP: Record<string, number> = {
  一: 0,
  二: 1,
  三: 2,
  四: 3,
  五: 4,
  六: 5,
  日: 6,
  天: 6,
  '1': 0,
  '2': 1,
  '3': 2,
  '4': 3,
  '5': 4,
  '6': 5,
  '7': 6,
};

function normalizeToolName(name: string): string {
  return name.toLowerCase().replace(/[_\s-]+/g, '');
}

function escapeRegExp(str: string): string {
  return str.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

function addDays(date: Date, days: number): Date {
  const result = new Date(date);
  result.setDate(result.getDate() + days);
  return result;
}

function formatDate(date: Date): string {
  const year = date.getFullYear();
  const month = String(date.getMonth() + 1).padStart(2, '0');
  const day = String(date.getDate()).padStart(2, '0');
  return `${year}-${month}-${day}`;
}

function parseRelativeDate(text: string): string | undefined {
  const normalized = text.toLowerCase();
  const now = new Date();

  if (/大后天/.test(normalized)) return formatDate(addDays(now, 3));
  if (/后天/.test(normalized)) return formatDate(addDays(now, 2));
  if (/明天/.test(normalized)) return formatDate(addDays(now, 1));
  if (/今天/.test(normalized)) return formatDate(now);

  if (/本周末/.test(normalized)) {
    const d = new Date(now);
    const day = d.getDay();
    if (day === 0) {
      return formatDate(d);
    }
    d.setDate(d.getDate() + (6 - day));
    return formatDate(d);
  }

  const match = /(下下周|下周)[一二三四五六日天1-7]/.exec(normalized);
  if (match) {
    const isNextNext = match[1] === '下下周';
    const char = match[0].slice(-1);
    const target = WEEKDAY_MAP[char];
    if (target !== undefined) {
      const currentDay = now.getDay();
      const mondayOffset = (currentDay + 6) % 7;
      let daysToAdd = (7 - mondayOffset) + target;
      if (isNextNext) daysToAdd += 7;
      return formatDate(addDays(now, daysToAdd));
    }
  }

  return undefined;
}

export function extractSearchParams(userText?: string): { from?: string; to?: string; date?: string } {
  const text = userText?.trim() || '';
  const result: { from?: string; to?: string; date?: string } = {};

  if (text) {
    const cityKeys = Object.keys(CITY_CODE_MAP).sort((a, b) => b.length - a.length);
    const matches: { index: number; code: string; raw: string }[] = [];

    for (const key of cityKeys) {
      const re = new RegExp(escapeRegExp(key), 'gi');
      let m: RegExpExecArray | null;
      while ((m = re.exec(text)) !== null) {
        matches.push({ index: m.index, code: CITY_CODE_MAP[key], raw: m[0] });
      }
    }

    matches.sort((a, b) => a.index - b.index || b.raw.length - a.raw.length);
    const deduped: typeof matches = [];
    for (const item of matches) {
      const overlaps = deduped.some(
        (k) => item.index < k.index + k.raw.length && item.index + item.raw.length > k.index
      );
      if (!overlaps) deduped.push(item);
    }

    if (deduped.length > 0) result.from = deduped[0].code;
    if (deduped.length > 1) result.to = deduped[1].code;
  }

  // DEPLOY: 可预订窗口 7 天；「下下周X」等解析结果可能超窗，夹回窗口内
  result.date = clampToBookingWindow(parseRelativeDate(text) || formatDate(addDays(new Date(), 1)));
  return result;
}

export function extractFlightNo(text?: string): string | undefined {
  if (!text) return undefined;
  // 匹配 IATA 航班号：2 位航司代码（2 字母 / 字母+数字 / 数字+字母）+ 3-4 位航班序号
  // 例如：CA1234、EU2511、7C9025、8L7524、5J1234
  const match = text.toLowerCase().match(/\b(?:[a-z]{2}|[a-z]\d|\d[a-z])\d{3,4}\b/);
  return match ? match[0].toUpperCase() : undefined;
}

export function getToolAction(toolName: string): ToolActionResult {
  const normalized = normalizeToolName(toolName);
  const exact = EXACT_TOOL_ACTIONS[normalized];
  if (exact) {
    return exact;
  }

  if (normalized.includes('flight') || normalized.includes('search') || normalized.includes('route')) {
    return { labelKey: 'ai.actions.searchFlight', target: '/search', fallback: true };
  }
  if (normalized.includes('order') || normalized.includes('book')) {
    return { labelKey: 'ai.actions.myOrders', target: '/orders', fallback: true };
  }
  if (normalized.includes('track') || normalized.includes('status') || normalized.includes('info')) {
    return { labelKey: 'ai.actions.flightTracker', target: '/flight-tracker', fallback: true };
  }

  return { labelKey: 'ai.actions.customerService', target: '/ai-service', fallback: true };
}

function containsAny(text: string, keywords: string[]): boolean {
  return keywords.some((kw) => text.includes(kw));
}

function isFlightSearchParams(value: unknown): value is { from?: string; to?: string; date?: string } {
  return typeof value === 'object' && value !== null && ('from' in value || 'to' in value || 'date' in value);
}

function withSearchParams(
  action: ToolActionResult,
  text?: string,
  toolData?: unknown
): ToolActionWithParams {
  if (action.labelKey === 'ai.actions.searchFlight') {
    if (isFlightSearchParams(toolData)) {
      // The tool may hand us city names (e.g. "北京") rather than IATA codes; the
      // backend search only accepts 3-letter codes and returns 400 otherwise. Normalise
      // before navigating, and fall back to text extraction when nothing resolves.
      const from = normalizeCityCode(toolData.from);
      const to = normalizeCityCode(toolData.to);
      if (from || to) {
        const date = clampToBookingWindow(toolData.date || parseRelativeDate(text || '') || formatDate(addDays(new Date(), 1)));
        return { ...action, searchParams: { from, to, date } };
      }
    }
    return { ...action, searchParams: extractSearchParams(text) };
  }
  // 对航班追踪/动态 action 提取航班号
  if (action.labelKey === 'ai.actions.flightTracker' || action.labelKey === 'ai.actions.flightStatus') {
    const flightNo = extractFlightNo(text);
    return flightNo ? { ...action, flightNo } : action;
  }
  return action;
}

function inferActionFromContext(contextText?: string): ToolActionResult | null {
  const text = contextText?.trim();
  if (!text) return null;
  const lower = text.toLowerCase();

  const hasFlightSearchKeyword = containsAny(lower, ['航班', '机票', '飞', '出发', '到达', '航线']);
  const hasCityPair = /上海.*北京|北京.*上海/.test(lower);
  if (hasFlightSearchKeyword || hasCityPair) {
    return { labelKey: 'ai.actions.searchFlight', target: '/search', fallback: true };
  }

  if (containsAny(lower, ['订单', '我的订单', '订票'])) {
    return { labelKey: 'ai.actions.myOrders', target: '/orders', fallback: true };
  }

  if (containsAny(lower, ['状态', '动态', '延误', '晚点', '航班号'])) {
    return { labelKey: 'ai.actions.flightTracker', target: '/flight-tracker', fallback: true };
  }

  if (containsAny(lower, ['退', '改', '取消', '行李', '餐食', '选座', '投诉'])) {
    return { labelKey: 'ai.actions.customerService', target: '/ai-service', fallback: true };
  }

  return null;
}

export function getContextualAction(
  toolName: string,
  contextText?: string,
  userText?: string,
  toolData?: unknown
): ToolActionWithParams {
  const isUnknownTool = !toolName || toolName === 'unknown';

  if (isUnknownTool) {
    return withSearchParams(
      inferActionFromContext(contextText) || {
        labelKey: 'ai.actions.customerService',
        target: '/ai-service',
        fallback: true,
      },
      userText ?? contextText,
      toolData
    );
  }

  const action = getToolAction(toolName);

  if (action.fallback && action.labelKey === 'ai.actions.customerService' && userText) {
    const inferred = inferIntentAction(userText, contextText);
    if (inferred && inferred.labelKey !== 'ai.actions.customerService') {
      return inferred;
    }
  }

  if (!action.fallback || !contextText?.trim()) {
    return withSearchParams(action, userText ?? contextText, toolData);
  }

  return withSearchParams(inferActionFromContext(contextText) || action, userText ?? contextText, toolData);
}

export function inferIntentAction(userText: string, assistantText?: string): ToolActionWithParams | null {
  const text = userText.toLowerCase();
  const assistant = assistantText ? assistantText.toLowerCase() : '';

  const hasFlightSearchKeyword = containsAny(text, ['查', '搜索', '航班', '机票', '飞']);
  const hasCityPair = /上海.*北京|北京.*上海/.test(text) || text.includes('到');
  const isFlightSearch = hasFlightSearchKeyword && hasCityPair;

  const hasOrderKeyword = containsAny(text, ['订单', '我的订单', '订', '票']);
  const isOrderQuery = hasOrderKeyword && !isFlightSearch;

  const hasFlightStatusKeyword = containsAny(text, ['状态', '动态', '延误', '晚点', '准点']);
  const hasFlightNumber = /\b[a-z]{2}\d{3,4}\b/.test(text);
  const isFlightStatus = hasFlightStatusKeyword || hasFlightNumber;

  const hasServiceKeyword = containsAny(text, ['退', '改', '取消', '投诉', '行李', '餐食', '选座', '客服']);
  const isService = hasServiceKeyword;

  const assistantHasFlightNumber = /\b[a-z]{2}\d{3,4}\b/.test(assistant);
  const assistantHasRoute = /上海.*北京|北京.*上海/.test(assistant);

  if (isFlightSearch) {
    return { labelKey: 'ai.actions.searchFlight', target: '/search', searchParams: extractSearchParams(userText) };
  }
  if (isFlightStatus || assistantHasFlightNumber) {
    return { labelKey: 'ai.actions.flightTracker', target: '/flight-tracker' };
  }
  if (isOrderQuery) {
    return { labelKey: 'ai.actions.myOrders', target: '/orders' };
  }
  if (isService) {
    return { labelKey: 'ai.actions.customerService', target: '/ai-service' };
  }

  if (assistantHasRoute && containsAny(assistant, ['航班', 'flight', 'fly'])) {
    return { labelKey: 'ai.actions.searchFlight', target: '/search', searchParams: extractSearchParams(userText) };
  }

  return null;
}

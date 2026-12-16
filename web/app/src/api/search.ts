import client from './client';
import i18n from '../i18n';
import type { Result } from '../types';

export interface PopularRoute { from: string; to: string; fromCity: string; toCity: string; count: number; }

/** Parameters extracted from a natural-language flight query. Matches the backend `nl_search_service.parse_query` output. */
export interface NLParsedParams {
  from: string;
  to: string;
  date: string;
  maxPrice: number | null;
  cabin: string | null;
  passengers: number;
  preferDirect: boolean | null;
  intentType: string;
  elasticReason: string | null;
}

/** A single flight result returned by the natural-language search endpoint. */
export interface NLFlightResult {
  flightNo: string;
  airlineName: string;
  airlineCode?: string;
  departureCity?: string;
  arrivalCity?: string;
  departureTime: string;
  arrivalTime: string;
  durationMinutes: number;
  economyPrice: number;
  businessPrice: number;
  firstPrice?: number;
  economySeats?: number;
  businessSeats?: number;
  firstSeats?: number;
  status: string;
  punctualityRate: number;
  isDirect?: boolean;
  luggageAllowance?: number;
}

/** Full response from `POST /api/search/natural-language`. */
export interface NLSearchResponse {
  parsed: NLParsedParams;
  results: NLFlightResult[];
  summary: string;
  source: string;
}

/** Error thrown by {@link naturalLanguageSearch} when the request cannot be completed. */
export class NLSearchError extends Error {
  constructor(
    message: string,
    /** HTTP status code when available. */
    public readonly status?: number,
  ) {
    super(message);
    this.name = 'NLSearchError';
  }
}

export async function getSearchHistory(): Promise<Result<{ from: string; to: string; searchDate: string }[]>> {
  const res = await client.get('/api/search/history');
  return res.data;
}

// 热门航线在搜索页与 SearchBar 中分别请求，缓存 + 共享 Promise 避免重复调用
const ROUTES_TTL = 10 * 60 * 1000;
let popularRoutesCache: { data: Result<PopularRoute[]>; ts: number } | null = null;
let popularRoutesInflight: Promise<Result<PopularRoute[]>> | null = null;

export async function getPopularRoutes(): Promise<Result<PopularRoute[]>> {
  if (popularRoutesCache && Date.now() - popularRoutesCache.ts < ROUTES_TTL) return popularRoutesCache.data;
  if (popularRoutesInflight) return popularRoutesInflight;
  popularRoutesInflight = client.get('/api/search/popular')
    .then(res => {
      popularRoutesCache = { data: res.data, ts: Date.now() };
      return res.data;
    })
    .finally(() => { popularRoutesInflight = null; });
  return popularRoutesInflight;
}

export async function getTopRoutes(): Promise<Result<PopularRoute[]>> {
  const res = await client.get('/api/search/top-routes');
  return res.data;
}

/**
 * Call the natural-language flight search endpoint.
 *
 * Error handling strategy: this function throws a {@link NLSearchError} on any
 * failure. Callers should wrap the call in `try/catch` and read `error.message`
 * (and optionally `error.status`) to surface a user-friendly message. This keeps
 * the return type as `NLSearchResponse`, which is easy for UI components like
 * `SearchBar` to consume directly on success.
 */
export async function naturalLanguageSearch(query: string): Promise<NLSearchResponse> {
  try {
    const res = await client.post<NLSearchResponse>('/api/search/natural-language', {
      query,
      // Ask the AI server for a summary in the active UI language.
      language: i18n.language,
    });

    // The axios response interceptor resolves non-401 4xx responses, so a business
    // error may arrive as a successful HTTP response. Guard against that here.
    if (res.status >= 400) {
      const errorData = res.data as unknown as { detail?: string; error?: string; message?: string };
      const detail = errorData.detail || errorData.error || errorData.message || `Request failed with status ${res.status}`;
      throw new NLSearchError(detail, res.status);
    }

    if (!res.data) {
      throw new NLSearchError('Empty response from natural language search.');
    }

    const data = res.data as unknown as { code?: number; message?: string; detail?: string };
    if (data && typeof data.code === 'number' && data.code !== 200) {
      const detail = data.message || data.detail || i18n.t('apiErrors.requestFailed', { code: data.code, defaultValue: `请求失败（code ${data.code}）` });
      throw new NLSearchError(detail, data.code);
    }

    return res.data;
  } catch (err) {
    if (err instanceof NLSearchError) {
      throw err;
    }

    // Network errors, timeouts, or 5xx responses after retry arrive as axios errors.
    if (err && typeof err === 'object' && 'response' in err) {
      const axiosErr = err as {
        response?: {
          data?: { detail?: string; error?: string; message?: string };
          status?: number;
        };
        message?: string;
      };
      const detail =
        axiosErr.response?.data?.detail ||
        axiosErr.response?.data?.error ||
        axiosErr.response?.data?.message ||
        axiosErr.message ||
        'Natural language search failed.';
      throw new NLSearchError(detail, axiosErr.response?.status);
    }

    throw new NLSearchError(err instanceof Error ? err.message : 'Natural language search failed.');
  }
}

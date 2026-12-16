import client from './client';
import type { Result, FlightVO, SeatVO, CabinVO, SearchParams, PriceCalendarItem } from '../types';

/** 服务端分页结果 */
export interface PageResult<T> {
  content: T[];
  total: number;
  page: number;
  size: number;
  totalPages: number;
}

export async function searchFlights(
  params: SearchParams & Record<string, string | number | boolean | string[] | undefined>
): Promise<Result<PageResult<FlightVO>>> {
  const clean: Record<string, string | string[]> = {};
  for (const [k, v] of Object.entries(params)) {
    if (v !== undefined && v !== null && v !== '') {
      if (Array.isArray(v)) { if (v.length > 0) clean[k] = v; }
      else clean[k] = String(v);
    }
  }
  const res = await client.get<Result<PageResult<FlightVO>>>('/api/flights/search', {
    params: clean,
    paramsSerializer: (p) => {
      const sp = new URLSearchParams();
      for (const [k, v] of Object.entries(p)) {
        if (Array.isArray(v)) v.forEach((i) => sp.append(k, String(i)));
        else sp.append(k, String(v));
      }
      return sp.toString();
    },
  });
  return res.data;
}

/** 首页使用独立的只读报价，避免把每张推荐卡片变成一次用户搜索。 */
export async function getFlightDeals(routes: string[], signal?: AbortSignal): Promise<FlightVO[]> {
  const request = () => client.get<Result<FlightVO[]>>('/api/flights/deals', {
    params: { routes: routes.join(',') }, signal,
  });
  const res = await request().catch(async error => {
    // Only retry a rate-limited, read-only quote once. Longer waits use the visible retry action.
    if (signal?.aborted || error.response?.status !== 429) throw error;
    const after = error.response.headers?.['retry-after'];
    const delay = after == null ? 2000
      : /^\d+$/.test(after) ? Number(after) * 1000 : Date.parse(after) - Date.now();
    if (!Number.isFinite(delay) || delay > 10000) throw error;
    await new Promise<void>((resolve, reject) => {
      const abort = () => { clearTimeout(timer); reject(error); };
      const timer = setTimeout(() => {
        signal?.removeEventListener('abort', abort);
        resolve();
      }, Math.max(1000, delay));
      signal?.addEventListener('abort', abort, { once: true });
    });
    if (signal?.aborted) throw error;
    return request();
  });
  return res.data.code === 200 ? res.data.data ?? [] : [];
}

export async function getFlightById(id: number): Promise<Result<FlightVO>> {
  const res = await client.get<Result<FlightVO>>(`/api/flights/detail/${id}`);
  return res.data;
}

export async function getSeatsByFlightId(id: number): Promise<Result<SeatVO[]>> {
  const res = await client.get<Result<SeatVO[]>>(`/api/flights/detail/${id}/seats`);
  return res.data;
}

export async function getFlightCabins(id: number): Promise<Result<CabinVO[]>> {
  const res = await client.get<Result<CabinVO[]>>(`/api/flights/detail/${id}/cabins`);
  return res.data;
}

export async function getPriceCalendar(from: string, to: string, days = 30): Promise<Result<PriceCalendarItem[]>> {
  const res = await client.get<Result<PriceCalendarItem[]>>('/api/flights/price-calendar', { params: { from, to, days } });
  return res.data;
}

export interface TransitV2Result {
  segments: FlightVO[];
  totalDurationMinutes: number;
  connectionMinutes: number;
  totalPrice: number;
  departureCity: string;
  arrivalCity: string;
  departureTime: string;
  arrivalTime: string;
  transitCity?: string;
  transitAirport?: string;
  directPrice?: number | null;
  priceDifference?: number | null;
  isCheaperThanDirect?: boolean;
  hasDirectFlight?: boolean;
  luggageInfo?: { throughCheck: boolean; reason: string; type: string };
}

export interface DestinationInfo { city: string; code: string; count: number; }

export async function getDestinations(): Promise<Result<DestinationInfo[]>> {
  const res = await client.get('/api/flights/destinations');
  return res.data;
}

export async function searchTransitV2(from: string, to: string, date: string, via?: string, sortBy?: string): Promise<Result<TransitV2Result[]>> {
  const res = await client.get<Result<TransitV2Result[]>>('/api/flights/search-transit-v2', { params: { from, to, date, via, sortBy } });
  return res.data;
}

export async function searchAutoTransit(from: string, to: string, date: string): Promise<Result<TransitV2Result[]>> {
  const res = await client.get<Result<TransitV2Result[]>>('/api/flights/search-auto-transit', { params: { from, to, date } });
  return res.data;
}

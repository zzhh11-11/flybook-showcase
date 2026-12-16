import client from './client';
import type { Result } from '../types';

export interface AirportInfo {
  id: number;
  code: string;
  name: string;
  city: string;
}

let cache: { data: Result<AirportInfo[]>; ts: number } | null = null;
let inflight: Promise<Result<AirportInfo[]>> | null = null;
const TTL = 10 * 60 * 1000;

export async function getAirports(): Promise<Result<AirportInfo[]>> {
  if (cache && Date.now() - cache.ts < TTL) return cache.data;
  // 同一次页面加载里 SearchBar / 搜索页 / 实体本地化会并发请求同一份机场表，
  // 共享同一个 Promise 可避免重复请求（也避免触发网关限流 429）。
  if (inflight) return inflight;
  inflight = client.get<Result<AirportInfo[]>>('/api/flights/airports')
    .then(res => {
      cache = { data: res.data, ts: Date.now() };
      return res.data;
    })
    .finally(() => { inflight = null; });
  return inflight;
}

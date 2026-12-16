import client from './client';
import type { Result } from '../types';

/** 候补状态枚举 */
export type WaitlistStatus = 'WAITING' | 'NOTIFIED' | 'BOOKED' | 'EXPIRED';

/** 候补记录基础字段（对应后端 WaitingQueue 实体） */
export interface WaitingQueue {
  id: number;
  flightId: number;
  userId: number;
  cabinClassId: number;
  status: WaitlistStatus;
  position: number;
  createdAt: string;
  notifiedAt: string | null;
  expireAt: string | null;
  notifyTimeoutMinutes: number;
  /** 候补用户预留座位ID（NOTIFIED 时由后端锁定写入，可为 null 兼容旧数据） */
  reservedSeatId?: number | null;
  /** 候补用户预留座位号（当 reservedSeatId 非空时为座位号，可为 null） */
  reservedSeatNo?: string | null;
}

/** 候补状态查询返回的 enrich 对象（GET /api/waiting/my-status） */
export interface WaitlistEntry extends Omit<WaitingQueue, 'id'> {
  /** 候补队列行 id（后端 enrich 以 queueId 暴露，实体自增 id 不在此返回） */
  queueId: number;
  flightNo: string;
  airlineName: string;
  departureAirportCode: string;
  departureAirportName: string;
  departureCity: string;
  arrivalAirportCode: string;
  arrivalAirportName: string;
  arrivalCity: string;
  departureTime: string;
  arrivalTime: string;
  waitingAhead: number;
  estimatedWaitHours: number;
  remainingSeconds: number;
}

/** 加入候补队列 */
export async function joinQueue(flightId: number, cabinClassId?: number): Promise<WaitingQueue> {
  const r = await client.post<Result<WaitingQueue>>('/api/waiting/join', { flightId, cabinClassId });
  return r.data.data;
}

/** 查询指定航班的候补状态 */
export async function getStatus(flightId: number): Promise<WaitingQueue | null> {
  const r = await client.get<Result<WaitingQueue | null>>('/api/waiting/status', { params: { flightId } });
  return r.data.data;
}

/** 取消候补 */
export async function cancel(queueId: number): Promise<void> {
  await client.post(`/api/waiting/${queueId}/cancel`);
}

/** 查询我的候补状态列表（V8.0 增强，含航班信息） */
export async function getMyStatus(): Promise<WaitlistEntry[]> {
  const r = await client.get<Result<WaitlistEntry[] | null>>('/api/waiting/my-status');
  return r.data.data ?? [];
}

/** 更新候补通知确认窗口超时时间 */
export async function updateTimeout(queueId: number, timeoutMinutes: 15 | 30 | 60): Promise<void> {
  await client.patch(`/api/waiting/${queueId}/timeout`, { timeoutMinutes });
}

/** @deprecated 使用 getMyStatus 替代 */
export async function getWaitlist(): Promise<WaitingQueue[]> {
  const r = await client.get<Result<WaitingQueue[] | null>>('/api/waiting/my');
  return r.data.data ?? [];
}

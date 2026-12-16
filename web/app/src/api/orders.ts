import client from './client';
import type { Result, OrderVO, FlightVO, SeatVO, ChangePreviewVO } from '../types';

export interface CreateOrderPassenger {
  name: string;
  idCard: string;
  phone?: string;
  seatId?: number;
  ticketType?: 'ADULT' | 'CHILD' | 'INFANT';
  /** Saved frequent-passenger ID when picked from the user's list. */
  passengerId?: number;
  /** For CHILD/INFANT: linked ADULT passenger ID. */
  linkedAdultId?: number;
}

export interface CreateOrderParams {
  flightId: number;
  seatId?: number;
  passengerName?: string;
  passengerIdCard?: string;
  passengerPhone?: string;
  ticketType?: string;
  /** Saved frequent-passenger ID when picked from the user's list. */
  passengerId?: number;
  /** For CHILD/INFANT: linked ADULT passenger ID. */
  linkedAdultId?: number;
  /** Group booking: each passenger carries its own seatId. */
  passengers?: CreateOrderPassenger[];
  /** Booking contact (for order-level notifications). */
  contactName?: string;
  contactPhone?: string;
  contactEmail?: string;
  /** Coupon code applied at booking time; backend validates & returns discount. */
  couponCode?: string;
  /** User explicitly agreed to booking terms before submitting. */
  agreeTerms?: boolean;
}

export async function createOrder(data: CreateOrderParams): Promise<Result<OrderVO>> {
  const res = await client.post<Result<OrderVO>>('/api/orders', data);
  return res.data;
}

/** Group booking (multiple passengers / multiple seats) via POST /api/orders/batch. */
export async function createOrdersBatch(data: {
  flightId: number;
  passengers: CreateOrderPassenger[];
  contactName?: string;
  contactPhone?: string;
  contactEmail?: string;
  couponCode?: string;
  agreeTerms?: boolean;
}): Promise<Result<OrderVO[]>> {
  const res = await client.post<Result<OrderVO[]>>('/api/orders/batch', data);
  return res.data;
}

export async function getOrderById(id: number): Promise<Result<OrderVO>> {
  const res = await client.get(`/api/orders/${id}`);
  return res.data;
}

export async function getMyOrders(): Promise<Result<OrderVO[]>> {
  const res = await client.get('/api/orders/all');
  return res.data;
}

export async function getOrdersByGroup(no: string): Promise<Result<OrderVO[]>> {
  const res = await client.get(`/api/orders/by-group/${encodeURIComponent(no)}`);
  return res.data;
}

export async function refundOrder(orderId: number, reason?: string): Promise<Result<OrderVO>> {
  const res = await client.post<Result<OrderVO>>(`/api/orders/${orderId}/refund`, { reason: reason || '' });
  return res.data;
}

/** 取消未支付订单：POST /api/orders/{id}/cancel（仅 PENDING 订单可取消，成功后释放座位） */
export async function cancelOrder(orderId: number): Promise<Result<OrderVO>> {
  const res = await client.post<Result<OrderVO>>(`/api/orders/${orderId}/cancel`);
  return res.data;
}

export interface ChangeOrderParams {
  newFlightId: number;
  newSeatId: number;
  reason?: string;
}

export async function changeOrder(orderId: number, params: ChangeOrderParams): Promise<Result<OrderVO>> {
  const res = await client.post<Result<OrderVO>>(`/api/orders/${orderId}/change`, params);
  return res.data;
}

/** 改签费用预计算：GET /api/orders/{id}/change/preview?newFlightId=&newSeatId= */
export async function previewChange(
  orderId: number,
  newFlightId: number,
  newSeatId: number,
): Promise<Result<ChangePreviewVO>> {
  const r = await client.get<Result<ChangePreviewVO>>(`/api/orders/${orderId}/change/preview`, {
    params: { newFlightId, newSeatId },
  });
  return r.data;
}

export async function getAvailableFlights(depCode: string, arrCode: string, date: string): Promise<Result<FlightVO[]>> {
  const res = await client.get<Result<FlightVO[]>>('/api/flights/search', {
    params: { from: depCode, to: arrCode, date },
  });
  return res.data;
}

export async function getFlightSeats(flightId: number): Promise<Result<SeatVO[]>> {
  const res = await client.get<Result<SeatVO[]>>(`/api/flights/detail/${flightId}/seats`);
  return res.data;
}

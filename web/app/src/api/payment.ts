import client from "./client"; import type { Result, PaymentVO, PaymentStatus, PaymentStatusVO, ChannelInfo } from "../types";
export async function payOrder(orderId: number, channel: string): Promise<Result<PaymentVO>> { const r = await client.post(`/api/pay/${orderId}`, { channel }); return r.data; }
export async function getPaymentChannels(): Promise<Result<ChannelInfo[]>> { const r = await client.get("/api/pay/channels"); return r.data; }
export async function queryPaymentStatus(orderId: number): Promise<Result<{ status: PaymentStatus; paidAt?: string }>> { const r = await client.get(`/api/payment/status/${orderId}`); return r.data; }
export async function queryPaymentStatusByOutTradeNo(outTradeNo: string): Promise<Result<{ status: PaymentStatus; paidAt?: string }>> { const r = await client.get(`/api/payment/status/by-out-trade-no/${encodeURIComponent(outTradeNo)}`); return r.data; }
// On-demand refresh: query the real payment status from the gateway (Alipay sandbox)
// so users can sync a pending order right after paying, without waiting for reconciliation.
export async function refreshOrderPaymentStatus(orderId: number): Promise<Result<PaymentStatusVO>> { const r = await client.post(`/api/payment/orders/${orderId}/refresh-status`); return r.data; }

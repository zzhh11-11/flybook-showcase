import type { OrderVO } from '../types';

type Charge = Pick<OrderVO, 'netPaidAmount' | 'pendingRefundAmount' | 'price' | 'status'>;

function cents(value: number | null | undefined): number {
  const amount = Number(value);
  return Number.isFinite(amount) ? Math.round(amount * 100) : 0;
}

// A rebooking may charge just the difference. A split refund may exceed that
// difference, so negative net amounts must survive until all orders are summed.
export function netPaidCents(order: Charge): number {
  if (order.netPaidAmount != null) return cents(order.netPaidAmount);
  return ['PAID', 'CHANGED', 'REFUND_PENDING'].includes(order.status) ? cents(order.price) : 0;
}

export function spendingSummary(orders: Charge[]) {
  return {
    totalSpent: orders.reduce((sum, order) => sum + netPaidCents(order), 0) / 100,
    pendingRefund: orders.reduce((sum, order) => sum + cents(order.pendingRefundAmount), 0) / 100,
  };
}

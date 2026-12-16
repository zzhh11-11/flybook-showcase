import { describe, expect, it } from 'vitest';
import { spendingSummary } from '../orderSpending';

describe('user spending totals', () => {
  it('counts original ticket and rebooking difference, not the cancelled quote', () => {
    expect(spendingSummary([
      { status: 'CANCELLED', price: 635, netPaidAmount: 0 },
      { status: 'CHANGED', price: 605, netPaidAmount: 605 },
      { status: 'PAID', price: 410, netPaidAmount: 410 },
    ])).toEqual({ totalSpent: 1015, pendingRefund: 0 });
  });

  it('retains money still under review and handles partial and cross-ticket refunds', () => {
    expect(spendingSummary([
      { status: 'REFUND_PENDING', price: 596.55, netPaidAmount: 596.55, pendingRefundAmount: 575.25 },
      { status: 'CHANGED', price: 600, netPaidAmount: 580.10 },
      { status: 'REFUNDED', price: 20, netPaidAmount: -500.11 },
    ])).toEqual({ totalSpent: 676.54, pendingRefund: 575.25 });
  });

  it('uses the ledger even when it is zero, and accepts legacy orders', () => {
    expect(spendingSummary([
      { status: 'PAID', price: 200, netPaidAmount: 0 }, { status: 'PENDING', price: 200 },
      { status: 'CHANGED', price: 0.1 }, { status: 'PAID', price: 0.2 },
    ]).totalSpent).toBe(0.3);
  });
});

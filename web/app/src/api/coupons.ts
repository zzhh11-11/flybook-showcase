import client from './client';
import i18n from '../i18n';

export interface CouponVO {
  id: number;
  code: string;
  name: string;
  type: 'FIXED' | 'PERCENT';
  value: number;
  minAmount: number;
  validFrom: string;
  validTo: string;
  applicableRoutes?: string | null;
  description?: string;
}

export interface ValidateCouponVO {
  valid: boolean;
  couponId?: number;
  discountAmount?: number;
  reason?: string;
  description?: string;
}

export interface ValidateCouponRequest {
  code: string;
  flightId: number;
  amount: number;
}

export async function getAvailableCoupons(flightId: number, amount: number): Promise<CouponVO[]> {
  const res = await client.get('/api/coupons/available', { params: { flightId, amount } });
  return (res.data?.data as CouponVO[]) || [];
}

export async function validateCoupon(req: ValidateCouponRequest): Promise<ValidateCouponVO> {
  const res = await client.post('/api/coupons/validate', req);
  return res.data?.data || { valid: false, reason: i18n.t('apiErrors.校验失败', { defaultValue: '校验失败' }) };
}

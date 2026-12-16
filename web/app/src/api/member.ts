import client from "./client";
import type { Result, MemberInfo } from "../types";

export const MEMBER_LEVEL_COLORS: Record<string, string> = { PLATINUM: "purple", GOLD: "gold", SILVER: "cyan", BRONZE: "default" };
export const MEMBER_LEVEL_I18N: Record<string, string> = { PLATINUM: "member.platinum", GOLD: "member.gold", SILVER: "member.silver", BRONZE: "member.bronze" };

/**
 * Member discount rates aligned with backend MemberLevelConfig.discountRate.
 * BRONZE=0, SILVER=0.03, GOLD=0.08, PLATINUM=0.12.
 */
export const MEMBER_DISCOUNT_RATES: Record<string, number> = {
  PLATINUM: 0.12,
  GOLD: 0.08,
  SILVER: 0.03,
  BRONZE: 0,
};

export interface MemberLevelConfig {
  level: string;
  name: string;
  threshold: number;
  discountRate: number;
  freeChange: boolean;
  freeRefund: boolean;
  loungeAccess: boolean;
  priorityBoarding: boolean;
  extraBaggage: number;
  nextLevel: string | null;
}

export interface MileageRecord {
  id: number;
  userId: number;
  type: 'EARN' | 'REDEEM' | 'EXPIRE';
  miles: number;
  balanceAfter: number;
  description: string;
  orderNo: string;
  createdAt: string;
}

export async function getMemberInfo(): Promise<Result<MemberInfo>> {
  const r = await client.get("/api/user/member");
  return r.data;
}

export async function getMemberConfig(): Promise<Result<MemberLevelConfig[]>> {
  const r = await client.get("/api/member/config");
  return r.data;
}

export async function getMileageRecords(
  type?: string,
  page: number = 1,
  size: number = 20
): Promise<Result<{ records: MileageRecord[]; total: number; current: number; size: number }>> {
  const params: Record<string, unknown> = { page, size };
  if (type) params.type = type;
  const r = await client.get("/api/user/mileage/records", { params });
  return r.data;
}

export function getMemberDiscount(price: number, level: string): number {
  return price * (MEMBER_DISCOUNT_RATES[level] || 0);
}

/**
 * Display-layer localization for member-center data that originates from the
 * backend as Chinese text (no language dimension server-side, so it is
 * translated here at render time, keyed by the stable `category` code for the
 * miles-exchange catalog and by the fixed description templates for mileage
 * records).
 *
 * Unknown values fall back to the original Chinese so new/unmapped entries
 * degrade gracefully.
 */

/** Miles-exchange catalog keyed by the stable `category` code seeded in V50. */
export const EXCHANGE_ITEM_EN: Record<string, { name: string; description: string }> = {
  UPGRADE: {
    name: 'Economy Class Upgrade Voucher',
    description: 'One-time upgrade from economy to business class',
  },
  LOUNGE: {
    name: 'Airport Lounge Voucher',
    description: 'One-time lounge access',
  },
  BAGGAGE: {
    name: 'Extra Baggage 10kg',
    description: 'One-time free extra 10kg baggage',
  },
  PRIORITY: {
    name: 'Priority Boarding Service',
    description: 'One-time priority boarding',
  },
};

/** Chinese exchange-item name -> English (for descriptions that embed the item name). */
const EXCHANGE_NAME_EN: Record<string, string> = {
  经济舱升舱券: 'Economy Class Upgrade Voucher',
  机场贵宾休息室券: 'Airport Lounge Voucher',
  额外行李额度10kg: 'Extra Baggage 10kg',
  优先登机服务: 'Priority Boarding Service',
};

/** Fixed mileage-record description templates written by MemberService. */
const MILEAGE_DESC_EN: Record<string, string> = {
  订单支付累计里程: 'Miles earned from order payment',
  订单退款扣减里程: 'Miles deducted for order refund',
};

export function exchangeItemNameEn(category: string | undefined, fallback: string): string {
  if (!category) return fallback;
  return EXCHANGE_ITEM_EN[category.toUpperCase()]?.name ?? fallback;
}

export function exchangeItemDescriptionEn(category: string | undefined, fallback: string): string {
  if (!category) return fallback;
  return EXCHANGE_ITEM_EN[category.toUpperCase()]?.description ?? fallback;
}

export function mileageDescriptionEn(zh: string | undefined): string | undefined {
  if (!zh) return zh;
  if (MILEAGE_DESC_EN[zh]) return MILEAGE_DESC_EN[zh];
  const redeemed = zh.match(/^兑换商品[:：](.+)$/);
  if (redeemed) {
    const item = redeemed[1].trim();
    return `Redeemed: ${EXCHANGE_NAME_EN[item] ?? item}`;
  }
  return zh;
}

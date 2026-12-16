import type { TFunction } from 'i18next';

/**
 * 后端下发的舱位名（cabinClassName）为中文（如“经济舱/公务舱/头等舱”），
 * 英文界面下需要本地化展示。按名称/代码模糊匹配到 cabin.* 词条，未命中则回退原值。
 */
export function cabinLabel(name: string | null | undefined, t: TFunction): string {
  if (!name) return '-';
  const upper = name.toUpperCase();
  if (upper.includes('FIRST') || name.includes('头等')) {
    return t('cabin.first', { defaultValue: '头等舱' });
  }
  if (upper.includes('BUSINESS') || name.includes('公务') || name.includes('商务')) {
    return t('cabin.business', { defaultValue: '公务舱' });
  }
  if (upper.includes('ECONOMY') || name.includes('经济')) {
    return t('cabin.economy', { defaultValue: '经济舱' });
  }
  return name;
}

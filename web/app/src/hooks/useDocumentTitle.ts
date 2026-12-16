import { useEffect } from 'react';
import { useTranslation } from 'react-i18next';

/** Brand suffix appended to every page title. */
export const TITLE_SUFFIX = 'FlyBook';

/**
 * Compose a browser tab title, guaranteeing the site brand appears exactly once.
 *
 * Rules:
 * - empty / whitespace-only input           -> just the brand
 * - already contains the brand anywhere     -> returned unchanged
 * - otherwise                               -> "<title> - FlyBook"
 *
 * 用 `includes` 而不是 `endsWith`：项目里两种惯例并存——
 * 「我的订单 - FlyBook」（后缀式，多数页面）与「FlyBook - 航班预订」（前缀式，首页）。
 * 只判断后缀会把前缀式的变成「FlyBook - 航班预订 - FlyBook」（D-12 修复时踩过）。
 */
export function formatPageTitle(title?: string | null): string {
  const clean = (title ?? '').trim();
  if (!clean) return TITLE_SUFFIX;
  if (clean.includes(TITLE_SUFFIX)) return clean;
  return `${clean} - ${TITLE_SUFFIX}`;
}

/**
 * 统一设置页面标题，并随语言切换更新。
 *
 * DEFECT D-12：此前各页面各自写 `document.title = ...`，风格不统一——
 * 有的带「 - FlyBook」后缀，有的不带，还有 9 个后台页面干脆没设置标题，
 * 浏览器标签一直停留在 index.html 的默认值。本 hook 统一收口：
 *
 * - 传入纯标题（如「座位管理」），自动补品牌后缀
 * - 已带后缀的不会被重复追加
 * - 语言切换时自动重算
 *
 * @param key       i18n 键
 * @param fallback  词条缺失时的兜底标题（无需自带「 - FlyBook」）
 */
export function useDocumentTitle(key: string, fallback: string): void {
  const { t } = useTranslation();
  useEffect(() => {
    document.title = formatPageTitle(t(key, { defaultValue: fallback }));
  }, [t, key, fallback]);
}

/**
 * 与 {@link useDocumentTitle} 相同，但接受已经解析好的标题字符串。
 * 适用于需要拼接动态内容（如「航班 12345」）的页面。
 */
export function useDocumentTitleValue(title: string | undefined | null): void {
  useEffect(() => {
    document.title = formatPageTitle(title);
  }, [title]);
}

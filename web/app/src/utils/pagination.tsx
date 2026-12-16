import type { ReactNode } from 'react';

export type PaginationItemType = 'page' | 'prev' | 'next' | 'jump-prev' | 'jump-next';

/**
 * AntD 默认把页码渲染成 `<a rel="nofollow">`（没有 href）。
 * 不带 href 的 <a> 既不在 Tab 焦点序列里，也不会响应键盘回车，
 * 所以键盘用户根本没法翻页；Lighthouse 还会把它判定为不可抓取链接。
 *
 * 这里把页码换成真正的 <button>，外观由 global.css 里的
 * `.ant-pagination-page-btn` 接管，和原来的页码视觉一致。
 */
export function pageItemRender(
  page: number,
  type: PaginationItemType,
  originalElement: ReactNode,
): ReactNode {
  if (type !== 'page') return originalElement;
  return (
    <button type="button" className="ant-pagination-page-btn">
      {page}
    </button>
  );
}

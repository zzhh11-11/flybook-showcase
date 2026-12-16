/**
 * AntD Table 的「测量行」无障碍补丁。
 *
 * 只要表格设置了 `scroll.x`，rc-table 就会渲染一行
 * `<tr aria-hidden="true" class="ant-table-measure-row" tabindex="-1">`，
 * 用来测量各列宽度。这一行里会复制选择列的复选框 —— 行本身被 aria-hidden，
 * 里面的 `<input>` 却仍然在 Tab 序列里，于是触发 axe 的
 * `aria-hidden-focus`（辅助技术视角下"隐藏容器里有可聚焦元素"），
 * 同时也会污染无障碍树。
 *
 * 这里只在 DOM 层面把测量行内的可聚焦元素移出 Tab 序列，
 * 不改变布局、不改任何可见行为。
 */

const MEASURE_ROW_SELECTOR = '.ant-table-measure-row';
const FOCUSABLE_SELECTOR = 'input, button, select, textarea, a[href], [tabindex]';

export function neutralizeMeasureRowFocus(root: ParentNode = document): void {
  root.querySelectorAll<HTMLElement>(MEASURE_ROW_SELECTOR).forEach((row) => {
    row.querySelectorAll<HTMLElement>(FOCUSABLE_SELECTOR).forEach((el) => {
      if (el.getAttribute('tabindex') !== '-1') {
        el.setAttribute('tabindex', '-1');
      }
    });
  });
}

/**
 * 表格是异步渲染的，所以用 MutationObserver 兜住后续插入的测量行。
 * 用 requestAnimationFrame 合并同一帧内的多次变更，避免每个节点都跑一次查询。
 *
 * @returns 清理函数，供 useEffect 卸载时调用。
 */
export function installMeasureRowFocusGuard(): () => void {
  let frame = 0;

  const run = () => {
    frame = 0;
    neutralizeMeasureRowFocus();
  };

  const schedule = () => {
    if (frame) return;
    frame = window.requestAnimationFrame(run);
  };

  schedule();
  const observer = new MutationObserver(schedule);
  observer.observe(document.body, { childList: true, subtree: true });

  return () => {
    observer.disconnect();
    if (frame) window.cancelAnimationFrame(frame);
  };
}

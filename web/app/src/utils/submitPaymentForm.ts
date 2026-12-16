import { logger } from './logger';

/**
 * 提交支付宝网关返回的自提交 HTML 表单。
 *
 * 后端会返回一段包含 `<form>` 与自动 submit 脚本的 HTML 字符串。
 * 由于通过 `innerHTML` 插入的 `<script>` 不会被执行,这里需要手动
 * 调用 `form.submit()` 以驱动主窗口(top window)导航到支付宝沙箱页,
 * 而不是放到 iframe 中,避免跳转被困在 iframe 内。
 *
 * @param formHtml - 后端支付宝网关返回的完整 HTML 表单字符串
 * @returns 成功找到并提交表单返回 `true`;未找到表单或发生异常返回 `false`,
 *          调用方可据此安全回退到其他处理逻辑
 */
export function submitPaymentForm(formHtml: string): boolean {
  try {
    // 1. 在 body 末尾创建一个隐藏容器,避免表单渲染影响页面
    const container = document.createElement('div');
    container.style.display = 'none';

    // 2. 将后端返回的 HTML 写入容器
    container.innerHTML = formHtml;
    document.body.appendChild(container);

    // 2.1 防御性净化：支付表单 HTML 来自后端/网关，正常可信，但统一做净化，
    //     移除脚本/iframe/object/embed 以及所有 on* 事件属性，杜绝 XSS 注入
    //     （修复：此前直接 innerHTML 注入未做任何清理）。
    sanitizePaymentForm(container);

    // 3. 查找表单元素
    const form = container.querySelector('form');

    if (!form) {
      // 5. 未找到表单:记录错误(仅保留前 200 字符以防日志过大)并清理临时容器
      const preview = formHtml.slice(0, 200);
      logger.error('[submitPaymentForm] 未在返回的 HTML 中找到 <form> 元素', undefined, { preview });
      container.remove();
      return false;
    }

    // 4. 找到表单:手动触发提交,使主窗口导航到支付宝页面
    form.submit();
    return true;
  } catch (error) {
    // 6. 捕获任何异常,确保调用方可以安全回退,绝不向上抛出
    const preview = formHtml.slice(0, 200);
    logger.error(
      '[submitPaymentForm] 提交支付表单时发生异常',
      error instanceof Error ? error : undefined,
      { preview }
    );
    return false;
  }
}

/**
 * 净化支付表单容器：移除可执行的脚本/嵌入式内容（script、iframe、object、embed）
 * 以及所有 on* 事件处理器属性。仅保留表单结构与隐藏字段，提交由下方手动
 * `form.submit()` 驱动，不依赖内联脚本。
 */
function sanitizePaymentForm(root: HTMLElement): void {
  root
    .querySelectorAll('script, iframe, object, embed')
    .forEach((el) => el.remove());
  root.querySelectorAll('*').forEach((el) => {
    for (const attr of Array.from(el.attributes)) {
      if (attr.name.toLowerCase().startsWith('on')) {
        el.removeAttribute(attr.name);
      }
    }
  });
}

export default submitPaymentForm;

import i18n from '../i18n';

/**
 * Localize a backend-provided message for display.
 *
 * The backend returns its messages in Chinese (ErrorCode enum + ad-hoc
 * exceptions). The English UI must not surface Chinese text, so this maps the
 * known stable messages to i18n keys and falls back to a generic localized
 * message for any unrecognized Chinese text.
 *
 * IMPORTANT: this only affects DISPLAY. Callers that branch on the message
 * text (e.g. FlightDetailPage's sold-out / business-error detection) must read
 * the preserved raw value, which the axios client stores in `rawMessage`.
 *
 * Chinese UI keeps the backend text untouched.
 */
const MESSAGE_KEYS: Record<string, string> = {
  // ---- ErrorCode enum ----
  '成功': 'apiErrors.server.success',
  '请求参数错误': 'apiErrors.server.badRequest',
  '未登录或登录已过期': 'apiErrors.server.unauthorized',
  '权限不足': 'apiErrors.server.forbidden',
  '资源不存在': 'apiErrors.server.notFound',
  '服务器内部错误': 'apiErrors.server.internal',
  '订单不存在': 'apiErrors.server.orderNotFound',
  '订单已支付': 'apiErrors.server.orderAlreadyPaid',
  '订单不可退票': 'apiErrors.server.orderCannotRefund',
  '航班不存在': 'apiErrors.server.flightNotFound',
  '航班已售罄': 'apiErrors.server.flightSoldOut',
  '座位不可用': 'apiErrors.server.seatNotAvailable',
  '支付失败': 'apiErrors.server.paymentFailed',
  '支付超时': 'apiErrors.server.paymentTimeout',
  'Token 已过期，请重新登录': 'apiErrors.server.tokenExpired',
  'Token 无效': 'apiErrors.server.tokenInvalid',
  'Token 已被吊销': 'apiErrors.server.tokenRevoked',
  '邮箱或密码错误': 'apiErrors.server.credentialsWrong',
  '该邮箱已被注册': 'apiErrors.server.emailExists',
  '用户名已存在': 'apiErrors.server.usernameExists',
  '用户不存在': 'apiErrors.server.userNotFound',
  '请求过于频繁': 'apiErrors.server.rateLimited',
  // nginx edge rate-limit body (@rate_limited in the edge config)
  '请求过于频繁，请稍后重试': 'apiErrors.server.rateLimited',

  // ---- GlobalExceptionHandler ----
  '参数校验失败': 'apiErrors.server.badRequest',
  '请求参数不合法': 'apiErrors.server.badRequest',
  '请求数据格式错误': 'apiErrors.server.badJson',
  '日期或时间格式不正确': 'apiErrors.server.badDateTime',
  '数据库操作异常': 'apiErrors.server.internal',
  '订单状态冲突，无法执行此操作': 'apiErrors.server.orderStateConflict',
  '数据已被其他操作修改，请刷新后重试': 'apiErrors.server.concurrentModify',

  // ---- Service-level messages ----
  '日期格式必须为yyyy-MM-dd': 'apiErrors.server.badDateTime',
  '邮箱验证码不能为空': 'apiErrors.server.emailCodeRequired',
  '座位已被其他用户预订，请刷新后重试': 'apiErrors.server.seatTaken',
};

export function localizeApiMessage(message?: string): string | undefined {
  if (!message) return message;
  const lang = (i18n.language || 'zh-CN').toLowerCase();
  if (lang.startsWith('zh')) return message;

  const key = MESSAGE_KEYS[message];
  if (key) return i18n.t(key, { defaultValue: message });

  if (/[\u4e00-\u9fff]/.test(message)) {
    return i18n.t('apiErrors.server.generic', {
      defaultValue: 'The operation could not be completed. Please try again.',
    });
  }
  return message;
}

/**
 * Rewrite `data.message` in place with the localized text and preserve the
 * original at `data.rawMessage` so message-based logic keeps working.
 */
export function localizePayload(data: unknown): void {
  if (!data || typeof data !== 'object') return;
  const d = data as { message?: unknown; rawMessage?: unknown };
  if (typeof d.message !== 'string' || d.rawMessage !== undefined) return;
  const localized = localizeApiMessage(d.message);
  if (localized !== undefined && localized !== d.message) {
    d.rawMessage = d.message;
    d.message = localized;
  }
}

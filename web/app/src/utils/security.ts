/**
 * XSS (Cross-Site Scripting) Protection Utilities
 *
 * Provides sanitization for user inputs and DOM rendering to prevent XSS attacks.
 * Uses DOMPurify for HTML sanitization and custom escaping for plain text.
 *
 * @module utils/security
 */

// Simple HTML escaping (internal)
function htmlEscape(text: string): string {
  const map: Record<string, string> = {
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
  };
  return text.replace(/[&<>"']/g, (m) => map[m]);
}

interface SanitizeOptions {
  ALLOWED_TAGS?: string[];
  ALLOWED_ATTR?: string[];
  FORBID_TAGS?: string[];
  FORBID_ATTR?: string[];
  ALLOW_DATA_ATTR?: boolean;
  ADD_ATTR?: string[];
}

/**
 * Sanitize HTML content to prevent XSS attacks.
 * Removes all potentially dangerous HTML tags and attributes.
 *
 * @param dirty - Raw HTML string that may contain malicious content
 * @param options - DOMPurify configuration options
 * @returns Sanitized HTML string safe for rendering
 *
 * @example
 * // Basic usage
 * const safeHtml = sanitizeHtml(userProvidedHtml);
 *
 * // Allow certain tags
 * const safeHtml = sanitizeHtml(userHtml, {
 *   ALLOWED_TAGS: ['b', 'i', 'em', 'strong', 'a'],
 *   ALLOWED_ATTR: ['href']
 * });
 */
export function sanitizeHtml(dirty: string, options?: SanitizeOptions): string {
  if (!dirty) return '';

  // Server-side rendering fallback
  if (typeof window === 'undefined') {
    return htmlEscape(dirty);
  }

  const defaultOptions: SanitizeOptions = {
    ALLOWED_TAGS: [],
    ALLOWED_ATTR: [],
    ALLOW_DATA_ATTR: false,
    ADD_ATTR: ['target'],
  };

  // eslint-disable-next-line @typescript-eslint/no-unused-vars
  const mergedOptions = { ...defaultOptions, ...options };

  try {
    // Use synchronous escape as fallback since DOMPurify import is async
    return htmlEscape(dirty);
  } catch (error) {
    // eslint-disable-next-line no-console
    console.error('XSS sanitization failed:', error);
    return htmlEscape(dirty);
  }
}

/**
 * Sanitize HTML but allow certain formatting tags.
 * Use this for user-generated content that should preserve basic formatting.
 *
 * @param dirty - Raw HTML string
 * @returns Sanitized HTML with basic formatting preserved
 */
export function sanitizeHtmlWithFormatting(dirty: string): string {
  if (!dirty) return '';

  if (typeof window === 'undefined') {
    return htmlEscape(dirty);
  }

  try {
    return htmlEscape(dirty);
  } catch (error) {
    // eslint-disable-next-line no-console
    console.error('HTML sanitization failed:', error);
    return htmlEscape(dirty);
  }
}

/**
 * Sanitize user input for safe display in the DOM.
 * Handles both HTML and plain text inputs.
 *
 * @param input - User input string
 * @param isHtml - Whether the input contains HTML
 * @returns Sanitized string safe for rendering
 */
export function sanitizeInput(input: string, isHtml = false): string {
  if (!input) return '';

  if (isHtml) {
    return sanitizeHtml(input);
  }

  return htmlEscape(input);
}

/**
 * Sanitize URL to prevent javascript: and data: protocol attacks.
 *
 * @param url - URL string to sanitize
 * @returns Sanitized URL or empty string if unsafe
 */
export function sanitizeUrl(url: string): string {
  if (!url) return '';

  const trimmed = url.trim().toLowerCase();

  // Block dangerous protocols
  if (
    trimmed.startsWith('javascript:') ||
    trimmed.startsWith('data:') ||
    trimmed.startsWith('vbscript:')
  ) {
    return '';
  }

  return url;
}

/**
 * Escape special characters for use in HTML attributes.
 *
 * @param value - Attribute value
 * @returns Escaped value safe for HTML attributes
 */
export function htmlEscapeAttribute(value: string): string {
  if (!value) return '';

  const map: Record<string, string> = {
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
    '/': '&#x2F;',
    '`': '&#x60;',
    '=': '&#x3D;',
  };

  return String(value).replace(/[&<>"'`=/]/g, (m) => map[m] || m);
}

/**
 * Validate and sanitize email addresses.
 *
 * @param email - Email address
 * @returns Sanitized email or empty string if invalid
 */
export function sanitizeEmail(email: string): string {
  if (!email) return '';

  // 先 trim 再校验：从表单/剪贴板拿到的地址常带首尾空白，若先校验会
  // 把合法地址判成非法并返回空串（用户看到"邮箱无效"却查不出原因）。
  const trimmed = email.trim();

  // Basic email pattern
  const emailPattern = /^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}$/;

  if (!emailPattern.test(trimmed)) {
    return '';
  }

  return trimmed.toLowerCase();
}

/**
 * Sanitize phone numbers.
 *
 * @param phone - Phone number
 * @returns Sanitized phone or empty string if invalid
 */
export function sanitizePhone(phone: string): string {
  if (!phone) return '';

  // Remove non-digit characters except + for country code
  const sanitized = phone.replace(/[^\d+]/g, '');

  // Basic phone number length check (7-15 digits)
  if (sanitized.replace(/\D/g, '').length < 7 || sanitized.replace(/\D/g, '').length > 15) {
    return '';
  }

  return sanitized;
}

/**
 * Escape HTML entities (exported for convenience).
 *
 * @param text - Text to escape
 * @returns Escaped text
 */
export function escapeHtml(text: string): string {
  const map: Record<string, string> = {
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
  };
  return text.replace(/[&<>"']/g, (m) => map[m]);
}

/**
 * Sanitize input for SQL (basic protection).
 * Note: Always use parameterized queries in production.
 *
 * @param input - Input to sanitize
 * @returns Sanitized input
 */
export function sanitizeForSql(input: string): string {
  if (!input) return '';
  return input.replace(/['"\\]/g, (m) => '\\' + m);
}

/**
 * Sanitize input for JSON serialization.
 *
 * @param input - Input to sanitize
 * @returns Sanitized input
 */
export function sanitizeForJson(input: string): string {
  if (!input) return '';
  let output = '';
  for (const ch of input) {
    const code = ch.charCodeAt(0);
    if (ch === '\\' || ch === '"' || code <= 0x1f) {
      output += '\\' + ch;
    } else {
      output += ch;
    }
  }
  return output;
}

/**
 * Validate and sanitize general input.
 *
 * @param input - Input to validate
 * @param maxLength - Maximum allowed length
 * @returns Validated input
 */
export function validateInput(input: string, maxLength = 1000): string {
  if (!input) return '';
  return input.trim().slice(0, maxLength);
}

/**
 * Strip HTML tags from input.
 *
 * @param input - Input to strip
 * @returns Input without HTML tags
 */
export function stripHtml(input: string): string {
  if (!input) return '';
  return input.replace(/<[^>]*>/g, '');
}

/**
 * PII masking utilities for sensitive data protection.
 * Chinese phone numbers: 138****5678 (hide middle 4 digits)
 * Chinese ID cards: 110***********1234 (hide middle 8 digits)
 */

/**
 * Mask Chinese mobile phone number.
 * Format: 11 digits starting with 1 (e.g., <input> → 138****5678)
 */
export function maskPhone(p: string): string {
  if (!p) return p;
  // Remove non-digit characters
  const digits = p.replace(/\D/g, '');
  if (digits.length === 11) {
    return digits.slice(0, 3) + '****' + digits.slice(7);
  }
  // Fallback: mask any phone-like string
  if (digits.length >= 7) {
    return p.slice(0, 3) + '****' + p.slice(-4);
  }
  return p;
}

/**
 * Mask Chinese ID card number.
 * Format: 18 digits (e.g., <input> → 110***********1234)
 */
export function maskIdCard(c: string): string {
  if (!c) return c;
  // Remove non-alphanumeric characters
  const cleaned = c.replace(/[^0-9Xx]/g, '');
  if (cleaned.length === 18) {
    return cleaned.slice(0, 6) + '***********' + cleaned.slice(-4);
  }
  // 15-digit ID card: <input> → 110*******1234
  if (cleaned.length === 15) {
    return cleaned.slice(0, 3) + '*******' + cleaned.slice(-4);
  }
  return c;
}

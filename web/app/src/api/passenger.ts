import client from "./client";
import { Result } from "../types";

/**
 * Passenger/Trip Companion Management API
 *
 * Features:
 * - CRUD operations for passengers
 * - Quick selection for booking
 * - Default passenger setting
 */

// Types
export interface Passenger {
  id: number;
  userId: number;
  name: string;
  idCard: string;
  phone?: string;
  email?: string;
  birthDate?: string;
  gender?: 'MALE' | 'FEMALE' | 'OTHER';
  nationality?: string;
  passportNo?: string;
  passportExpiry?: string;
  /** Ticket type: ADULT / CHILD / INFANT. Defaults to ADULT. */
  ticketType?: 'ADULT' | 'CHILD' | 'INFANT';
  /** For CHILD/INFANT: linked ADULT passenger ID. */
  linkedAdultId?: number;
  /** Transient: name of the linked adult, for display only. */
  linkedAdultName?: string;
  isDefault: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface CreatePassengerRequest {
  name: string;
  idCard: string;
  phone?: string;
  email?: string;
  birthDate?: string;
  gender?: 'MALE' | 'FEMALE' | 'OTHER';
  nationality?: string;
  passportNo?: string;
  passportExpiry?: string;
  isDefault?: boolean;
  /** Ticket type: ADULT / CHILD / INFANT. */
  ticketType?: 'ADULT' | 'CHILD' | 'INFANT';
  /** For CHILD/INFANT: linked ADULT passenger ID. */
  linkedAdultId?: number;
}

export interface UpdatePassengerRequest extends CreatePassengerRequest {
  isDefault?: boolean;
}

// API Functions

/**
 * Get all passengers for the current user
 */
export async function getPassengers(): Promise<Result<Passenger[]>> {
  const response = await client.get("/api/user/passengers");
  return response.data;
}

/**
 * Get a single passenger by ID
 */
export async function getPassenger(id: number): Promise<Result<Passenger>> {
  const response = await client.get(`/api/user/passengers/${id}`);
  return response.data;
}

/**
 * Create a new passenger
 */
export async function createPassenger(data: CreatePassengerRequest): Promise<Result<Passenger>> {
  const response = await client.post("/api/user/passengers", data);
  return response.data;
}

/**
 * Update an existing passenger
 */
export async function updatePassenger(id: number, data: UpdatePassengerRequest): Promise<Result<Passenger>> {
  const response = await client.put(`/api/user/passengers/${id}`, data);
  return response.data;
}

/**
 * Delete a passenger
 */
export async function deletePassenger(id: number): Promise<Result<void>> {
  const response = await client.delete(`/api/user/passengers/${id}`);
  return response.data;
}

/**
 * Set a passenger as default for booking
 */
export async function setDefaultPassenger(id: number): Promise<Result<Passenger>> {
  const response = await client.put(`/api/user/passengers/${id}/default`);
  return response.data;
}

/**
 * Batch get passengers (for quick selection)
 */
export async function batchGetPassengers(ids: number[]): Promise<Result<Passenger[]>> {
  const response = await client.post("/api/user/passengers/batch", { ids });
  return response.data;
}

/**
 * Validate passenger information
 */
export async function validatePassenger(data: CreatePassengerRequest): Promise<Result<{ valid: boolean; errors?: string[] }>> {
  const response = await client.post("/api/user/passengers/validate", data);
  return response.data;
}

/**
 * Get frequent passengers (most used)
 */
export async function getFrequentPassengers(limit: number = 5): Promise<Result<Passenger[]>> {
  const response = await client.get("/api/user/passengers/frequent", { params: { limit } });
  return response.data;
}

/** Result of ID card validation. `errorKey` is an i18n key; `error` is a zh fallback. */
export interface IdCardValidationResult {
  valid: boolean;
  error?: string;
  errorKey?: string;
}

/**
 * Check that year-month-day is a real calendar date.
 *
 * The ID card regex only limits the day to 01-31, so dates such as 02-30 or
 * 04-31 pass the regex even though they never existed. Anyone born on such a
 * date cannot exist either, so the number is a typo.
 */
function isRealCalendarDate(year: number, month: number, day: number): boolean {
  if (month < 1 || month > 12 || day < 1) return false;
  const daysInMonth = [31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31][month - 1];
  const isLeapYear = (year % 4 === 0 && year % 100 !== 0) || year % 400 === 0;
  const maxDay = month === 2 && isLeapYear ? 29 : daysInMonth;
  return day <= maxDay;
}

/**
 * Validate ID card / certificate number based on ticketType.
 * - ADULT: 15-digit or 18-digit Chinese ID card
 * - CHILD/INFANT: 6-20 alphanumeric chars (birth cert, household register, etc.)
 *
 * Returns an i18n `errorKey` (plus a zh `error` fallback) so callers can render
 * localized messages via `t(errorKey, { defaultValue: error })`.
 */
export function validateIdCard(idCard: string, ticketType: string = 'ADULT'): IdCardValidationResult {
  if (!idCard) {
    return { valid: false, errorKey: "passenger.idCardErrEmpty", error: "身份证号不能为空" };
  }

  const type = (ticketType || 'ADULT').toUpperCase();

  // CHILD/INFANT: accept generic certificate numbers (birth cert, household register, etc.)
  if (type === 'CHILD' || type === 'INFANT') {
    if (!/^[A-Za-z0-9]{6,20}$/.test(idCard)) {
      return { valid: false, errorKey: "passenger.idCardErrChildFormat", error: "证件号应为6-20位字母或数字" };
    }
    return { valid: true };
  }

  // ADULT: accept 15-digit or 18-digit Chinese ID card
  const length = idCard.length;
  if (length !== 15 && length !== 18) {
    return { valid: false, errorKey: "passenger.idCardErrLength", error: "身份证号长度应为15位或18位" };
  }

  // Regex validation aligned with backend IdCardValidator (date segment legality)
  const ADULT_18_REGEX = /^[1-9]\d{5}(19|20)\d{2}(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])\d{3}[\dXx]$/;
  const ADULT_15_REGEX = /^[1-9]\d{7}(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])\d{3}$/;

  if (length === 18 && !ADULT_18_REGEX.test(idCard)) {
    return { valid: false, errorKey: "passenger.idCardErrFormat", error: "身份证号格式不正确" };
  }
  if (length === 15 && !ADULT_15_REGEX.test(idCard)) {
    return { valid: false, errorKey: "passenger.idCardErrFormat", error: "身份证号格式不正确" };
  }

  // The regex above only bounds the day to 01-31; it still accepts impossible
  // dates such as 0230 (Feb 30) or 0431 (Apr 31). Validate the real calendar.
  const year = length === 18 ? Number(idCard.substring(6, 10)) : 1900 + Number(idCard.substring(6, 8));
  const month = Number(idCard.substring(length === 18 ? 10 : 8, length === 18 ? 12 : 10));
  const day = Number(idCard.substring(length === 18 ? 12 : 10, length === 18 ? 14 : 12));
  if (!isRealCalendarDate(year, month, day)) {
    return { valid: false, errorKey: "passenger.idCardErrFormat", error: "身份证号格式不正确" };
  }

  // 18-digit ID card checksum validation
  if (length === 18) {
    const factors = [7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2];
    const checkCodes = ['1', '0', 'X', '9', '8', '7', '6', '5', '4', '3', '2'];

    let sum = 0;
    for (let i = 0; i < 17; i++) {
      if (!/\d/.test(idCard[i])) {
        return { valid: false, errorKey: "passenger.idCardErrDigit", error: "身份证号前17位应为数字" };
      }
      sum += parseInt(idCard[i]) * factors[i];
    }

    const checkCode = checkCodes[sum % 11];
    if (idCard[17].toUpperCase() !== checkCode) {
      return { valid: false, errorKey: "passenger.idCardErrChecksum", error: "身份证号校验码不正确" };
    }
  }

  // 15-digit: regex already validated, no checksum needed
  return { valid: true };
}

// Phone validation helper
export function validatePhone(phone: string): { valid: boolean; errorKey?: string; error?: string } {
  if (!phone) {
    return { valid: false, errorKey: "passenger.phoneErrEmpty", error: "手机号不能为空" };
  }

  const phoneRegex = /^1[3-9]\d{9}$/;
  if (!phoneRegex.test(phone)) {
    return { valid: false, errorKey: "passenger.phoneErrFormat", error: "请输入正确的11位手机号" };
  }

  return { valid: true };
}

// Extract birth date from ID card
export function extractBirthDateFromIdCard(idCard: string): string | null {
  if (!idCard) return null;

  let birthDate: string;
  if (idCard.length === 18) {
    birthDate = idCard.substring(6, 14);
  } else if (idCard.length === 15) {
    const year = "19" + idCard.substring(6, 8);
    const month = idCard.substring(8, 10);
    const day = idCard.substring(10, 12);
    birthDate = year + month + day;
  } else {
    return null;
  }

  // Format: YYYY-MM-DD
  return `${birthDate.substring(0, 4)}-${birthDate.substring(4, 6)}-${birthDate.substring(6, 8)}`;
}

// Extract gender from ID card
export function extractGenderFromIdCard(idCard: string): 'MALE' | 'FEMALE' | 'OTHER' {
  // 15-digit legacy cards carry the sequence at offset 12 (digit 15),
  // 18-digit cards at offset 14 (digit 17). Both are valid ID cards, so the
  // length guard must accept both — a `< 16` check silently dropped 15-digit
  // cards, which the backend IdCardValidator does accept.
  if (!idCard || (idCard.length !== 15 && idCard.length !== 18)) return 'OTHER';

  const genderDigit = idCard.length === 18 ? idCard.charAt(16) : idCard.charAt(14);
  if (!/\d/.test(genderDigit)) return 'OTHER';
  return parseInt(genderDigit, 10) % 2 === 0 ? 'FEMALE' : 'MALE';
}

// Mask ID card for display
export function maskIdCard(idCard: string): string {
  if (!idCard || idCard.length < 8) return "****";
  return idCard.substring(0, 4) + "****" + idCard.substring(idCard.length - 4);
}

// Mask phone for display
export function maskPhone(phone: string): string {
  if (!phone || phone.length < 7) return "****";
  return phone.substring(0, 3) + "****" + phone.substring(phone.length - 4);
}

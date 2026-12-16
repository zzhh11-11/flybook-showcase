import axios from 'axios';
import { refreshToken as apiRefreshToken } from './auth';
import { STORAGE_KEYS } from '../constants/storage';
import { safeStorage } from '../utils/safeStorage';
import { localizePayload } from '../utils/apiMessage';

const RETRY_MAX = 1;
const RETRY_DELAY_MS = [1500];

const client = axios.create({
  baseURL: import.meta.env.VITE_API_BASE || '',
  timeout: 8000,
  withCredentials: true,
  headers: { 'Content-Type': 'application/json' },
});

let isRefreshing = false;
interface RefreshSubscriber {
  onSuccess: () => void;
  onError: (error: unknown) => void;
}
let refreshSubscribers: RefreshSubscriber[] = [];
function onRefreshed() { refreshSubscribers.forEach(s => s.onSuccess()); refreshSubscribers = []; }
function onRefreshFailed(error: unknown) { refreshSubscribers.forEach(s => s.onError(error)); refreshSubscribers = []; }

function getCsrfToken(): string | null {
  if (typeof document === 'undefined') return null;
  const match = document.cookie.match(/XSRF-TOKEN=([^;]+)/);
  return match ? decodeURIComponent(match[1]) : null;
}

function shouldSendCsrfToken(method: string | undefined): boolean {
  if (!method) return false;
  const m = method.toUpperCase();
  return m !== 'GET' && m !== 'HEAD' && m !== 'OPTIONS';
}

client.interceptors.request.use((config) => {
  const deviceId = safeStorage.get(STORAGE_KEYS.DEVICE_ID);
  if (deviceId) config.headers['X-Device-Id'] = deviceId;

  if (shouldSendCsrfToken(config.method)) {
    const csrfToken = getCsrfToken();
    if (csrfToken) {
      config.headers['X-XSRF-TOKEN'] = csrfToken;
    }
  }
  return config;
}, (error) => Promise.reject(error));

function clearAuthAndNotify() {
  if (typeof window !== 'undefined') {
    window.dispatchEvent(new CustomEvent('fb:auth:expired', { detail: { reason: 'unauthorized' } }));
  }
}

client.interceptors.response.use((response) => {
  // Localize the business message for display while preserving the raw value
  // (rawMessage) for callers that branch on the message text.
  localizePayload(response.data);
  return response;
}, async (error) => {
  if (error?.response?.data) localizePayload(error.response.data);
  const originalRequest = error.config;
  if (error.response?.status === 401 && !originalRequest._retry) {
    // Defense in depth: if there's no stored user ID, the user was never
    // logged in, so there's no refresh token to use and no session to
    // expire. Skip the refresh attempt and the fb:auth:expired event to
    // avoid redirecting public-page visitors to /login.
    const hasStoredSession = safeStorage.get(STORAGE_KEYS.USER_ID);
    if (!hasStoredSession) {
      return Promise.reject(error);
    }
    if (isRefreshing) {
      return new Promise((resolve, reject) => {
        refreshSubscribers.push({
          onSuccess: () => { resolve(client(originalRequest)); },
          onError: (err: unknown) => { reject(err); },
        });
      });
    }
    originalRequest._retry = true;
    isRefreshing = true;
    try {
      const res = await apiRefreshToken();
      if (res.code !== 200 || !res.data) {
        clearAuthAndNotify();
        onRefreshFailed(error);
        return Promise.reject(error);
      }
      onRefreshed();
      return client(originalRequest);
    } catch (refreshError) {
      clearAuthAndNotify();
      onRefreshFailed(refreshError);
      return Promise.reject(refreshError);
    } finally {
      isRefreshing = false;
    }
  }

  // For non-401 4xx responses, reject so callers' .catch handlers run and
  // business code can be checked in the rejection handler. 401 is excluded to
  // preserve the token-refresh flow above; 5xx still falls through to the
  // retry logic below.
  if (
    error.response &&
    error.response.status !== 401 &&
    error.response.status >= 400 &&
    error.response.status < 500
  ) {
    return Promise.reject(error);
  }

  // Retry logic: 5xx, timeout (ECONNABORTED), or network error (no response).
  //
  // SECURITY/CORRECTNESS: only idempotent methods may be retried. Replaying a POST after
  // a timeout can execute the same intent twice -- POST /api/pay/{orderId} would start a
  // second gateway payment, POST /api/orders would place a second order, and the refund /
  // change endpoints would each run again. The backend's "check then insert" idempotency
  // has a window that a replay fits inside, and the second write collides with
  // uk_payment_out_trade_no, surfacing to the user as a bogus failure for a payment that
  // may actually be in flight.
  const method = (originalRequest?.method || 'get').toLowerCase();
  const isIdempotent = ['get', 'head', 'options', 'put', 'delete'].includes(method);

  const isRetryable =
    isIdempotent &&
    ((error.response && error.response.status >= 500 && error.response.status < 600) ||
      error.code === 'ECONNABORTED' ||
      !error.response);

  if (isRetryable) {
    const retryCount = (originalRequest._retryCount as number) || 0;
    if (retryCount < RETRY_MAX) {
      originalRequest._retryCount = retryCount + 1;
      await new Promise((resolve) => setTimeout(resolve, RETRY_DELAY_MS[retryCount]));
      return client(originalRequest);
    }
  }

  return Promise.reject(error);
});

export default client;

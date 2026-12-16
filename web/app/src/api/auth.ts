import client from './client';
import type { Result, AuthSuccessResponse } from '../types';

export type SmsScene = 'LOGIN' | 'REGISTER' | 'RESET';

export interface RegisterData { username: string; password: string; email?: string; verifyCode?: string; realName?: string; phone?: string; phoneVerifyCode?: string; idCard?: string; }
export interface LoginData { email: string; password: string; }

export async function register(data: RegisterData): Promise<Result<AuthSuccessResponse>> {
  const cleaned: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(data)) {
    if (v === '' && (k === 'realName' || k === 'phone' || k === 'idCard')) continue;
    cleaned[k] = v;
  }
  const res = await client.post<Result<AuthSuccessResponse>>('/api/auth/register', cleaned);
  return res.data;
}

export async function login(data: LoginData): Promise<Result<AuthSuccessResponse>> {
  const res = await client.post<Result<AuthSuccessResponse>>('/api/auth/login', data);
  return res.data;
}

export async function loginByPhone(phone: string, code: string): Promise<Result<AuthSuccessResponse>> {
  const res = await client.post<Result<AuthSuccessResponse>>('/api/auth/login-by-phone', { phone, code });
  return res.data;
}

export async function sendSmsCode(phone: string, scene: SmsScene): Promise<Result<unknown>> {
  const res = await client.post<Result<unknown>>('/api/auth/send-sms-code', { phone, scene });
  return res.data;
}

export async function sendVerifyCode(email: string): Promise<Result<unknown>> {
  const res = await client.post<Result<unknown>>('/api/auth/send-code', { email });
  return res.data;
}

/**
 * Refresh the access token.
 *
 * The refresh token is stored in an HttpOnly cookie and is sent automatically
 * by the browser; the frontend does not need to provide it.
 */
export async function refreshToken(): Promise<Result<AuthSuccessResponse>> {
  const res = await client.post('/api/auth/refresh');
  return res.data;
}

export async function logout(): Promise<Result<unknown>> {
  const res = await client.post('/api/auth/logout');
  return res.data;
}

export async function getCurrentUser(): Promise<Result<AuthSuccessResponse>> {
  const res = await client.get<Result<AuthSuccessResponse>>('/api/auth/me');
  return res.data;
}

export async function getWechatOAuthUrl(): Promise<Result<{ authUrl: string }>> {
  const res = await fetch('/api/auth/oauth/wechat/url');
  return res.json();
}

export async function oauthSuccess(token: string): Promise<Result<AuthSuccessResponse>> {
  const res = await client.get<Result<AuthSuccessResponse>>('/api/auth/oauth/success', { params: { token } });
  return res.data;
}

export async function forgotPassword(data: { email?: string; phone?: string }): Promise<Result<string>> {
  const res = await client.post<Result<string>>('/api/auth/forgot-password', data);
  return res.data;
}

export async function resetPassword(data: { email?: string; phone?: string; code: string; newPassword: string }): Promise<Result<string>> {
  const res = await client.post<Result<string>>('/api/auth/reset-password', data);
  return res.data;
}

// ── Bind / unbind email & phone via /api/user/* ──

export async function sendBindCode(data: { email?: string; phone?: string }): Promise<Result<string>> {
  const res = await client.post<Result<string>>('/api/user/send-bind-code', data);
  return res.data;
}

export async function bindEmail(email: string, code: string): Promise<Result<string>> {
  const res = await client.put<Result<string>>('/api/user/bind-email', { email, code });
  return res.data;
}

export async function bindPhone(phone: string, code: string): Promise<Result<string>> {
  const res = await client.put<Result<string>>('/api/user/bind-phone', { phone, code });
  return res.data;
}

export async function unbindEmail(): Promise<Result<string>> {
  const res = await client.delete<Result<string>>('/api/user/unbind-email');
  return res.data;
}

export async function unbindPhone(): Promise<Result<string>> {
  const res = await client.delete<Result<string>>('/api/user/unbind-phone');
  return res.data;
}

export async function wechatCallback(code: string): Promise<Result<AuthSuccessResponse>> {
  const res = await client.get<Result<AuthSuccessResponse>>('/api/auth/oauth/wechat/callback', { params: { code } });
  return res.data;
}

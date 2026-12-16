import React, { createContext, useContext, useState, useEffect, useCallback } from 'react';
import { useNavigate } from 'react-router-dom';
import client from '../api/client';
import { logout as apiLogout, getCurrentUser } from '../api/auth';
import type { Result, User, AuthSuccessResponse } from '../types';
import { STORAGE_KEYS } from '../constants/storage';
import { safeStorage } from '../utils/safeStorage';
import { clearAllSessions } from '../utils/chatSessionStorage';

interface AuthState { publicId: string | null; role: string | null; username: string | null; user: User | null; isLoggedIn: boolean; loading: boolean; }
interface AuthContextType extends AuthState { login: (data: AuthSuccessResponse) => void; logout: () => void; refreshUser: () => Promise<void>; }

const AuthContext = createContext<AuthContextType | null>(null);

function readAuthFromStorage() {
  return {
    publicId: safeStorage.get(STORAGE_KEYS.USER_ID),
    role: safeStorage.get(STORAGE_KEYS.ROLE),
    username: safeStorage.get(STORAGE_KEYS.USERNAME),
    memberLevel: safeStorage.get(STORAGE_KEYS.MEMBER_LEVEL),
    miles: safeStorage.get(STORAGE_KEYS.MILES),
    avatarUrl: safeStorage.get(STORAGE_KEYS.AVATAR_URL),
  };
}

function clearAuthFromStorage() {
  safeStorage.remove(STORAGE_KEYS.USER_ID);
  safeStorage.remove(STORAGE_KEYS.ROLE);
  safeStorage.remove(STORAGE_KEYS.USERNAME);
  safeStorage.remove(STORAGE_KEYS.MEMBER_LEVEL);
  safeStorage.remove(STORAGE_KEYS.MILES);
  safeStorage.remove(STORAGE_KEYS.AVATAR_URL);
}

function writeAuthToStorage(data: AuthSuccessResponse) {
  safeStorage.set(STORAGE_KEYS.USER_ID, data.publicId);
  safeStorage.set(STORAGE_KEYS.ROLE, data.role);
  safeStorage.set(STORAGE_KEYS.USERNAME, data.username || '');
  if (data.memberLevel) safeStorage.set(STORAGE_KEYS.MEMBER_LEVEL, data.memberLevel);
  if (data.miles != null) safeStorage.set(STORAGE_KEYS.MILES, String(data.miles));
  if (data.avatarUrl) safeStorage.set(STORAGE_KEYS.AVATAR_URL, data.avatarUrl);
}

function toUser(data: AuthSuccessResponse): User {
  return {
    publicId: data.publicId,
    username: data.username,
    role: data.role,
    memberLevel: data.memberLevel,
    miles: data.miles,
    avatarUrl: data.avatarUrl,
  };
}

export const AuthProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const navigate = useNavigate();
  const storage = readAuthFromStorage();
  const [publicId, setPublicId] = useState<string | null>(storage.publicId);
  const [role, setRole] = useState<string | null>(storage.role);
  const [username, setUsername] = useState<string | null>(storage.username);
  const [user, setUser] = useState<User | null>(storage.publicId ? toUser({ publicId: storage.publicId, username: storage.username || '', role: storage.role || 'USER', memberLevel: storage.memberLevel || undefined, miles: storage.miles ? Number(storage.miles) : undefined, avatarUrl: storage.avatarUrl || undefined }) : null);
  const [loading, setLoading] = useState(true);
  const isLoggedIn = !!user;

  const refreshUser = useCallback(async () => {
    try {
      const res = await client.get<Result<User>>('/api/user/profile');
      if (res.data.code === 200) {
        const profile = res.data.data;
        setUser(profile);
      }
    } catch (err) {
      // eslint-disable-next-line no-console
      console.warn('Failed to refresh user info:', err);
    }
  }, []);

  const restoreSession = useCallback(async () => {
    // Skip session restore entirely when there's no stored user ID — the user
    // was never logged in, so calling GET /api/auth/me would return 401 and
    // trigger the axios interceptor's refresh flow, which in turn dispatches
    // fb:auth:expired and redirects public-page visitors to /login.
    const storedUserId = safeStorage.get(STORAGE_KEYS.USER_ID);
    if (!storedUserId) {
      setLoading(false);
      return;
    }
    try {
      const res = await getCurrentUser();
      if (res.code === 200 && res.data) {
        writeAuthToStorage(res.data);
        setPublicId(res.data.publicId);
        setRole(res.data.role);
        setUsername(res.data.username);
        setUser(toUser(res.data));
      }
    } catch (err) {
      // eslint-disable-next-line no-console
      console.warn('Failed to restore session:', err);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => { restoreSession(); }, [restoreSession]);

  const login = useCallback((data: AuthSuccessResponse) => {
    const previousPublicId = safeStorage.get(STORAGE_KEYS.USER_ID);
    if (previousPublicId && previousPublicId !== data.publicId) {
      // A different account is signing in on this browser: drop the previous
      // account's chat references so its conversations are not reopened.
      clearAllSessions();
    }
    writeAuthToStorage(data);
    setPublicId(data.publicId);
    setRole(data.role);
    setUsername(data.username || null);
    setUser(toUser(data));
  }, []);

  const logout = useCallback(async () => {
    try {
      await apiLogout();
    } catch (err) {
      // eslint-disable-next-line no-console
      console.warn('Logout request failed:', err);
    }
    clearAuthFromStorage();
    // Conversation ids live in plain localStorage and are not scoped to an
    // account; leaving them behind means the next user of this browser reopens
    // the previous user's chat (order numbers, member tier, mileage).
    clearAllSessions();
    setPublicId(null);
    setRole(null);
    setUsername(null);
    setUser(null);
  }, []);

  // Listen for global auth expiration events from axios interceptor
  useEffect(() => {
    const handleExpired = () => { logout().then(() => navigate('/login', { replace: true })); };
    window.addEventListener('fb:auth:expired', handleExpired);
    return () => window.removeEventListener('fb:auth:expired', handleExpired);
  }, [logout, navigate]);

  return <AuthContext.Provider value={{ publicId, role, username, user, isLoggedIn, loading, login, logout, refreshUser }}>{children}</AuthContext.Provider>;
};

export function useAuth(): AuthContextType { const ctx = useContext(AuthContext); if (!ctx) throw new Error('useAuth must be used within AuthProvider'); return ctx; }
export default AuthContext;

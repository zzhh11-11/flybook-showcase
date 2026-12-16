import './i18n';
import ReactDOM from 'react-dom/client';
import App from './App';
import './global.css';
import './mobile.css';
import { STORAGE_KEYS } from './constants/storage';

// Generate/get device fingerprint
function getDeviceId(): string {
  let deviceId = localStorage.getItem(STORAGE_KEYS.DEVICE_ID);
  if (!deviceId) {
    deviceId = 'dev_' + Date.now().toString(36) + '_' + Math.random().toString(36).substring(2, 10);
    localStorage.setItem(STORAGE_KEYS.DEVICE_ID, deviceId);
  }
  return deviceId;
}

getDeviceId();

const root = ReactDOM.createRoot(document.getElementById('root')!);
root.render(<App />);

// Lazy-load OpenTelemetry AFTER first paint so it never blocks the
// critical rendering path.  The tracing instrumentation (fetch/XHR
// wrappers) is non-essential for initial render and can be safely
// deferred until the browser is idle.
if (typeof window !== 'undefined') {
  const loadOtel = () => {
    import('./otel').catch((err) => {
      // eslint-disable-next-line no-console
      console.warn('[otel] Failed to load OpenTelemetry:', err);
    });
  };
  // Prefer requestIdleCallback when available; fall back to setTimeout.
  if ('requestIdleCallback' in window) {
    (window as Window).requestIdleCallback(loadOtel, { timeout: 3000 });
  } else {
    setTimeout(loadOtel, 1500);
  }
}

// Register service worker for PWA (only in production build; dev mode
// doesn't serve /sw.js and the 404 fallback triggers a MIME type error)
if ('serviceWorker' in navigator && !import.meta.env.DEV) {
  window.addEventListener('load', () => {
    // 记录注册瞬间是否「已经」有 SW 在控制本页。
    //
    // 这一步决定 controllerchange 是否应当触发刷新：
    //   · 首次访问 —— 还没有 controller。新 SW 安装后因 skipWaiting + clientsClaim
    //     立刻接管本页，于是 controllerchange 也会触发。此时刷新纯属多余，而且
    //     是有害的：它会在用户刚落地首页、可能已经开始输入城市/日期时把整页
    //     重新加载，清空所有表单状态（实测首次访问约 3-5s 时发生一次 NAV）。
    //   · 后续访问 —— 已有旧 SW 在控制，新版本接管才需要刷新以换掉旧 chunk。
    const hadController = !!navigator.serviceWorker.controller;

    navigator.serviceWorker.register('/sw.js').then((registration) => {
      // If a new SW is already waiting (e.g. user returned to the tab),
      // tell it to skip waiting and activate immediately.
      if (registration.waiting) {
        registration.waiting.postMessage({ type: 'SKIP_WAITING' });
      }
      // When a new SW finishes installing, prompt it to skip waiting.
      registration.addEventListener('updatefound', () => {
        const newWorker = registration.installing;
        if (newWorker) {
          newWorker.addEventListener('statechange', () => {
            // 只在「旧 SW 已在控制本页」时才刷新：首次安装没有旧内容可换，
            // 刷新只会打断用户正在进行的操作。
            if (newWorker.state === 'installed' && navigator.serviceWorker.controller) {
              // New content available — reload to load fresh JS chunks.
              window.location.reload();
            }
          });
        }
      });
      // Attempt push subscription after service worker is ready
      subscribePush();
    }).catch((err) => {
      // eslint-disable-next-line no-console
      console.warn('Service worker registration failed:', err);
    });

    // When the new SW takes control (after skipWaiting), reload once so the
    // page picks up the new precached assets instead of stale chunks.
    // 首次访问时 controller 本来就是空的：新 SW 接管是预期结果，不是「有更新」，
    // 因此不刷新（否则会在首页加载后 3-5 秒把表单状态清空）。
    let refreshing = false;
    navigator.serviceWorker.addEventListener('controllerchange', () => {
      if (!hadController || refreshing) return;
      refreshing = true;
      window.location.reload();
    });
  });
}

/**
 * Convert a URL-safe base64 string to a Uint8Array for use as
 * an applicationServerKey in pushManager.subscribe().
 */
function urlB64ToUint8Array(base64String: string): Uint8Array {
  const padding = '='.repeat((4 - (base64String.length % 4)) % 4);
  const base64 = (base64String + padding).replace(/-/g, '+').replace(/_/g, '/');
  const rawData = atob(base64);
  const outputArray = new Uint8Array(rawData.length);
  for (let i = 0; i < rawData.length; i++) {
    outputArray[i] = rawData.charCodeAt(i);
  }
  return outputArray;
}

/**
 * Request notification permission and subscribe to push notifications.
 * Called after the service worker is registered.
 */
async function subscribePush() {
  /* eslint-disable no-console */
  if (!('PushManager' in window)) {
    console.debug('PushManager not supported by this browser');
    return;
  }

  try {
    const permission = await Notification.requestPermission();
    if (permission !== 'granted') {
      console.debug('Notification permission denied');
      return;
    }

    const registration = await navigator.serviceWorker.ready;

    // Fetch the server's VAPID public key. Authentication is handled
    // automatically by the browser via HttpOnly cookies.
    const vapidResp = await fetch('/api/push/vapid-public-key', {
      credentials: 'same-origin',
    });
    if (!vapidResp.ok) {
      console.warn('Failed to fetch VAPID public key');
      return;
    }
    const vapidData = await vapidResp.json();
    const vapidPublicKey = vapidData.data;

    // Subscribe with the browser's push manager
    const subscription = await registration.pushManager.subscribe({
      userVisibleOnly: true,
      applicationServerKey: urlB64ToUint8Array(vapidPublicKey) as unknown as ArrayBuffer,
    });

    // Send the subscription object to the backend. Cookies provide auth.
    await fetch('/api/push/subscribe', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      credentials: 'same-origin',
      body: JSON.stringify(subscription.toJSON()),
    });

    console.debug('Push subscription successful');
  } catch (err) {
    console.warn('Push subscription failed:', err);
  }
  /* eslint-enable no-console */
}

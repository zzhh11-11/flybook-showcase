/// <reference types="vitest" />
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import { visualizer } from 'rollup-plugin-visualizer';
import { VitePWA } from 'vite-plugin-pwa';

/**
 * Proxy rules used by both the Vite dev server and `vite preview`.
 * This lets staging E2E run against the production build while still
 * forwarding /api and /oauth2 to the real Java backend.
 */

/**
 * Java 后端地址。
 *
 * 原来写死 `http://localhost:8082`（后端直连端口）。但在容器化部署里，
 * compose **没有**把 backend 的 8082 映射到宿主机，只有 nginx 的 /api 反代
 * 可达（宿主 80 端口）。于是 `vite preview` 把 /api 代理到 8082 时直接
 * 连接被拒，前端收到 500 —— 实测 staging E2E 的 UI 登录就是这样失败的
 * （POST /api/auth/login → 500）。
 *
 * 改为可配置：默认走 nginx（http://127.0.0.1），需要直连后端时设置
 * VITE_BACKEND_TARGET=http://localhost:8082。
 */
const BACKEND_TARGET = process.env.VITE_BACKEND_TARGET || 'http://127.0.0.1';

/**
 * Python AI service address (port 8000).
 *
 * Uses 127.0.0.1 rather than `localhost`: on Windows `localhost` resolves to
 * `::1` first, while the AI container only publishes on IPv4 — every fresh
 * connection then waits ~21s for the IPv6 attempt to fail before falling back.
 */
const AI_TARGET = process.env.VITE_AI_TARGET || 'http://127.0.0.1:8000';

const apiProxy = {
  // ── Routes that the production gateway also sends to the AI service ────
  //
  // The dev server must mirror `services/api-gateway/.../application.yml`
  // exactly, otherwise local development exercises a different topology than
  // production and defects that only exist in one of them stay invisible.
  // The gateway forwards to the AI service only these prefixes:
  //   /api/search/natural-language, /api/search/parse,
  //   /api/rag/langgraph/stream, /api/chat/stream
  // Everything else under /api falls through to the Java backend.
  //
  // Removed rules (they used to point at the AI service and were wrong):
  //   /api/ml        — the backend has no such mapping; the real admin
  //                    endpoints are /api/admin/ml/* and live on Java.
  //   /api/optimize  — the Java DemandForecastController owns
  //                    /api/optimize/{routes,demand} and translates
  //                    start_date/end_date → start/end.  Pointing the proxy
  //                    straight at the AI service instead sent the frontend's
  //                    start_date/end_date to FastAPI, which returned 422.
  //   /api/recommend — the Java ChatController proxies these with the caller's
  //                    JWT; bypassing it dropped the identity.
  //   /api/chat      — Java ChatController owns it (CSRF-protected).
  //
  // These must come BEFORE the catch-all '/api' rule so that
  // Vite's first-match policy routes them to the correct backend.
  '/api/search/natural-language': {
    target: AI_TARGET,
    changeOrigin: true,
  },
  '/api/search/parse': {
    target: AI_TARGET,
    changeOrigin: true,
  },
  // AI server RAG-LangGraph chat + streaming endpoints
  '/api/rag/langgraph': {
    target: AI_TARGET,
    changeOrigin: true,
  },
  // Legacy SSE path retained for parity with the gateway route table.
  // The AI service no longer serves it (removed with the orchestrator chain),
  // so it now returns 404 — same as production.
  '/api/chat/stream': {
    target: AI_TARGET,
    changeOrigin: true,
  },
  // WebSocket connections (waitlist, flights, payment)
  '/ws': {
    target: AI_TARGET,
    changeOrigin: true,
    ws: true,
  },
  // ── OAuth2 redirect endpoints (Spring Security) ──────────────────────
  '/oauth2': {
    target: BACKEND_TARGET,
    changeOrigin: true,
  },
  // ── Java backend catch-all ────────────────────────────────────────────
  '/api': {
    target: BACKEND_TARGET,
    changeOrigin: true,
    // 让后端把请求视为同源，绕开 CORS。
    //
    // 注意 Origin 的值必须落在后端 flight.cors.allowed-origins 白名单里
    // （当前为 http://localhost,http://localhost:3000）。原先改写成一个固定
    // 的 http://localhost:8082，既不在白名单、又指向未映射端口；改成
    // BACKEND_TARGET 后又变成 http://127.0.0.1 —— 与白名单的 localhost
    // 主机名不同，后端仍判为跨域并返回 403（实测带 Origin 的 POST 全部 403，
    // 不带 Origin 则 200）。
    // 因此这里显式使用白名单里的规范 origin。
    configure: (proxy: any) => {
      proxy.on('proxyReq', (proxyReq: any) => {
        proxyReq.setHeader('origin', 'http://localhost');
      });
    },
  },
};

export default defineConfig({
  plugins: [
    react(),
    visualizer({
      emitFile: true,
      filename: 'stats.html',
      open: false,
      gzipSize: false,
      brotliSize: false,
    }),
    VitePWA({
      // The service worker is registered manually in src/index.tsx,
      // so we disable auto-injection to avoid double registration.
      injectRegister: false,
      registerType: 'autoUpdate',
      strategies: 'generateSW',
      filename: 'sw.js',
      manifest: {
        name: '航班预订系统',
        short_name: '航班预订',
        description: '智能航班搜索与预订平台',
        theme_color: '#1677ff',
        background_color: '#ffffff',
        display: 'standalone',
        start_url: '/',
        icons: [
          { src: '/icon-192.svg', sizes: '192x192', type: 'image/svg+xml', purpose: 'any maskable' },
          { src: '/icon-512.svg', sizes: '512x512', type: 'image/svg+xml', purpose: 'any maskable' },
        ],
      },
      workbox: {
        // New service worker activates immediately, evicting stale precache
        // entries that referenced old chunk filenames. Without this, the old
        // SW keeps serving stale JS chunks (containing fixed bugs) and the
        // lazy-loaded MemberCenterPage chunk fails with "Loading chunk X failed".
        skipWaiting: true,
        clientsClaim: true,
        // Precache app shell and static assets
        globPatterns: ['**/*.{js,css,html,svg,png,ico,woff2}'],
        // Exclude large non-runtime assets from the service worker precache.
        // Screenshots are marketing assets (each ~0.5-1.4 MB) and stats.html is
        // the bundle analyzer report (2.4 MB); including them bloats the SW
        // manifest and can cause workbox-build to OOM/timeout in constrained
        // environments, which makes `npm run build` exit with code 1.
        globIgnores: ['**/screenshots/**', '**/stats.html'],
        // Skip large files to avoid storage quota issues
        maximumFileSizeToCacheInBytes: 3 * 1024 * 1024,
        // Exclude OAuth2 paths from SPA fallback — these must reach the backend
        // for the GitHub/WeChat login redirect flow to work.
        navigateFallbackDenylist: [/^\/oauth2\//, /^\/login\/oauth2\//],
        // Runtime caching for API requests (network-first for freshness)
        runtimeCaching: [
          {
            urlPattern: /^https?:\/\/[^/]+\/api\/(airports|airlines|flights\/search)/,
            handler: 'NetworkFirst',
            options: {
              cacheName: 'api-cache',
              expiration: { maxEntries: 50, maxAgeSeconds: 300 },
              networkTimeoutSeconds: 3,
            },
          },
          {
            urlPattern: /^https?:\/\/[^/]+\/api\//,
            handler: 'NetworkFirst',
            options: {
              cacheName: 'api-data',
              expiration: { maxEntries: 100, maxAgeSeconds: 60 },
              networkTimeoutSeconds: 5,
            },
          },
        ],
      },
    }),
  ],
  server: {
    port: 3000,
    headers: {
      // Security Headers
      // Content Security Policy - restrict resource loading
      'Content-Security-Policy': [
        "default-src 'self'",
        // Allow inline scripts for React hydration only from same origin
        "script-src 'self' 'unsafe-inline' 'unsafe-eval'", // Required for React in development
        // Restrict style sources
        "style-src 'self' 'unsafe-inline' https://fonts.googleapis.com",
        // Restrict font sources
        "font-src 'self' https://fonts.gstatic.com data:",
        // Restrict image sources
        "img-src 'self' data: blob: https:",
        // Restrict connect sources (API calls)
        "connect-src 'self' http://localhost:* http://127.0.0.1:* ws://localhost:* wss://localhost:*",
        // Frame options
        "frame-ancestors 'none'",
        // Base URI restrictions
        "base-uri 'self'",
        // Form action restrictions
        "form-action 'self'",
      ].join('; '),
      // X-Content-Type-Options - prevent MIME type sniffing
      'X-Content-Type-Options': 'nosniff',
      // X-Frame-Options - prevent clickjacking
      'X-Frame-Options': 'DENY',
      // X-XSS-Protection - legacy XSS filter (modern browsers use CSP)
      'X-XSS-Protection': '1; mode=block',
      // Referrer Policy - control information in Referer header
      'Referrer-Policy': 'strict-origin-when-cross-origin',
      // Permissions Policy - disable unnecessary browser features
      'Permissions-Policy': 'camera=(), microphone=(), geolocation=()',
      // Strict-Transport-Security - force HTTPS
      'Strict-Transport-Security': 'max-age=31536000; includeSubDomains',
    },
    proxy: apiProxy,
  },
  preview: {
    port: 4173,
    proxy: apiProxy,
  },
  esbuild: {
    // Strip console.* statements in production to avoid leaking
    // debug data, internal state, or PII via browser devtools.
    drop: ['console', 'debugger'],
  },
  build: {
    outDir: 'dist',
    emptyOutDir: true,
    target: 'es2020',
    sourcemap: false,
    minify: 'esbuild',
    cssCodeSplit: true,
    // Preload direct imports for the current route.
    // Vite injects <link rel="modulepreload"> for direct imports by default;
    // setting polyfill: true ensures older browsers benefit too.
    modulePreload: { polyfill: true },
    // Inline small assets (< 4KB) as base64 to reduce HTTP requests
    assetsInlineLimit: 4096,
    // Report chunk sizes for visibility
    chunkSizeWarningLimit: 600,
    rollupOptions: {
      output: {
        manualChunks(id) {
          // Node modules splitting — function-based for finer control
          if (id.includes('node_modules')) {
            // React core + React ecosystem (must be in ONE chunk to avoid
            // createContext/Children undefined errors from chunk load-order races).
            // All React-related utilities are grouped here to prevent
            // circular chunk dependencies (vendors <-> react).
            if (id.includes('react-dom') || id.includes('react-router')) {
              return 'react';
            }
            if (id.includes('react/') || id.includes('scheduler/')) {
              return 'react';
            }
            // react-i18next calls React.createContext at module load time,
            // so it MUST live in the same chunk as React to avoid load-order races.
            if (id.includes('react-i18next') || id.includes('i18next')) {
              return 'react';
            }
            // React ecosystem utilities — these depend on React at module load
            // time and MUST be in the same chunk to avoid circular deps.
            if (
              id.includes('react-is') ||
              id.includes('prop-types') ||
              id.includes('object-assign') ||
              id.includes('hoist-non-react-statics') ||
              id.includes('react-transition-group') ||
              id.includes('@babel/runtime')
            ) {
              return 'react';
            }
            // Let Rollup keep feature-specific controls with the routes that need
            // them. Forcing all Ant Design and rc-* modules into one shared file
            // made visitors download the admin and reporting controls on the home page.
            // Charts — lazy loaded but pre-split for better caching
            if (id.includes('recharts') || id.includes('d3-') || id.includes('victory-')) {
              return 'charts';
            }
            // Framer Motion
            if (id.includes('framer-motion')) {
              return 'framer';
            }
            // Utility libs
            if (id.includes('dayjs')) {
              return 'date';
            }
            if (id.includes('axios')) {
              return 'vendors';
            }
            // OpenTelemetry — separate so it doesn't bloat the main chunk
            if (id.includes('@opentelemetry')) {
              return 'otel-vendor';
            }
            // NOTE: No catch-all 'vendors' return. Returning undefined lets
            // Rollup bundle remaining node_modules into the importing chunk,
            // which eliminates circular chunk dependencies (vendors <-> react).
          }
        },
      },
    },
  },
  test: {
    globals: true,
    environment: 'jsdom',
    setupFiles: './src/setupTests.ts',
    include: ['src/**/*.test.{ts,tsx}'],
    exclude: ['node_modules/**', 'qa-demo/**'],
    coverage: {
      provider: 'v8',
      // The gate covers the layer that unit tests actually own: pure logic
      // (utils, hooks, contexts, constants). Pages and components are covered
      // by the Playwright suites instead — counting 39 page modules and 52
      // components here would only measure "does a .test.tsx exist", and the
      // v8 provider scores every never-imported file as 0%, which is why the
      // whole-repo number sat at 8% while the logic layer was above 65%.
      //
      // Thresholds are a regression floor, not a target: they sit ~4 points
      // under the measured value (66.07 / 82.99 / 84.62) so ordinary churn
      // does not break the build, but deleting tests or dropping a module
      // from the suite does.
      thresholds: {
        lines: 62,
        branches: 78,
        functions: 80,
      },
      include: [
        'src/utils/**/*.{ts,tsx}',
        'src/hooks/**/*.{ts,tsx}',
        'src/contexts/**/*.{ts,tsx}',
        'src/constants/**/*.{ts,tsx}',
      ],
      exclude: ['src/**/*.test.*', 'src/**/__tests__/**', 'src/types/', 'src/vite-env.d.ts', 'src/react-app-env.d.ts'],
    },
  },
});

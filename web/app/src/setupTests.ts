import './i18n';
import '@testing-library/jest-dom';

// ---------------------------------------------------------------------------
// Global jsdom polyfills for Ant Design & framer-motion
// ---------------------------------------------------------------------------

// window.matchMedia (required by antd Row/Col, AutoComplete, DatePicker, etc.)
Object.defineProperty(window, 'matchMedia', {
  writable: true,
  value: (query: string) => ({
    matches: false,
    media: query,
    onchange: null,
    addListener: () => {},
    removeListener: () => {},
    addEventListener: () => {},
    removeEventListener: () => {},
    dispatchEvent: () => false,
  }),
});

// IntersectionObserver (required by framer-motion viewport animations)
if (typeof IntersectionObserver === 'undefined') {
  const globalWithMock = globalThis as unknown as { IntersectionObserver?: unknown };
  globalWithMock.IntersectionObserver = class MockIntersectionObserver {
    readonly root: Element | null = null;
    readonly rootMargin: string = '';
    readonly thresholds: ReadonlyArray<number> = [];
    // eslint-disable-next-line @typescript-eslint/no-unused-vars
    constructor(callback?: IntersectionObserverCallback, options?: IntersectionObserverInit) {}
    observe() {}
    unobserve() {}
    disconnect() {}
    takeRecords(): unknown[] { return []; }
  };
}

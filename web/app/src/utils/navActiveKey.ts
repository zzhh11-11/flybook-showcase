export type BottomNavKey = 'home' | 'search' | 'orders' | 'favorites' | 'member' | 'profile' | null;

export interface NavActiveKeys {
  topKey: string;       // e.g. '/', '/orders', '/admin'
  bottomKey: BottomNavKey;
}

export function getNavActiveKeys(pathname: string): NavActiveKeys {
  const first = pathname.split('/')[1] || '';
  const map: Record<string, { top: string; bottom: BottomNavKey }> = {
    '': { top: '/', bottom: 'home' },
    search: { top: '/search', bottom: 'search' },
    orders: { top: '/orders', bottom: 'orders' },
    favorites: { top: '/favorites', bottom: 'favorites' },
    member: { top: '/member', bottom: 'member' },
    profile: { top: '/profile', bottom: 'profile' },
    waitlist: { top: '/waitlist', bottom: null },
    'price-alerts': { top: '/price-alerts', bottom: null },
    passengers: { top: '/passengers', bottom: null },
    'flight-tracker': { top: '/flight-tracker', bottom: null },
    'ai-service': { top: '/ai-service', bottom: null },
    admin: { top: '/admin', bottom: null },
  };
  if (pathname === '/login') {
    return { topKey: '', bottomKey: 'profile' };
  }
  const m = map[first];
  return m ? { topKey: m.top, bottomKey: m.bottom } : { topKey: '', bottomKey: null };
}

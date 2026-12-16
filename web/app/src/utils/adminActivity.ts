/**
 * Display-layer localization for the admin "recent activity" live event stream.
 *
 * The backend (`AdminService.getRecentActivity`) returns a cached, language-neutral
 * payload: a stable `code` plus a `params` map, alongside legacy Chinese
 * `title`/`description` strings. The client renders the event in English from the
 * structured fields, falling back to the legacy strings for unknown codes (or when
 * the active language is not English). City values reuse the shared entity
 * dictionary so they stay consistent with the rest of the UI.
 */
import { cityNameEn } from './entityNames';

export interface RawActivityEvent {
  type?: string;
  code?: string;
  params?: Record<string, unknown>;
  title?: string;
  description?: string;
  timestamp?: number;
}

const FLIGHT_ACTION_EN: Record<string, string> = {
  FLIGHT_CREATED: 'created',
  FLIGHT_UPDATED: 'updated',
  FLIGHT_DELETED: 'deleted',
  FLIGHT_ARCHIVED: 'archived',
  FLIGHT_RESTORED: 'restored',
  FLIGHT_CANCELLED: 'cancelled',
};

export function localizeActivityTitle(ev: RawActivityEvent, isEn: boolean): string {
  const fallback = ev.title ?? '';
  if (!isEn || !ev.code) return fallback;
  const p = ev.params ?? {};
  switch (ev.code) {
    case 'ORDER_CREATED':
      return `New order ${String(p.orderNo ?? '')}`.trim();
    case 'USER_REGISTERED':
      return 'New user registered';
    case 'FLIGHT_STATUS_CHANGED': {
      const action = String(p.action ?? '');
      return `Flight ${FLIGHT_ACTION_EN[action] ?? action}`.trim();
    }
    default:
      return fallback;
  }
}

export function localizeActivityDescription(ev: RawActivityEvent, isEn: boolean): string {
  const fallback = ev.description ?? '';
  if (!isEn || !ev.code) return fallback;
  const p = ev.params ?? {};
  switch (ev.code) {
    case 'ORDER_CREATED':
      return `${String(p.passengerName ?? '')} booked ${cityNameEn(String(p.fromCity ?? ''))} → ${cityNameEn(String(p.toCity ?? ''))}`;
    case 'USER_REGISTERED':
      return `${String(p.username ?? '')} joined the flight booking system`;
    default:
      return fallback;
  }
}

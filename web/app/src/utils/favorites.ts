import { STORAGE_KEYS } from '../constants/storage';
import type { FlightVO } from '../types';

export interface FavoriteItem {
  flightId: number;
  /** Snapshot captured at time of favoriting — avoids a round-trip to fetch. */
  snapshot: Pick<
    FlightVO,
    | 'flightNo'
    | 'airlineName'
    | 'departureCity'
    | 'arrivalCity'
    | 'departureTime'
    | 'arrivalTime'
    | 'durationMinutes'
    | 'economyPrice'
    | 'businessPrice'
    | 'firstPrice'
    | 'isDirect'
    | 'aircraftType'
    | 'punctualityRate'
    | 'luggageAllowance'
    | 'economySeats'
    | 'businessSeats'
    | 'firstSeats'
    | 'departureAirportName'
    | 'arrivalAirportName'
  > & {
    /** Entity codes captured so the snapshot can be localized at display time.
     *  Optional so favorites saved before these fields existed stay valid. */
    airlineCode?: string;
    departureAirportCode?: string;
    arrivalAirportCode?: string;
  };
  /** ISO timestamp when the item was favorited. */
  savedAt: number;
  /** User-provided label (optional). */
  label?: string;
}

const KEY = STORAGE_KEYS.FAVORITES;
const MAX = 50;

function read(): FavoriteItem[] {
  try {
    const raw = localStorage.getItem(KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

function write(items: FavoriteItem[]): void {
  try {
    localStorage.setItem(KEY, JSON.stringify(items));
  } catch {
    // Storage full or unavailable — surface nothing rather than crash.
  }
}

/** Returns true if the given flight is currently favorited. */
export function isFavorited(flightId: number): boolean {
  return read().some((f) => f.flightId === flightId);
}

/** Adds or updates a favorite. Idempotent — safe to call multiple times. */
export function addFavorite(flightId: number, snapshot: FavoriteItem['snapshot'], label?: string): void {
  const items = read().filter((f) => f.flightId !== flightId);
  items.unshift({ flightId, snapshot, savedAt: Date.now(), label });
  write(items.slice(0, MAX));
}

/** Removes a favorite by flight ID. No-op if not found. */
export function removeFavorite(flightId: number): void {
  write(read().filter((f) => f.flightId !== flightId));
}

/** Returns all favorites, newest first. */
export function getFavorites(): FavoriteItem[] {
  return read();
}

/** Clears every favorite. */
export function clearFavorites(): void {
  try {
    localStorage.removeItem(KEY);
  } catch {
    // ignore
  }
}

/** Returns the count of favorites (fast — no full parse). */
export function getFavoritesCount(): number {
  return read().length;
}

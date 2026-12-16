import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import {
  localizeEntities,
  airlineNameEn,
  cityNameEn,
  airportNameEn,
  type EntityLocalizable,
} from '../utils/entityNames';

export interface EntityLocalizer {
  /** True when the active language is English. */
  isEn: boolean;
  /** Returns a copy of the VO with entity names translated when in English. */
  localize: <T extends EntityLocalizable>(vo: T) => T;
  /** Airline display name keyed by IATA code (falls back to `fallback`). */
  airlineName: (code?: string, fallback?: string) => string | undefined;
  /** City display name keyed by the Chinese city name. */
  cityName: (zh?: string) => string | undefined;
  /** Airport display name keyed by IATA code (falls back to `fallback`). */
  airportName: (code?: string, fallback?: string) => string | undefined;
}

/**
 * Reactive display-layer localizer for backend entity names.
 *
 * Reads the active i18n language, so it re-computes (and re-renders callers)
 * whenever the user switches language. See `utils/entityNames.ts` for why this
 * lives on the client instead of the server.
 */
export function useEntityLocalization(): EntityLocalizer {
  const { i18n } = useTranslation();
  const isEn = (i18n.language || '').toLowerCase().startsWith('en');
  return useMemo<EntityLocalizer>(() => ({
    isEn,
    localize: (vo) => localizeEntities(vo, isEn),
    airlineName: (code, fallback) => (isEn ? airlineNameEn(code, fallback) : fallback),
    cityName: (zh) => (isEn ? cityNameEn(zh) : zh),
    airportName: (code, fallback) => (isEn ? airportNameEn(code, fallback) : fallback),
  }), [isEn]);
}

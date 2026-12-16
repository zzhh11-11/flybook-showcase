import { useState, useEffect, useCallback, useMemo } from 'react';
import {
  addFavorite,
  removeFavorite,
  getFavorites,
  clearFavorites,
  isFavorited,
  getFavoritesCount,
  type FavoriteItem,
} from '../utils/favorites';

export interface UseFavoritesReturn {
  /** All currently stored favorites. */
  favorites: FavoriteItem[];
  /** Total number of favorites. */
  count: number;
  /** Whether a specific flight is favorited. */
  isFavorited: (flightId: number) => boolean;
  /** Add a flight to favorites. */
  add: (flightId: number, snapshot: FavoriteItem['snapshot'], label?: string) => void;
  /** Remove a flight from favorites. */
  remove: (flightId: number) => void;
  /** Toggle — adds if absent, removes if present. */
  toggle: (flightId: number, snapshot: FavoriteItem['snapshot'], label?: string) => void;
  /** Clear all favorites. */
  clear: () => void;
}

/**
 * Singleton-like hook for managing flight favorites across the app.
 *
 * Uses a module-level event bus so that updates from one component
 * (e.g. the toggle button) are reflected in all consumers without
 * needing a global context.
 */
const listeners = new Set<(items: FavoriteItem[]) => void>();

function notifyListeners(): void {
  const items = getFavorites();
  listeners.forEach((fn) => fn(items));
}

export function useFavorites(): UseFavoritesReturn {
  const [favorites, setFavorites] = useState<FavoriteItem[]>(getFavorites);
  const [count, setCount] = useState(getFavoritesCount);

  useEffect(() => {
    listeners.add(setFavorites);
    return () => {
      listeners.delete(setFavorites);
    };
  }, []);

  const isFav = useCallback(
    (flightId: number) => isFavorited(flightId),
    [favorites],
  );

  const add = useCallback(
    (flightId: number, snapshot: FavoriteItem['snapshot'], label?: string) => {
      addFavorite(flightId, snapshot, label);
      setCount(getFavoritesCount());
      notifyListeners();
    },
    [],
  );

  const remove = useCallback((flightId: number) => {
    removeFavorite(flightId);
    setCount(getFavoritesCount());
    notifyListeners();
  }, []);

  const toggle = useCallback(
    (flightId: number, snapshot: FavoriteItem['snapshot'], label?: string) => {
      if (isFavorited(flightId)) {
        removeFavorite(flightId);
      } else {
        addFavorite(flightId, snapshot, label);
      }
      setCount(getFavoritesCount());
      notifyListeners();
    },
    [],
  );

  const clear = useCallback(() => {
    clearFavorites();
    setCount(0);
    notifyListeners();
  }, []);

  return useMemo(
    () => ({ favorites, count, isFavorited: isFav, add, remove, toggle, clear }),
    [favorites, count, isFav, add, remove, toggle, clear],
  );
}

export default useFavorites;

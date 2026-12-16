import { useCallback, useState } from 'react';

/**
 * 序列化/反序列化选项，用于处理 dayjs 等非 JSON 原生对象。
 */
export interface UsePersistedFiltersOptions<T> {
  /** 自定义序列化函数，默认 JSON.stringify。 */
  serialize?: (v: T) => string;
  /** 自定义反序列化函数，默认 JSON.parse。 */
  deserialize?: (s: string) => T;
}

/**
 * 将搜索条件持久化到 sessionStorage，切回页面时恢复。
 * @param key sessionStorage key（如 'admin:orders:filters'）
 * @param initialValues 默认值
 * @param options 可选的序列化/反序列化函数，用于处理 dayjs 等非 JSON 原生对象
 */
export function usePersistedFilters<T>(
  key: string,
  initialValues: T,
  options?: UsePersistedFiltersOptions<T>,
): [T, (v: T) => void, () => void] {
  const serialize = options?.serialize ?? JSON.stringify;
  const deserialize = options?.deserialize ?? (JSON.parse as (s: string) => T);

  const [filters, setFilters] = useState<T>(() => {
    try {
      const stored = sessionStorage.getItem(key);
      if (stored) return { ...initialValues, ...deserialize(stored) };
    } catch {
      // ignore parse errors
    }
    return initialValues;
  });

  const updateFilters = useCallback(
    (v: T) => {
      setFilters(v);
      try {
        sessionStorage.setItem(key, serialize(v));
      } catch {
        // ignore quota errors
      }
    },
    [key, serialize],
  );

  const resetFilters = useCallback(() => {
    setFilters(initialValues);
    sessionStorage.removeItem(key);
  }, [key, initialValues]);

  return [filters, updateFilters, resetFilters];
}

export default usePersistedFilters;

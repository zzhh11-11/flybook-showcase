import React, { useState, useCallback } from 'react';
import { Slider, Checkbox, Button, Typography, Divider, Select, Radio, Space, Collapse } from 'antd';
import { FilterOutlined, ReloadOutlined, DollarOutlined, FieldTimeOutlined, SendOutlined, SortAscendingOutlined, CrownOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { FilterParams } from '../types';
import { useEntityLocalization } from '../hooks/useEntityLocalization';
import styles from './FlightFilter.module.css';

const { Text } = Typography;

interface FlightFilterProps { onChange: (filters: FilterParams) => void; }

// Common Chinese airlines (proper nouns — kept as-is, treated as data)
const AIRLINE_OPTIONS = [
  { code: 'CA', name: '中国国航' },
  { code: 'MU', name: '东方航空' },
  { code: 'CZ', name: '南方航空' },
  { code: 'HU', name: '海南航空' },
  { code: '3U', name: '四川航空' },
  { code: 'ZH', name: '深圳航空' },
];

const SORT_OPTIONS = [
  { value: 'departure_asc', labelKey: 'flightFilter.sortDeparture', label: '起飞时间最早' },
  { value: 'price_asc', labelKey: 'flightFilter.sortPrice', label: '价格最低' },
  { value: 'duration_asc', labelKey: 'flightFilter.sortDuration', label: '用时最短' },
];

const CABIN_OPTIONS = [
  { value: 'ECONOMY', labelKey: 'flight.economy', label: '经济舱' },
  { value: 'BUSINESS', labelKey: 'flight.business', label: '商务舱' },
  { value: 'FIRST', labelKey: 'flight.firstClass', label: '头等舱' },
];

type TimeOfDay = 'all' | 'morning' | 'afternoon' | 'evening';
type SortBy = 'departure_asc' | 'price_asc' | 'duration_asc';
type CabinClass = 'ECONOMY' | 'BUSINESS' | 'FIRST';

const FlightFilter: React.FC<FlightFilterProps> = ({ onChange }) => {
  const { t } = useTranslation();
  const { airlineName } = useEntityLocalization();
  const [priceMin, setPriceMin] = useState<number | null>(null);
  const [priceMax, setPriceMax] = useState<number | null>(null);
  const [selectedAirlines, setSelectedAirlines] = useState<string[]>([]);
  const [timeOfDay, setTimeOfDay] = useState<TimeOfDay>('all');
  const [directOnly, setDirectOnly] = useState(false);
  const [sortBy, setSortBy] = useState<SortBy>('departure_asc');
  const [cabinClass, setCabinClass] = useState<CabinClass>('ECONOMY');

  const timeRanges: Record<Exclude<TimeOfDay, 'all'>, { start: string; end: string }> = {
    morning: { start: '06:00', end: '12:00' },
    afternoon: { start: '12:00', end: '18:00' },
    evening: { start: '18:00', end: '23:59' },
  };

  const sortOptions = SORT_OPTIONS.map(o => ({ value: o.value, label: t(o.labelKey, { defaultValue: o.label }) }));
  const cabinOptions = CABIN_OPTIONS.map(o => ({ value: o.value, label: t(o.labelKey, { defaultValue: o.label }) }));

  const apply = useCallback(() => {
    const filters: FilterParams = {};
    if (priceMin != null) filters.priceMin = priceMin;
    if (priceMax != null) filters.priceMax = priceMax;
    if (selectedAirlines.length > 0) filters.airlines = selectedAirlines;
    if (timeOfDay !== 'all') {
      filters.departureStart = timeRanges[timeOfDay].start;
      filters.departureEnd = timeRanges[timeOfDay].end;
    }
    if (directOnly) filters.isDirect = true;
    filters.sortBy = sortBy;
    filters.cabinClass = cabinClass;
    onChange(filters);
  }, [priceMin, priceMax, selectedAirlines, timeOfDay, directOnly, sortBy, cabinClass, onChange]);

  // 修复「筛选/排序慢一拍」：setState 后用 setTimeout(apply,0) 捕获的是旧渲染的
  // 闭包，导致发出的请求仍用上一次的值。这里显式传入“下一帧”的覆盖值组包，
  // 保证事件当次就携带最新筛选条件。
  const applyWith = useCallback((overrides: {
    priceMin?: number | null;
    priceMax?: number | null;
    selectedAirlines?: string[];
    timeOfDay?: TimeOfDay;
    directOnly?: boolean;
    sortBy?: SortBy;
    cabinClass?: CabinClass;
  }) => {
    const next = {
      priceMin, priceMax, selectedAirlines, timeOfDay, directOnly, sortBy, cabinClass,
      ...overrides,
    };
    const filters: FilterParams = {};
    if (next.priceMin != null) filters.priceMin = next.priceMin;
    if (next.priceMax != null) filters.priceMax = next.priceMax;
    if (next.selectedAirlines.length > 0) filters.airlines = next.selectedAirlines;
    if (next.timeOfDay !== 'all') {
      filters.departureStart = timeRanges[next.timeOfDay].start;
      filters.departureEnd = timeRanges[next.timeOfDay].end;
    }
    if (next.directOnly) filters.isDirect = true;
    filters.sortBy = next.sortBy;
    filters.cabinClass = next.cabinClass;
    onChange(filters);
  }, [priceMin, priceMax, selectedAirlines, timeOfDay, directOnly, sortBy, cabinClass, onChange]);

  const reset = useCallback(() => {
    setPriceMin(null); setPriceMax(null);
    setSelectedAirlines([]); setTimeOfDay('all'); setDirectOnly(false);
    setSortBy('departure_asc');
    setCabinClass('ECONOMY');
    onChange({ sortBy: 'departure_asc', cabinClass: 'ECONOMY' });
  }, [onChange]);

  const hasFilters = priceMin != null || priceMax != null || selectedAirlines.length > 0 || timeOfDay !== 'all' || directOnly || sortBy !== 'departure_asc' || cabinClass !== 'ECONOMY';

  return (
    <div className={styles.container}>
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', marginBottom: 16 }}>
        <Space><FilterOutlined style={{ color: 'var(--fb-tide)' }} /><Text strong style={{ fontSize: 14 }}>{t('flightFilter.title', { defaultValue: '筛选' })}</Text></Space>
        {hasFilters && <Button type="link" size="small" icon={<ReloadOutlined />} onClick={reset} className={styles.resetBtn}>{t('flightFilter.reset', { defaultValue: '重置' })}</Button>}
      </div>

      {/* Direct Only — top priority */}
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 12 }}>
        <Checkbox checked={directOnly} onChange={e => { setDirectOnly(e.target.checked); applyWith({ directOnly: e.target.checked }); }}>
          <Text strong style={{ fontSize: 13 }}>{t('flightFilter.directOnly', { defaultValue: '仅看直飞' })}</Text>
        </Checkbox>
        {hasFilters && <Button type="link" size="small" icon={<ReloadOutlined />} onClick={reset}>{t('flightFilter.reset', { defaultValue: '重置' })}</Button>}
      </div>

      <Divider style={{ margin: '12px 0' }} />

      {/* Price Range — Slider */}
      <div className={styles.filterSection}>
        <Text className={styles.sectionLabel}><DollarOutlined style={{ marginRight: 4 }} />{t('flightFilter.priceRange', { defaultValue: '价格范围' })}</Text>
        <Text type="secondary" style={{ fontSize: 12, display: 'block', marginBottom: 8 }}>
          ¥{priceMin ?? 0} - ¥{priceMax ?? 5000}
        </Text>
        <Slider range min={0} max={5000} step={100} value={[priceMin ?? 0, priceMax ?? 5000]}
          ariaLabelForHandle={[
            t('flightFilter.priceMin', { defaultValue: '最低价格' }),
            t('flightFilter.priceMax', { defaultValue: '最高价格' }),
          ]}
          onChange={([min, max]) => { setPriceMin(min); setPriceMax(max); }}
          onAfterChange={() => apply()} />
      </div>

      <Divider style={{ margin: '12px 0' }} />

      {/* Departure Time */}
      <div className={styles.filterSection}>
        <Text className={styles.sectionLabel}><FieldTimeOutlined style={{ marginRight: 4 }} />{t('flightFilter.departureTime', { defaultValue: '出发时段' })}</Text>
        <Radio.Group value={timeOfDay} onChange={e => { setTimeOfDay(e.target.value); applyWith({ timeOfDay: e.target.value }); }} style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
          <Radio.Button value="all" style={{ textAlign: 'center' }}>{t('flightFilter.timeAll', { defaultValue: '全天' })}</Radio.Button>
          <Radio.Button value="morning" style={{ textAlign: 'center' }}>{t('flightFilter.timeMorning', { defaultValue: '上午 6-12点' })}</Radio.Button>
          <Radio.Button value="afternoon" style={{ textAlign: 'center' }}>{t('flightFilter.timeAfternoon', { defaultValue: '下午 12-18点' })}</Radio.Button>
          <Radio.Button value="evening" style={{ textAlign: 'center' }}>{t('flightFilter.timeEvening', { defaultValue: '晚间 18-24点' })}</Radio.Button>
        </Radio.Group>
      </div>

      <Divider style={{ margin: '12px 0' }} />

      {/* Airlines — Collapsible */}
      <Collapse ghost size="small" items={[{
        key: 'airlines', label: <Text className={styles.sectionLabel}><SendOutlined style={{ marginRight: 4 }} />{t('flightFilter.airlines', { defaultValue: '航空公司' })}</Text>,
        children: <Select mode="multiple" placeholder={t('flightFilter.allAirlines', { defaultValue: '全部航司' })} aria-label={t('flightFilter.airlines', { defaultValue: '航空公司' })} value={selectedAirlines} onChange={v => { setSelectedAirlines(v); applyWith({ selectedAirlines: v }); }}
          options={AIRLINE_OPTIONS.map(a => ({ value: a.code, label: airlineName(a.code, a.name) }))}
          style={{ width: '100%' }} size="small" allowClear maxTagCount={2} />
      }]} />

      <Divider style={{ margin: '12px 0' }} />

      {/* Sort */}
      <div className={styles.filterSection}>
        <Text className={styles.sectionLabel}><SortAscendingOutlined style={{ marginRight: 4 }} />{t('flightFilter.sort', { defaultValue: '排序' })}</Text>
        <Select value={sortBy} onChange={v => { setSortBy(v); applyWith({ sortBy: v }); }} aria-label={t('flightFilter.sort', { defaultValue: '排序' })}
          options={sortOptions}
          style={{ width: '100%' }} size="small" />
      </div>

      <Divider style={{ margin: '12px 0' }} />

      {/* Cabin Class */}
      <div className={styles.filterSection}>
        <Text className={styles.sectionLabel}><CrownOutlined style={{ marginRight: 4 }} />{t('flightFilter.cabin', { defaultValue: '舱位' })}</Text>
        <Select value={cabinClass} onChange={v => { setCabinClass(v); applyWith({ cabinClass: v }); }} aria-label={t('flightFilter.cabin', { defaultValue: '舱位' })}
          options={cabinOptions}
          style={{ width: '100%' }} size="small" />
      </div>

    </div>
  );
};

export default FlightFilter;

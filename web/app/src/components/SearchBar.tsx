import React, { useState, useEffect, useMemo, useCallback } from 'react';
import { Input, DatePicker, Button, Select, Typography, message, Card, Segmented, Space, Tag, Alert } from 'antd';
import { SearchOutlined, SwapOutlined, NodeIndexOutlined, RobotOutlined, ThunderboltOutlined, FormOutlined, CalendarOutlined, EnvironmentOutlined, DollarOutlined, UserOutlined, ThunderboltFilled } from '@ant-design/icons';
import dayjs, { Dayjs } from 'dayjs';
import { motion, AnimatePresence } from 'framer-motion';
import { useTranslation } from 'react-i18next';
import type { SearchParams } from '../types';
import { motionVariants } from '../theme';
import { getAirports, type AirportInfo } from '../api/airports';
import { getPopularRoutes, getTopRoutes, naturalLanguageSearch, NLSearchError, type NLSearchResponse, type NLParsedParams } from '../api/search';
import { logger } from '../utils/logger';
import { clampToBookingWindow, disabledOutsideBookingWindow } from '../utils/bookingWindow';
import { useEntityLocalization } from '../hooks/useEntityLocalization';
import styles from './SearchBar.module.css';

const { Text } = Typography;

interface SearchBarProps { onSearch: (params: SearchParams) => void; selectedDate?: string; initialFrom?: string; initialTo?: string; onSmartResult?: (result: NLSearchResponse | null) => void; smartResult?: NLSearchResponse | null; }

const SearchBar: React.FC<SearchBarProps> = ({ onSearch, selectedDate, initialFrom, initialTo, onSmartResult, smartResult: smartResultProp }) => {
  const { t } = useTranslation();
  const { cityName } = useEntityLocalization();
  const [searchMode, setSearchMode] = useState<'smart' | 'advanced'>('advanced');
  const [smartQuery, setSmartQuery] = useState('');
  const [smartLoading, setSmartLoading] = useState(false);
  const [localSmartResult, setLocalSmartResult] = useState<NLSearchResponse | null>(null);
  // When the host passes smartResult, it is the single source of truth (the
  // host persists the AI summary across the hero→results branch swap, so the
  // inline card is not duplicated by a page-level card). Otherwise fall back to
  // the component's own state.
  const smartResult = smartResultProp !== undefined ? smartResultProp : localSmartResult;
  const [smartError, setSmartError] = useState('');
  const [from, setFrom] = useState(initialFrom || '');
  const [to, setTo] = useState(initialTo || '');
  const [via, setVia] = useState('');
  const [date, setDate] = useState<Dayjs>(dayjs().add(1, 'day'));
  const [allowTransit, setAllowTransit] = useState(false);
  const [flexibleDate, setFlexibleDate] = useState(false);
  const [airports, setAirports] = useState<AirportInfo[]>([]);
  const [quickRoutes, setQuickRoutes] = useState<{ from: string; to: string; label: string }[]>([]);

  useEffect(() => { if (selectedDate) setDate(dayjs(selectedDate)); }, [selectedDate]);

  // Sync internal state with external props so clicking quick routes / browser back updates the inputs
  useEffect(() => {
    setFrom(initialFrom || '');
    setTo(initialTo || '');
  }, [initialFrom, initialTo]);


  useEffect(() => {
    let active = true;
    async function load() {
      // 并行获取机场白名单，用于过滤脏数据（如 AAA/BBB、起降相同）
      const [airportsRes, popularRes, topRes] = await Promise.all([
        getAirports().catch(err => { logger.error('Failed to load airports', err); return null; }),
        getPopularRoutes().catch(() => null),
        getTopRoutes().catch(() => null),
      ]);
      if (!active) return;
      const list = airportsRes?.code === 200 ? airportsRes.data ?? [] : [];
      setAirports(list);
      const cities = new Map(list.map(a => [a.code, a.city]));
      const isValid = (from?: string, to?: string) =>
        !!from && !!to && from !== to && (!cities.size ||
          (cities.has(from) && cities.has(to) && cities.get(from) !== cities.get(to)));
      const collected: Map<string, { from: string; to: string; label: string }> = new Map();
      if (popularRes?.code === 200 && popularRes.data) popularRes.data.forEach((x: { from?: string; to?: string; fromCity?: string; toCity?: string }) => { if (isValid(x.from, x.to)) { const k = `${x.from}-${x.to}`; if (!collected.has(k)) collected.set(k, { from: x.from!, to: x.to!, label: `${cityName(x.fromCity) || x.from}-${cityName(x.toCity) || x.to}` }); } });
      if (collected.size < 6 && topRes?.code === 200 && topRes.data) topRes.data.forEach((x: { from?: string; to?: string; fromCity?: string; toCity?: string }) => { if (isValid(x.from, x.to)) { const k = `${x.from}-${x.to}`; if (!collected.has(k)) collected.set(k, { from: x.from!, to: x.to!, label: `${cityName(x.fromCity) || x.from}-${cityName(x.toCity) || x.to}` }); if (collected.size >= 8) return; } });
      if (active) { const result = Array.from(collected.values()).slice(0, 8); setQuickRoutes(result.length > 0 ? result : [{ from: 'PEK', to: 'SHA', label: 'PEK-SHA' }, { from: 'PEK', to: 'CAN', label: 'PEK-CAN' }]); }
    }
    load(); return () => { active = false; };
  }, [cityName]);

  const cityOptions = useMemo(() => airports.map(a => ({ value: a.code, label: `${cityName(a.city)} (${a.code})` })), [airports, cityName]);

  const handleSearch = useCallback(() => {
    if (!date) return;
    if (!from || !to) { message.warning(t('search.bothCitiesRequired')); return; }
    if (from === to) { message.warning(t('search.sameCityNotAllowed', { defaultValue: '出发城市和到达城市不能相同' })); return; }
    // A manual (advanced) search supersedes any previous AI result summary.
    onSmartResult?.(null);
    onSearch({ date: date.format('YYYY-MM-DD'), from: from || undefined, to: to || undefined, via: allowTransit && via ? via : undefined, autoTransit: allowTransit && !via || undefined, flexible: flexibleDate, dateRange: flexibleDate ? 3 : undefined });
  }, [date, from, to, via, allowTransit, flexibleDate, onSearch, t, onSmartResult]);

  const handleQuickRoute = (route: { from: string; to: string }) => { setFrom(route.from); setTo(route.to); onSmartResult?.(null); if (date) onSearch({ date: date.format('YYYY-MM-DD'), from: route.from, to: route.to }); };

  const handleSmartSearch = useCallback(async () => {
    const q = smartQuery.trim(); if (!q) { message.warning(t('search.atLeastOneCity')); return; }
    setSmartLoading(true); setSmartError(''); setLocalSmartResult(null);
    try {
      const res = await naturalLanguageSearch(q);
      setLocalSmartResult(res);
      // Surface the summary on the host page so it survives this component
      // unmounting (hero → results branch swap) after navigation.
      onSmartResult?.(res);
      // Display results in the main search results area (like advanced search)
      // instead of rendering inline FlightCards whose mapped IDs (index + 1)
      // don't correspond to real flights and cause wrong detail-page navigation.
      if (res.parsed && res.parsed.from && res.parsed.to) {
        onSearch({
          // DEPLOY: 可预订窗口只有 7 天，AI 解析出的日期可能超窗，夹回窗口内
          date: clampToBookingWindow(res.parsed.date),
          from: res.parsed.from,
          to: res.parsed.to,
          autoTransit: res.parsed.preferDirect === false ? true : undefined,
          // Forward the AI budget so the results list actually honours it.
          maxPrice: res.parsed.maxPrice ?? undefined,
        });
      }
    } catch (err) {
      let detail: string;
      if (err instanceof NLSearchError) {
        detail = err.status === 503 ? t('search.backendUnavailable') : err.message;
      } else {
        detail = t('search.smartSearchParseError');
      }
      setSmartError(detail);
    } finally { setSmartLoading(false); }
  }, [smartQuery, t, onSearch]);

  const applyParsedToAdvanced = useCallback((parsed: NLParsedParams) => {
    if (parsed.from) setFrom(parsed.from);
    if (parsed.to) setTo(parsed.to);
    if (parsed.date) {
      const d = dayjs(parsed.date);
      if (d.isValid()) setDate(dayjs(clampToBookingWindow(parsed.date)));
    }
    if (parsed.preferDirect === true) {
      setAllowTransit(false);
    } else if (parsed.preferDirect === false) {
      setAllowTransit(true);
    }
  }, []);

  return (
    <motion.div className={styles.container} variants={motionVariants.slideDown} initial="initial" animate="animate">
      <div className={styles.modeToggle}>
        <Segmented value={searchMode} onChange={(val) => setSearchMode(val as 'smart' | 'advanced')}
          options={[{ label: <Space size={4}><RobotOutlined /><span>{t('search.smartSearch')}</span></Space>, value: 'smart' }, { label: <Space size={4}><FormOutlined /><span>{t('search.advancedSearch')}</span></Space>, value: 'advanced' }]} block size="middle" />
      </div>
      {/* initial={false}：首次挂载不做 0 → auto 的高度动画，否则会把下方整页内容顶下去（CLS） */}
      <AnimatePresence mode="wait" initial={false}>
        {searchMode === 'smart' && (
          <motion.div key="smart" initial={{ opacity: 0, height: 0 }} animate={{ opacity: 1, height: 'auto' }} exit={{ opacity: 0, height: 0 }} className={styles.smartSection}>
            <div className={styles.smartInputRow}>
              <div className={styles.smartInputWrap}>
                <Input.TextArea value={smartQuery} onChange={e => setSmartQuery(e.target.value)} onKeyDown={e => { if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); handleSmartSearch(); } }}
                  placeholder={t('search.smartSearchPlaceholder')} autoSize={{ minRows: 1, maxRows: 4 }} className={styles.smartInput} disabled={smartLoading} autoFocus />
              </div>
              <Button type="primary" size="large" icon={<ThunderboltOutlined />} onClick={handleSmartSearch} loading={smartLoading} className={styles.smartSearchBtn}>{t('search.searchWithAI')}</Button>
            </div>
            {smartError && <Alert type="error" showIcon message={smartError} />}
          </motion.div>
        )}
        {searchMode === 'advanced' && (
          <motion.div key="advanced" initial={{ opacity: 0, height: 0 }} animate={{ opacity: 1, height: 'auto' }} exit={{ opacity: 0, height: 0 }}>
            <div className={styles.searchRow}>
              <Select showSearch value={from || undefined} onChange={setFrom} placeholder={t('search.departureCity')} size="large" aria-label={t('search.departureCity')} className={styles.inputField} allowClear options={cityOptions} filterOption={(i, o) => (o?.label as string)?.toLowerCase().includes(i.toLowerCase())} />
              <button type="button" className={styles.swapHint} aria-label={t('tripFinder.swap')}
                onClick={() => { setFrom(to); setTo(from); onSmartResult?.(null); }}>
                <SwapOutlined aria-hidden="true" />
              </button>
              <Select showSearch value={to || undefined} onChange={setTo} placeholder={t('search.arrivalCity')} size="large" aria-label={t('search.arrivalCity')} className={styles.inputField} allowClear options={cityOptions} filterOption={(i, o) => (o?.label as string)?.toLowerCase().includes(i.toLowerCase())} />
              <DatePicker value={date} onChange={d => setDate(d || dayjs().add(1, 'day'))} size="large" className={styles.datePicker} disabledDate={c => disabledOutsideBookingWindow(c)} />
              <motion.button type="button" className={`${styles.transitChip} ${allowTransit ? styles.transitChipActive : ''}`} onClick={() => { setAllowTransit(!allowTransit); if (allowTransit) setVia(''); }} whileTap={{ scale: 0.95 }}>
                <NodeIndexOutlined /><span>{t('search.allowTransit')}</span>
              </motion.button>
              <motion.button type="button" className={`${styles.transitChip} ${flexibleDate ? styles.transitChipActive : ''}`} onClick={() => setFlexibleDate(!flexibleDate)} whileTap={{ scale: 0.95 }}>
                <CalendarOutlined /><span>{t('search.nearbyDates', { defaultValue: '±3天' })}</span>
              </motion.button>
              <Button type="primary" size="large" icon={<SearchOutlined />} onClick={handleSearch} className={styles.searchBtn}>{t('search.searchFlights')}</Button>
            </div>
            {allowTransit && (
              <div className={styles.transitRow}>
                <Select showSearch value={via || undefined} onChange={setVia} placeholder={t('search.transitCity')} size="middle" aria-label={t('search.transitCity')} className={styles.transitInput} allowClear options={cityOptions} filterOption={(i, o) => (o?.label as string)?.toLowerCase().includes(i.toLowerCase())} />
              </div>
            )}
            <div className={styles.quickRoutes}>
              <span className={styles.quickLabel}>{t('search.popularRoutes')}</span>
              {quickRoutes.map(r => <button key={r.label} type="button" className={styles.quickTag} data-testid="quick-route-tag" onClick={() => handleQuickRoute(r)}>{r.label}</button>)}
            </div>
          </motion.div>
        )}
      </AnimatePresence>
      {smartResult && smartResult.parsed && smartResult.results && (
        <div className={styles.smartResults}>
          <Card
            size="small"
            title={t('search.smartSearchParsedParams')}
            extra={(
              <Button type="link" size="small" icon={<FormOutlined />} onClick={() => { applyParsedToAdvanced(smartResult.parsed); setSearchMode('advanced'); }}>
                {t('search.editInAdvanced')}
              </Button>
            )}
            className={styles.summaryCard}
          >
            <div className={styles.parsedPills}>
              <Tag icon={<EnvironmentOutlined />}>{t('search.from')}: {smartResult.parsed.from}</Tag>
              <Tag icon={<EnvironmentOutlined />}>{t('search.to')}: {smartResult.parsed.to}</Tag>
              <Tag icon={<CalendarOutlined />}>{t('search.date')}: {smartResult.parsed.date}</Tag>
              {smartResult.parsed.maxPrice != null && <Tag icon={<DollarOutlined />}>{t('search.maxPrice')}: ¥{smartResult.parsed.maxPrice}</Tag>}
              {smartResult.parsed.cabin && <Tag>{t('search.cabin')}: {smartResult.parsed.cabin}</Tag>}
              <Tag icon={<ThunderboltFilled />}>{t('search.preferDirect')}: {smartResult.parsed.preferDirect === true ? t('common.yes', { defaultValue: '是' }) : smartResult.parsed.preferDirect === false ? t('common.no', { defaultValue: '否' }) : '-'}</Tag>
              <Tag icon={<UserOutlined />}>{t('search.passengers')}: {smartResult.parsed.passengers}</Tag>
            </div>
            {smartResult.summary && <Text className={styles.summaryText}>{smartResult.summary}</Text>}
          </Card>
        </div>
      )}
    </motion.div>
  );
};

export default SearchBar;

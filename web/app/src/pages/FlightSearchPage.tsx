import React, { useState, useCallback, useEffect, useMemo } from 'react';
import { useSearchParams } from 'react-router-dom';
import { Row, Col, Typography, Alert, Space, Input, Button, Pagination, Tabs, message } from 'antd';
import { useTranslation } from 'react-i18next';
import { SearchOutlined } from '@ant-design/icons';
import { motion, AnimatePresence } from 'framer-motion';
import dayjs from 'dayjs';
import SearchBar from '../components/SearchBar';
import FlightCard from '../components/FlightCard';
import FlightFilter from '../components/FlightFilter';
import FareWeek from '../components/FareWeek';
import FlightCompare from '../components/FlightCompare';
import CompareToolbar from '../components/CompareToolbar';
import { recordRecentView } from '../utils/recentViews';
import { clampToBookingWindow, PRICE_CALENDAR_DAYS } from '../utils/bookingWindow';
import { searchFlights, getPriceCalendar, searchTransitV2, searchAutoTransit } from '../api/flights';
import type { TransitV2Result } from '../api/flights';
import { getSearchHistory, type NLSearchResponse } from '../api/search';
import type { FlightVO, SearchParams, FilterParams, PriceCalendarItem } from '../types';
import { motionVariants } from '../theme';
import ListSkeleton from '../components/ListSkeleton';
import EmptyState from '../components/EmptyState';
import TransitTimeline from '../components/TransitTimeline';
import { logger } from '../utils/logger';
import { pageItemRender } from '../utils/pagination';
import { useAuth } from '../contexts/AuthContext';
import styles from './FlightSearchPage.module.css';
import { formatPageTitle } from '../hooks/useDocumentTitle';

const { Title, Text } = Typography;
const pageSize = 20;

/**
 * Build the flight-search payload, mapping an AI budget (`maxPrice`) onto the
 * backend `priceMax` filter. When the user also set a price ceiling via the
 * filter panel, the stricter (smaller) of the two wins.
 */
function buildSearchPayload(params: SearchParams & { via?: string }, filters: FilterParams, pageNum: number) {
  const { maxPrice, ...rest } = params;
  const effectiveMax = maxPrice != null && filters.priceMax != null
    ? Math.min(maxPrice, filters.priceMax)
    : (filters.priceMax ?? maxPrice);
  return {
    ...rest,
    ...filters,
    ...(effectiveMax != null ? { priceMax: effectiveMax } : {}),
    sortBy: filters.sortBy,
    page: pageNum - 1,
    size: pageSize,
  };
}

const FlightSearchPage: React.FC = () => {
  const { t } = useTranslation();

  const { isLoggedIn } = useAuth();
  const [urlParams, setUrlSearchParams] = useSearchParams();
  // 带查询参数的深链接（客服跳转、分享链接、回退）在首帧就应进入结果态：
  // 否则会先渲染首页 hero 再整体切换成结果区，产生一次整页级布局位移。
  const deepLinked = useMemo(() => {
    const from = urlParams.get('from');
    const to = urlParams.get('to');
    return !!(urlParams.get('flightNo') || (from && to && from !== to));
  }, [urlParams]);
  const [flights, setFlights] = useState<FlightVO[]>([]);
  const [transitV2Results, setTransitV2Results] = useState<TransitV2Result[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(deepLinked);
  const [searchParams, setSearchParams] = useState<SearchParams | null>(null);
  const [filterParams, setFilterParams] = useState<FilterParams>({});
  // AI natural-language search result (summary + parsed params), lifted out of
  // SearchBar so it survives the hero → results branch swap.
  const [aiResult, setAiResult] = useState<NLSearchResponse | null>(null);
  const [searched, setSearched] = useState(deepLinked);
  const [flightNo, setFlightNo] = useState('');
  const [page, setPage] = useState(1);
  const [total, setTotal] = useState(0);
  const [searchHistory, setSearchHistory] = useState<{ from: string; to: string }[]>([]);
  const [calendarData, setCalendarData] = useState<PriceCalendarItem[]>([]);
  const [filtersOpen, setFiltersOpen] = useState(false);
  const [activeTab, setActiveTab] = useState<string>('direct');
  const [useTransitV2, setUseTransitV2] = useState(false);
  const [autoTransitMode, setAutoTransitMode] = useState(false);
  const [transitAttempted, setTransitAttempted] = useState(false);

  // Compare feature
  const [compareMode, setCompareMode] = useState(false);
  const [compareIds, setCompareIds] = useState<number[]>([]);
  const [compareDrawerOpen, setCompareDrawerOpen] = useState(false);

  const abortRef = React.useRef<AbortController | null>(null);
  const autoSearchedRef = React.useRef<string | false>(false);

  // 从 URL 读取搜索参数，确保客服跳转或浏览器回退时 SearchBar 能同步预填
  const { urlFrom, urlTo, urlDate } = useMemo(() => ({
    urlFrom: urlParams.get('from') || undefined,
    urlTo: urlParams.get('to') || undefined,
    urlDate: urlParams.get('date') || undefined,
  }), [urlParams]);

  useEffect(() => { document.title = formatPageTitle(t('search.pageTitle')); }, [t]);

  useEffect(() => {
    if (isLoggedIn) getSearchHistory().then(r => { if (r.code === 200) setSearchHistory(r.data); }).catch(err => { logger.error('Failed to load search history', err); });
  }, [isLoggedIn]);

  // Classify error for user-friendly i18n messages
  const classifySearchError = useCallback((err: unknown): string => {
    if (typeof err !== 'object' || err === null) return t('search.errorUnknown');
    const error = err as { code?: string; message?: string; response?: { status?: number; data?: { message?: string } } };
    if (error.code === 'ECONNABORTED' || error.message?.includes('timeout')) return t('search.errorTimeout');
    if (error.response?.status && error.response.status >= 500) return t('search.errorServer');
    if (!error.response) return t('search.errorNetwork');
    return error.response.data?.message || t('search.errorUnknown');
  }, [t]);

  const doSearch = useCallback(async (params: SearchParams & { via?: string }, filters: FilterParams = {}, pageNum: number = 1) => {
    if (abortRef.current) abortRef.current.abort();
    const controller = new AbortController(); abortRef.current = controller;
    const { signal } = controller;
    setError(null); setLoading(true); setSearched(true); setPage(pageNum); setActiveTab('direct'); setTransitAttempted(false);
    // Honour an AI budget for transit results too, so a ¥500-budget search does not
    // silently default to over-budget transfer itineraries when there are no direct flights.
    const budget = params.maxPrice;
    const withinBudget = (list: TransitV2Result[]) =>
      budget != null ? list.filter((x) => (x.totalPrice ?? 0) <= budget) : list;

    try {
      if (params.via) {
        setCalendarData([]);
        setUseTransitV2(true); setAutoTransitMode(false); setActiveTab('transit');
        const result = await searchTransitV2(params.from!, params.to!, params.date, params.via);
        if (signal.aborted) return;
        if (result.code === 200) { setTransitV2Results(withinBudget(result.data)); setFlights([]); setTotal(0); }
        else { setError(result.message || t('search.errorUnknown')); setTransitV2Results([]); setFlights([]); setTotal(0); }
      } else if (params.autoTransit) {
        setAutoTransitMode(true); setUseTransitV2(false); setActiveTab('direct');
        const [result, transitResult, calRes] = await Promise.all([
          searchFlights(buildSearchPayload(params, filters, pageNum)),
          params.from && params.to ? searchAutoTransit(params.from, params.to, params.date).catch(() => null) : Promise.resolve(null),
          params.from && params.to ? getPriceCalendar(params.from, params.to, PRICE_CALENDAR_DAYS).catch(() => null) : Promise.resolve(null),
        ]);
        if (signal.aborted) return;
        if (result.code === 200) { setFlights(result.data.content); setTotal(result.data.total); } else { setError(result.message || t('search.errorUnknown')); setFlights([]); setTotal(0); }
        if (transitResult && transitResult.code === 200) setTransitV2Results(withinBudget(transitResult.data)); else setTransitV2Results([]);
        if (calRes && calRes.code === 200) setCalendarData(calRes.data); else setCalendarData([]);
      } else {
        setUseTransitV2(false); setAutoTransitMode(false); setTransitV2Results([]);
        const [result, calRes] = await Promise.all([
          searchFlights(buildSearchPayload(params, filters, pageNum)),
          params.from && params.to ? getPriceCalendar(params.from, params.to, PRICE_CALENDAR_DAYS).catch(() => null) : Promise.resolve(null),
        ]);
        if (signal.aborted) return;
        const directFlights = result.code === 200 ? result.data.content : [];
        const directTotal = result.code === 200 ? result.data.total : 0;
        if (result.code !== 200) { setError(result.message || t('search.errorUnknown')); setFlights([]); setTotal(0); }
        else { setFlights(directFlights); setTotal(directTotal); }
        if (calRes && calRes.code === 200) setCalendarData(calRes.data); else setCalendarData([]);

        // 按需航班生成已移除：当直飞结果为空且具备起降机场时，自动调用中转搜索为用户推荐中转方案
        if (directTotal === 0 && params.from && params.to) {
          const transitResult = await searchAutoTransit(params.from, params.to, params.date).catch(() => null);
          if (signal.aborted) return;
          const transitOptions = transitResult && transitResult.code === 200 && transitResult.data
            ? withinBudget(transitResult.data as unknown as TransitV2Result[])
            : [];
          if (transitOptions.length > 0) {
            setTransitV2Results(transitOptions);
            setAutoTransitMode(true);
            setActiveTab('transit');
          } else {
            setTransitV2Results([]);
            setTransitAttempted(true);
          }
        }
      }
    } catch (err) {
      if (signal.aborted) return;
      setError(classifySearchError(err));
      setFlights([]); setTransitV2Results([]); setTotal(0);
    } finally { if (!signal.aborted) setLoading(false); }
  }, [classifySearchError, t]);

  const handleCancel = useCallback(() => {
    if (abortRef.current) { abortRef.current.abort(); abortRef.current = null; }
    setLoading(false); setError(null);
  }, []);

  const handleSearch = useCallback((params: SearchParams) => {
    const query: Record<string, string> = {};
    if (params.from) query.from = params.from;
    if (params.to) query.to = params.to;
    if (params.date) query.date = params.date;
    if (params.flightNo) query.flightNo = params.flightNo;
    if (params.autoTransit) query.autoTransit = 'true';
    if (params.via) query.via = params.via;
    // Carry the AI budget through the URL. Otherwise the URL-driven re-search
    // effect below fires with a maxPrice-less param object and overwrites the
    // budgeted query, so the list kept showing over-budget flights.
    if (params.maxPrice != null) query.maxPrice = String(params.maxPrice);
    setUrlSearchParams(query);
    setSearchParams(params);
    doSearch(params, filterParams);
  }, [filterParams, doSearch, setUrlSearchParams]);
  const handleFilterChange = useCallback((filters: FilterParams) => { setFilterParams(filters); if (searchParams) doSearch(searchParams, filters); }, [searchParams, doSearch]);
  const handleCalendarDateSelect = useCallback((date: string) => { if (searchParams) handleSearch({ ...searchParams, date }); }, [searchParams, handleSearch]);
  // 服务端分页：翻页时带新 page 重新请求后端（page 为 antd 1-based）
  const handlePageChange = useCallback((newPage: number) => { if (searchParams) doSearch(searchParams, filterParams, newPage); }, [searchParams, filterParams, doSearch]);

  useEffect(() => {
    const from = urlParams.get('from'); const to = urlParams.get('to'); const date = urlParams.get('date'); const flightNoParam = urlParams.get('flightNo'); const autoTransitParam = urlParams.get('autoTransit'); const viaParam = urlParams.get('via'); const maxPriceParam = urlParams.get('maxPrice');
    // Build a key from URL params so we re-trigger even when the component
    // stays mounted (e.g., React Router client-side navigation changes the URL).
    const key = `${from || ''}|${to || ''}|${date || ''}|${flightNoParam || ''}|${autoTransitParam || ''}|${viaParam || ''}|${maxPriceParam || ''}`;
    if (autoSearchedRef.current === key) return; // already searched this combo
    // Require a complete, valid route: both cities present and distinct.
    if (from && to && from !== to) {
      autoSearchedRef.current = key;
      // Record this route for the home page personalized recommendations
      if (from && to) {
        recordRecentView({ from, to });
      }
      const params: SearchParams = { from: from || undefined, to: to || undefined, date: clampToBookingWindow(date || dayjs().add(1, 'day').format('YYYY-MM-DD')), autoTransit: autoTransitParam === 'true', via: viaParam || undefined, maxPrice: maxPriceParam ? Number(maxPriceParam) : undefined };
      setSearchParams(params); doSearch(params, filterParams);
    } else if (flightNoParam) {
      autoSearchedRef.current = key;
      const params: SearchParams = { flightNo: flightNoParam, date: clampToBookingWindow(date || dayjs().add(1, 'day').format('YYYY-MM-DD')) };
      setFlightNo(flightNoParam);
      setSearchParams(params); doSearch(params, filterParams);
    }
  }, [urlParams, doSearch, filterParams]);

  const handleFlightNoSearch = () => {
    if (!flightNo.trim()) return;
    const params: SearchParams = { flightNo: flightNo.trim(), date: '' };
    setSearchParams(params); doSearch(params, filterParams);
  };

  const handleQuickRoute = (from: string, to: string) => {
    const date = dayjs().add(1, 'day').format('YYYY-MM-DD');
    const params: SearchParams = { date, from, to };
    setUrlSearchParams({ from, to, date });
    setSearchParams(params);
    doSearch(params, filterParams);
  };

  // Compare feature handlers
  const MAX_COMPARE = 3;
  const handleCompareToggle = (flight: FlightVO, checked: boolean) => {
    setCompareIds(prev => {
      if (checked) {
        if (prev.includes(flight.id)) return prev;
        if (prev.length >= MAX_COMPARE) {
          message.warning(t('search.maxCompareReached', { max: MAX_COMPARE }));
          return prev;
        }
        return [...prev, flight.id];
      }
      return prev.filter(id => id !== flight.id);
    });
  };

  const handleCompareRemove = (id: number) => {
    setCompareIds(prev => prev.filter(x => x !== id));
  };

  const handleToggleCompareMode = (val: boolean) => {
    setCompareMode(val);
    if (!val) setCompareIds([]);
  };

  const handleOpenCompare = () => {
    if (compareIds.length < 2) {
      message.warning(t('search.minCompareHint'));
      return;
    }
    setCompareDrawerOpen(true);
  };

  const compareFlights = flights.filter(f => compareIds.includes(f.id));

  return (
    <div className={styles.page}>
      <AnimatePresence mode="wait">
        {!searched ? (
          <motion.div key="hero" variants={motionVariants.slideDown} initial="initial" animate="animate" exit="exit">
            <div className={styles.heroSection}>
              <Title level={1} className={styles.heroTitle}>{t('search.heroTitle')}</Title>
              <Text className={styles.heroSubtitle}>{t('search.heroSubtitle')}</Text>
              <SearchBar onSearch={handleSearch} selectedDate={urlDate} initialFrom={urlFrom} initialTo={urlTo} onSmartResult={setAiResult} smartResult={aiResult} />
              <div className={styles.flightNoSearch}>
                <Input id="flight-no-search" name="flightNo" autoComplete="off" placeholder={t('search.flightNoPlaceholder')} value={flightNo} onChange={e => setFlightNo(e.target.value)} onPressEnter={handleFlightNoSearch} aria-label={t('search.flightNoPlaceholder')} prefix={<SearchOutlined />} />
                <Button onClick={handleFlightNoSearch}>{t('search.query')}</Button>
              </div>
            </div>
            {isLoggedIn && searchHistory.length > 0 && (
              <div className={styles.history}>
                <Text>{t('search.recentSearches')}</Text>
                <Space wrap>
                  {searchHistory.map((h, i) => (
                    <button type="button" key={i} onClick={() => handleQuickRoute(h.from, h.to)}>
                      {h.from} → {h.to}
                    </button>
                  ))}
                </Space>
              </div>
            )}

          </motion.div>
        ) : (
          <motion.div key="results" variants={motionVariants.fadeIn} initial="initial" animate="animate" exit="exit">
            <SearchBar onSearch={handleSearch} selectedDate={urlDate} initialFrom={urlFrom} initialTo={urlTo} onSmartResult={setAiResult} smartResult={aiResult} />

            {error && (
              <Alert type="error" message={error} showIcon closable
                action={<Button size="small" type="primary" onClick={() => searchParams && doSearch(searchParams, filterParams)}>{t('search.retrySearch')}</Button>}
                style={{ marginBottom: 16 }}
                onClose={() => setError(null)} />
            )}

            {useTransitV2 && transitV2Results.length > 0 && flights.length === 0 ? (
              <div><Text>{t('search.transitResultCount', { count: transitV2Results.length })}</Text>
                {transitV2Results.map((item, idx) => <TransitTimeline key={idx} segments={item.segments} totalDurationMinutes={item.totalDurationMinutes} connectionMinutes={item.connectionMinutes} totalPrice={item.totalPrice} transitCity={item.transitCity} transitAirport={item.transitAirport} directPrice={item.directPrice ?? null} priceDifference={item.priceDifference ?? null} isCheaperThanDirect={item.isCheaperThanDirect} hasDirectFlight={item.hasDirectFlight} luggageInfo={item.luggageInfo} />)}
              </div>
            ) : (
              <>
                {!error && <FareWeek data={calendarData} loading={loading} onDateSelect={handleCalendarDateSelect} selectedDate={searchParams?.date} />}
                {!error && <Row gutter={24}>
                  <Col xs={24} lg={7}>
                    <Button block className={styles.filterToggle} aria-expanded={filtersOpen} aria-controls="flight-filters"
                      onClick={() => setFiltersOpen(open => !open)}>{t('tripFinder.options')}</Button>
                    <div id="flight-filters" className={filtersOpen ? undefined : styles.closedFilters}>
                      <FlightFilter onChange={handleFilterChange} />
                    </div>
                  </Col>
                  <Col xs={24} lg={17} className={styles.resultsArea}>
                    <AnimatePresence mode="wait">
                      {loading ? (
                        <motion.div key="loading" variants={motionVariants.fadeIn} initial="initial" animate="animate" exit="exit">
                          {/* 加载态至少占满一屏：否则页脚在首屏可见，结果渲染时被推出视口会记一次布局位移 */}
                          <div style={{ padding: '24px 0', minHeight: 'calc(100vh - 200px)' }}>
                            <ListSkeleton rows={5} />
                            <div style={{ textAlign: 'center', marginTop: 16 }}>
                              <Button type="link" onClick={handleCancel}>{t('search.cancelSearch')}</Button>
                            </div>
                          </div>
                        </motion.div>
                      ) : flights.length === 0 && !error && !(autoTransitMode && transitV2Results.length > 0) ? (
                        <motion.div key="empty" variants={motionVariants.fadeIn} initial="initial" animate="animate" exit="exit" className={styles.emptyState}>
                          <EmptyState
                            title={t('search.noFlightsFound')}
                            description={
                              searchParams?.maxPrice != null
                                ? t('search.emptyGuidanceBudget', { budget: searchParams.maxPrice })
                                : transitAttempted
                                  ? t('search.emptyGuidanceNoTransit')
                                  : t('search.emptyGuidance')
                            }
                          />
                          <Space style={{ marginTop: 16, justifyContent: 'center' }}>
                            {searchParams?.date && (
                              <Button onClick={() => {
                                const d = dayjs(searchParams.date);
                                handleSearch({ ...searchParams, date: d.subtract(3, 'day').format('YYYY-MM-DD'), flexible: true, dateRange: 3 });
                              }}>{t('search.emptyTryNearbyDates')}</Button>
                            )}
                            {!searchParams?.autoTransit && !transitAttempted && searchParams?.from && searchParams?.to && (
                              <Button type="primary" onClick={() => handleSearch({ ...searchParams, autoTransit: true })}>{t('search.emptyTryTransit')}</Button>
                            )}
                          </Space>
                        </motion.div>
                      ) : (
                        <motion.div key="results" variants={motionVariants.stagger} initial="initial" animate="animate">
                          {autoTransitMode && transitV2Results.length > 0 ? (
                            <Tabs activeKey={activeTab} onChange={setActiveTab} items={[
                              { key: 'direct', label: `${t('search.directFlights')} (${flights.length})`, children: flights.length === 0 ? <EmptyState title={t('search.noDirectFlights')} /> : <>
                                <div className={styles.resultsHeader}>
                                  <Text>{t('search.directResultCount', { count: total })}</Text>
                                  <CompareToolbar
                                    compareMode={compareMode}
                                    onToggleCompareMode={handleToggleCompareMode}
                                    compareCount={compareIds.length}
                                    onOpenCompare={handleOpenCompare}
                                  />
                                </div>
                                <AnimatePresence>{flights.map(f => <FlightCard
                                  key={f.id}
                                  flight={f}
                                  compareMode={compareMode}
                                  compareSelected={compareIds.includes(f.id)}
                                  compareDisabled={!compareIds.includes(f.id) && compareIds.length >= MAX_COMPARE}
                                  onCompareToggle={handleCompareToggle}
                                />)}</AnimatePresence>
                                {total > pageSize && <Pagination current={page} total={total} pageSize={pageSize} itemRender={pageItemRender} onChange={handlePageChange} />}
                              </> },
                              { key: 'transit', label: `${t('search.transitPlans')} (${transitV2Results.length})`, children: transitV2Results.map((item, idx) => <TransitTimeline key={idx} segments={item.segments} totalDurationMinutes={item.totalDurationMinutes} connectionMinutes={item.connectionMinutes} totalPrice={item.totalPrice} transitCity={item.transitCity} transitAirport={item.transitAirport} directPrice={item.directPrice ?? null} priceDifference={item.priceDifference ?? null} isCheaperThanDirect={item.isCheaperThanDirect} hasDirectFlight={item.hasDirectFlight} luggageInfo={item.luggageInfo} />) },
                            ]} />
                          ) : (
                            <>
                              <div className={styles.resultsHeader}>
                                <Text>{t('search.directResultCount', { count: total })}</Text>
                                <CompareToolbar
                                  compareMode={compareMode}
                                  onToggleCompareMode={handleToggleCompareMode}
                                  compareCount={compareIds.length}
                                  onOpenCompare={handleOpenCompare}
                                />
                              </div>
                              <AnimatePresence>{flights.map(f => <FlightCard
                                key={f.id}
                                flight={f}
                                compareMode={compareMode}
                                compareSelected={compareIds.includes(f.id)}
                                compareDisabled={!compareIds.includes(f.id) && compareIds.length >= MAX_COMPARE}
                                onCompareToggle={handleCompareToggle}
                              />)}</AnimatePresence>
                              {total > pageSize && <Pagination current={page} total={total} pageSize={pageSize} itemRender={pageItemRender} onChange={handlePageChange} />}
                            </>
                          )}
                        </motion.div>
                      )}
                    </AnimatePresence>
                  </Col>
                </Row>}
              </>
            )}
          </motion.div>
        )}
      </AnimatePresence>
      <FlightCompare
        visible={compareDrawerOpen}
        flights={compareFlights}
        onClose={() => setCompareDrawerOpen(false)}
        onRemove={handleCompareRemove}
      />
      {searched && (
        <div style={{ textAlign: 'center', padding: '32px 0 16px', color: '#64748B', fontSize: 12, borderTop: '1px solid #E2E8F0', marginTop: 32 }}>
          <span>{t('pageFooter.slogan', { defaultValue: '合作航司直供 · 24小时内免费退改 · 数据加密传输 · 7×24小时客服' })}</span>
        </div>
      )}
    </div>
  );
};

export default FlightSearchPage;

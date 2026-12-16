import React, { useCallback, useEffect, useState } from 'react';
import {
  Card,
  Row,
  Col,
  Button,
  Switch,
  Space,
  Segmented,
  Progress,
  Tag,
  Spin,
} from 'antd';
import {
  ReloadOutlined,
  DashboardOutlined,
  MoneyCollectOutlined,
  ShoppingCartOutlined,
  RocketOutlined,
  TeamOutlined,
  CustomerServiceOutlined,
  RollbackOutlined,
  ExclamationCircleOutlined,
  HistoryOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { TFunction } from 'i18next';
import { useNavigate } from 'react-router-dom';
import {
  ResponsiveContainer,
  ComposedChart,
  Line,
  XAxis,
  YAxis,
  CartesianGrid,
  Tooltip as ReTooltip,
  Legend,
} from 'recharts';
import { useAutoRefresh } from '../../hooks/useAutoRefresh';
import { useDocumentTitle } from '../../hooks/useDocumentTitle';
import RealtimeKpiCard from '../../components/RealtimeKpiCard';
import LoadingSpinner from '../../components/LoadingSpinner';
import EmptyState from '../../components/EmptyState';
import { logger } from '../../utils/logger';
import {
  getOverview,
  getOverviewTrend,
  getOverviewRanking,
  type OverviewStatsVO,
  type OverviewTrendItem,
  type OverviewRankingItem,
  type OverviewRankingMetric,
} from '../../api/admin';
import AdminPageHeader from '../../components/AdminPageHeader';
import { chartColors } from '../../theme';
import styles from './OverviewDashboard.module.css';

const REFRESH_INTERVAL_MS = 60_000; // 60s

// Build a caption showing the change percentage vs yesterday.
const buildTrendCaption = (t: TFunction, changePct: number | undefined): string | undefined => {
  if (changePct === undefined || changePct === null || Number.isNaN(changePct)) return undefined;
  const arrow = changePct >= 0 ? '↑' : '↓';
  return `${arrow}${Math.abs(changePct).toFixed(1)}% ${t('admin.overview.vsYesterday', { defaultValue: 'vs 昨日' })}`;
};

// Rank badge class based on position (1-3 special, rest normal).
const getRankBadgeClass = (idx: number): string => {
  if (idx === 0) return styles.rankGold;
  if (idx === 1) return styles.rankSilver;
  if (idx === 2) return styles.rankBronze;
  return styles.rankNormal;
};

const OverviewDashboard: React.FC = () => {
  const { t } = useTranslation();
  useDocumentTitle('admin.overview.pageTitle', '运营总览 - FlyBook');
  const navigate = useNavigate();
  const [autoEnabled, setAutoEnabled] = useState<boolean>(true);

  // ── Overview KPIs (auto-refreshed) ────────────────────────────────────────
  const fetcher = useCallback(async (): Promise<OverviewStatsVO> => {
    return await getOverview();
  }, []);

  const { data, loading, refresh, setEnabled } = useAutoRefresh<OverviewStatsVO>(fetcher, {
    intervalMs: REFRESH_INTERVAL_MS,
    enabled: autoEnabled,
  });

  const handleToggle = useCallback(
    (next: boolean) => {
      setAutoEnabled(next);
      setEnabled(next);
    },
    [setEnabled],
  );

  const handleManualRefresh = useCallback(() => {
    refresh();
  }, [refresh]);

  // ── Trend chart (independent fetch based on days) ─────────────────────────
  const [trendDays, setTrendDays] = useState<number>(7);
  const [trendData, setTrendData] = useState<OverviewTrendItem[]>([]);
  const [trendLoading, setTrendLoading] = useState<boolean>(false);

  useEffect(() => {
    let cancelled = false;
    const fetchTrend = async () => {
      setTrendLoading(true);
      try {
        const res = await getOverviewTrend(trendDays);
        if (!cancelled) {
          setTrendData(res?.items || []);
        }
      } catch (err) {
        logger.error('Failed to fetch overview trend', err instanceof Error ? err : undefined);
        if (!cancelled) setTrendData([]);
      } finally {
        if (!cancelled) setTrendLoading(false);
      }
    };
    fetchTrend();
    return () => {
      cancelled = true;
    };
  }, [trendDays]);

  // ── Route ranking (independent fetch based on metric) ─────────────────────
  const [routeData, setRouteData] = useState<OverviewRankingItem[]>([]);
  const [routeMetric, setRouteMetric] = useState<OverviewRankingMetric>('orderCount');
  const [routeLoading, setRouteLoading] = useState<boolean>(false);

  useEffect(() => {
    let cancelled = false;
    const fetchRoute = async () => {
      setRouteLoading(true);
      try {
        const res = await getOverviewRanking('route', routeMetric, 10);
        if (!cancelled) {
          setRouteData(res?.items || []);
        }
      } catch (err) {
        logger.error('Failed to fetch route ranking', err instanceof Error ? err : undefined);
        if (!cancelled) setRouteData([]);
      } finally {
        if (!cancelled) setRouteLoading(false);
      }
    };
    fetchRoute();
    return () => {
      cancelled = true;
    };
  }, [routeMetric]);

  // ── Airline ranking (independent fetch based on metric) ───────────────────
  const [airlineData, setAirlineData] = useState<OverviewRankingItem[]>([]);
  const [airlineMetric, setAirlineMetric] = useState<OverviewRankingMetric>('orderCount');
  const [airlineLoading, setAirlineLoading] = useState<boolean>(false);

  useEffect(() => {
    let cancelled = false;
    const fetchAirline = async () => {
      setAirlineLoading(true);
      try {
        const res = await getOverviewRanking('airline', airlineMetric, 10);
        if (!cancelled) {
          setAirlineData(res?.items || []);
        }
      } catch (err) {
        logger.error('Failed to fetch airline ranking', err instanceof Error ? err : undefined);
        if (!cancelled) setAirlineData([]);
      } finally {
        if (!cancelled) setAirlineLoading(false);
      }
    };
    fetchAirline();
    return () => {
      cancelled = true;
    };
  }, [airlineMetric]);

  // ── Derived stats ─────────────────────────────────────────────────────────
  const revenue = data?.revenue;
  const order = data?.order;
  const flight = data?.flight;
  const user = data?.user;
  const afterSales = data?.afterSales;

  const formatYuan = (n: number) => `¥${n.toLocaleString()}`;
  const formatPercent = (n: number) => `${n}%`;

  // Render a ranking list item.
  const renderRankingItem = (item: OverviewRankingItem, idx: number, metric: OverviewRankingMetric) => {
    const valueText =
      metric === 'orderCount'
        ? t('admin.overview.countSuffix', { count: item.orderCount, defaultValue: '{{count}} 单' })
        : `¥${item.revenue.toLocaleString()}`;
    return (
      <div key={`${item.name}-${idx}`} className={styles.rankingItem}>
        <div className={`${styles.rankBadge} ${getRankBadgeClass(idx)}`}>{idx + 1}</div>
        <div className={styles.rankingName} title={item.name}>
          {item.name}
        </div>
        <div className={styles.rankingProgress}>
          <Progress
            percent={Number(item.percentage?.toFixed(1) ?? 0)}
            size="small"
            aria-label={t('admin.overview.rankingAria', {
              name: item.name,
              percent: Number(item.percentage?.toFixed(1) ?? 0),
              defaultValue: `${item.name} 占比 ${Number(item.percentage?.toFixed(1) ?? 0)}%`,
            })}
          />
        </div>
        <div className={styles.rankingValue}>{valueText}</div>
      </div>
    );
  };

  // Render a todo card.
  const renderTodoCard = (
    icon: React.ReactNode,
    title: string,
    count: number,
    navigateTo: string,
    dangerColor: 'amber' | 'red' = 'amber',
  ) => {
    const tagColor = count > 0 ? dangerColor : 'green';
    return (
      <Col xs={12} sm={6} key={title}>
        <Card
          hoverable
          size="small"
          className={styles.todoCard}
          onClick={() => navigate(navigateTo)}
        >
          <div className={styles.todoHeader}>
            <span className={styles.todoIcon}>{icon}</span>
            <span className={styles.todoTitle}>{title}</span>
          </div>
          <div className={styles.todoValue}>
            <Tag color={tagColor} style={{ fontSize: 16, padding: '2px 12px' }}>
              {count}
            </Tag>
          </div>
          <div className={styles.todoFooter}>{t('admin.overview.clickToView', { defaultValue: '点击查看 →' })}</div>
        </Card>
      </Col>
    );
  };

  return (
    <div className={styles.container} role="region" aria-label={t('admin.overview.regionAria', { defaultValue: '运营总览看板' })}>
      {/* ── Page Header ─────────────────────────────────────────────────── */}
      <AdminPageHeader
        icon={<DashboardOutlined aria-hidden="true" />}
        title={t('admin.overview.title', { defaultValue: '运营总览' })}
        subtitle={t('admin.overview.subtitle', { defaultValue: '跨模块汇总关键 KPI 与趋势' })}
        eyebrow={t('admin.overview.eyebrow', { defaultValue: 'Command Center' })}
        extra={
          <>
            <span className={styles.autoRefreshLabel}>{t('admin.overview.autoRefresh', { defaultValue: '自动刷新' })}</span>
            <Switch
              checked={autoEnabled}
              onChange={handleToggle}
              aria-label={t('admin.overview.autoRefresh', { defaultValue: '自动刷新' })}
            />
            <Button
              icon={<ReloadOutlined />}
              onClick={handleManualRefresh}
              loading={loading}
              ghost
            >
              {t('admin.overview.refresh', { defaultValue: '刷新' })}
            </Button>
          </>
        }
      />

      {loading && !data ? (
        <LoadingSpinner tip={t('admin.overview.loading', { defaultValue: '加载中...' })} />
      ) : data ? (
        <>
          {/* ── KPI Matrix (5 rows × 4 cols) ─────────────────────────────── */}
          <div className={styles.kpiSection}>
            {/* 收入行 */}
            <Row gutter={[16, 16]} className={styles.kpiRow}>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiTodayRevenue', { defaultValue: '今日收入' })}
                  value={revenue?.todayRevenue ?? 0}
                  icon={<MoneyCollectOutlined />}
                  color="green"
                  format={formatYuan}
                  caption={buildTrendCaption(t, revenue?.revenueChangePct)}
                  loading={loading}
                />
              </Col>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiTotalRevenue', { defaultValue: '总营收' })}
                  value={revenue?.totalRevenue ?? 0}
                  icon={<MoneyCollectOutlined />}
                  color="blue"
                  format={formatYuan}
                  loading={loading}
                />
              </Col>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiWeeklyRevenue', { defaultValue: '周收入' })}
                  value={revenue?.weeklyRevenue ?? 0}
                  icon={<MoneyCollectOutlined />}
                  color="cyan"
                  format={formatYuan}
                  loading={loading}
                />
              </Col>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiMonthlyRevenue', { defaultValue: '月收入' })}
                  value={revenue?.monthlyRevenue ?? 0}
                  icon={<MoneyCollectOutlined />}
                  color="purple"
                  format={formatYuan}
                  loading={loading}
                />
              </Col>
            </Row>

            {/* 订单行 */}
            <Row gutter={[16, 16]} className={styles.kpiRow}>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiTodayOrders', { defaultValue: '今日订单' })}
                  value={order?.todayOrders ?? 0}
                  icon={<ShoppingCartOutlined />}
                  color="green"
                  caption={buildTrendCaption(t, order?.ordersChangePct)}
                  loading={loading}
                />
              </Col>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiTotalOrders', { defaultValue: '总订单' })}
                  value={order?.totalOrders ?? 0}
                  icon={<ShoppingCartOutlined />}
                  color="blue"
                  loading={loading}
                />
              </Col>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiPaidRate', { defaultValue: '支付率' })}
                  value={order?.paidOrderRate ?? 0}
                  icon={<ShoppingCartOutlined />}
                  color="amber"
                  format={formatPercent}
                  loading={loading}
                />
              </Col>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiAbnormalOrders', { defaultValue: '异常订单' })}
                  value={order?.abnormalOrderCount ?? 0}
                  icon={<ShoppingCartOutlined />}
                  color="red"
                  betterDirection="down"
                  loading={loading}
                />
              </Col>
            </Row>

            {/* 航班行 */}
            <Row gutter={[16, 16]} className={styles.kpiRow}>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiTodayFlights', { defaultValue: '今日航班' })}
                  value={flight?.todayFlights ?? 0}
                  icon={<RocketOutlined />}
                  color="blue"
                  loading={loading}
                />
              </Col>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiActiveFlights', { defaultValue: '活跃航班' })}
                  value={flight?.totalActiveFlights ?? 0}
                  icon={<RocketOutlined />}
                  color="cyan"
                  loading={loading}
                />
              </Col>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiCoverage', { defaultValue: '覆盖率' })}
                  value={flight?.coveragePct ?? 0}
                  icon={<RocketOutlined />}
                  color="green"
                  format={formatPercent}
                  loading={loading}
                />
              </Col>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiPendingArchive', { defaultValue: '待归档' })}
                  value={flight?.pendingArchiveCount ?? 0}
                  icon={<RocketOutlined />}
                  color="amber"
                  betterDirection="down"
                  loading={loading}
                />
              </Col>
            </Row>

            {/* 用户行 */}
            <Row gutter={[16, 16]} className={styles.kpiRow}>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiTotalUsers', { defaultValue: '总用户' })}
                  value={user?.totalUsers ?? 0}
                  icon={<TeamOutlined />}
                  color="blue"
                  loading={loading}
                />
              </Col>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiTodayNew', { defaultValue: '今日新增' })}
                  value={user?.todayNewUsers ?? 0}
                  icon={<TeamOutlined />}
                  color="green"
                  loading={loading}
                />
              </Col>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiWeeklyNew', { defaultValue: '周新增' })}
                  value={user?.weeklyNewUsers ?? 0}
                  icon={<TeamOutlined />}
                  color="cyan"
                  loading={loading}
                />
              </Col>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiActiveUsers', { defaultValue: '活跃用户' })}
                  value={user?.activeUsers7d ?? 0}
                  icon={<TeamOutlined />}
                  color="purple"
                  loading={loading}
                />
              </Col>
            </Row>

            {/* 售后行 */}
            <Row gutter={[16, 16]} className={styles.kpiRow}>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiPendingRefund', { defaultValue: '待审退款' })}
                  value={afterSales?.pendingRefundCount ?? 0}
                  icon={<CustomerServiceOutlined />}
                  color="amber"
                  betterDirection="down"
                  loading={loading}
                />
              </Col>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiTodayRefund', { defaultValue: '今日退款' })}
                  value={afterSales?.todayRefundAmount ?? 0}
                  icon={<RollbackOutlined />}
                  color="red"
                  format={formatYuan}
                  loading={loading}
                />
              </Col>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiRefundRate', { defaultValue: '退款率' })}
                  value={afterSales?.refundApprovalRate ?? 0}
                  icon={<CustomerServiceOutlined />}
                  color="green"
                  format={formatPercent}
                  loading={loading}
                />
              </Col>
              <Col xs={24} sm={12} md={6}>
                <RealtimeKpiCard
                  title={t('admin.overview.kpiPendingChange', { defaultValue: '待审改签' })}
                  value={afterSales?.pendingChangeCount ?? 0}
                  icon={<CustomerServiceOutlined />}
                  color="amber"
                  betterDirection="down"
                  loading={loading}
                />
              </Col>
            </Row>
          </div>

          {/* ── Multi-dimension Trend Chart ──────────────────────────────── */}
          <Row gutter={[16, 16]} style={{ marginBottom: 16 }}>
            <Col xs={24}>
              <Card
                title={
                  <Space>
                    <DashboardOutlined style={{ color: '#4F46E5' }} aria-hidden="true" />
                    {t('admin.overview.trendTitle', { defaultValue: '多维趋势对比' })}
                  </Space>
                }
                className={styles.sectionCard}
                extra={
                  <Segmented
                    value={trendDays}
                    onChange={(value) => setTrendDays(Number(value))}
                    options={[
                      { label: t('admin.overview.daysSuffix', { count: 7, defaultValue: '{{count}}日' }), value: 7 },
                      { label: t('admin.overview.daysSuffix', { count: 14, defaultValue: '{{count}}日' }), value: 14 },
                      { label: t('admin.overview.daysSuffix', { count: 30, defaultValue: '{{count}}日' }), value: 30 },
                    ]}
                    size="small"
                  />
                }
              >
                {trendLoading && trendData.length === 0 ? (
                  <Spin size="large" className={styles.centerSpin} />
                ) : trendData.length > 0 ? (
                  <div className={styles.chartContainer}>
                    <ResponsiveContainer width="100%" height="100%">
                      <ComposedChart
                        data={trendData}
                        margin={{ top: 16, right: 16, bottom: 8, left: 8 }}
                      >
                        <CartesianGrid strokeDasharray="3 3" />
                        <XAxis dataKey="date" tick={{ fontSize: 12 }} />
                        <YAxis
                          yAxisId="left"
                          tick={{ fontSize: 12 }}
                          label={{
                            value: t('admin.overview.axisRevenue', { defaultValue: '收入(¥)' }),
                            angle: -90,
                            position: 'insideLeft',
                            style: { fontSize: 12 },
                          }}
                        />
                        <YAxis
                          yAxisId="right"
                          orientation="right"
                          tick={{ fontSize: 12 }}
                          label={{
                            value: t('admin.overview.axisCount', { defaultValue: '数量' }),
                            angle: 90,
                            position: 'insideRight',
                            style: { fontSize: 12 },
                          }}
                        />
                        <ReTooltip />
                        <Legend />
                        <Line
                          yAxisId="left"
                          type="monotone"
                          dataKey="revenue"
                          stroke={chartColors.indigo}
                          name={t('admin.overview.axisRevenue', { defaultValue: '收入(¥)' })}
                          strokeWidth={2}
                          dot={{ r: 3 }}
                        />
                        <Line
                          yAxisId="right"
                          type="monotone"
                          dataKey="orders"
                          stroke={chartColors.sky}
                          name={t('admin.overview.metricOrders', { defaultValue: '订单数' })}
                          strokeWidth={2}
                          dot={{ r: 3 }}
                        />
                        <Line
                          yAxisId="right"
                          type="monotone"
                          dataKey="newUsers"
                          stroke={chartColors.amber}
                          name={t('admin.overview.newUsers', { defaultValue: '新增用户' })}
                          strokeWidth={2}
                          dot={{ r: 3 }}
                        />
                        <Line
                          yAxisId="right"
                          type="monotone"
                          dataKey="flights"
                          stroke={chartColors.emerald}
                          name={t('admin.overview.metricFlights', { defaultValue: '航班数' })}
                          strokeWidth={2}
                          dot={{ r: 3 }}
                        />
                      </ComposedChart>
                    </ResponsiveContainer>
                  </div>
                ) : (
                  <div className={styles.emptyText}>{t('admin.overview.noTrendData', { defaultValue: '暂无趋势数据' })}</div>
                )}
              </Card>
            </Col>
          </Row>

          {/* ── Ranking Section (Route + Airline) ────────────────────────── */}
          <Row gutter={[16, 16]} style={{ marginBottom: 16 }}>
            <Col xs={24} lg={12}>
              <Card
                title={
                  <Space>
                    <RocketOutlined style={{ color: '#4F46E5' }} aria-hidden="true" />
                    {t('admin.overview.topRoutes', { defaultValue: '热门航线 Top 10' })}
                  </Space>
                }
                className={styles.sectionCard}
                extra={
                  <Segmented
                    value={routeMetric}
                    onChange={(value) => setRouteMetric(value as OverviewRankingMetric)}
                    options={[
                      { label: t('admin.overview.metricOrders', { defaultValue: '订单数' }), value: 'orderCount' },
                      { label: t('admin.overview.metricRevenue', { defaultValue: '收入' }), value: 'revenue' },
                    ]}
                    size="small"
                  />
                }
              >
                {routeLoading && routeData.length === 0 ? (
                  <Spin size="large" className={styles.centerSpin} />
                ) : routeData.length > 0 ? (
                  routeData.map((item, idx) => renderRankingItem(item, idx, routeMetric))
                ) : (
                  <EmptyState
                    title={t('admin.overview.noRouteRankData', { defaultValue: '暂无航线排行数据' })}
                    description={t('admin.overview.noRouteRankDesc', { defaultValue: '当前没有热门航线数据' })}
                  />
                )}
              </Card>
            </Col>
            <Col xs={24} lg={12}>
              <Card
                title={
                  <Space>
                    <RocketOutlined style={{ color: '#722ed1' }} aria-hidden="true" />
                    {t('admin.overview.topAirlines', { defaultValue: '航空公司 Top 10' })}
                  </Space>
                }
                className={styles.sectionCard}
                extra={
                  <Segmented
                    value={airlineMetric}
                    onChange={(value) => setAirlineMetric(value as OverviewRankingMetric)}
                    options={[
                      { label: t('admin.overview.metricOrders', { defaultValue: '订单数' }), value: 'orderCount' },
                      { label: t('admin.overview.metricRevenue', { defaultValue: '收入' }), value: 'revenue' },
                    ]}
                    size="small"
                  />
                }
              >
                {airlineLoading && airlineData.length === 0 ? (
                  <Spin size="large" className={styles.centerSpin} />
                ) : airlineData.length > 0 ? (
                  airlineData.map((item, idx) => renderRankingItem(item, idx, airlineMetric))
                ) : (
                  <EmptyState
                    title={t('admin.overview.noAirlineRankData', { defaultValue: '暂无航空公司排行数据' })}
                    description={t('admin.overview.noAirlineRankDesc', { defaultValue: '当前没有航空公司数据' })}
                  />
                )}
              </Card>
            </Col>
          </Row>

          {/* ── Todo Cards ───────────────────────────────────────────────── */}
          <Row gutter={[16, 16]}>
            <Col xs={24}>
              <Card
                title={
                  <Space>
                    <ExclamationCircleOutlined style={{ color: '#F59E0B' }} aria-hidden="true" />
                    {t('admin.overview.todoTitle', { defaultValue: '待办事项' })}
                  </Space>
                }
                className={styles.sectionCard}
              >
                <Row gutter={[12, 12]}>
                  {renderTodoCard(
                    <CustomerServiceOutlined style={{ color: '#F59E0B' }} />,
                    t('admin.overview.kpiPendingRefund', { defaultValue: '待审退款' }),
                    afterSales?.pendingRefundCount ?? 0,
                    '/admin/after-sales',
                    'amber',
                  )}
                  {renderTodoCard(
                    <ExclamationCircleOutlined style={{ color: '#EF4444' }} />,
                    t('admin.overview.kpiAbnormalOrders', { defaultValue: '异常订单' }),
                    order?.abnormalOrderCount ?? 0,
                    '/admin/orders',
                    'red',
                  )}
                  {renderTodoCard(
                    <HistoryOutlined style={{ color: '#F59E0B' }} />,
                    t('admin.overview.todoPendingArchiveFlights', { defaultValue: '待归档航班' }),
                    flight?.pendingArchiveCount ?? 0,
                    '/admin/flight-ops',
                    'amber',
                  )}
                  {renderTodoCard(
                    <CustomerServiceOutlined style={{ color: '#F59E0B' }} />,
                    t('admin.overview.kpiPendingChange', { defaultValue: '待审改签' }),
                    afterSales?.pendingChangeCount ?? 0,
                    '/admin/after-sales',
                    'amber',
                  )}
                </Row>
              </Card>
            </Col>
          </Row>
        </>
      ) : (
        <EmptyState
          title={t('admin.overview.noOverviewData', { defaultValue: '暂无总览数据' })}
          description={t('admin.overview.noOverviewDataDesc', { defaultValue: '无法加载运营总览数据，请稍后重试' })}
          actionText={t('admin.overview.refresh', { defaultValue: '刷新' })}
          onAction={handleManualRefresh}
        />
      )}
    </div>
  );
};

export default OverviewDashboard;

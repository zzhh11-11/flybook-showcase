import React, { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Button,
  Card,
  Col,
  DatePicker,
  Empty,
  Radio,
  Row,
  Space,
  Spin,
  Table,
  Tabs,
  Tag,
  Typography,
  message,
} from 'antd';
import {
  WalletOutlined,
  DollarOutlined,
  DownloadOutlined,
  PercentageOutlined,
  RollbackOutlined,
  RiseOutlined,
  ShoppingCartOutlined,
  TrophyOutlined,
  UserOutlined,
} from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import {
  Bar,
  BarChart as ReBarChart,
  CartesianGrid,
  Cell,
  ComposedChart,
  Legend,
  Line,
  Pie,
  PieChart as RePieChart,
  ResponsiveContainer,
  Tooltip as ReTooltip,
  XAxis,
  YAxis,
} from 'recharts';
import {
  exportMonthlyReport,
  getFinanceOverview,
  getPaymentChannelStats,
  getReceivablesAging,
  getRefundAnalysis,
  getRevenueByDimension,
  type DisputeOrderItem,
  type FinanceOverviewVO,
  type PaymentChannelStat,
  type PaymentChannelStatsVO,
  type ReceivablesAgingDetail,
  type ReceivablesAgingVO,
  type RefundAnalysisVO,
  type RevenueByDimensionVO,
  type RevenueDimension,
  type RevenueDimensionItem,
  type TopReasonItem,
} from '../../api/admin';
import { logger } from '../../utils/logger';
import { pageItemRender } from '../../utils/pagination';
import AdminPageHeader from '../../components/AdminPageHeader';
import { chartColors } from '../../theme';
import styles from './FinanceDashboard.module.css';
import { formatPageTitle } from '../../hooks/useDocumentTitle';

const { Text } = Typography;

/* 图表扇形色板 —— 采用全站航空色板，替代 recharts 默认的杂乱高饱和色 */
const COLORS = [
  chartColors.indigo,
  chartColors.sky,
  chartColors.amber,
  chartColors.emerald,
  chartColors.purple,
  chartColors.rose,
  chartColors.cyan,
  chartColors.indigo,
  chartColors.sky,
  '#FF6A19',
];

const formatAmount = (n?: number): string =>
  n != null ? `¥${Number(n).toFixed(2)}` : '¥0.00';

const formatPercent = (n?: number): string =>
  n != null ? `${Number(n).toFixed(2)}%` : '0.00%';

const formatDuration = (ms?: number): string => {
  if (ms == null || Number.isNaN(ms)) return '-';
  if (ms < 1000) return `${ms}ms`;
  const s = ms / 1000;
  if (s < 60) return `${s.toFixed(1)}s`;
  const m = Math.floor(s / 60);
  const rest = Math.round(s % 60);
  return `${m}m ${rest}s`;
};

interface KpiCardDescriptor {
  key: string;
  title: string;
  value: string;
  icon: React.ReactNode;
  color: string;
  danger?: boolean;
}

const FinanceDashboard: React.FC = () => {
  const { t } = useTranslation();

  // ── State: overview KPIs ───────────────────────────────────────────────────
  const [overviewData, setOverviewData] = useState<FinanceOverviewVO | null>(null);
  const [overviewLoading, setOverviewLoading] = useState<boolean>(false);

  // ── State: revenue by dimension ────────────────────────────────────────────
  const [dimensionData, setDimensionData] = useState<RevenueDimensionItem[]>([]);
  const [dimensionLoading, setDimensionLoading] = useState<boolean>(false);
  const [activeDimension, setActiveDimension] = useState<RevenueDimension>('route');

  // ── State: global date range ───────────────────────────────────────────────
  const [dateRange, setDateRange] = useState<7 | 30>(30);

  // ── State: refund analysis ─────────────────────────────────────────────────
  const [refundAnalysisData, setRefundAnalysisData] = useState<RefundAnalysisVO | null>(null);
  const [refundLoading, setRefundLoading] = useState<boolean>(false);

  // ── State: payment channels ────────────────────────────────────────────────
  const [paymentChannelData, setPaymentChannelData] = useState<PaymentChannelStatsVO | null>(null);
  const [paymentLoading, setPaymentLoading] = useState<boolean>(false);

  // ── State: receivables aging ───────────────────────────────────────────────
  const [agingData, setAgingData] = useState<ReceivablesAgingVO | null>(null);
  const [agingLoading, setAgingLoading] = useState<boolean>(false);

  // ── State: monthly report export ───────────────────────────────────────────
  const [reportMonth, setReportMonth] = useState<Dayjs>(dayjs());
  const [exporting, setExporting] = useState<boolean>(false);

  useEffect(() => {
    document.title = formatPageTitle(t('admin.finance.pageTitle', {
      defaultValue: '财务分析中心',
    }));
  }, [t]);

  // ── Fetchers ───────────────────────────────────────────────────────────────
  const fetchOverview = useCallback(async () => {
    setOverviewLoading(true);
    try {
      const data = await getFinanceOverview();
      setOverviewData(data);
    } catch (err) {
      logger.error(
        'Failed to fetch finance overview',
        err instanceof Error ? err : undefined,
      );
    } finally {
      setOverviewLoading(false);
    }
  }, []);

  const fetchDimension = useCallback(
    async (dimension: RevenueDimension, days: 7 | 30) => {
      setDimensionLoading(true);
      try {
        const res: RevenueByDimensionVO = await getRevenueByDimension(dimension, days);
        setDimensionData(res?.items || []);
      } catch (err) {
        logger.error(
          'Failed to fetch revenue by dimension',
          err instanceof Error ? err : undefined,
        );
        setDimensionData([]);
      } finally {
        setDimensionLoading(false);
      }
    },
    [],
  );

  const fetchRefund = useCallback(async (days: 7 | 30) => {
    setRefundLoading(true);
    try {
      const data = await getRefundAnalysis(days);
      setRefundAnalysisData(data);
    } catch (err) {
      logger.error(
        'Failed to fetch refund analysis',
        err instanceof Error ? err : undefined,
      );
      setRefundAnalysisData(null);
    } finally {
      setRefundLoading(false);
    }
  }, []);

  const fetchPayment = useCallback(async (days: 7 | 30) => {
    setPaymentLoading(true);
    try {
      const data = await getPaymentChannelStats(days);
      setPaymentChannelData(data);
    } catch (err) {
      logger.error(
        'Failed to fetch payment channel stats',
        err instanceof Error ? err : undefined,
      );
      setPaymentChannelData(null);
    } finally {
      setPaymentLoading(false);
    }
  }, []);

  const fetchAging = useCallback(async () => {
    setAgingLoading(true);
    try {
      const data = await getReceivablesAging();
      setAgingData(data);
    } catch (err) {
      logger.error(
        'Failed to fetch receivables aging',
        err instanceof Error ? err : undefined,
      );
      setAgingData(null);
    } finally {
      setAgingLoading(false);
    }
  }, []);

  // Initial load of overview + aging (independent of dateRange)
  useEffect(() => {
    fetchOverview();
    fetchAging();
  }, [fetchOverview, fetchAging]);

  // Reload dimension on dimension/days change
  useEffect(() => {
    fetchDimension(activeDimension, dateRange);
  }, [activeDimension, dateRange, fetchDimension]);

  // Reload refund + payment on dateRange change
  useEffect(() => {
    fetchRefund(dateRange);
    fetchPayment(dateRange);
  }, [dateRange, fetchRefund, fetchPayment]);

  // ── Export handler ─────────────────────────────────────────────────────────
  const handleExport = useCallback(async () => {
    const year = reportMonth.year();
    const month = reportMonth.month() + 1; // dayjs months are 0-indexed
    setExporting(true);
    try {
      await exportMonthlyReport(year, month);
      message.success(
        t('admin.finance.exportSuccess', { defaultValue: '月报导出已开始下载' }),
      );
    } catch (err) {
      logger.error(
        'Failed to export monthly report',
        err instanceof Error ? err : undefined,
      );
      message.error(
        t('admin.finance.exportFailed', { defaultValue: '月报导出失败，请稍后重试' }),
      );
    } finally {
      setExporting(false);
    }
  }, [reportMonth, t]);

  // ── KPI cards ──────────────────────────────────────────────────────────────
  const kpiCards = useMemo<KpiCardDescriptor[]>(() => {
    const o = overviewData;
    const refundRate = Number(o?.refundRate ?? 0);
    return [
      {
        key: 'todayRevenue',
        title: t('admin.finance.kpiTodayRevenue', { defaultValue: '今日收入' }),
        value: formatAmount(o?.todayRevenue),
        icon: <DollarOutlined />,
        color: '#4F46E5',
      },
      {
        key: 'todayOrders',
        title: t('admin.finance.kpiTodayOrders', { defaultValue: '今日订单数' }),
        value: String(o?.todayOrders ?? 0),
        icon: <ShoppingCartOutlined />,
        color: '#16A34A',
      },
      {
        key: 'todayRefundAmount',
        title: t('admin.finance.kpiTodayRefund', { defaultValue: '今日退款金额' }),
        value: formatAmount(o?.todayRefundAmount),
        icon: <RollbackOutlined />,
        color: '#EA580C',
      },
      {
        key: 'monthlyRevenue',
        title: t('admin.finance.kpiMonthlyRevenue', { defaultValue: '本月收入' }),
        value: formatAmount(o?.monthRevenue),
        icon: <DollarOutlined />,
        color: '#4F46E5',
      },
      {
        key: 'monthlyOrders',
        title: t('admin.finance.kpiMonthlyOrders', { defaultValue: '本月订单数' }),
        value: String(o?.monthOrders ?? 0),
        icon: <ShoppingCartOutlined />,
        color: '#16A34A',
      },
      {
        key: 'monthlyRefundAmount',
        title: t('admin.finance.kpiMonthlyRefund', { defaultValue: '本月退款金额' }),
        value: formatAmount(o?.monthRefundAmount),
        icon: <RollbackOutlined />,
        color: '#EA580C',
      },
      {
        key: 'yearlyRevenue',
        title: t('admin.finance.kpiYearlyRevenue', { defaultValue: '本年收入' }),
        value: formatAmount(o?.yearRevenue),
        icon: <TrophyOutlined />,
        color: '#7C3AED',
      },
      {
        key: 'refundRate',
        title: t('admin.finance.kpiRefundRate', { defaultValue: '退款率' }),
        value: formatPercent(refundRate),
        icon: <PercentageOutlined />,
        color: '#DC2626',
        danger: refundRate > 5,
      },
      {
        key: 'netRevenue',
        title: t('admin.finance.kpiNetRevenue', { defaultValue: '净收入' }),
        value: formatAmount(o?.netRevenue),
        icon: <RiseOutlined />,
        color: '#16A34A',
      },
      {
        key: 'arpu',
        title: t('admin.finance.kpiArpu', { defaultValue: 'ARPU' }),
        value: formatAmount(o?.arpu),
        icon: <UserOutlined />,
        color: '#0891B2',
      },
    ];
  }, [overviewData, t]);

  // ── Revenue dimension table columns ────────────────────────────────────────
  const dimensionColumns = useMemo(
    () => [
      {
        title: t('admin.finance.colName', { defaultValue: '名称' }),
        dataIndex: 'name',
        ellipsis: true,
      },
      {
        title: t('admin.finance.colOrders', { defaultValue: '订单数' }),
        dataIndex: 'orderCount',
        width: 90,
        render: (v: number) => v ?? 0,
      },
      {
        title: t('admin.finance.colRevenue', { defaultValue: '收入' }),
        dataIndex: 'revenue',
        width: 120,
        render: (v: number) => formatAmount(v),
        sorter: (a: RevenueDimensionItem, b: RevenueDimensionItem) =>
          (a.revenue ?? 0) - (b.revenue ?? 0),
      },
      {
        title: t('admin.finance.colAvgPrice', { defaultValue: '均价' }),
        dataIndex: 'avgPrice',
        width: 110,
        render: (v: number) => formatAmount(v),
      },
      {
        title: t('admin.finance.colRefundCount', { defaultValue: '退款数' }),
        dataIndex: 'refundCount',
        width: 80,
        render: (v: number) => v ?? 0,
      },
      {
        title: t('admin.finance.colRefundAmount', { defaultValue: '退款金额' }),
        dataIndex: 'refundAmount',
        width: 120,
        render: (v: number) => formatAmount(v),
      },
      {
        title: t('admin.finance.colNetRevenue', { defaultValue: '净收入' }),
        dataIndex: 'netRevenue',
        width: 120,
        render: (v: number) => formatAmount(v),
      },
    ],
    [t],
  );

  // Top 10 revenue items for bar chart
  const topRevenueItems = useMemo(
    () =>
      [...dimensionData]
        .sort((a, b) => (b.revenue ?? 0) - (a.revenue ?? 0))
        .slice(0, 10),
    [dimensionData],
  );

  // ── Refund analysis: dispute orders table columns ──────────────────────────
  const disputeColumns = useMemo(
    () => [
      {
        title: t('admin.finance.colOrderNo', { defaultValue: '订单号' }),
        dataIndex: 'orderNo',
        width: 160,
      },
      {
        title: t('admin.finance.colPassenger', { defaultValue: '乘客' }),
        dataIndex: 'passengerName',
        width: 120,
        render: (v?: string) => v || '-',
      },
      {
        title: t('admin.finance.colRefundAmount', { defaultValue: '退款金额' }),
        dataIndex: 'refundAmount',
        width: 120,
        render: (v: number) => formatAmount(v),
      },
      {
        title: t('admin.finance.colReason', { defaultValue: '原因' }),
        dataIndex: 'reason',
        ellipsis: true,
        render: (v?: string) => v || '-',
      },
      {
        title: t('admin.finance.colStatus', { defaultValue: '状态' }),
        dataIndex: 'status',
        width: 100,
        render: (v?: string) => {
          if (!v) return '-';
          const color =
            v === 'APPROVED' || v === 'REFUNDED'
              ? 'success'
              : v === 'REJECTED'
                ? 'error'
                : v === 'PENDING'
                  ? 'warning'
                  : 'default';
          return <Tag color={color}>{v}</Tag>;
        },
      },
      {
        title: t('admin.finance.colCreatedAt', { defaultValue: '创建时间' }),
        dataIndex: 'createdAt',
        width: 160,
        render: (v?: string) =>
          v ? dayjs(v).format('YYYY-MM-DD HH:mm') : '-',
      },
    ],
    [t],
  );

  // ── Payment channels table columns ─────────────────────────────────────────
  const paymentColumns = useMemo(
    () => [
      {
        title: t('admin.finance.colChannel', { defaultValue: '渠道' }),
        dataIndex: 'channel',
        width: 120,
      },
      {
        title: t('admin.finance.colTotal', { defaultValue: '总数' }),
        dataIndex: 'totalAttempts',
        width: 80,
        render: (v: number) => v ?? 0,
      },
      {
        title: t('admin.finance.colSuccess', { defaultValue: '成功' }),
        dataIndex: 'successCount',
        width: 80,
        render: (v: number) => v ?? 0,
      },
      {
        title: t('admin.finance.colFail', { defaultValue: '失败' }),
        dataIndex: 'failedCount',
        width: 80,
        render: (v: number) => v ?? 0,
      },
      {
        title: t('admin.finance.colSuccessRate', { defaultValue: '成功率' }),
        dataIndex: 'successRate',
        width: 110,
        render: (v: number) => {
          const rate = Number(v ?? 0);
          const color = rate >= 95 ? 'success' : rate >= 90 ? 'warning' : 'error';
          return <Tag color={color}>{formatPercent(rate)}</Tag>;
        },
      },
      {
        title: t('admin.finance.colTotalAmount', { defaultValue: '总金额' }),
        dataIndex: 'totalAmount',
        width: 120,
        render: (v: number) => formatAmount(v),
      },
      {
        title: t('admin.finance.colAvgDuration', { defaultValue: '平均时长' }),
        dataIndex: 'avgDurationMs',
        width: 120,
        render: (v: number) => formatDuration(v),
      },
    ],
    [t],
  );

  // ── Receivables aging: high-risk orders columns ────────────────────────────
  const agingDetailColumns = useMemo(
    () => [
      {
        title: t('admin.finance.colOrderNo', { defaultValue: '订单号' }),
        dataIndex: 'orderNo',
        width: 160,
      },
      {
        title: t('admin.finance.colUserEmail', { defaultValue: '用户邮箱' }),
        dataIndex: 'userEmail',
        ellipsis: true,
        render: (v?: string) => v || '-',
      },
      {
        title: t('admin.finance.colAmount', { defaultValue: '金额' }),
        dataIndex: 'amount',
        width: 120,
        render: (v: number) => formatAmount(v),
      },
      {
        title: t('admin.finance.colCreatedAt', { defaultValue: '创建时间' }),
        dataIndex: 'createdAt',
        width: 160,
        render: (v?: string) =>
          v ? dayjs(v).format('YYYY-MM-DD HH:mm') : '-',
      },
      {
        title: t('admin.finance.colAgingDays', { defaultValue: '账龄天数' }),
        dataIndex: 'ageDays',
        width: 110,
        render: (v: number) => {
          const days = Number(v ?? 0);
          const color = days > 7 ? 'error' : days > 3 ? 'warning' : 'default';
          return <Tag color={color}>{t('admin.finance.agingDaysValue', { count: days, defaultValue: '{{count}} 天' })}</Tag>;
        },
      },
    ],
    [t],
  );

  // ── Bar color helpers ──────────────────────────────────────────────────────
  const getAgingBarColor = (bucket: string): string => {
    if (bucket.includes('>7') || bucket.includes('7d')) return '#DC2626';
    return '#4F46E5';
  };

  const getChannelBarColor = (rate: number): string => {
    if (rate >= 95) return '#16A34A';
    if (rate >= 90) return '#FACC15';
    return '#DC2626';
  };

  // ── Render KPI card ────────────────────────────────────────────────────────
  const renderKpiCard = (card: KpiCardDescriptor) => (
    <div
      key={card.key}
      className={styles.kpiCard}
      style={{ opacity: overviewLoading && !overviewData ? 0.6 : 1 }}
    >
      <div
        className={styles.kpiIcon}
        style={{ background: `${card.color}1a`, color: card.color }}
      >
        {card.icon}
      </div>
      <div className={styles.kpiBody}>
        <div className={styles.kpiTitle}>{card.title}</div>
        <div className={`${styles.kpiValue} ${card.danger ? styles.kpiValueDanger : ''}`}>
          {card.value}
        </div>
      </div>
    </div>
  );

  return (
    <div className={styles.container} role="region" aria-label={t('admin.finance.ariaLabel', { defaultValue: '财务分析中心' })}>
      {/* ── Page Header ─────────────────────────────────────────────────── */}
      <AdminPageHeader
        icon={<WalletOutlined aria-hidden="true" />}
        title={t('admin.finance.title', { defaultValue: '财务分析中心' })}
        subtitle={t('admin.finance.subtitle', {
          defaultValue: '收入多维分析、退款率、支付渠道、应收账款账龄',
        })}
        eyebrow={t('admin.finance.eyebrow', { defaultValue: 'Finance Desk' })}
        extra={
          <Radio.Group
            value={dateRange}
            onChange={(e) => setDateRange(Number(e.target.value) as 7 | 30)}
            buttonStyle="solid"
          >
            <Radio.Button value={7}>{t('admin.finance.rangeDays', { count: 7, defaultValue: '{{count}}天' })}</Radio.Button>
            <Radio.Button value={30}>{t('admin.finance.rangeDays', { count: 30, defaultValue: '{{count}}天' })}</Radio.Button>
          </Radio.Group>
        }
      />

      {/* ── KPI Grid (5 × 2) ────────────────────────────────────────────── */}
      <div className={styles.kpiGrid}>
        {overviewLoading && !overviewData ? (
          <div style={{ gridColumn: '1 / -1' }}>
            <Spin size="large" className={styles.centerSpin} />
          </div>
        ) : (
          kpiCards.map(renderKpiCard)
        )}
      </div>

      {/* ── Revenue Multi-dimension Analysis ────────────────────────────── */}
      <Card
        className={styles.sectionCard}
        title={
          <Space>
            <DollarOutlined style={{ color: '#4F46E5' }} aria-hidden="true" />
            {t('admin.finance.revenueAnalysisTitle', { defaultValue: '收入多维分析' })}
          </Space>
        }
      >
        <Tabs
          activeKey={activeDimension}
          onChange={(key) => setActiveDimension(key as RevenueDimension)}
          items={[
            {
              key: 'route',
              label: t('admin.finance.dimRoute', { defaultValue: '航线' }),
            },
            {
              key: 'airline',
              label: t('admin.finance.dimAirline', { defaultValue: '航空公司' }),
            },
            {
              key: 'cabin',
              label: t('admin.finance.dimCabin', { defaultValue: '舱位' }),
            },
            {
              key: 'memberLevel',
              label: t('admin.finance.dimMemberLevel', { defaultValue: '会员等级' }),
            },
          ]}
        />
        <Row gutter={[16, 16]}>
          <Col xs={24} lg={14}>
            <Text type="secondary" style={{ fontSize: 12 }}>
              {t('admin.finance.dimTableHint', { defaultValue: '维度明细表' })}
            </Text>
            <Table<RevenueDimensionItem>
              rowKey="name"
              size="small"
              loading={dimensionLoading}
              dataSource={dimensionData}
              columns={dimensionColumns}
              pagination={{ pageSize: 10, showSizeChanger: false, itemRender: pageItemRender }}
              scroll={{ x: 720 }}
              locale={{
                emptyText: (
                  <Empty
                    description={t('admin.finance.noDimensionData', {
                      defaultValue: '暂无数据',
                    })}
                  />
                ),
              }}
            />
          </Col>
          <Col xs={24} lg={10}>
            <Text type="secondary" style={{ fontSize: 12 }}>
              {t('admin.finance.topRevenueChart', { defaultValue: 'Top 10 收入柱状图' })}
            </Text>
            {dimensionLoading && topRevenueItems.length === 0 ? (
              <Spin size="large" className={styles.centerSpin} />
            ) : topRevenueItems.length === 0 ? (
              <Empty
                description={t('admin.finance.noChartData', {
                  defaultValue: '暂无图表数据',
                })}
              />
            ) : (
              <div className={styles.chartContainer}>
                <ResponsiveContainer width="100%" height="100%">
                  <ReBarChart
                    data={topRevenueItems}
                    layout="vertical"
                    margin={{ top: 8, right: 16, bottom: 8, left: 8 }}
                  >
                    <CartesianGrid strokeDasharray="3 3" horizontal={false} />
                    <XAxis type="number" tick={{ fontSize: 11 }} />
                    <YAxis
                      type="category"
                      dataKey="name"
                      width={90}
                      tick={{ fontSize: 11 }}
                    />
                    <ReTooltip
                      // eslint-disable-next-line @typescript-eslint/no-explicit-any
                      formatter={(value: any) => [formatAmount(Number(value)), t('admin.finance.revenueLabel', { defaultValue: '收入' })]}
                    />
                    <Bar
                      dataKey="revenue"
                      name={t('admin.finance.colRevenue', { defaultValue: '收入' })}
                      fill="#4F46E5"
                      radius={[0, 4, 4, 0]}
                    />
                  </ReBarChart>
                </ResponsiveContainer>
              </div>
            )}
          </Col>
        </Row>
      </Card>

      {/* ── Refund Analysis Section ─────────────────────────────────────── */}
      <Card
        className={styles.sectionCard}
        title={
          <Space>
            <RollbackOutlined style={{ color: '#EA580C' }} aria-hidden="true" />
            {t('admin.finance.refundTitle', { defaultValue: '退款分析' })}
          </Space>
        }
      >
        <Row gutter={[16, 16]}>
          <Col xs={24} lg={14}>
            <Text type="secondary" style={{ fontSize: 12 }}>
              {t('admin.finance.refundTrendChart', { defaultValue: '退款率趋势' })}
            </Text>
            {refundLoading && (!refundAnalysisData || refundAnalysisData.refundRateTrend.length === 0) ? (
              <Spin size="large" className={styles.centerSpin} />
            ) : !refundAnalysisData || refundAnalysisData.refundRateTrend.length === 0 ? (
              <Empty
                description={t('admin.finance.noTrendData', {
                  defaultValue: '暂无趋势数据',
                })}
              />
            ) : (
              <div className={styles.chartContainer}>
                <ResponsiveContainer width="100%" height="100%">
                  <ComposedChart
                    data={refundAnalysisData.refundRateTrend}
                    margin={{ top: 16, right: 16, bottom: 8, left: 8 }}
                  >
                    <CartesianGrid strokeDasharray="3 3" />
                    <XAxis dataKey="date" tick={{ fontSize: 11 }} />
                    <YAxis
                      yAxisId="left"
                      tick={{ fontSize: 11 }}
                      label={{
                        value: t('admin.finance.axisPaidCount', { defaultValue: '笔数' }),
                        angle: -90,
                        position: 'insideLeft',
                        style: { fontSize: 11 },
                      }}
                    />
                    <YAxis
                      yAxisId="right"
                      orientation="right"
                      tick={{ fontSize: 11 }}
                      tickFormatter={(v) => `${Number(v).toFixed(0)}%`}
                      label={{
                        value: t('admin.finance.refundRateLabel', { defaultValue: '退款率' }),
                        angle: 90,
                        position: 'insideRight',
                        style: { fontSize: 11 },
                      }}
                    />
                    <ReTooltip
                      // eslint-disable-next-line @typescript-eslint/no-explicit-any
                      formatter={(value: any, name: any) => {
                        if (name === 'refundRate' || name === '退款率') {
                          return [formatPercent(Number(value)), t('admin.finance.refundRateLabel', { defaultValue: '退款率' })];
                        }
                        return [value, name];
                      }}
                    />
                    <Legend />
                    <Line
                      yAxisId="left"
                      type="monotone"
                      dataKey="paidCount"
                      name={t('admin.finance.paidCount', { defaultValue: '支付数' })}
                      stroke={chartColors.indigo}
                      strokeWidth={2}
                      dot={{ r: 3 }}
                    />
                    <Line
                      yAxisId="left"
                      type="monotone"
                      dataKey="refundCount"
                      name={t('admin.finance.refundCount', { defaultValue: '退款数' })}
                      stroke={chartColors.rose}
                      strokeWidth={2}
                      dot={{ r: 3 }}
                    />
                    <Line
                      yAxisId="right"
                      type="monotone"
                      dataKey="refundRate"
                      name={t('admin.finance.refundRate', { defaultValue: '退款率' })}
                      stroke={chartColors.amber}
                      strokeWidth={2}
                      dot={{ r: 3 }}
                    />
                  </ComposedChart>
                </ResponsiveContainer>
              </div>
            )}
          </Col>
          <Col xs={24} lg={10}>
            <Text type="secondary" style={{ fontSize: 12 }}>
              {t('admin.finance.refundReasonPie', { defaultValue: '退款原因 Top 10' })}
            </Text>
            {refundLoading &&
            (!refundAnalysisData || refundAnalysisData.topReasons.length === 0) ? (
              <Spin size="large" className={styles.centerSpin} />
            ) : !refundAnalysisData || refundAnalysisData.topReasons.length === 0 ? (
              <Empty
                description={t('admin.finance.noReasonData', {
                  defaultValue: '暂无原因数据',
                })}
              />
            ) : (
              <div className={styles.chartContainer}>
                <ResponsiveContainer width="100%" height="100%">
                  <RePieChart>
                    <Pie
                      data={refundAnalysisData.topReasons}
                      dataKey="count"
                      nameKey="reason"
                      cx="50%"
                      cy="50%"
                      outerRadius={90}
                      labelLine={false}
                      // eslint-disable-next-line @typescript-eslint/no-explicit-any
                      label={(entry: any) =>
                        entry && entry.percent != null
                          ? `${(entry.percent * 100).toFixed(1)}%`
                          : ''
                      }
                    >
                      {refundAnalysisData.topReasons.map((entry, idx) => (
                        <Cell
                          key={(entry as TopReasonItem).reason}
                          fill={COLORS[idx % COLORS.length]}
                        />
                      ))}
                    </Pie>
                    <ReTooltip
                      // eslint-disable-next-line @typescript-eslint/no-explicit-any
                      formatter={(value: any, name: any, item: any) => {
                        const data = (item?.payload ?? {}) as TopReasonItem;
                        return [
                          t('admin.finance.tooltipCountAmount', {
                            count: value,
                            amount: formatAmount(data.totalRefundAmount),
                            defaultValue: '{{count}} 笔 / {{amount}}',
                          }),
                          String(name ?? ''),
                        ];
                      }}
                    />
                    <Legend />
                  </RePieChart>
                </ResponsiveContainer>
              </div>
            )}
          </Col>
        </Row>
        <div style={{ marginTop: 16 }}>
          <Text type="secondary" style={{ fontSize: 12 }}>
            {t('admin.finance.disputeOrders', { defaultValue: '纠纷订单列表' })}
          </Text>
          <Table<DisputeOrderItem>
            rowKey="orderId"
            size="small"
            loading={refundLoading}
            dataSource={refundAnalysisData?.disputeOrders || []}
            columns={disputeColumns}
            pagination={{ pageSize: 5, showSizeChanger: false, itemRender: pageItemRender }}
            scroll={{ x: 720 }}
            locale={{
              emptyText: (
                <Empty
                  description={t('admin.finance.noDisputeOrders', {
                    defaultValue: '暂无纠纷订单',
                  })}
                />
              ),
            }}
          />
        </div>
      </Card>

      {/* ── Payment Channel Analysis Section ────────────────────────────── */}
      <Card
        className={styles.sectionCard}
        title={
          <Space>
            <ShoppingCartOutlined style={{ color: '#16A34A' }} aria-hidden="true" />
            {t('admin.finance.paymentTitle', { defaultValue: '支付渠道分析' })}
          </Space>
        }
      >
        <Row gutter={[16, 16]}>
          <Col xs={24} lg={14}>
            <Text type="secondary" style={{ fontSize: 12 }}>
              {t('admin.finance.successRateChart', { defaultValue: '各渠道成功率对比' })}
            </Text>
            {paymentLoading &&
            (!paymentChannelData || paymentChannelData.channels.length === 0) ? (
              <Spin size="large" className={styles.centerSpin} />
            ) : !paymentChannelData || paymentChannelData.channels.length === 0 ? (
              <Empty
                description={t('admin.finance.noChannelData', {
                  defaultValue: '暂无渠道数据',
                })}
              />
            ) : (
              <div className={styles.chartContainer}>
                <ResponsiveContainer width="100%" height="100%">
                  <ReBarChart
                    data={paymentChannelData.channels}
                    margin={{ top: 16, right: 16, bottom: 8, left: 8 }}
                  >
                    <CartesianGrid strokeDasharray="3 3" vertical={false} />
                    <XAxis dataKey="channel" tick={{ fontSize: 11 }} />
                    <YAxis
                      tick={{ fontSize: 11 }}
                      tickFormatter={(v) => `${Number(v).toFixed(0)}%`}
                    />
                    <ReTooltip
                      // eslint-disable-next-line @typescript-eslint/no-explicit-any
                      formatter={(value: any) => [
                        formatPercent(Number(value)),
                        t('admin.finance.colSuccessRate', { defaultValue: '成功率' }),
                      ]}
                    />
                    <Bar
                      dataKey="successRate"
                      name={t('admin.finance.colSuccessRate', { defaultValue: '成功率' })}
                      radius={[4, 4, 0, 0]}
                    >
                      {paymentChannelData.channels.map((entry) => (
                        <Cell
                          key={(entry as PaymentChannelStat).channel}
                          fill={getChannelBarColor(Number(entry.successRate ?? 0))}
                        />
                      ))}
                    </Bar>
                  </ReBarChart>
                </ResponsiveContainer>
              </div>
            )}
          </Col>
          <Col xs={24} lg={10}>
            <Text type="secondary" style={{ fontSize: 12 }}>
              {t('admin.finance.failureReasonPie', { defaultValue: '失败原因分布' })}
            </Text>
            {paymentLoading &&
            (!paymentChannelData || paymentChannelData.failureReasons.length === 0) ? (
              <Spin size="large" className={styles.centerSpin} />
            ) : !paymentChannelData ||
              paymentChannelData.failureReasons.length === 0 ? (
              <Empty
                description={t('admin.finance.noFailureReasons', {
                  defaultValue: '暂无失败原因数据',
                })}
              />
            ) : (
              <div className={styles.chartContainer}>
                <ResponsiveContainer width="100%" height="100%">
                  <RePieChart>
                    <Pie
                      data={paymentChannelData.failureReasons}
                      dataKey="count"
                      nameKey="reason"
                      cx="50%"
                      cy="50%"
                      outerRadius={90}
                      labelLine={false}
                      // eslint-disable-next-line @typescript-eslint/no-explicit-any
                      label={(entry: any) =>
                        entry && entry.percent != null
                          ? `${(entry.percent * 100).toFixed(1)}%`
                          : ''
                      }
                    >
                      {paymentChannelData.failureReasons.map((entry, idx) => (
                        <Cell
                          key={entry.reason}
                          fill={COLORS[idx % COLORS.length]}
                        />
                      ))}
                    </Pie>
                    <ReTooltip
                      // eslint-disable-next-line @typescript-eslint/no-explicit-any
                      formatter={(value: any, name: any) => [
                        t('admin.finance.tooltipTimes', { count: value, defaultValue: '{{count}} 次' }),
                        String(name ?? ''),
                      ]}
                    />
                    <Legend />
                  </RePieChart>
                </ResponsiveContainer>
              </div>
            )}
          </Col>
        </Row>
        <div style={{ marginTop: 16 }}>
          <Text type="secondary" style={{ fontSize: 12 }}>
            {t('admin.finance.channelDetailTable', { defaultValue: '渠道详细统计' })}
          </Text>
          <Table<PaymentChannelStat>
            rowKey="channel"
            size="small"
            loading={paymentLoading}
            dataSource={paymentChannelData?.channels || []}
            columns={paymentColumns}
            pagination={false}
            scroll={{ x: 720 }}
            locale={{
              emptyText: (
                <Empty
                  description={t('admin.finance.noChannelData', {
                    defaultValue: '暂无渠道数据',
                  })}
                />
              ),
            }}
          />
        </div>
      </Card>

      {/* ── Receivables Aging Section ───────────────────────────────────── */}
      <Card
        className={styles.sectionCard}
        title={
          <Space>
            <RiseOutlined style={{ color: '#DC2626' }} aria-hidden="true" />
            {t('admin.finance.agingTitle', { defaultValue: '应收账款账龄' })}
          </Space>
        }
      >
        <Row gutter={[16, 16]}>
          <Col xs={24} lg={12}>
            <Text type="secondary" style={{ fontSize: 12 }}>
              {t('admin.finance.agingDistChart', { defaultValue: '账龄分布' })}
            </Text>
            {agingLoading && (!agingData || agingData.agingBuckets.length === 0) ? (
              <Spin size="large" className={styles.centerSpin} />
            ) : !agingData || agingData.agingBuckets.length === 0 ? (
              <Empty
                description={t('admin.finance.noAgingData', {
                  defaultValue: '暂无账龄数据',
                })}
              />
            ) : (
              <div className={styles.chartContainer}>
                <ResponsiveContainer width="100%" height="100%">
                  <ReBarChart
                    data={agingData.agingBuckets}
                    margin={{ top: 16, right: 16, bottom: 8, left: 8 }}
                  >
                    <CartesianGrid strokeDasharray="3 3" vertical={false} />
                    <XAxis dataKey="bucket" tick={{ fontSize: 11 }} />
                    <YAxis tick={{ fontSize: 11 }} />
                    <ReTooltip
                      // eslint-disable-next-line @typescript-eslint/no-explicit-any
                      formatter={(value: any) => [
                        t('admin.finance.tooltipOrders', { count: value, defaultValue: '{{count}} 单' }),
                        t('admin.finance.colOrderCount', { defaultValue: '订单数' }),
                      ]}
                    />
                    <Bar
                      dataKey="orderCount"
                      name={t('admin.finance.colOrderCount', { defaultValue: '订单数' })}
                      radius={[4, 4, 0, 0]}
                    >
                      {agingData.agingBuckets.map((entry) => (
                        <Cell
                          key={entry.bucket}
                          fill={getAgingBarColor(entry.bucket)}
                        />
                      ))}
                    </Bar>
                  </ReBarChart>
                </ResponsiveContainer>
              </div>
            )}
          </Col>
          <Col xs={24} lg={12}>
            <Text type="secondary" style={{ fontSize: 12 }}>
              {t('admin.finance.highRiskOrders', { defaultValue: '高风险订单列表' })}
            </Text>
            <Table<ReceivablesAgingDetail>
              rowKey="orderId"
              size="small"
              loading={agingLoading}
              dataSource={agingData?.details || []}
              columns={agingDetailColumns}
              pagination={{ pageSize: 5, showSizeChanger: false, itemRender: pageItemRender }}
              scroll={{ x: 600 }}
              locale={{
                emptyText: (
                  <Empty
                    description={t('admin.finance.noHighRiskOrders', {
                      defaultValue: '暂无高风险订单',
                    })}
                  />
                ),
              }}
            />
          </Col>
        </Row>
      </Card>

      {/* ── Monthly Report Export Section ───────────────────────────────── */}
      <Card
        className={styles.sectionCard}
        title={
          <Space>
            <DownloadOutlined style={{ color: '#7C3AED' }} aria-hidden="true" />
            {t('admin.finance.exportTitle', { defaultValue: '财务月报导出' })}
          </Space>
        }
      >
        <div className={styles.exportRow}>
          <DatePicker.MonthPicker
            value={reportMonth}
            onChange={(d) => d && setReportMonth(d)}
            allowClear={false}
            format="YYYY-MM"
            placeholder={t('admin.finance.selectMonth', { defaultValue: '选择年月' })}
          />
          <Button
            type="primary"
            icon={<DownloadOutlined />}
            loading={exporting}
            onClick={handleExport}
          >
            {t('admin.finance.exportButton', { defaultValue: '导出月报' })}
          </Button>
          <span className={styles.exportHint}>
            {t('admin.finance.exportHint', {
              defaultValue: '点击按钮将下载所选月份的财务月报（PDF/CSV）',
            })}
          </span>
        </div>
      </Card>
    </div>
  );
};

export default FinanceDashboard;
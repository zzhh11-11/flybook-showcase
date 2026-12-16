import React, { useEffect, useState, useRef } from 'react';
import { Card, Row, Col, Skeleton, Segmented, Button, message, Spin } from 'antd';
import {
  Area, BarChart, Bar, ComposedChart, Line,
  XAxis, YAxis, CartesianGrid, Tooltip, ResponsiveContainer, Legend,
} from 'recharts';
import { useTranslation } from 'react-i18next';
import { DownloadOutlined } from '@ant-design/icons';
import dayjs from 'dayjs';
import { getRevenueTrend } from '../api/admin';
import styles from './AdminDashboardCharts.module.css';

interface AdminDashboardChartsProps {
  stats?: {
    flights: number;
    orders: number;
    users: number;
    revenue: number;
    userOrderRate: number;
    paidOrderRate: number;
  };
  loading?: boolean;
}

type RangeKey = '7d' | '30d' | '90d';

const RANGE_DAYS: Record<RangeKey, number> = {
  '7d': 7,
  '30d': 30,
  '90d': 90,
};

const AdminDashboardCharts: React.FC<AdminDashboardChartsProps> = ({
  stats,
  loading,
}) => {
  const { t } = useTranslation();
  const [range, setRange] = useState<RangeKey>('7d');
  const containerRef = useRef<HTMLDivElement>(null);

  const [chartData, setChartData] = useState<
    Array<{ date: string; orders: number; revenue: number; flights: number }>
  >([]);
  const [chartLoading, setChartLoading] = useState(false);

  useEffect(() => {
    let cancelled = false;
    const days = RANGE_DAYS[range];
    setChartLoading(true);
    getRevenueTrend(days)
      .then((res) => {
        if (cancelled) return;
        const items = res.items || [];
        setChartData(
          items.map((item) => ({
            date: dayjs(item.date).format('MM-DD'),
            orders: item.orders ?? 0,
            revenue: item.revenue ?? 0,
            flights: item.flights ?? 0,
          }))
        );
      })
      .catch(() => {
        if (cancelled) return;
        setChartData([]);
      })
      .finally(() => {
        if (!cancelled) setChartLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [range]);

  if (loading) {
    return (
      <Row gutter={[12, 12]}>
        <Col xs={24} lg={12}>
          <Card size="small"><Skeleton active paragraph={{ rows: 4 }} /></Card>
        </Col>
        <Col xs={24} lg={12}>
          <Card size="small"><Skeleton active paragraph={{ rows: 4 }} /></Card>
        </Col>
      </Row>
    );
  }

  if (!stats) {
    return null;
  }

  const handleExport = async () => {
    try {
      // Build a simple CSV from the chart data and stats summary
      const headers = [
        t('admin.charts.csvDate', { defaultValue: '日期' }),
        t('admin.charts.csvOrders', { defaultValue: '订单数' }),
        t('admin.charts.csvRevenue', { defaultValue: '收入' }),
        t('admin.charts.csvFlights', { defaultValue: '航班数' }),
      ];
      const rows = chartData.map(d => [d.date, d.orders, d.revenue, d.flights]);
      const summary = [
        [],
        [t('admin.charts.csvKeyMetrics', { defaultValue: '关键指标' }), t('admin.charts.csvValue', { defaultValue: '值' })],
        [t('admin.charts.csvDailyAvgOrders', { defaultValue: '日均订单数' }), Math.round(stats.orders / RANGE_DAYS[range])],
        [t('admin.charts.csvDailyAvgRevenue', { defaultValue: '日均收入' }), Math.round(stats.revenue / RANGE_DAYS[range])],
        [t('admin.charts.csvDailyAvgFlights', { defaultValue: '日均航班数' }), Math.round(stats.flights / RANGE_DAYS[range])],
        [t('admin.charts.csvTotalFlights', { defaultValue: '航班总数' }), stats.flights],
        [t('admin.charts.csvAvgOrderValue', { defaultValue: '平均订单价值' }), stats.revenue > 0 && stats.orders > 0 ? Math.round(stats.revenue / stats.orders) : 0],
        [t('admin.charts.csvUserOrderRate', { defaultValue: '用户下单率(%)' }), stats.userOrderRate.toFixed(1)],
        [t('admin.charts.csvPaidOrderRate', { defaultValue: '订单支付率(%)' }), stats.paidOrderRate.toFixed(1)],
      ];
      const csv = '\uFEFF' + [headers, ...rows, ...summary]
        .map(r => r.map(cell => `"${String(cell ?? '').replace(/"/g, '""')}"`).join(','))
        .join('\n');
      const blob = new Blob([csv], { type: 'text/csv;charset=utf-8;' });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = `admin-dashboard-${range}_${dayjs().format('YYYYMMDD_HHmmss')}.csv`;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      setTimeout(() => URL.revokeObjectURL(url), 100);
      message.success(t('admin.charts.exportChart'));
    } catch {
      message.error(t('admin.exportFailed', { defaultValue: '导出失败' }));
    }
  };

  return (
    <div className={styles.wrap} ref={containerRef}>
      <div className={styles.header}>
        <Segmented
          value={range}
          onChange={(v) => setRange(v as RangeKey)}
          options={[
            { label: t('admin.charts.range.7d'), value: '7d' },
            { label: t('admin.charts.range.30d'), value: '30d' },
            { label: t('admin.charts.range.90d'), value: '90d' },
          ]}
        />
        <Button
          size="small"
          icon={<DownloadOutlined />}
          onClick={handleExport}
        >
          {t('admin.charts.exportChart')}
        </Button>
      </div>

      <Row gutter={[12, 12]}>
        {/* Composed chart: revenue area + orders line */}
        <Col xs={24} lg={12}>
          <Card size="small" title={`${t('admin.charts.revenueTrend', { days: RANGE_DAYS[range] })} / ${t('admin.charts.ordersTrend', { days: RANGE_DAYS[range] })}`} className={styles.card}>
            <Spin spinning={chartLoading}>
              <ResponsiveContainer width="100%" height={220}>
                <ComposedChart data={chartData} margin={{ top: 5, right: 10, left: -10, bottom: 5 }}>
                  <defs>
                    <linearGradient id="admRev" x1="0" y1="0" x2="0" y2="1">
                      <stop offset="5%" stopColor="#F59E0B" stopOpacity={0.22} />
                      <stop offset="95%" stopColor="#F59E0B" stopOpacity={0.02} />
                    </linearGradient>
                  </defs>
                  <CartesianGrid strokeDasharray="3 3" stroke="#E2E8F0" vertical={false} />
                  <XAxis dataKey="date" tick={{ fontSize: 11, fill: '#64748B' }} tickLine={false} />
                  <YAxis yAxisId="left" tick={{ fontSize: 11, fill: '#64748B' }} tickLine={false} tickFormatter={v => `¥${(v / 1000).toFixed(0)}k`} />
                  <YAxis yAxisId="right" orientation="right" tick={{ fontSize: 11, fill: '#64748B' }} tickLine={false} allowDecimals={false} />
                  <Tooltip
                    formatter={(v, name) => {
                      if (name === t('admin.charts.revenue')) return [`¥${(v ?? 0).toLocaleString()}`, name];
                      return [v ?? 0, name];
                    }}
                    labelStyle={{ color: '#475569' }}
                  />
                  <Legend wrapperStyle={{ fontSize: 11 }} />
                  <Area
                    yAxisId="left"
                    type="monotone"
                    dataKey="revenue"
                    name={t('admin.charts.revenue')}
                    stroke="#B45309"
                    fill="url(#admRev)"
                    strokeWidth={2}
                  />
                  <Line
                    yAxisId="right"
                    type="monotone"
                    dataKey="orders"
                    name={t('admin.charts.orders')}
                    stroke="#334155"
                    strokeWidth={1.8}
                    dot={false}
                  />
                </ComposedChart>
              </ResponsiveContainer>
            </Spin>
          </Card>
        </Col>

        {/* Flights bar chart */}
        <Col xs={24} lg={12}>
          <Card size="small" title={t('admin.charts.avgFlightsPerDay', { days: RANGE_DAYS[range] })} className={styles.card}>
            <Spin spinning={chartLoading}>
              <ResponsiveContainer width="100%" height={220}>
                <BarChart data={chartData} margin={{ top: 5, right: 10, left: -10, bottom: 5 }}>
                  <CartesianGrid strokeDasharray="3 3" stroke="#E2E8F0" vertical={false} />
                  <XAxis dataKey="date" tick={{ fontSize: 11, fill: '#64748B' }} tickLine={false} />
                  <YAxis tick={{ fontSize: 11, fill: '#64748B' }} tickLine={false} allowDecimals={false} />
                  <Tooltip
                    formatter={(v) => [v ?? 0, t('admin.charts.flights', { defaultValue: '航班数' })]}
                    labelStyle={{ color: '#475569' }}
                  />
                  <Bar dataKey="flights" fill="#334155" radius={[3, 3, 0, 0]} maxBarSize={40} />
                </BarChart>
              </ResponsiveContainer>
            </Spin>
          </Card>
        </Col>

        {/* KPI Summary Cards */}
        <Col xs={24}>
          <Card size="small" title={t('admin.charts.kpiSummary')} className={styles.card}>
            <Row gutter={[12, 12]}>
              <Col xs={12} sm={6}>
                <div className={styles.kpiItem}>
                  <div className={styles.kpiLabel}>{t('admin.charts.avgOrderValue')}</div>
                  <div className={styles.kpiValue}>
                    ¥{stats.revenue > 0 && stats.orders > 0 ? Math.round(stats.revenue / stats.orders).toLocaleString() : 0}
                  </div>
                </div>
              </Col>
              <Col xs={12} sm={6}>
                <div className={styles.kpiItem}>
                  <div className={styles.kpiLabel}>{t('admin.charts.totalFlights', { defaultValue: '航班总数' })}</div>
                  <div className={styles.kpiValue}>{(stats.flights || 0).toLocaleString()}</div>
                </div>
              </Col>
              <Col xs={12} sm={6}>
                <div className={styles.kpiItem}>
                  <div className={styles.kpiLabel}>{t('admin.charts.userOrderRate')}</div>
                  <div className={styles.kpiValue}>
                    {`${stats.userOrderRate.toFixed(1)}%`}
                  </div>
                </div>
              </Col>
              <Col xs={12} sm={6}>
                <div className={styles.kpiItem}>
                  <div className={styles.kpiLabel}>{t('admin.charts.paidOrderRate', { defaultValue: '订单支付率' })}</div>
                  <div className={styles.kpiValue}>
                    {`${stats.paidOrderRate.toFixed(1)}%`}
                  </div>
                </div>
              </Col>
            </Row>
          </Card>
        </Col>
      </Row>
    </div>
  );
};

export default AdminDashboardCharts;

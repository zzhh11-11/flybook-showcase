import React, { useMemo, useState } from 'react';
import { Card, Row, Col, Skeleton, Empty, Segmented, Tag, Tooltip } from 'antd';
import {
  BarChart, Bar, XAxis, YAxis, CartesianGrid, Tooltip as RTooltip, ResponsiveContainer,
  PieChart, Pie, Cell, Legend,
  AreaChart, Area,
} from 'recharts';
import { useTranslation } from 'react-i18next';
import { ArrowUpOutlined, ArrowDownOutlined } from '@ant-design/icons';
import dayjs from 'dayjs';
import type { OrderVO } from '../types';
import { netPaidCents } from '../utils/orderSpending';
import { useEntityLocalization } from '../hooks/useEntityLocalization';
import styles from './OrderStatsChart.module.css';

interface OrderStatsChartProps {
  orders: OrderVO[];
  loading?: boolean;
}

type RangeKey = '3m' | '6m' | '12m' | 'all';

const RANGE_MONTHS: Record<RangeKey, number | null> = {
  '3m': 3,
  '6m': 6,
  '12m': 12,
  all: null,
};

// 夜航配色：墨蓝主色 + 琥珀/砖红点缀，避免高饱和靛紫堆叠
const COLORS = ['#334155', '#B45309', '#15803D', '#B91C1C', '#475569', '#7C3AED'];

const OrderStatsChart: React.FC<OrderStatsChartProps> = ({ orders, loading }) => {
  const { t } = useTranslation();
  const { cityName } = useEntityLocalization();
  const [range, setRange] = useState<RangeKey>('6m');

  const chartData = useMemo(() => {
    // Defensive: any malformed data or unexpected throw inside the transform
    // is caught so the chart renders empty instead of crashing the whole page.
    const empty = {
      monthlyData: [] as { month: string; count: number; amount: number }[],
      routeData: [] as { name: string; value: number }[],
      statusData: [] as { name: string; value: number }[],
      comparison: { countDelta: null as number | null, amountDelta: null as number | null },
    };
    try {
      if (!Array.isArray(orders)) return empty;

      const now = dayjs();
      const monthsLimit = RANGE_MONTHS[range];
      const cutoff = monthsLimit ? now.subtract(monthsLimit, 'month') : null;

      // Previous period: same length immediately before the current period
      const previousCutoff = cutoff
        ? cutoff.subtract(monthsLimit!, 'month')
        : null;

      const paid = orders.filter(o => {
        if (!o || o.status !== 'PAID') return false;
        if (!o.departureTime) return false;
        const d = dayjs(o.departureTime);
        if (!d.isValid()) return false;
        if (cutoff && d.isBefore(cutoff)) return false;
        return true;
      });

      const previousPaid = orders.filter(o => {
        if (!o || o.status !== 'PAID') return false;
        if (!o.departureTime) return false;
        const d = dayjs(o.departureTime);
        if (!d.isValid()) return false;
        if (!cutoff || !previousCutoff) return false;
        return d.isAfter(previousCutoff) && d.isBefore(cutoff);
      });

      // Keep active flight counts separate from actual spending. A changed
      // ticket contributes its original payment, but is no longer a flight.
      const settled = orders.filter(o => o && netPaidCents(o) !== 0 && o.departureTime
        && dayjs(o.departureTime).isValid());
      const currentCharges = settled.filter(o => !cutoff || !dayjs(o.departureTime).isBefore(cutoff));
      const previousCharges = settled.filter(o => cutoff && previousCutoff
        && !dayjs(o.departureTime).isBefore(previousCutoff) && dayjs(o.departureTime).isBefore(cutoff));
      const monthMap = new Map<string, { count: number; amount: number }>();
      paid.forEach(o => {
        const d = dayjs(o.departureTime);
        if (!d.isValid()) return;
        const m = d.format('YYYY-MM');
        const prev = monthMap.get(m) || { count: 0, amount: 0 };
        monthMap.set(m, { count: prev.count + 1, amount: prev.amount });
      });
      currentCharges.forEach(o => {
        const m = dayjs(o.departureTime).format('YYYY-MM');
        const prev = monthMap.get(m) || { count: 0, amount: 0 };
        monthMap.set(m, { count: prev.count, amount: prev.amount + netPaidCents(o) });
      });
      const monthlyData = Array.from(monthMap.entries())
        .sort(([a], [b]) => a.localeCompare(b))
        .map(([month, v]) => ({ month: t('order.stats.monthSuffix', { month: month.slice(5), defaultValue: '{{month}}月' }), count: v.count, amount: v.amount / 100 }));

      // Route distribution
      const routeMap = new Map<string, number>();
      paid.forEach(o => {
        const key = `${cityName(o.departureCity) || '?'}→${cityName(o.arrivalCity) || '?'}`;
        routeMap.set(key, (routeMap.get(key) || 0) + 1);
      });
      const routeData = Array.from(routeMap.entries())
        .map(([name, value]) => ({ name, value }))
        .sort((a, b) => b.value - a.value)
        .slice(0, 6);

      // Status distribution
      const statusMap = new Map<string, number>();
      const rangedOrders = orders.filter(o => {
        if (!o) return false;
        if (!cutoff) return true;
        if (!o.createdAt) return false;
        const d = dayjs(o.createdAt);
        if (!d.isValid()) return false;
        return d.isAfter(cutoff);
      });
      rangedOrders.forEach(o => {
        const s = o.status || 'UNKNOWN';
        statusMap.set(s, (statusMap.get(s) || 0) + 1);
      });
      const statusData = Array.from(statusMap.entries())
        .map(([name, value]) => ({
          // REFUND_PENDING is the one status whose i18n key is camelCase
          // (`order.refundPending`); the naive toLowerCase() produced the missing
          // key `order.refund_pending` and leaked the raw key into the legend.
          name: t(name === 'REFUND_PENDING' ? 'order.refundPending' : `order.${name.toLowerCase()}`) || name,
          value,
        }))
        .filter(d => d.name);

      // Comparison metrics
      const currentCount = paid.length;
      const previousCount = previousPaid.length;
      const currentAmount = currentCharges.reduce((s, o) => s + netPaidCents(o), 0);
      const previousAmount = previousCharges.reduce((s, o) => s + netPaidCents(o), 0);

      const calcDelta = (cur: number, prev: number): number | null => {
        if (prev === 0) return null;
        return ((cur - prev) / prev) * 100;
      };

      return {
        monthlyData,
        routeData,
        statusData,
        comparison: {
          countDelta: calcDelta(currentCount, previousCount),
          amountDelta: calcDelta(currentAmount, previousAmount),
        },
      };
    } catch {
      return empty;
    }
  }, [orders, range, t, cityName]);

  const renderDelta = (delta: number | null) => {
    if (delta === null) {
      return <Tag color="default">{t('order.stats.noComparison')}</Tag>;
    }
    const isUp = delta >= 0;
    return (
      <Tag color={isUp ? 'green' : 'red'} className={styles.deltaTag}>
        {isUp ? <ArrowUpOutlined /> : <ArrowDownOutlined />}
        {Math.abs(delta).toFixed(1)}% {t('order.stats.comparedTo')}
      </Tag>
    );
  };

  if (loading) {
    return (
      <Card title={t('order.stats.title')}>
        <Skeleton active paragraph={{ rows: 6 }} />
      </Card>
    );
  }

  if (orders.length === 0) {
    return null;
  }

  const { monthlyData, routeData, statusData, comparison } = chartData;

  return (
    <div className={styles.wrap}>
      <div className={styles.header}>
        <Segmented
          value={range}
          onChange={(v) => setRange(v as RangeKey)}
          options={[
            { label: t('order.stats.range.3m'), value: '3m' },
            { label: t('order.stats.range.6m'), value: '6m' },
            { label: t('order.stats.range.12m'), value: '12m' },
            { label: t('order.stats.range.all'), value: 'all' },
          ]}
        />
        <div className={styles.deltas}>
          <Tooltip title={t('order.stats.comparedTo')}>
            <span className={styles.deltaGroup}>
              {t('order.stats.orders')}: {renderDelta(comparison.countDelta)}
            </span>
          </Tooltip>
          <Tooltip title={t('order.stats.comparedTo')}>
            <span className={styles.deltaGroup}>
              {t('order.stats.amount')}: {renderDelta(comparison.amountDelta)}
            </span>
          </Tooltip>
        </div>
      </div>

      <Row gutter={[12, 12]}>
        {/* Monthly orders bar chart */}
        <Col xs={24} lg={12}>
          <Card size="small" title={t('order.stats.monthlyOrders')} className={styles.card}>
            {monthlyData.length === 0 ? (
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('order.stats.noData')} />
            ) : (
              <ResponsiveContainer width="100%" height={200}>
                <BarChart data={monthlyData} margin={{ top: 5, right: 10, left: -10, bottom: 5 }}>
                  <CartesianGrid strokeDasharray="3 3" stroke="#E2E8F0" vertical={false} />
                  <XAxis dataKey="month" tick={{ fontSize: 11, fill: '#64748B' }} axisLine={{ stroke: '#E2E8F0' }} tickLine={false} />
                  <YAxis tick={{ fontSize: 11, fill: '#64748B' }} axisLine={false} tickLine={false} allowDecimals={false} />
                  <RTooltip
                    formatter={(v, name) => [name === 'amount' ? `¥${v}` : v, name === 'amount' ? t('order.stats.amount') : t('order.stats.orders')]}
                    labelStyle={{ color: '#475569' }}
                  />
                  <Bar dataKey="count" fill="#334155" radius={[3, 3, 0, 0]} maxBarSize={40} name={t('order.stats.orders')} />
                </BarChart>
              </ResponsiveContainer>
            )}
          </Card>
        </Col>

        {/* Route pie chart */}
        <Col xs={24} lg={12}>
          <Card size="small" title={t('order.stats.routeDist')} className={styles.card}>
            {routeData.length === 0 ? (
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('order.stats.noData')} />
            ) : (
              <ResponsiveContainer width="100%" height={200}>
                <PieChart>
                  <Pie
                    data={routeData}
                    cx="50%"
                    cy="50%"
                    innerRadius={40}
                    outerRadius={80}
                    paddingAngle={2}
                    dataKey="value"
                    label={({ name, percent }) => `${name} ${((percent ?? 0) * 100).toFixed(0)}%`}
                    labelLine={{ stroke: '#CBD5E1' }}
                  >
                    {routeData.map((_, index) => (
                      <Cell key={`cell-${index}`} fill={COLORS[index % COLORS.length]} />
                    ))}
                  </Pie>
                  <RTooltip
                    formatter={(v) => [v ?? 0, t('order.stats.flights')]}
                    labelStyle={{ color: '#6B7280' }}
                  />
                  <Legend wrapperStyle={{ fontSize: 11 }} />
                </PieChart>
              </ResponsiveContainer>
            )}
          </Card>
        </Col>

        {/* Monthly amount area chart */}
        <Col xs={24} lg={12}>
          <Card size="small" title={t('order.stats.monthlyAmount')} className={styles.card}>
            {monthlyData.length === 0 ? (
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('order.stats.noData')} />
            ) : (
              <ResponsiveContainer width="100%" height={200}>
                <AreaChart data={monthlyData} margin={{ top: 5, right: 10, left: -10, bottom: 5 }}>
                  <CartesianGrid strokeDasharray="3 3" stroke="#E2E8F0" vertical={false} />
                  <XAxis dataKey="month" tick={{ fontSize: 11, fill: '#64748B' }} axisLine={{ stroke: '#E2E8F0' }} tickLine={false} />
                  <YAxis tick={{ fontSize: 11, fill: '#64748B' }} axisLine={false} tickLine={false} tickFormatter={v => `¥${v}`} />
                  <RTooltip
                    formatter={(v) => [`¥${v ?? 0}`, t('order.stats.amount')]}
                    labelStyle={{ color: '#475569' }}
                  />
                  <Area
                    type="monotone"
                    dataKey="amount"
                    stroke="#B45309"
                    fill="#F59E0B"
                    fillOpacity={0.14}
                    strokeWidth={2}
                  />
                </AreaChart>
              </ResponsiveContainer>
            )}
          </Card>
        </Col>

        {/* Order status donut */}
        <Col xs={24} lg={12}>
          <Card size="small" title={t('order.stats.statusDist')} className={styles.card}>
            {statusData.length === 0 ? (
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('order.stats.noData')} />
            ) : (
              <ResponsiveContainer width="100%" height={200}>
                <PieChart>
                  <Pie
                    data={statusData}
                    cx="50%"
                    cy="50%"
                    innerRadius={45}
                    outerRadius={80}
                    paddingAngle={3}
                    dataKey="value"
                    label={({ name, percent }) => `${name} ${((percent ?? 0) * 100).toFixed(0)}%`}
                  >
                    {statusData.map((_, index) => (
                      <Cell key={`cell-${index}`} fill={COLORS[index % COLORS.length]} />
                    ))}
                  </Pie>
                  <RTooltip labelStyle={{ color: '#6B7280' }} />
                  <Legend wrapperStyle={{ fontSize: 11 }} />
                </PieChart>
              </ResponsiveContainer>
            )}
          </Card>
        </Col>
      </Row>
    </div>
  );
};

export default OrderStatsChart;

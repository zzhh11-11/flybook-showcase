import React, { useMemo, useState } from 'react';
import { Card, Empty, Skeleton, Tooltip, Tag, Segmented } from 'antd';
import { useTranslation } from 'react-i18next';
import { LineChartOutlined, RiseOutlined, FallOutlined, MinusOutlined } from '@ant-design/icons';
import type { PriceCalendarItem } from '../types';
import styles from './PriceTrendChart.module.css';

interface PriceTrendChartProps {
  data: PriceCalendarItem[];
  loading?: boolean;
  selectedDate?: string;
  onDateSelect?: (date: string) => void;
}

type Metric = 'min' | 'avg';

const PriceTrendChart: React.FC<PriceTrendChartProps> = ({ data, loading, selectedDate, onDateSelect }) => {
  const { t } = useTranslation();
  const [metric, setMetric] = useState<Metric>('min');

  const points = useMemo(() => {
    if (!data?.length) return [];
    // Backend currently returns minPrice; avgPrice is optional. We always have minPrice.
    return data
      .filter((d): d is PriceCalendarItem & { minPrice: number } => d.minPrice !== null)
      .map(d => ({
        date: d.date,
        // Use minPrice for both metrics when avgPrice is not available
        value: (d as PriceCalendarItem & { avgPrice?: number | null }).avgPrice ?? d.minPrice,
        day: new Date(d.date).getDate(),
        month: new Date(d.date).getMonth() + 1,
        weekday: new Date(d.date).getDay(),
      }));
  }, [data, metric]);

  const stats = useMemo(() => {
    if (points.length === 0) return null;
    const values = points.map(p => p.value);
    const min = Math.min(...values);
    const max = Math.max(...values);
    const avg = values.reduce((a, b) => a + b, 0) / values.length;
    const halfIdx = Math.floor(values.length / 2);
    const firstHalf = values.slice(0, halfIdx);
    const secondHalf = values.slice(halfIdx);
    const firstAvg = firstHalf.reduce((a, b) => a + b, 0) / Math.max(1, firstHalf.length);
    const secondAvg = secondHalf.reduce((a, b) => a + b, 0) / Math.max(1, secondHalf.length);
    const trend = secondAvg - firstAvg;
    const cheapest = points.find(p => p.value === min);
    const mostExpensive = points.find(p => p.value === max);
    return { min, max, avg, trend, cheapest, mostExpensive };
  }, [points]);

  if (loading) {
    // 骨架高度对齐真实卡片（实测桌面端 ~511px），避免数据到达时把航班列表整体下推
    return <Card className={styles.card}><div className={styles.loadingShell}><Skeleton active paragraph={{ rows: 4 }} /></div></Card>;
  }
  if (!points.length) {
    return <Card className={styles.card}><Empty description={t('priceTrend.noData', { defaultValue: '暂无价格数据' })} image={Empty.PRESENTED_IMAGE_SIMPLE} /></Card>;
  }

  // Chart geometry
  const W = 720, H = 220;
  const padding = { top: 24, right: 24, bottom: 36, left: 48 };
  const chartW = W - padding.left - padding.right;
  const chartH = H - padding.top - padding.bottom;
  const minV = stats ? stats.min - 20 : 0;
  const maxV = stats ? stats.max + 20 : 100;
  const range = maxV - minV || 1;

  const xFor = (i: number) => padding.left + (i / Math.max(1, points.length - 1)) * chartW;
  const yFor = (v: number) => padding.top + chartH - ((v - minV) / range) * chartH;

  // Build path
  const pathD = points.map((p, i) => `${i === 0 ? 'M' : 'L'}${xFor(i).toFixed(2)},${yFor(p.value).toFixed(2)}`).join(' ');
  const areaD = `${pathD} L${xFor(points.length - 1).toFixed(2)},${(padding.top + chartH).toFixed(2)} L${xFor(0).toFixed(2)},${(padding.top + chartH).toFixed(2)} Z`;

  // Y-axis ticks
  const yTicks = 4;
  const yValues = Array.from({ length: yTicks + 1 }, (_, i) => minV + (range * i) / yTicks);

  // X-axis label: show every Nth label to avoid overlap
  const xLabelStep = Math.max(1, Math.ceil(points.length / 7));

  const trendPct = stats && stats.avg > 0 ? Math.round((stats.trend / stats.avg) * 100) : 0;
  const TrendIcon = !stats || Math.abs(trendPct) < 3 ? MinusOutlined : trendPct > 0 ? RiseOutlined : FallOutlined;

  return (
    <Card
      className={styles.card}
      title={<span className={styles.title}><LineChartOutlined /> {t('priceTrend.title', { defaultValue: '价格趋势' })}</span>}
      extra={
        <Segmented
          size="small"
          value={metric}
          onChange={(v) => setMetric(v as Metric)}
          options={[{ label: t('priceTrend.minPrice', { defaultValue: '最低价' }), value: 'min' }, { label: t('priceTrend.avgPrice', { defaultValue: '均价' }), value: 'avg' }]}
        />
      }
    >
      {/* Summary chips */}
      {stats && (
        <div className={styles.summaryRow}>
          <Tooltip title={t('priceTrend.cheapestTooltip', { date: stats.cheapest?.date, defaultValue: `${stats.cheapest?.date} 是这段时间内最便宜的日期` })}>
            <Tag color="green" className={styles.summaryTag}>
              {t('priceTrend.minLabel', { price: stats.min, defaultValue: `最低 ¥${stats.min}` })} · {stats.cheapest?.month}/{stats.cheapest?.day}
            </Tag>
          </Tooltip>
          <Tooltip title={t('priceTrend.mostExpensiveTooltip', { date: stats.mostExpensive?.date, defaultValue: `${stats.mostExpensive?.date} 是这段时间内最贵的日期` })}>
            <Tag color="red" className={styles.summaryTag}>
              {t('priceTrend.maxLabel', { price: stats.max, defaultValue: `最高 ¥${stats.max}` })} · {stats.mostExpensive?.month}/{stats.mostExpensive?.day}
            </Tag>
          </Tooltip>
          <Tooltip title={t('priceTrend.avgTrendTooltip', { defaultValue: '对比前半段与后半段的均价变化' })}>
            <Tag color={Math.abs(trendPct) < 3 ? 'default' : trendPct > 0 ? 'volcano' : 'cyan'} className={styles.summaryTag}>
              <TrendIcon style={{ marginRight: 4 }} />
              {trendPct > 0 ? '+' : ''}{trendPct}%
            </Tag>
          </Tooltip>
          <span className={styles.avgText}>{t('priceTrend.avgLabel', { price: Math.round(stats.avg), defaultValue: `均价 ¥${Math.round(stats.avg)}` })}</span>
        </div>
      )}

      {/* SVG Chart */}
      <div className={styles.chartWrap}>
        <svg viewBox={`0 0 ${W} ${H}`} preserveAspectRatio="xMidYMid meet" className={styles.svg}>
          <defs>
            <linearGradient id="priceArea" x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" stopColor="#007583" stopOpacity="0.30" />
              <stop offset="100%" stopColor="#007583" stopOpacity="0.02" />
            </linearGradient>
          </defs>

          {/* Y grid lines */}
          {yValues.map((v, i) => (
            <g key={`y-${i}`}>
              <line x1={padding.left} x2={W - padding.right} y1={yFor(v)} y2={yFor(v)} stroke="#F1F5F9" strokeDasharray="2,3" />
              <text x={padding.left - 8} y={yFor(v) + 4} fontSize="10" fill="#64748B" textAnchor="end">¥{Math.round(v)}</text>
            </g>
          ))}

          {/* Area */}
          <path d={areaD} fill="url(#priceArea)" />

          {/* Line */}
          <path d={pathD} fill="none" stroke="#007583" strokeWidth={2} strokeLinecap="round" strokeLinejoin="round" />

          {/* Points */}
          {points.map((p, i) => {
            const isSelected = selectedDate === p.date;
            const isCheapest = stats && p.value === stats.min;
            const fill = isSelected ? '#007583' : isCheapest ? '#10B981' : '#FFFFFF';
            const stroke = isCheapest ? '#10B981' : '#007583';
            return (
              <g key={p.date}>
                <circle
                  cx={xFor(i)} cy={yFor(p.value)} r={isSelected ? 6 : 4}
                  fill={fill} stroke={stroke} strokeWidth={2}
                  onClick={() => onDateSelect?.(p.date)}
                  style={{ cursor: 'pointer' }}
                />
                {isCheapest && (
                  <text x={xFor(i)} y={yFor(p.value) - 10} fontSize="9" fill="#10B981" textAnchor="middle" fontWeight="600">
                    ¥{p.value}
                  </text>
                )}
              </g>
            );
          })}

          {/* X axis labels */}
          {points.map((p, i) => (
            (i % xLabelStep === 0 || i === points.length - 1) ? (
              <text key={`x-${p.date}`} x={xFor(i)} y={H - 12} fontSize="10" fill="#64748B" textAnchor="middle">
                {p.month}/{p.day}
              </text>
            ) : null
          ))}
        </svg>
      </div>
    </Card>
  );
};

export default React.memo(PriceTrendChart);

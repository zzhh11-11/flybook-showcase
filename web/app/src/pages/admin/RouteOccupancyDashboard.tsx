import React, { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Button,
  Card,
  Col,
  Empty,
  Popconfirm,
  Progress,
  Row,
  Segmented,
  Space,
  Statistic,
  Table,
  Tag,
  Typography,
  message,
} from 'antd';
import { ReloadOutlined, RiseOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useDocumentTitle } from '../../hooks/useDocumentTitle';
import {
  ResponsiveContainer,
  ComposedChart,
  Line,
  Bar,
  XAxis,
  YAxis,
  CartesianGrid,
  Tooltip as ReTooltip,
} from 'recharts';
import {
  getRouteOccupancy,
  getRouteOccupancySuggestions,
  applyRouteOccupancySuggestion,
  type AdminRouteOccupancyDashboard,
  type AdminRouteOccupancyItem,
  type AdminOccupancySuggestion,
  type AdminOccupancyAction,
  type AdminOccupancySuggestionType,
} from '../../api/admin';
import { pageItemRender } from '../../utils/pagination';
import AdminPageHeader from '../../components/AdminPageHeader';
import styles from './RouteOccupancyDashboard.module.css';

const { Text } = Typography;

const WINDOW_OPTIONS = [7, 14, 30] as const;

/** 客座率分档配色：≥95 红 / ≥85 橙 / ≤30 蓝 / 其余绿 */
const occupancyColor = (v: number): string =>
  v >= 95 ? '#f5222d' : v >= 85 ? '#fa8c16' : v <= 30 ? '#1890ff' : '#52c41a';

/** 百分比展示（1 位小数） */
const pct = (v: number): number => Math.round(v * 10) / 10;

const routeKey = (r: { fromCode: string; toCode: string }): string =>
  `${r.fromCode}-${r.toCode}`;

const RouteOccupancyDashboard: React.FC = () => {
  // DEFECT D-12: 本页此前完全没有设置 document.title，浏览器标签停留在默认标题。
  useDocumentTitle('admin.occupancyManagement', '航线客座率');
  const { t } = useTranslation();
  const [days, setDays] = useState<number>(7);
  const [dashboard, setDashboard] = useState<AdminRouteOccupancyDashboard | null>(null);
  const [suggestions, setSuggestions] = useState<AdminOccupancySuggestion[]>([]);
  const [loading, setLoading] = useState(true);
  const [applyingId, setApplyingId] = useState<string | null>(null);
  const [selectedKey, setSelectedKey] = useState<string | null>(null);

  const fetchAll = useCallback(async () => {
    setLoading(true);
    try {
      const [dashRes, suggRes] = await Promise.all([
        getRouteOccupancy(days),
        getRouteOccupancySuggestions(days),
      ]);
      setDashboard(dashRes);
      setSuggestions(suggRes);
    } catch {
      message.error(t('admin.occupancyMgmt.loadFailed'));
    } finally {
      setLoading(false);
    }
  }, [days, t]);

  useEffect(() => {
    fetchAll();
  }, [fetchAll]);

  const suggestionTag = (type: AdminOccupancySuggestionType) => {
    if (type === 'UPSELL') return <Tag color="orange">{t('admin.occupancyMgmt.suggestionUpsell')}</Tag>;
    if (type === 'REDUCE') return <Tag color="blue">{t('admin.occupancyMgmt.suggestionReduce')}</Tag>;
    if (type === 'NEAR_FULL') return <Tag color="red">{t('admin.occupancyMgmt.suggestionNearFull')}</Tag>;
    return '-';
  };

  const handleApply = async (s: AdminOccupancySuggestion, a: AdminOccupancyAction) => {
    const id = `${s.routeId}:${a.action}`;
    setApplyingId(id);
    try {
      await applyRouteOccupancySuggestion({
        routeId: s.routeId,
        action: a.action,
        value: a.action === 'SET_DAILY_MIN' ? a.value ?? undefined : undefined,
      });
      message.success(t('admin.occupancyMgmt.applySuccess'));
      await fetchAll();
    } catch (err: unknown) {
      const e = err as { response?: { data?: { message?: string } }; message?: string } | null | undefined;
      message.error(e?.response?.data?.message || e?.message || t('admin.occupancyMgmt.applyFailed'));
    } finally {
      setApplyingId(null);
    }
  };

  const cols = useMemo(() => [
    {
      title: t('admin.occupancyMgmt.colRoute'), width: 190,
      render: (_: unknown, r: AdminRouteOccupancyItem) => (
        <Space>
          <Tag color="blue">{r.fromCode}</Tag>
          <span>→</span>
          <Tag color="blue">{r.toCode}</Tag>
          {!r.routeManaged && <Tag>{t('admin.occupancyMgmt.unmanaged')}</Tag>}
        </Space>
      ),
    },
    {
      title: t('admin.occupancyMgmt.colStatus'), width: 90,
      render: (_: unknown, r: AdminRouteOccupancyItem) => {
        if (!r.routeManaged || r.enabled == null) return '-';
        return r.enabled
          ? <Tag color="green">{t('admin.occupancyMgmt.statusEnabled')}</Tag>
          : <Tag>{t('admin.occupancyMgmt.statusDisabled')}</Tag>;
      },
    },
    {
      title: t('admin.occupancyMgmt.colDailyMin'), width: 120,
      render: (_: unknown, r: AdminRouteOccupancyItem) => {
        if (!r.routeManaged) return '-';
        if (r.currentDailyMinFlights === 0) return <Tag>{t('admin.routeMgmt.globalDefault')}</Tag>;
        return r.effectiveDailyMinFlights == null ? '-' : <Text>{r.effectiveDailyMinFlights}</Text>;
      },
    },
    {
      title: t('admin.occupancyMgmt.colFlightCount'), dataIndex: 'flightCount', width: 80,
    },
    {
      title: t('admin.occupancyMgmt.colTotalSeats'), dataIndex: 'totalSeats', width: 80,
    },
    {
      title: t('admin.occupancyMgmt.colSoldSeats'), dataIndex: 'soldSeats', width: 80,
    },
    {
      title: t('admin.occupancyMgmt.colOccupancy'), dataIndex: 'occupancy', width: 170,
      // 行内进度条没有文字标签，用航线 + 百分比拼出可访问名
      render: (v: number, r: { fromCode: string; toCode: string }) => (
        <Progress
          percent={pct(v)}
          size="small"
          strokeColor={occupancyColor(v)}
          aria-label={t('admin.occupancyMgmt.occupancyAria', {
            route: `${r.fromCode}-${r.toCode}`,
            percent: pct(v),
            defaultValue: `航线 ${r.fromCode}-${r.toCode} 的客座率 ${pct(v)}%`,
          })}
        />
      ),
    },
    {
      title: t('admin.occupancyMgmt.colSuggestion'), dataIndex: 'suggestionType', width: 100,
      render: (v: AdminOccupancySuggestionType) => suggestionTag(v),
    },
    {
      title: t('admin.occupancyMgmt.colTrend', { days }), width: 150,
      render: (_: unknown, r: AdminRouteOccupancyItem) => (
        <div style={{ display: 'flex', gap: 2, alignItems: 'center' }}>
          {(r.trend || []).map((d) => (
            <div
              key={d.date}
              title={`${d.date} ${pct(d.occupancy)}%`}
              style={{ width: 8, height: 16, borderRadius: 1, backgroundColor: occupancyColor(d.occupancy) }}
            />
          ))}
        </div>
      ),
    },
  ], [t, days]);

  const selected = useMemo(
    () => (dashboard?.routes || []).find((r) => routeKey(r) === selectedKey) || null,
    [dashboard, selectedKey],
  );

  return (
    <div className={styles.page}>
      <AdminPageHeader
        title={t('admin.occupancyMgmt.title')}
        subtitle={t('admin.occupancyMgmt.subtitle')}
        icon={<RiseOutlined aria-hidden="true" />}
      />
      <Card
        title={<Space><RiseOutlined style={{ color: '#4F46E5' }} />{t('admin.occupancyMgmt.title')}</Space>}
        extra={
          <Space>
            <Segmented
              value={days}
              onChange={(v) => setDays(v as number)}
              options={WINDOW_OPTIONS.map((n) => ({
                label: t('admin.occupancyMgmt.daysOption', { n }),
                value: n,
              }))}
            />
            <Button icon={<ReloadOutlined />} onClick={() => fetchAll()} loading={loading}>
              {t('admin.occupancyMgmt.refresh')}
            </Button>
          </Space>
        }
      >
        <Typography.Text type="secondary" style={{ display: 'block', marginBottom: 16 }}>
          {t('admin.occupancyMgmt.subtitle', { days })}
        </Typography.Text>

        <Row gutter={[16, 16]} style={{ marginBottom: 16 }}>
          <Col xs={24} sm={12} md={6}>
            <Card size="small">
              <Statistic
                title={t('admin.occupancyMgmt.kpiOverallOccupancy')}
                value={dashboard ? pct(dashboard.overallOccupancy) : 0}
                suffix="%"
                loading={loading && !dashboard}
              />
            </Card>
          </Col>
          <Col xs={24} sm={12} md={6}>
            <Card size="small">
              <Statistic
                title={t('admin.occupancyMgmt.kpiTotalRoutes')}
                value={dashboard?.totalRoutes ?? 0}
                loading={loading && !dashboard}
              />
            </Card>
          </Col>
          <Col xs={24} sm={12} md={6}>
            <Card size="small">
              <Statistic
                title={t('admin.occupancyMgmt.kpiTotalFlights')}
                value={dashboard?.totalFlights ?? 0}
                loading={loading && !dashboard}
              />
            </Card>
          </Col>
          <Col xs={24} sm={12} md={6}>
            <Card size="small">
              <Statistic
                title={t('admin.occupancyMgmt.kpiPendingSuggestions')}
                value={dashboard?.suggestionCount ?? 0}
                valueStyle={{ color: '#cf1322' }}
                loading={loading && !dashboard}
              />
            </Card>
          </Col>
        </Row>

        {suggestions.length > 0 && (
          <Card size="small" title={t('admin.occupancyMgmt.suggestionsTitle')} style={{ marginBottom: 16 }}>
            {suggestions.map((s, idx) => (
              <div
                key={`${s.routeId}-${s.type}-${idx}`}
                style={{
                  display: 'flex',
                  flexWrap: 'wrap',
                  alignItems: 'center',
                  gap: 12,
                  padding: '8px 0',
                  borderBottom: idx < suggestions.length - 1 ? '1px solid rgba(0,0,0,0.06)' : 'none',
                }}
              >
                {suggestionTag(s.type)}
                <Text strong>{s.fromCode} → {s.toCode}</Text>
                <Text>{t('admin.occupancyMgmt.colOccupancy')} {pct(s.occupancy)}%</Text>
                <Text type="secondary">
                  {t('admin.occupancyMgmt.avgDailyFlights')} {pct(s.avgDailyFlights)}
                </Text>
                <Text type="secondary" style={{ flex: 1, minWidth: 200 }}>{s.reason}</Text>
                <Space>
                  {s.actions.map((a) => {
                    const applying = applyingId === `${s.routeId}:${a.action}`;
                    if (a.action === 'DISABLE') {
                      return (
                        <Popconfirm
                          key={a.action}
                          title={t('admin.occupancyMgmt.confirmDisable', { route: `${s.fromCode}-${s.toCode}` })}
                          okButtonProps={{ danger: true }}
                          onConfirm={() => handleApply(s, a)}
                        >
                          <Button size="small" danger loading={applying}>
                            {a.label || t('admin.occupancyMgmt.actionDisable')}
                          </Button>
                        </Popconfirm>
                      );
                    }
                    const targetValue = a.value ?? s.suggestedValue;
                    return (
                      <Popconfirm
                        key={a.action}
                        title={t('admin.occupancyMgmt.confirmSetDailyMin', {
                          route: `${s.fromCode}-${s.toCode}`,
                          value: targetValue ?? '-',
                        })}
                        onConfirm={() => handleApply(s, a)}
                      >
                        <Button size="small" type="primary" loading={applying}>
                          {a.label || t('admin.occupancyMgmt.actionSetMin', { value: targetValue ?? '-' })}
                        </Button>
                      </Popconfirm>
                    );
                  })}
                </Space>
              </div>
            ))}
          </Card>
        )}

        <Table
          dataSource={dashboard?.routes || []}
          columns={cols}
          rowKey={(r: AdminRouteOccupancyItem) => routeKey(r)}
          loading={loading}
          pagination={{ showSizeChanger: true, defaultPageSize: 20, pageSizeOptions: [10, 20, 50, 100], itemRender: pageItemRender }}
          size="middle"
          onRow={(r: AdminRouteOccupancyItem) => ({
            onClick: () => setSelectedKey(routeKey(r)),
            style: { cursor: 'pointer' },
          })}
        />

        {selected && (selected.trend || []).length > 0 ? (
          <Card
            size="small"
            style={{ marginTop: 16 }}
            title={t('admin.occupancyMgmt.trendCardTitle', {
              route: `${selected.fromCode} → ${selected.toCode}`,
            })}
          >
            <ResponsiveContainer width="100%" height={280}>
              <ComposedChart
                data={selected.trend}
                margin={{ top: 16, right: 16, bottom: 8, left: 8 }}
              >
                <CartesianGrid strokeDasharray="3 3" vertical={false} />
                <XAxis dataKey="date" tick={{ fontSize: 12 }} />
                <YAxis yAxisId="count" tick={{ fontSize: 12 }} allowDecimals={false} />
                <YAxis yAxisId="occ" orientation="right" domain={[0, 100]} tick={{ fontSize: 12 }} />
                <ReTooltip />
                <Bar
                  yAxisId="count"
                  dataKey="flightCount"
                  name={t('admin.occupancyMgmt.chartFlights')}
                  fill="#4F46E5"
                  radius={[4, 4, 0, 0]}
                  barSize={24}
                />
                <Line
                  yAxisId="occ"
                  dataKey="occupancy"
                  name={t('admin.occupancyMgmt.chartOccupancy')}
                  stroke="#fa8c16"
                  strokeWidth={2}
                />
              </ComposedChart>
            </ResponsiveContainer>
          </Card>
        ) : (
          <Card size="small" style={{ marginTop: 16 }}>
            <Empty description={t('admin.occupancyMgmt.trendEmpty')} />
          </Card>
        )}
      </Card>
    </div>
  );
};

export default RouteOccupancyDashboard;

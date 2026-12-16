import React, { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Button,
  Card,
  Col,
  DatePicker,
  Empty,
  Row,
  Segmented,
  Space,
  Spin,
  Switch,
  Table,
  Tag,
  Tooltip,
  Typography,
  message,
} from 'antd';
import {
  RocketOutlined,
  ThunderboltOutlined,
  CheckCircleOutlined,
  ExclamationCircleOutlined,
  CloseCircleOutlined,
  CheckSquareOutlined,
  PieChartOutlined,
  PercentageOutlined,
  TeamOutlined,
  DollarOutlined,
  MonitorOutlined,
  ReloadOutlined,
} from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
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
  getAircraftUtilization,
  getFlightAlerts,
  getFlightMonitorOverview,
  getFlightStatusDistribution,
  getFlightTimeline,
  getLoadFactorHeatmap,
  getRouteExecution,
  type AircraftUtilizationItem,
  type FlightAlertItem,
  type FlightHourlyItem,
  type FlightMonitorOverviewVO,
  type FlightStatusItem,
  type LoadFactorRouteItem,
  type RouteExecutionItem,
} from '../../api/admin';
import { logger } from '../../utils/logger';
import { pageItemRender } from '../../utils/pagination';
import AdminPageHeader from '../../components/AdminPageHeader';
import styles from './FlightMonitorDashboard.module.css';
import { formatPageTitle } from '../../hooks/useDocumentTitle';

const { Text } = Typography;

/** 状态 → 饼图扇区颜色映射。 */
const STATUS_COLORS: Record<string, string> = {
  SCHEDULED: '#2563EB',
  DEPARTED: '#10B981',
  ARRIVED: '#06B6D4',
  DELAYED: '#F59E0B',
  CANCELLED: '#EF4444',
  NORMAL: '#10B981',
};

const formatAmount = (n?: number): string =>
  n != null ? `¥${Number(n).toLocaleString()}` : '¥0';

const formatPercent = (n?: number): string =>
  n != null ? `${Number(n).toFixed(1)}%` : '0.0%';

/** 将分钟数格式化为 Xh Ym。 */
const formatMinutes = (mins?: number): string => {
  if (mins == null || Number.isNaN(mins)) return '-';
  const m = Math.max(0, Math.floor(mins));
  const h = Math.floor(m / 60);
  const rest = m % 60;
  return `${h}h ${rest}m`;
};

interface KpiCardDescriptor {
  key: string;
  title: string;
  value: string;
  icon: React.ReactNode;
  color: string;
  /** 'warn' | 'danger' | undefined 触发高亮色 */
  highlight?: 'warn' | 'danger';
}

const FlightMonitorDashboard: React.FC = () => {
  const { t } = useTranslation();
  const navigate = useNavigate();

  // ── 自动刷新状态 ────────────────────────────────────────────────────────────
  const [autoRefresh, setAutoRefresh] = useState<boolean>(true);
  const [intervalSec, setIntervalSec] = useState<number>(30);
  const [refreshing, setRefreshing] = useState<boolean>(false);

  // ── 各模块数据状态 ──────────────────────────────────────────────────────────
  const [overview, setOverview] = useState<FlightMonitorOverviewVO | null>(null);
  const [statusDist, setStatusDist] = useState<FlightStatusItem[]>([]);
  const [heatmapDate, setHeatmapDate] = useState<Dayjs>(dayjs());
  const [heatmapRoutes, setHeatmapRoutes] = useState<LoadFactorRouteItem[]>([]);
  const [routeDays, setRouteDays] = useState<number>(7);
  const [routeExec, setRouteExec] = useState<RouteExecutionItem[]>([]);
  const [aircraftDays, setAircraftDays] = useState<number>(7);
  const [aircraft, setAircraft] = useState<AircraftUtilizationItem[]>([]);
  const [alerts, setAlerts] = useState<FlightAlertItem[]>([]);
  const [hourly, setHourly] = useState<FlightHourlyItem[]>([]);

  useEffect(() => {
    document.title = formatPageTitle(t('admin.flightMonitor.pageTitle', {
      defaultValue: '航班运营监控大屏',
    }));
  }, [t]);

  // ── 全量拉取所有 7 个 API ───────────────────────────────────────────────────
  const fetchAll = useCallback(async () => {
    setRefreshing(true);
    const results = await Promise.allSettled([
      getFlightMonitorOverview(),
      getFlightStatusDistribution(),
      getLoadFactorHeatmap(heatmapDate.format('YYYY-MM-DD')),
      getRouteExecution(routeDays),
      getAircraftUtilization(aircraftDays),
      getFlightAlerts(),
      getFlightTimeline(),
    ]);

    // Overview
    if (results[0].status === 'fulfilled') {
      setOverview(results[0].value);
    } else {
      logger.error(
        'Failed to fetch flight monitor overview',
        results[0].reason instanceof Error ? results[0].reason : undefined,
      );
      message.error(
        t('admin.flightMonitor.fetchOverviewFailed', {
          defaultValue: '获取监控总览失败',
        }),
      );
    }

    // Status distribution
    if (results[1].status === 'fulfilled') {
      setStatusDist(results[1].value.items || []);
    } else {
      logger.error(
        'Failed to fetch flight status distribution',
        results[1].reason instanceof Error ? results[1].reason : undefined,
      );
      message.error(
        t('admin.flightMonitor.fetchStatusFailed', {
          defaultValue: '获取状态分布失败',
        }),
      );
    }

    // Load factor heatmap
    if (results[2].status === 'fulfilled') {
      setHeatmapRoutes(results[2].value.routes || []);
    } else {
      logger.error(
        'Failed to fetch load factor heatmap',
        results[2].reason instanceof Error ? results[2].reason : undefined,
      );
      message.error(
        t('admin.flightMonitor.fetchHeatmapFailed', {
          defaultValue: '获取上座率热力图失败',
        }),
      );
    }

    // Route execution
    if (results[3].status === 'fulfilled') {
      setRouteExec(results[3].value.routes || []);
    } else {
      logger.error(
        'Failed to fetch route execution',
        results[3].reason instanceof Error ? results[3].reason : undefined,
      );
      message.error(
        t('admin.flightMonitor.fetchRouteExecFailed', {
          defaultValue: '获取航线执行率失败',
        }),
      );
    }

    // Aircraft utilization
    if (results[4].status === 'fulfilled') {
      setAircraft(results[4].value.aircrafts || []);
    } else {
      logger.error(
        'Failed to fetch aircraft utilization',
        results[4].reason instanceof Error ? results[4].reason : undefined,
      );
      message.error(
        t('admin.flightMonitor.fetchAircraftFailed', {
          defaultValue: '获取机型利用率失败',
        }),
      );
    }

    // Alerts
    if (results[5].status === 'fulfilled') {
      setAlerts(results[5].value.alerts || []);
    } else {
      logger.error(
        'Failed to fetch flight alerts',
        results[5].reason instanceof Error ? results[5].reason : undefined,
      );
      message.error(
        t('admin.flightMonitor.fetchAlertsFailed', {
          defaultValue: '获取异常告警失败',
        }),
      );
    }

    // Timeline
    if (results[6].status === 'fulfilled') {
      setHourly(results[6].value.hourly || []);
    } else {
      logger.error(
        'Failed to fetch flight timeline',
        results[6].reason instanceof Error ? results[6].reason : undefined,
      );
      message.error(
        t('admin.flightMonitor.fetchTimelineFailed', {
          defaultValue: '获取航班时间轴失败',
        }),
      );
    }

    setRefreshing(false);
  }, [heatmapDate, routeDays, aircraftDays, t]);

  // 初次加载
  useEffect(() => {
    fetchAll();
  }, []);

  // 自动刷新定时器
  useEffect(() => {
    if (!autoRefresh) return;
    const ms = intervalSec * 1000;
    const id = setInterval(() => {
      fetchAll();
    }, ms);
    return () => clearInterval(id);
  }, [autoRefresh, intervalSec, fetchAll]);

  // 日期/天数变化时重新拉取对应模块
  useEffect(() => {
    let cancelled = false;
    (async () => {
      try {
        const data = await getLoadFactorHeatmap(heatmapDate.format('YYYY-MM-DD'));
        if (!cancelled) setHeatmapRoutes(data.routes || []);
      } catch (err) {
        logger.error(
          'Failed to refetch load factor heatmap',
          err instanceof Error ? err : undefined,
        );
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [heatmapDate]);

  useEffect(() => {
    let cancelled = false;
    (async () => {
      try {
        const data = await getRouteExecution(routeDays);
        if (!cancelled) setRouteExec(data.routes || []);
      } catch (err) {
        logger.error(
          'Failed to refetch route execution',
          err instanceof Error ? err : undefined,
        );
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [routeDays]);

  useEffect(() => {
    let cancelled = false;
    (async () => {
      try {
        const data = await getAircraftUtilization(aircraftDays);
        if (!cancelled) setAircraft(data.aircrafts || []);
      } catch (err) {
        logger.error(
          'Failed to refetch aircraft utilization',
          err instanceof Error ? err : undefined,
        );
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [aircraftDays]);

  // ── KPI 卡片描述 ────────────────────────────────────────────────────────────
  const kpiCards = useMemo<KpiCardDescriptor[]>(() => {
    const o = overview;
    const delayed = Number(o?.delayed ?? 0);
    const cancelled = Number(o?.cancelled ?? 0);
    const loadFactor = Number(o?.avgLoadFactor ?? 0);
    const execRate = Number(o?.executionRate ?? 0);
    return [
      {
        key: 'totalScheduled',
        title: t('admin.flightMonitor.kpiTotalScheduled', { defaultValue: '计划航班' }),
        value: String(o?.totalScheduled ?? 0),
        icon: <RocketOutlined />,
        color: '#2563EB',
      },
      {
        key: 'departed',
        title: t('admin.flightMonitor.kpiDeparted', { defaultValue: '已起飞' }),
        value: String(o?.departed ?? 0),
        icon: <ThunderboltOutlined />,
        color: '#10B981',
      },
      {
        key: 'arrived',
        title: t('admin.flightMonitor.kpiArrived', { defaultValue: '已到达' }),
        value: String(o?.arrived ?? 0),
        icon: <CheckCircleOutlined />,
        color: '#06B6D4',
      },
      {
        key: 'delayed',
        title: t('admin.flightMonitor.kpiDelayed', { defaultValue: '延误' }),
        value: String(delayed),
        icon: <ExclamationCircleOutlined />,
        color: '#F59E0B',
        highlight: delayed > 0 ? 'warn' : undefined,
      },
      {
        key: 'cancelled',
        title: t('admin.flightMonitor.kpiCancelled', { defaultValue: '取消' }),
        value: String(cancelled),
        icon: <CloseCircleOutlined />,
        color: '#EF4444',
        highlight: cancelled > 0 ? 'danger' : undefined,
      },
      {
        key: 'normal',
        title: t('admin.flightMonitor.kpiNormal', { defaultValue: '正常' }),
        value: String(o?.normal ?? 0),
        icon: <CheckSquareOutlined />,
        color: '#10B981',
      },
      {
        key: 'avgLoadFactor',
        title: t('admin.flightMonitor.kpiAvgLoadFactor', { defaultValue: '平均上座率' }),
        value: formatPercent(loadFactor),
        icon: <PieChartOutlined />,
        color: '#8B5CF6',
        highlight: loadFactor < 50 ? 'warn' : undefined,
      },
      {
        key: 'executionRate',
        title: t('admin.flightMonitor.kpiExecutionRate', { defaultValue: '执行率' }),
        value: formatPercent(execRate),
        icon: <PercentageOutlined />,
        color: '#2563EB',
        highlight: execRate < 90 ? 'danger' : undefined,
      },
      {
        key: 'totalPassengers',
        title: t('admin.flightMonitor.kpiTotalPassengers', { defaultValue: '预计旅客数' }),
        value: (o?.totalPassengers ?? 0).toLocaleString(),
        icon: <TeamOutlined />,
        color: '#06B6D4',
      },
      {
        key: 'totalRevenue',
        title: t('admin.flightMonitor.kpiTotalRevenue', { defaultValue: '预计收入' }),
        value: formatAmount(o?.totalRevenue),
        icon: <DollarOutlined />,
        color: '#D4AC0D',
      },
    ];
  }, [overview, t]);

  // ── 告警表格列 ──────────────────────────────────────────────────────────────
  const alertColumns = useMemo(
    () => [
      {
        title: t('admin.flightMonitor.colAlertLevel', { defaultValue: '等级' }),
        dataIndex: 'alertLevel',
        width: 80,
        render: (v: FlightAlertItem['alertLevel']) => {
          const color =
            v === 'CRITICAL' ? 'red' : v === 'WARNING' ? 'orange' : 'blue';
          return <Tag color={color}>{v}</Tag>;
        },
      },
      {
        title: t('admin.flightMonitor.colFlightNo', { defaultValue: '航班号' }),
        dataIndex: 'flightNo',
        width: 110,
      },
      {
        title: t('admin.flightMonitor.colRoute', { defaultValue: '航线' }),
        dataIndex: 'route',
        width: 140,
      },
      {
        title: t('admin.flightMonitor.colScheduledTime', { defaultValue: '计划时间' }),
        dataIndex: 'scheduledTime',
        width: 160,
        render: (v?: string) =>
          v ? dayjs(v).format('YYYY-MM-DD HH:mm') : '-',
      },
      {
        title: t('admin.flightMonitor.colAlertType', { defaultValue: '告警类型' }),
        dataIndex: 'alertType',
        width: 110,
      },
      {
        title: t('admin.flightMonitor.colDetail', { defaultValue: '详情' }),
        dataIndex: 'detail',
        ellipsis: true,
      },
    ],
    [t],
  );

  // ── 上座率热力图表格列 ──────────────────────────────────────────────────────
  const heatmapColumns = useMemo(
    () => [
      {
        title: t('admin.flightMonitor.colRoute', { defaultValue: '航线' }),
        dataIndex: 'route',
        width: 140,
      },
      {
        title: t('admin.flightMonitor.colFlightCount', { defaultValue: '航班数' }),
        dataIndex: 'flightCount',
        width: 90,
        render: (v: number) => v ?? 0,
      },
      {
        title: t('admin.flightMonitor.colTotalSeats', { defaultValue: '总座位' }),
        dataIndex: 'totalSeats',
        width: 90,
        render: (v: number) => v ?? 0,
      },
      {
        title: t('admin.flightMonitor.colSoldSeats', { defaultValue: '已售' }),
        dataIndex: 'soldSeats',
        width: 90,
        render: (v: number) => v ?? 0,
      },
      {
        title: t('admin.flightMonitor.colLoadFactor', { defaultValue: '上座率' }),
        dataIndex: 'loadFactor',
        width: 110,
        render: (v: number) => {
          const rate = Number(v ?? 0);
          const color = rate < 30 ? 'red' : rate < 50 ? 'orange' : rate < 80 ? 'gold' : 'green';
          return <Tag color={color}>{formatPercent(rate)}</Tag>;
        },
      },
    ],
    [t],
  );

  // ── 航线执行率表格列 ────────────────────────────────────────────────────────
  const routeExecColumns = useMemo(
    () => [
      {
        title: t('admin.flightMonitor.colRoute', { defaultValue: '航线' }),
        dataIndex: 'route',
        width: 160,
      },
      {
        title: t('admin.flightMonitor.colScheduledCount', { defaultValue: '计划' }),
        dataIndex: 'scheduledCount',
        width: 90,
        render: (v: number) => v ?? 0,
      },
      {
        title: t('admin.flightMonitor.colExecutedCount', { defaultValue: '执行' }),
        dataIndex: 'executedCount',
        width: 90,
        render: (v: number) => v ?? 0,
      },
      {
        title: t('admin.flightMonitor.colCancelledCount', { defaultValue: '取消' }),
        dataIndex: 'cancelledCount',
        width: 90,
        render: (v: number) => v ?? 0,
      },
      {
        title: t('admin.flightMonitor.colExecutionRate', { defaultValue: '执行率' }),
        dataIndex: 'executionRate',
        width: 110,
        render: (v: number) => {
          const rate = Number(v ?? 0);
          const color = rate < 70 ? 'red' : rate < 90 ? 'orange' : 'green';
          return <Tag color={color}>{formatPercent(rate)}</Tag>;
        },
      },
    ],
    [t],
  );

  // ── 机型利用率表格列 ────────────────────────────────────────────────────────
  const aircraftColumns = useMemo(
    () => [
      {
        title: t('admin.flightMonitor.colAircraftType', { defaultValue: '机型' }),
        dataIndex: 'aircraftType',
        width: 120,
      },
      {
        title: t('admin.flightMonitor.colFlightCount', { defaultValue: '架次' }),
        dataIndex: 'flightCount',
        width: 90,
        render: (v: number) => v ?? 0,
      },
      {
        title: t('admin.flightMonitor.colTotalDuration', { defaultValue: '总时长' }),
        dataIndex: 'totalDurationMinutes',
        width: 110,
        render: (v: number) => formatMinutes(v),
      },
      {
        title: t('admin.flightMonitor.colDailyAvgFlights', { defaultValue: '日均架次' }),
        dataIndex: 'dailyAvgFlights',
        width: 110,
        render: (v: number) => (v ?? 0).toFixed(1),
      },
      {
        title: t('admin.flightMonitor.colUtilizationRate', { defaultValue: '利用率' }),
        dataIndex: 'avgUtilizationRate',
        width: 110,
        render: (v: number) => {
          const rate = Number(v ?? 0);
          const color = rate < 50 ? 'red' : rate < 75 ? 'orange' : 'green';
          return <Tag color={color}>{formatPercent(rate)}</Tag>;
        },
      },
    ],
    [t],
  );

  // ── 上座率热力图 Top10 柱状图数据 ───────────────────────────────────────────
  const topHeatmapRoutes = useMemo(
    () =>
      [...heatmapRoutes]
        .sort((a, b) => (b.loadFactor ?? 0) - (a.loadFactor ?? 0))
        .slice(0, 10),
    [heatmapRoutes],
  );

  const getLoadFactorBarColor = (rate: number): string => {
    if (rate < 30) return '#EF4444';
    if (rate < 50) return '#F59E0B';
    if (rate < 80) return '#FACC15';
    return '#10B981';
  };

  // ── 渲染 KPI 卡片 ───────────────────────────────────────────────────────────
  const renderKpiCard = (card: KpiCardDescriptor) => {
    const valueClass =
      card.highlight === 'danger'
        ? `${styles.kpiValue} ${styles.kpiValueDanger}`
        : card.highlight === 'warn'
          ? `${styles.kpiValue} ${styles.kpiValueWarn}`
          : styles.kpiValue;
    return (
      <div
        key={card.key}
        className={styles.kpiCard}
        style={{ opacity: refreshing && !overview ? 0.6 : 1 }}
      >
        <div
          className={styles.kpiIcon}
          style={{ background: `${card.color}1a`, color: card.color }}
        >
          {card.icon}
        </div>
        <div className={styles.kpiBody}>
          <div className={styles.kpiTitle}>{card.title}</div>
          <div className={valueClass}>{card.value}</div>
        </div>
      </div>
    );
  };

  // ── 告警行点击跳转 ──────────────────────────────────────────────────────────
  const handleAlertClick = useCallback(
    (record: FlightAlertItem) => {
      navigate(`/flight-tracker?flightNo=${encodeURIComponent(record.flightNo)}`);
    },
    [navigate],
  );

  return (
    <div className={styles.container} role="region" aria-label={t('admin.flightMonitor.title', { defaultValue: '航班运营监控大屏' })}>
      {/* ── 页面顶部 ─────────────────────────────────────────────────────────── */}
      <AdminPageHeader
        icon={<MonitorOutlined aria-hidden="true" />}
        title={
          <>
            {t('admin.flightMonitor.title', { defaultValue: '航班运营监控大屏' })}
            <Tooltip
              title={t('admin.flightMonitor.titleTooltip', {
                defaultValue:
                  '实时监控航班状态分布、上座率热力图、航线执行率、机型利用率与异常告警',
              })}
            >
              <span style={{ fontSize: 14, cursor: 'help', marginLeft: 4 }}>ⓘ</span>
            </Tooltip>
          </>
        }
        subtitle={t('admin.flightMonitor.subtitle', {
          defaultValue: '实时航班状态、上座率热力图、异常告警',
        })}
        eyebrow={t('admin.flightMonitor.eyebrow', { defaultValue: 'Live Flight Deck' })}
        extra={
          <Space wrap>
            <span className={styles.refreshLabel}>
              {t('admin.flightMonitor.autoRefresh', { defaultValue: '自动刷新' })}
              <Switch
                checked={autoRefresh}
                onChange={setAutoRefresh}
                size="small"
                aria-label={t('admin.flightMonitor.autoRefresh', { defaultValue: '自动刷新' })}
              />
            </span>
            <Segmented
              size="small"
              value={intervalSec}
              onChange={(val) => setIntervalSec(Number(val))}
              options={[
                { label: '30s', value: 30 },
                { label: '60s', value: 60 },
              ]}
            />
            <Button
              icon={<ReloadOutlined />}
              onClick={fetchAll}
              loading={refreshing}
              size="small"
              ghost
            >
              {t('admin.flightMonitor.refreshNow', { defaultValue: '立即刷新' })}
            </Button>
          </Space>
        }
      />

      {/* ── KPI 工作台 (5 × 2) ────────────────────────────────────────────────── */}
      <div className={styles.kpiGrid}>
        {refreshing && !overview ? (
          <div style={{ gridColumn: '1 / -1' }}>
            <Spin size="large" className={styles.centerSpin} />
          </div>
        ) : (
          kpiCards.map(renderKpiCard)
        )}
      </div>

      {/* ── 状态分布 + 异常告警 ───────────────────────────────────────────────── */}
      <Row gutter={[16, 16]}>
        <Col xs={24} lg={10}>
          <Card
            className={styles.sectionCard}
            title={
              <Space>
                <PieChartOutlined style={{ color: '#8B5CF6' }} aria-hidden="true" />
                {t('admin.flightMonitor.statusDistTitle', { defaultValue: '状态分布' })}
              </Space>
            }
          >
            {refreshing && statusDist.length === 0 ? (
              <Spin size="large" className={styles.centerSpin} />
            ) : statusDist.length === 0 ? (
              <Empty
                description={t('admin.flightMonitor.noStatusData', {
                  defaultValue: '暂无状态数据',
                })}
              />
            ) : (
              <div className={styles.chartContainer}>
                <ResponsiveContainer width="100%" height="100%">
                  <RePieChart>
                    <Pie
                      data={statusDist}
                      dataKey="count"
                      nameKey="status"
                      cx="50%"
                      cy="50%"
                      outerRadius={100}
                      // eslint-disable-next-line @typescript-eslint/no-explicit-any
                      label={(entry: any) =>
                        `${entry.status ?? ''} ${formatPercent(entry.percentage)}`
                      }
                    >
                      {statusDist.map((item) => (
                        <Cell
                          key={item.status}
                          fill={STATUS_COLORS[item.status] || '#94A3B8'}
                        />
                      ))}
                    </Pie>
                    <ReTooltip
                      // eslint-disable-next-line @typescript-eslint/no-explicit-any
                      formatter={(value: any, name: any) => {
                        const item = statusDist.find((s) => s.status === name);
                        return [
                          `${value} (${formatPercent(item?.percentage)})`,
                          name,
                        ];
                      }}
                    />
                    <Legend />
                  </RePieChart>
                </ResponsiveContainer>
              </div>
            )}
          </Card>
        </Col>
        <Col xs={24} lg={14}>
          <Card
            className={styles.sectionCard}
            title={
              <Space>
                <ExclamationCircleOutlined style={{ color: '#EF4444' }} aria-hidden="true" />
                {t('admin.flightMonitor.alertsTitle', { defaultValue: '异常航班告警' })}
              </Space>
            }
            extra={
              <Tag color="red">
                {t('admin.flightMonitor.alertCount', {
                  count: alerts.length,
                  defaultValue: `${alerts.length} 条`,
                })}
              </Tag>
            }
          >
            <Table<FlightAlertItem>
              rowKey="flightId"
              size="small"
              dataSource={alerts.slice(0, 50)}
              columns={alertColumns}
              pagination={{ pageSize: 10, showSizeChanger: false, itemRender: pageItemRender }}
              scroll={{ x: 720 }}
              loading={refreshing && alerts.length === 0}
              onRow={(record) => ({
                onClick: () => handleAlertClick(record),
                className: styles.alertRow,
              })}
              locale={{
                emptyText: (
                  <Empty
                    description={t('admin.flightMonitor.noAlerts', {
                      defaultValue: '暂无异常告警',
                    })}
                  />
                ),
              }}
            />
          </Card>
        </Col>
      </Row>

      {/* ── 航线上座率热力图 ─────────────────────────────────────────────────── */}
      <Card
        className={styles.sectionCard}
        title={
          <Space>
            <PieChartOutlined style={{ color: '#8B5CF6' }} aria-hidden="true" />
            {t('admin.flightMonitor.heatmapTitle', { defaultValue: '航线上座率热力图' })}
          </Space>
        }
        extra={
          <DatePicker
            value={heatmapDate}
            onChange={(d) => d && setHeatmapDate(d)}
            allowClear={false}
          />
        }
      >
        <Row gutter={[16, 16]}>
          <Col xs={24} lg={14}>
            <Text type="secondary" className={styles.sectionHint}>
              {t('admin.flightMonitor.heatmapTableHint', { defaultValue: '航线明细' })}
            </Text>
            <Table<LoadFactorRouteItem>
              rowKey="route"
              size="small"
              dataSource={heatmapRoutes}
              columns={heatmapColumns}
              pagination={{ pageSize: 10, showSizeChanger: false, itemRender: pageItemRender }}
              scroll={{ x: 560 }}
              loading={refreshing && heatmapRoutes.length === 0}
              locale={{
                emptyText: (
                  <Empty
                    description={t('admin.flightMonitor.noHeatmapData', {
                      defaultValue: '暂无上座率数据',
                    })}
                  />
                ),
              }}
            />
          </Col>
          <Col xs={24} lg={10}>
            <Text type="secondary" className={styles.sectionHint}>
              {t('admin.flightMonitor.topLoadFactorChart', {
                defaultValue: 'Top 10 上座率航线',
              })}
            </Text>
            {refreshing && topHeatmapRoutes.length === 0 ? (
              <Spin size="large" className={styles.centerSpin} />
            ) : topHeatmapRoutes.length === 0 ? (
              <Empty
                description={t('admin.flightMonitor.noChartData', {
                  defaultValue: '暂无图表数据',
                })}
              />
            ) : (
              <div className={styles.chartContainer}>
                <ResponsiveContainer width="100%" height="100%">
                  <ReBarChart
                    data={topHeatmapRoutes}
                    layout="vertical"
                    margin={{ top: 8, right: 16, bottom: 8, left: 8 }}
                  >
                    <CartesianGrid strokeDasharray="3 3" horizontal={false} />
                    <XAxis type="number" tick={{ fontSize: 11 }} unit="%" />
                    <YAxis
                      type="category"
                      dataKey="route"
                      width={90}
                      tick={{ fontSize: 11 }}
                    />
                    <ReTooltip
                      // eslint-disable-next-line @typescript-eslint/no-explicit-any
                      formatter={(value: any) => [formatPercent(Number(value)), t('admin.flightMonitor.loadFactorLabel', { defaultValue: '上座率' })]}
                    />
                    <Bar dataKey="loadFactor" name={t('admin.flightMonitor.loadFactorLabel', { defaultValue: '上座率' })} radius={[0, 4, 4, 0]}>
                      {topHeatmapRoutes.map((item) => (
                        <Cell
                          key={item.route}
                          fill={getLoadFactorBarColor(Number(item.loadFactor ?? 0))}
                        />
                      ))}
                    </Bar>
                  </ReBarChart>
                </ResponsiveContainer>
              </div>
            )}
          </Col>
        </Row>
      </Card>

      {/* ── 航线执行率 ───────────────────────────────────────────────────────── */}
      <Card
        className={styles.sectionCard}
        title={
          <Space>
            <CheckSquareOutlined style={{ color: '#10B981' }} aria-hidden="true" />
            {t('admin.flightMonitor.routeExecTitle', { defaultValue: '航线执行率' })}
          </Space>
        }
        extra={
          <Segmented
            value={routeDays}
            onChange={(val) => setRouteDays(Number(val))}
            options={[
              { label: t('admin.flightMonitor.daysSuffix', { count: 7, defaultValue: '{{count}}天' }), value: 7 },
              { label: t('admin.flightMonitor.daysSuffix', { count: 30, defaultValue: '{{count}}天' }), value: 30 },
            ]}
          />
        }
      >
        <Table<RouteExecutionItem>
          rowKey="route"
          size="small"
          dataSource={routeExec}
          columns={routeExecColumns}
          pagination={{ pageSize: 10, showSizeChanger: false, itemRender: pageItemRender }}
          scroll={{ x: 560 }}
          loading={refreshing && routeExec.length === 0}
          locale={{
            emptyText: (
              <Empty
                description={t('admin.flightMonitor.noRouteExecData', {
                  defaultValue: '暂无执行率数据',
                })}
              />
            ),
          }}
        />
      </Card>

      {/* ── 机型利用率 ───────────────────────────────────────────────────────── */}
      <Card
        className={styles.sectionCard}
        title={
          <Space>
            <RocketOutlined style={{ color: '#2563EB' }} aria-hidden="true" />
            {t('admin.flightMonitor.aircraftTitle', { defaultValue: '机型利用率' })}
          </Space>
        }
        extra={
          <Segmented
            value={aircraftDays}
            onChange={(val) => setAircraftDays(Number(val))}
            options={[
              { label: t('admin.flightMonitor.daysSuffix', { count: 7, defaultValue: '{{count}}天' }), value: 7 },
              { label: t('admin.flightMonitor.daysSuffix', { count: 30, defaultValue: '{{count}}天' }), value: 30 },
            ]}
          />
        }
      >
        <Row gutter={[16, 16]}>
          <Col xs={24} lg={14}>
            <Text type="secondary" className={styles.sectionHint}>
              {t('admin.flightMonitor.aircraftTableHint', { defaultValue: '机型明细' })}
            </Text>
            <Table<AircraftUtilizationItem>
              rowKey="aircraftType"
              size="small"
              dataSource={aircraft}
              columns={aircraftColumns}
              pagination={{ pageSize: 10, showSizeChanger: false, itemRender: pageItemRender }}
              scroll={{ x: 560 }}
              loading={refreshing && aircraft.length === 0}
              locale={{
                emptyText: (
                  <Empty
                    description={t('admin.flightMonitor.noAircraftData', {
                      defaultValue: '暂无机型数据',
                    })}
                  />
                ),
              }}
            />
          </Col>
          <Col xs={24} lg={10}>
            <Text type="secondary" className={styles.sectionHint}>
              {t('admin.flightMonitor.aircraftFlightChart', {
                defaultValue: '机型架次柱状图',
              })}
            </Text>
            {refreshing && aircraft.length === 0 ? (
              <Spin size="large" className={styles.centerSpin} />
            ) : aircraft.length === 0 ? (
              <Empty
                description={t('admin.flightMonitor.noChartData', {
                  defaultValue: '暂无图表数据',
                })}
              />
            ) : (
              <div className={styles.chartContainer}>
                <ResponsiveContainer width="100%" height="100%">
                  <ReBarChart
                    data={aircraft}
                    margin={{ top: 8, right: 16, bottom: 8, left: 8 }}
                  >
                    <CartesianGrid strokeDasharray="3 3" />
                    <XAxis dataKey="aircraftType" tick={{ fontSize: 11 }} />
                    <YAxis tick={{ fontSize: 11 }} />
                    <ReTooltip
                      // eslint-disable-next-line @typescript-eslint/no-explicit-any
                      formatter={(value: any) => [Number(value), t('admin.flightMonitor.sortiesLabel', { defaultValue: '架次' })]}
                    />
                    <Bar dataKey="flightCount" name={t('admin.flightMonitor.sortiesLabel', { defaultValue: '架次' })} fill="#2563EB" radius={[4, 4, 0, 0]} />
                  </ReBarChart>
                </ResponsiveContainer>
              </div>
            )}
          </Col>
        </Row>
      </Card>

      {/* ── 今日航班 24 小时分布 ─────────────────────────────────────────────── */}
      <Card
        className={styles.sectionCard}
        title={
          <Space>
            <ThunderboltOutlined style={{ color: '#10B981' }} aria-hidden="true" />
            {t('admin.flightMonitor.timelineTitle', { defaultValue: '今日航班 24 小时分布' })}
          </Space>
        }
      >
        {refreshing && hourly.length === 0 ? (
          <Spin size="large" className={styles.centerSpin} />
        ) : hourly.length === 0 ? (
          <Empty
            description={t('admin.flightMonitor.noTimelineData', {
              defaultValue: '暂无时间轴数据',
            })}
          />
        ) : (
          <div className={styles.chartContainer}>
            <ResponsiveContainer width="100%" height="100%">
              <ComposedChart
                data={hourly}
                margin={{ top: 16, right: 16, bottom: 8, left: 8 }}
                barGap={4}
              >
                <CartesianGrid strokeDasharray="3 3" />
                <XAxis
                  dataKey="hour"
                  tick={{ fontSize: 11 }}
                  tickFormatter={(v) => `${v}:00`}
                />
                <YAxis tick={{ fontSize: 11 }} />
                <ReTooltip
                  // eslint-disable-next-line @typescript-eslint/no-explicit-any
                  formatter={(value: any, name: any) => {
                    if (name === 'totalActive' || name === t('admin.flightMonitor.totalActive', { defaultValue: '在飞数' })) {
                      return [Number(value), t('admin.flightMonitor.totalActive', { defaultValue: '在飞数' })];
                    }
                    if (name === 'departures' || name === t('admin.flightMonitor.departures', { defaultValue: '起飞数' })) {
                      return [Number(value), t('admin.flightMonitor.departures', { defaultValue: '起飞数' })];
                    }
                    return [Number(value), name];
                  }}
                  labelFormatter={(label: unknown) => `${String(label)}:00`}
                />
                <Legend />
                <Bar
                  dataKey="departures"
                  name={t('admin.flightMonitor.departures', { defaultValue: '起飞数' })}
                  fill="#10B981"
                  radius={[4, 4, 0, 0]}
                />
                <Bar
                  dataKey="arrivals"
                  name={t('admin.flightMonitor.arrivals', { defaultValue: '到达数' })}
                  fill="#06B6D4"
                  radius={[4, 4, 0, 0]}
                />
                <Line
                  type="monotone"
                  dataKey="totalActive"
                  name={t('admin.flightMonitor.totalActive', { defaultValue: '在飞数' })}
                  stroke="#EF4444"
                  strokeWidth={2}
                  dot={{ r: 3 }}
                />
              </ComposedChart>
            </ResponsiveContainer>
          </div>
        )}
      </Card>
    </div>
  );
};

export default FlightMonitorDashboard;
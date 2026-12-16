import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { Alert, Card, Table, Tag, Typography, Row, Col, Button, Space, Input, message } from 'antd';
import {
  ReloadOutlined,
  RocketOutlined,
  ShoppingCartOutlined,
  TeamOutlined,
  DollarOutlined,
  ThunderboltOutlined,
  DashboardOutlined,
  ClusterOutlined,
  LineChartOutlined,
  UndoOutlined,
  RobotOutlined,
  GlobalOutlined,
  FileSearchOutlined,
  CustomerServiceOutlined,
  SafetyCertificateOutlined,
  EnvironmentOutlined,
  AppstoreOutlined,
  WalletOutlined,
  MonitorOutlined,
  NodeIndexOutlined,
  PercentageOutlined,
  RiseOutlined,
} from '@ant-design/icons';
import dayjs from 'dayjs';
import { motion } from 'framer-motion';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import client from '../api/client';
import { restoreFlight } from '../api/admin';
import { useAutoRefresh } from '../hooks/useAutoRefresh';
import LiveDataIndicator from '../components/LiveDataIndicator';
import RealtimeKpiCard from '../components/RealtimeKpiCard';
import LiveEventStream, { LiveEvent } from '../components/LiveEventStream';
import AdminDashboardCharts from '../components/AdminDashboardCharts';
import LoadingSpinner from '../components/LoadingSpinner';
import EmptyState from '../components/EmptyState';
import { logger } from '../utils/logger';
import { formatPageTitle } from '../hooks/useDocumentTitle';
import { useEntityLocalization } from '../hooks/useEntityLocalization';
import { localizeActivityTitle, localizeActivityDescription, type RawActivityEvent } from '../utils/adminActivity';
import styles from './AdminPage.module.css';

const { Title } = Typography;

interface AdminStats {
  flights: number;
  orders: number;
  users: number;
  revenue: number;
  userOrderRate: number;
  paidOrderRate: number;
}

interface FetchedAdminData {
  stats: AdminStats;
  flights: Array<Record<string, unknown> & { id: number }>;
}

const REFRESH_INTERVAL = 60_000; // 60s

const AdminPage: React.FC = () => {
  const { t, i18n } = useTranslation();
  const { cityName, airlineName } = useEntityLocalization();
  const isEn = (i18n.language || '').toLowerCase().startsWith('en');
  const [events, setEvents] = useState<LiveEvent[]>([]);
  const [autoEnabled, setAutoEnabled] = useState<boolean>(true);

  useEffect(() => {
    document.title = formatPageTitle(t('admin.pageTitle', { defaultValue: '管理后台' }));
  }, [t]);

  // Fetcher: use dedicated /api/admin/dashboard endpoint for real stats,
  // and /api/admin/flights for recent flight list.
  const fetcher = useCallback(async (): Promise<FetchedAdminData> => {
    const results = await Promise.allSettled([
      client.get('/api/admin/dashboard'),
      client.get('/api/admin/flights', { params: { page: 1, size: 10 } }),
    ]);
    const dashRes = results[0];
    const flightsRes = results[1];

    if (dashRes.status === 'rejected') {
      throw dashRes.reason instanceof Error
        ? dashRes.reason
        : new Error(String(dashRes.reason));
    }
    if (dashRes.value.data.code !== 200) {
      throw new Error(dashRes.value.data.message || t('apiErrors.获取仪表盘数据失败', { defaultValue: '获取仪表盘数据失败' }));
    }

    const dashData = dashRes.value.data.data as {
      userCount?: number;
      flightCount?: number;
      orderCount?: number;
      paidOrderCount?: number;
      totalRevenue?: number;
      userOrderRate?: number;
      paidOrderRate?: number;
    } | undefined;

    const flights: FetchedAdminData['flights'] = flightsRes.status === 'fulfilled'
      ? flightsRes.value.data.code === 200
        ? (() => {
            const raw = flightsRes.value.data.data as unknown;
            return Array.isArray(raw) ? raw : (raw as { records?: FetchedAdminData['flights'] })?.records || [];
          })()
        : []
      : [];

    return {
      stats: {
        flights: dashData?.flightCount ?? 0,
        orders: dashData?.orderCount ?? 0,
        users: dashData?.userCount ?? 0,
        revenue: Number(dashData?.totalRevenue ?? 0),
        userOrderRate: dashData?.userOrderRate ?? 0,
        paidOrderRate: dashData?.paidOrderRate ?? 0,
      },
      flights,
    };
  }, [t]);

  const { data, status, lastUpdate, loading, error, refresh, setEnabled } = useAutoRefresh<FetchedAdminData>(
    fetcher,
    {
      intervalMs: REFRESH_INTERVAL,
      enabled: autoEnabled,
      onError: (err) => logger.error('Admin dashboard refresh failed', err instanceof Error ? err : undefined),
    },
  );

  const errorMessage = error instanceof Error
    ? error.message
    : typeof error === 'string'
      ? error
      : error ? String(error) : '';
  const showErrorAlert = Boolean(error) && !(loading && !data);

  // Fetch real recent activity from the backend for the live event stream.
  useEffect(() => {
    if (!autoEnabled) return;
    let cancelled = false;

    const fetchActivity = async () => {
      try {
        const res = await client.get('/api/admin/recent-activity?limit=20');
        if (cancelled || res.data.code !== 200) return;
        const raw: RawActivityEvent[] = res.data.data || [];
        const mapped: LiveEvent[] = raw.map((item, idx) => ({
          id: `evt-${(item.timestamp as number) || idx}-${idx}`,
          type: (item.type as LiveEvent['type']) || 'system',
          title: localizeActivityTitle(item, isEn),
          description: localizeActivityDescription(item, isEn),
          timestamp: (item.timestamp as number) || Date.now(),
        }));
        if (!cancelled) setEvents(mapped);
      } catch (err) {
        logger.error('Failed to fetch recent activity', err instanceof Error ? err : undefined);
      }
    };

    fetchActivity();
    const id = setInterval(fetchActivity, 15000);
    return () => { cancelled = true; clearInterval(id); };
  }, [autoEnabled, i18n.language]);

  const handleManualRefresh = useCallback(() => {
    refresh();
  }, [refresh]);

  const handleToggleAuto = useCallback((next: boolean) => {
    setAutoEnabled(next);
    setEnabled(next);
  }, [setEnabled]);

  const [restoreId, setRestoreId] = useState('');
  const [restoring, setRestoring] = useState(false);

  const handleRestore = useCallback(async () => {
    const id = Number(restoreId.trim());
    if (!id || Number.isNaN(id)) {
      message.warning(t('admin.restore.invalidId', { defaultValue: '请输入有效的航班ID' }));
      return;
    }
    setRestoring(true);
    try {
      await restoreFlight(id);
      message.success(t('admin.restore.success', { defaultValue: '航班已恢复为活跃状态' }));
      setRestoreId('');
      refresh();
    } catch {
      message.error(t('admin.restore.failed', { defaultValue: '恢复失败，航班不存在或未被归档' }));
    } finally {
      setRestoring(false);
    }
  }, [restoreId, t, refresh]);

  const columns = useMemo(() => [
    { title: t('admin.flightNo'), dataIndex: 'flightNo', width: 100 },
    { title: t('admin.airline'), dataIndex: 'airlineName', width: 120, render: (_: unknown, r: Record<string, unknown>) => airlineName(r.airlineCode as string, r.airlineName as string) },
    {
      title: t('admin.route'),
      width: 140,
      render: (_: unknown, r: Record<string, unknown>) => `${cityName(r.departureCity as string)} → ${cityName(r.arrivalCity as string)}`,
    },
    {
      title: t('admin.departureTime'),
      dataIndex: 'departureTime',
      width: 140,
      render: (v: string) => (v ? dayjs(v).format('YYYY-MM-DD HH:mm') : '-'),
    },
    {
      title: t('admin.economyCabin'),
      width: 90,
      render: (_: unknown, r: Record<string, unknown>) => `¥${(r as { economyPrice?: number }).economyPrice ?? '-'}`,
    },
    {
      title: t('admin.status'),
      dataIndex: 'status',
      width: 80,
      render: (v: string) => <Tag color="green">{v || t('flight.normal', { defaultValue: '正常' })}</Tag>,
    },
    // NOTE: a "数据来源" column used to live here, but /api/admin/flights does not
    // return a dataSource field, so it always rendered "-". Dropped rather than
    // showing a permanently empty column.
  ], [t, cityName, airlineName]);

  return (
    <div
      className={styles.page}
      aria-busy={loading && !data}
    >
      <div className={styles.pageHeader}>
        <div>
          <span className={styles.kicker}>{t('admin.kicker')}</span>
          <Title level={3} className={styles.pageTitle} style={{ margin: 0 }}>
            {t('admin.title', { defaultValue: '管理后台' })}
          </Title>
          <Typography.Text type="secondary" className={styles.pageSubtitle}>
            {t('admin.dashboardSubtitle', { defaultValue: '实时监控业务关键指标' })}
          </Typography.Text>
        </div>
        <Space>
          <Button
            icon={<ReloadOutlined />}
            onClick={handleManualRefresh}
            loading={loading && status === 'fetching'}
            aria-label={t('admin.refreshNow', { defaultValue: '立即刷新' })}
          >
            {t('admin.refreshNow', { defaultValue: '立即刷新' })}
          </Button>
        </Space>
      </div>

      {showErrorAlert && (
        <Alert
          type="error"
          showIcon
          message={t('admin.dataLoadFailed')}
          description={
            <Space direction="vertical" size="small" style={{ width: '100%' }}>
              <Typography.Text>{errorMessage || t('admin.dataLoadFailedDesc')}</Typography.Text>
              <Typography.Text type="secondary">
                {t('admin.dataStaleWarning')}
              </Typography.Text>
              <Button size="small" type="primary" danger onClick={refresh}>
                {t('common.retry')}
              </Button>
            </Space>
          }
          style={{ marginBottom: 16 }}
        />
      )}

      <LiveDataIndicator
        status={error ? 'error' : status}
        enabled={autoEnabled}
        lastUpdate={lastUpdate}
        intervalMs={REFRESH_INTERVAL}
        onToggle={handleToggleAuto}
        onRefresh={handleManualRefresh}
      />

      <Row gutter={[16, 16]} style={{ marginBottom: 20 }}>
        <Col xs={12} sm={6}>
          <RealtimeKpiCard
            title={t('admin.kpi.flights.title', { defaultValue: '航班总数' })}
            value={data?.stats.flights ?? 0}
            icon={<RocketOutlined />}
            color="blue"
            caption={t('admin.kpi.flights.caption', { defaultValue: '覆盖国内主要航线' })}
            tooltip={t('admin.kpi.flights.tooltip', { defaultValue: '系统中可售卖的航班数量' })}
            loading={loading && !data}
          />
        </Col>
        <Col xs={12} sm={6}>
          <RealtimeKpiCard
            title={t('admin.kpi.orders.title', { defaultValue: '订单总数' })}
            value={data?.stats.orders ?? 0}
            icon={<ShoppingCartOutlined />}
            color="green"
            caption={t('admin.kpi.orders.caption', { defaultValue: '累计订单数' })}
            tooltip={t('admin.kpi.orders.tooltip', { defaultValue: '系统中的累计订单数量' })}
            loading={loading && !data}
          />
        </Col>
        <Col xs={12} sm={6}>
          <RealtimeKpiCard
            title={t('admin.kpi.users.title', { defaultValue: '用户数' })}
            value={data?.stats.users ?? 0}
            icon={<TeamOutlined />}
            color="amber"
            caption={t('admin.kpi.users.caption', { defaultValue: '注册用户' })}
            tooltip={t('admin.kpi.users.tooltip', { defaultValue: '系统注册用户数量' })}
            loading={loading && !data}
          />
        </Col>
        <Col xs={12} sm={6}>
          <RealtimeKpiCard
            title={t('admin.kpi.revenue.title', { defaultValue: '预估收入' })}
            value={data?.stats.revenue ?? 0}
            icon={<DollarOutlined />}
            color="purple"
            format={(n) => `¥${n.toLocaleString()}`}
            caption={t('admin.kpi.revenue.caption', { defaultValue: '基于订单总额估算' })}
            tooltip={t('admin.kpi.revenue.tooltip', { defaultValue: '根据订单价格聚合的收入' })}
            loading={loading && !data}
          />
        </Col>
      </Row>

      {/* Dashboard charts */}
      <AdminDashboardCharts
        stats={data?.stats}
        loading={loading && !data}
      />

      {/* Admin sub-module navigation */}
      <Card
        className={styles.orderCard}
        title={
          <Space>
            <MonitorOutlined style={{ color: '#4F46E5' }} />
            {t('admin.groups.operations', { defaultValue: '运营监控' })}
          </Space>
        }
        style={{ marginBottom: 20 }}
      >
        <Row gutter={[16, 16]} className={styles.moduleGrid}>
          <Col xs={24} sm={12} lg={6}>
            <Link to="/admin/overview">
              <Card hoverable size="small">
                <Space>
                  <DashboardOutlined style={{ fontSize: 24, color: '#4F46E5' }} />
                  <div>
                    <Typography.Text strong>
                      {t('admin.overviewDashboard', { defaultValue: '运营总览' })}
                    </Typography.Text>
                    <Typography.Paragraph type="secondary" style={{ margin: 0, fontSize: 12 }}>
                      {t('admin.overviewDashboardDesc', { defaultValue: '跨模块汇总关键 KPI 与趋势' })}
                    </Typography.Paragraph>
                  </div>
                </Space>
              </Card>
            </Link>
          </Col>
          <Col xs={24} sm={12} lg={6}>
            <Link to="/admin/flight-ops">
              <Card hoverable size="small">
                <Space>
                  <GlobalOutlined style={{ fontSize: 24, color: '#fa541c' }} />
                  <div>
                    <Typography.Text strong>
                      {t('admin.flightOps.title', { defaultValue: '航班数据运营' })}
                    </Typography.Text>
                    <Typography.Paragraph type="secondary" style={{ margin: 0, fontSize: 12 }}>
                      {t('admin.flightOpsDesc', { defaultValue: '航线覆盖监控、批量航班生成、训练数据质量' })}
                    </Typography.Paragraph>
                  </div>
                </Space>
              </Card>
            </Link>
          </Col>
          <Col xs={24} sm={12} lg={6}>
            <Link to="/admin/flight-monitor">
              <Card hoverable size="small">
                <Space>
                  <MonitorOutlined style={{ fontSize: 24, color: '#2563EB' }} />
                  <div>
                    <Typography.Text strong>
                      {t('admin.flightMonitor.entryTitle', { defaultValue: '航班监控大屏' })}
                    </Typography.Text>
                    <Typography.Paragraph type="secondary" style={{ margin: 0, fontSize: 12 }}>
                      {t('admin.flightMonitor.entryDesc', { defaultValue: '实时航班状态、上座率热力图、异常告警' })}
                    </Typography.Paragraph>
                  </div>
                </Space>
              </Card>
            </Link>
          </Col>
          <Col xs={24} sm={12} lg={6}>
            <Link to="/admin/operations">
              <Card hoverable size="small">
                <Space>
                  <DashboardOutlined style={{ fontSize: 24, color: '#1890ff' }} />
                  <div>
                    <Typography.Text strong>
                      {t('admin.operationsDashboard', { defaultValue: '运营大盘' })}
                    </Typography.Text>
                    <Typography.Paragraph type="secondary" style={{ margin: 0, fontSize: 12 }}>
                      {t('admin.operationsDashboardDesc', { defaultValue: '系统健康、订单流水、运营 KPI' })}
                    </Typography.Paragraph>
                  </div>
                </Space>
              </Card>
            </Link>
          </Col>
          <Col xs={24} sm={12} lg={6}>
            <Link to="/admin/mq-monitor">
              <Card hoverable size="small">
                <Space>
                  <ClusterOutlined style={{ fontSize: 24, color: '#722ed1' }} />
                  <div>
                    <Typography.Text strong>
                      {t('admin.mqMonitor', { defaultValue: '消息队列监控' })}
                    </Typography.Text>
                    <Typography.Paragraph type="secondary" style={{ margin: 0, fontSize: 12 }}>
                      {t('admin.mqMonitorDesc', { defaultValue: 'RabbitMQ 队列、消费者、死信队列监控' })}
                    </Typography.Paragraph>
                  </div>
                </Space>
              </Card>
            </Link>
          </Col>
        </Row>
      </Card>

      <Card
        className={styles.orderCard}
        title={
          <Space>
            <AppstoreOutlined style={{ color: '#4F46E5' }} />
            {t('admin.groups.business', { defaultValue: '业务管理' })}
          </Space>
        }
        style={{ marginBottom: 20 }}
      >
        <Row gutter={[16, 16]} className={styles.moduleGrid}>
          <Col xs={24} sm={12} lg={6}>
            <Link to="/admin/flights">
              <Card hoverable size="small">
                <Space>
                  <EnvironmentOutlined style={{ fontSize: 24, color: '#1677ff' }} />
                  <div>
                    <Typography.Text strong>
                      {t('admin.flightManagement', { defaultValue: '航班管理' })}
                    </Typography.Text>
                    <Typography.Paragraph type="secondary" style={{ margin: 0, fontSize: 12 }}>
                      {t('admin.flightManagementDesc', { defaultValue: '航班 CRUD、状态变更、删除冲突提示' })}
                    </Typography.Paragraph>
                  </div>
                </Space>
              </Card>
            </Link>
          </Col>
          <Col xs={24} sm={12} lg={6}>
            <Link to="/admin/seats">
              <Card hoverable size="small">
                <Space>
                  <AppstoreOutlined style={{ fontSize: 24, color: '#52c41a' }} />
                  <div>
                    <Typography.Text strong>
                      {t('admin.seatManagement', { defaultValue: '座位管理' })}
                    </Typography.Text>
                    <Typography.Paragraph type="secondary" style={{ margin: 0, fontSize: 12 }}>
                      {t('admin.seatManagementDesc', { defaultValue: '座位布局、状态变更、批量重置与随机售出' })}
                    </Typography.Paragraph>
                  </div>
                </Space>
              </Card>
            </Link>
          </Col>
          <Col xs={24} sm={12} lg={6}>
            <Link to="/admin/aircraft">
              <Card hoverable size="small">
                <Space>
                  <RocketOutlined style={{ fontSize: 24, color: '#4F46E5' }} />
                  <div>
                    <Typography.Text strong>
                      {t('admin.aircraftManagement', { defaultValue: '机型管理' })}
                    </Typography.Text>
                    <Typography.Paragraph type="secondary" style={{ margin: 0, fontSize: 12 }}>
                      {t('admin.aircraftManagementDesc', { defaultValue: '机型 CRUD、座位配置、航程与速度参数' })}
                    </Typography.Paragraph>
                  </div>
                </Space>
              </Card>
            </Link>
          </Col>
          <Col xs={24} sm={12} lg={6}>
            <Link to="/admin/airport">
              <Card hoverable size="small">
                <Space>
                  <GlobalOutlined style={{ fontSize: 24, color: '#2f54eb' }} />
                  <div>
                    <Typography.Text strong>
                      {t('admin.airportManagement', { defaultValue: '机场管理' })}
                    </Typography.Text>
                    <Typography.Paragraph type="secondary" style={{ margin: 0, fontSize: 12 }}>
                      {t('admin.airportManagementDesc', { defaultValue: '机场信息的增删改查管理' })}
                    </Typography.Paragraph>
                  </div>
                </Space>
              </Card>
            </Link>
          </Col>
          <Col xs={24} sm={12} lg={6}>
            <Link to="/admin/routes">
              <Card hoverable size="small">
                <Space>
                  <NodeIndexOutlined style={{ fontSize: 24, color: '#4F46E5' }} />
                  <div>
                    <Typography.Text strong>
                      {t('admin.routeManagement', { defaultValue: '航线管理' })}
                    </Typography.Text>
                    <Typography.Paragraph type="secondary" style={{ margin: 0, fontSize: 12 }}>
                      {t('admin.routeManagementDesc', { defaultValue: '航线启停、每日最少航班与优先级管理' })}
                    </Typography.Paragraph>
                  </div>
                </Space>
              </Card>
            </Link>
          </Col>
          <Col xs={24} sm={12} lg={6}>
            <Link to="/admin/pricing-rules">
              <Card hoverable size="small">
                <Space>
                  <PercentageOutlined style={{ fontSize: 24, color: '#4F46E5' }} />
                  <div>
                    <Typography.Text strong>
                      {t('admin.pricingRuleManagement', { defaultValue: '定价规则' })}
                    </Typography.Text>
                    <Typography.Paragraph type="secondary" style={{ margin: 0, fontSize: 12 }}>
                      {t('admin.pricingRuleManagementDesc', { defaultValue: '定价规则增删改查、启停、优先级与价格试算' })}
                    </Typography.Paragraph>
                  </div>
                </Space>
              </Card>
            </Link>
          </Col>
          <Col xs={24} sm={12} lg={6}>
            <Link to="/admin/route-occupancy">
              <Card hoverable size="small">
                <Space>
                  <RiseOutlined style={{ fontSize: 24, color: '#fa541c' }} />
                  <div>
                    <Typography.Text strong>
                      {t('admin.occupancyManagement', { defaultValue: '航线客座率' })}
                    </Typography.Text>
                    <Typography.Paragraph type="secondary" style={{ margin: 0, fontSize: 12 }}>
                      {t('admin.occupancyManagementDesc', { defaultValue: '航线客座率排行、优化建议与趋势分析' })}
                    </Typography.Paragraph>
                  </div>
                </Space>
              </Card>
            </Link>
          </Col>
        </Row>
      </Card>

      <Card
        className={styles.orderCard}
        title={
          <Space>
            <WalletOutlined style={{ color: '#4F46E5' }} />
            {t('admin.groups.transactions', { defaultValue: '交易与用户' })}
          </Space>
        }
        style={{ marginBottom: 20 }}
      >
        <Row gutter={[16, 16]} className={styles.moduleGrid}>
          <Col xs={24} sm={12} lg={6}>
            <Link to="/admin/orders">
              <Card hoverable size="small">
                <Space>
                  <FileSearchOutlined style={{ fontSize: 24, color: '#4F46E5' }} />
                  <div>
                    <Typography.Text strong>
                      {t('admin.orderManagement', { defaultValue: '订单管理' })}
                    </Typography.Text>
                    <Typography.Paragraph type="secondary" style={{ margin: 0, fontSize: 12 }}>
                      {t('admin.orderManagementDesc', { defaultValue: '订单查询、详情、退款审核' })}
                    </Typography.Paragraph>
                  </div>
                </Space>
              </Card>
            </Link>
          </Col>
          <Col xs={24} sm={12} lg={6}>
            <Link to="/admin/after-sales">
              <Card hoverable size="small">
                <Space>
                  <CustomerServiceOutlined style={{ fontSize: 24, color: '#eb2f96' }} />
                  <div>
                    <Typography.Text strong>
                      {t('admin.afterSales.title', { defaultValue: '售后工单' })}
                    </Typography.Text>
                    <Typography.Paragraph type="secondary" style={{ margin: 0, fontSize: 12 }}>
                      {t('admin.afterSalesDesc', { defaultValue: '退款/改签工单审核与处理' })}
                    </Typography.Paragraph>
                  </div>
                </Space>
              </Card>
            </Link>
          </Col>
          <Col xs={24} sm={12} lg={6}>
            <Link to="/admin/finance">
              <Card hoverable size="small">
                <Space>
                  <WalletOutlined style={{ fontSize: 24, color: '#D4AC0D' }} />
                  <div>
                    <Typography.Text strong>
                      {t('admin.finance.title', { defaultValue: '财务分析' })}
                    </Typography.Text>
                    <Typography.Paragraph type="secondary" style={{ margin: 0, fontSize: 12 }}>
                      {t('admin.financeDesc', { defaultValue: '收入多维分析、退款率、支付渠道、应收账款' })}
                    </Typography.Paragraph>
                  </div>
                </Space>
              </Card>
            </Link>
          </Col>
          <Col xs={24} sm={12} lg={6}>
            <Link to="/admin/users">
              <Card hoverable size="small">
                <Space>
                  <TeamOutlined style={{ fontSize: 24, color: '#1890ff' }} />
                  <div>
                    <Typography.Text strong>
                      {t('admin.userManagement', { defaultValue: '用户管理' })}
                    </Typography.Text>
                    <Typography.Paragraph type="secondary" style={{ margin: 0, fontSize: 12 }}>
                      {t('admin.userManagementDesc', { defaultValue: '用户查询、角色与状态管理' })}
                    </Typography.Paragraph>
                  </div>
                </Space>
              </Card>
            </Link>
          </Col>
        </Row>
      </Card>

      <Card
        className={styles.orderCard}
        title={
          <Space>
            <RobotOutlined style={{ color: '#4F46E5' }} />
            {t('admin.groups.intelligence', { defaultValue: '智能与系统' })}
          </Space>
        }
        style={{ marginBottom: 20 }}
      >
        <Row gutter={[16, 16]} className={styles.moduleGrid}>
          <Col xs={24} sm={12} lg={6}>
            <Link to="/admin/demand">
              <Card hoverable size="small">
                <Space>
                  <LineChartOutlined style={{ fontSize: 24, color: '#fa8c16' }} />
                  <div>
                    <Typography.Text strong>
                      {t('admin.demandDashboard', { defaultValue: '需求预测大盘' })}
                    </Typography.Text>
                    <Typography.Paragraph type="secondary" style={{ margin: 0, fontSize: 12 }}>
                      {t('admin.demandDashboardDesc', { defaultValue: '航线需求预测与容量优化' })}
                    </Typography.Paragraph>
                  </div>
                </Space>
              </Card>
            </Link>
          </Col>
          <Col xs={24} sm={12} lg={6}>
            <Link to="/admin/ml-models">
              <Card hoverable size="small">
                <Space>
                  <RobotOutlined style={{ fontSize: 24, color: '#13c2c2' }} />
                  <div>
                    <Typography.Text strong>
                      {t('admin.mlModelStatus', { defaultValue: 'ML 模型状态' })}
                    </Typography.Text>
                    <Typography.Paragraph type="secondary" style={{ margin: 0, fontSize: 12 }}>
                      {t('admin.mlModelStatusDesc', { defaultValue: '模型训练状态、航线覆盖率、执飞概率查询' })}
                    </Typography.Paragraph>
                  </div>
                </Space>
              </Card>
            </Link>
          </Col>
          <Col xs={24} sm={12} lg={6}>
            <Link to="/admin/audit-logs">
              <Card hoverable size="small">
                <Space>
                  <SafetyCertificateOutlined style={{ fontSize: 24, color: '#13c2c2' }} />
                  <div>
                    <Typography.Text strong>
                      {t('admin.auditLog.title', { defaultValue: '审计日志' })}
                    </Typography.Text>
                    <Typography.Paragraph type="secondary" style={{ margin: 0, fontSize: 12 }}>
                      {t('admin.auditLogDesc', { defaultValue: '用户及管理员操作记录查询' })}
                    </Typography.Paragraph>
                  </div>
                </Space>
              </Card>
            </Link>
          </Col>
        </Row>
      </Card>

      <Row gutter={[16, 16]}>
        <Col xs={24} lg={16}>
          <motion.div
            initial={{ opacity: 0, y: 10 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.3 }}
          >
            <Card
              title={
                <Space>
                  <ThunderboltOutlined style={{ color: '#4F46E5' }} />
                  {t('admin.recentFlights', { defaultValue: '最近航班' })}
                </Space>
              }
              className={styles.orderCard}
              extra={
                <Tag color="blue">
                  {t('admin.recordCount', { count: data?.flights.length ?? 0, defaultValue: `${data?.flights.length ?? 0} 条记录` })}
                </Tag>
              }
            >
              {loading && !data ? (
                <LoadingSpinner tip={t('common.loading', { defaultValue: '加载中...' })} />
              ) : data && data.flights.length > 0 ? (
                <Table
                  dataSource={data.flights}
                  rowKey="id"
                  size="small"
                  columns={columns as never}
                  pagination={false}
                />
              ) : (
                <EmptyState
                  title={t('admin.noFlightData', { defaultValue: '暂无航班数据' })}
                  description={t('admin.noFlightDataDesc', { defaultValue: '当前没有可展示的航班数据' })}
                />
              )}
            </Card>

            {/* Restore archived flight */}
            <Card
              size="small"
              style={{ marginTop: 12 }}
              title={
                <Space>
                  <UndoOutlined />
                  {t('admin.restore.title', { defaultValue: '恢复归档航班' })}
                </Space>
              }
            >
              <Space.Compact style={{ width: '100%' }}>
                <Input
                  placeholder={t('admin.restore.placeholder', { defaultValue: '输入归档航班ID' })}
                  value={restoreId}
                  onChange={(e) => setRestoreId(e.target.value)}
                  onPressEnter={handleRestore}
                  disabled={restoring}
                />
                <Button
                  type="primary"
                  icon={<UndoOutlined />}
                  onClick={handleRestore}
                  loading={restoring}
                >
                  {t('admin.restore.button', { defaultValue: '恢复' })}
                </Button>
              </Space.Compact>
            </Card>
          </motion.div>
        </Col>
        <Col xs={24} lg={8}>
          <motion.div
            initial={{ opacity: 0, y: 10 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.3, delay: 0.05 }}
          >
            <LiveEventStream
              events={events}
              emptyText={t('admin.noLiveEvents', { defaultValue: '暂无实时事件' })}
            />
          </motion.div>
        </Col>
      </Row>
    </div>
  );
};

export default AdminPage;

import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { Card, Row, Col, Tag, Table, Space } from 'antd';
import {
  ThunderboltOutlined,
  CheckCircleOutlined,
  ClockCircleOutlined,
  ExclamationCircleOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useDocumentTitle } from '../../hooks/useDocumentTitle';
import { motion } from 'framer-motion';
import client from '../../api/client';
import { useAutoRefresh } from '../../hooks/useAutoRefresh';
import LiveDataIndicator from '../../components/LiveDataIndicator';
import RealtimeKpiCard from '../../components/RealtimeKpiCard';
import LiveEventStream, { LiveEvent, LiveEventType } from '../../components/LiveEventStream';
import LoadingSpinner from '../../components/LoadingSpinner';
import EmptyState from '../../components/EmptyState';
import ErrorState from '../../components/ErrorState';
import { logger } from '../../utils/logger';
import { localizeActivityTitle, localizeActivityDescription, type RawActivityEvent } from '../../utils/adminActivity';
import { pageItemRender } from '../../utils/pagination';
import styles from './OperationsDashboard.module.css';

interface OpsStats {
  todayOrders: number;
  yesterdayOrders: number;
  ordersChangePct: number;
  todayRevenue: number;
  yesterdayRevenue: number;
  revenueChangePct: number;
  activeUsers: number;
  avgLoadFactor: number;
}

interface RecentOrder {
  id: number;
  orderNo: string;
  passengerName: string;
  departureCity?: string;
  arrivalCity?: string;
  status: string;
  amount: number;
  createdAt: string;
}

interface DashboardData {
  stats: OpsStats;
  recentOrders: RecentOrder[];
}

const REFRESH_INTERVAL = 15_000; // 15s for operations dashboard

// 订单状态 -> i18n key + Tag 颜色映射，与 OrderManagement 保持一致
const ORDER_STATUS_MAP: Record<string, { label: string; color: string }> = {
  PENDING: { label: 'admin.orderStatus.PENDING', color: 'blue' },
  PROCESSING: { label: 'admin.orderStatus.PROCESSING', color: 'processing' },
  PAID: { label: 'admin.orderStatus.PAID', color: 'green' },
  CANCELLED: { label: 'admin.orderStatus.CANCELLED', color: 'red' },
  CHANGED: { label: 'admin.orderStatus.CHANGED', color: 'purple' },
  REFUND_PENDING: { label: 'admin.orderStatus.REFUND_PENDING', color: 'orange' },
  REFUNDED: { label: 'admin.orderStatus.REFUNDED', color: 'default' },
  REFUND_REJECTED: { label: 'admin.orderStatus.REFUND_REJECTED', color: 'volcano' },
};

const getStatusLabel = (status?: string) =>
  ORDER_STATUS_MAP[status || '']?.label || status || '-';

const getStatusColor = (status?: string) =>
  ORDER_STATUS_MAP[status || '']?.color || 'default';

const OperationsDashboard: React.FC = () => {
  // DEFECT D-12: 本页此前完全没有设置 document.title，浏览器标签停留在默认标题。
  useDocumentTitle('admin.operations.pageTitle', '运营总览');
  const { t, i18n } = useTranslation();
  const isEn = (i18n.language || '').toLowerCase().startsWith('en');
  const [autoEnabled, setAutoEnabled] = useState<boolean>(true);
  const [events, setEvents] = useState<LiveEvent[]>([]);

  const fetcher = useCallback(async (): Promise<DashboardData> => {
    try {
      const res = await client.get('/api/admin/operations/dashboard');
      if (res.data.code === 200) {
        const data = res.data.data || {};
        const kpi = data.kpi || {};
        return {
          stats: {
            todayOrders: kpi.todayOrders || 0,
            yesterdayOrders: kpi.yesterdayOrders || 0,
            ordersChangePct: kpi.ordersChangePct || 0,
            todayRevenue: Number(kpi.todayRevenue || 0),
            yesterdayRevenue: Number(kpi.yesterdayRevenue || 0),
            revenueChangePct: kpi.revenueChangePct || 0,
            activeUsers: kpi.activeUsers || 0,
            avgLoadFactor: kpi.avgLoadFactor || 0,
          },
          recentOrders: (data.recentOrders as RecentOrder[]) || [],
        };
      }
      throw new Error(res.data.message || 'unexpected response');
    } catch {
      // Fallback to the generic admin dashboard endpoint (DashboardStatsVO)
      try {
        const fallback = await client.get('/api/admin/dashboard');
        if (fallback.data.code === 200) {
          const data = fallback.data.data || {};
          return {
            stats: {
              todayOrders: data.orderCount || 0,
              yesterdayOrders: 0,
              ordersChangePct: 0,
              todayRevenue: Number(data.totalRevenue || 0),
              yesterdayRevenue: 0,
              revenueChangePct: 0,
              activeUsers: 0,
              avgLoadFactor: 0,
            },
            recentOrders: [],
          };
        }
        throw new Error('fallback returned non-200');
      } catch (fallbackErr) {
        logger.error(
          'Failed to fetch operations dashboard (fallback)',
          fallbackErr instanceof Error ? fallbackErr : undefined,
        );
        // Final fallback: empty dataset keeps the UI rendered
        return {
          stats: {
            todayOrders: 0,
            yesterdayOrders: 0,
            ordersChangePct: 0,
            todayRevenue: 0,
            yesterdayRevenue: 0,
            revenueChangePct: 0,
            activeUsers: 0,
            avgLoadFactor: 0,
          },
          recentOrders: [],
        };
      }
    }
  }, []);

  const { data, status, lastUpdate, loading, error, refresh, setEnabled } = useAutoRefresh<DashboardData>(
    fetcher,
    {
      intervalMs: REFRESH_INTERVAL,
      enabled: autoEnabled,
    },
  );

  // Fetch real recent activity from the backend instead of generating fake events.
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
          type: (item.type as LiveEventType) || 'system',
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

  const handleManualRefresh = useCallback(() => { refresh(); }, [refresh]);
  const handleToggle = useCallback((next: boolean) => {
    setAutoEnabled(next);
    setEnabled(next);
  }, [setEnabled]);

  const columns = useMemo(() => [
    { title: t('admin.operations.orderNo'), dataIndex: 'orderNo', width: 160 },
    { title: t('admin.operations.passenger'), dataIndex: 'passengerName', width: 100 },
    {
      title: t('admin.operations.amount'),
      dataIndex: 'amount',
      width: 100,
      render: (v: number) => `¥${(v || 0).toLocaleString()}`,
    },
    {
      title: t('admin.operations.status'),
      dataIndex: 'status',
      width: 100,
      render: (v: string) => <Tag color={getStatusColor(v)}>{t(getStatusLabel(v), { defaultValue: v })}</Tag>,
    },
    { title: t('admin.operations.time'), dataIndex: 'createdAt', width: 160 },
  ], [t]);

  const stats = data?.stats;

  return (
    <div role="region" aria-label={t('admin.operations.title')} aria-busy={loading}>
      <LiveDataIndicator
        status={error ? 'error' : status}
        enabled={autoEnabled}
        lastUpdate={lastUpdate}
        intervalMs={REFRESH_INTERVAL}
        onToggle={handleToggle}
        onRefresh={handleManualRefresh}
      />

      <Row gutter={[16, 16]} style={{ marginBottom: 16 }}>
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.operations.todayOrders')}
            value={stats?.todayOrders ?? 0}
            icon={<ThunderboltOutlined aria-hidden="true" />}
            color="blue"
            caption={`${t('admin.operations.yesterday')} ${stats?.ordersChangePct ?? 0}%`}
            loading={loading && !data}
          />
        </Col>
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.operations.todayRevenue')}
            value={stats?.todayRevenue ?? 0}
            icon={<CheckCircleOutlined aria-hidden="true" />}
            color="green"
            caption={`${t('admin.operations.yesterday')} ${stats?.revenueChangePct ?? 0}%`}
            loading={loading && !data}
          />
        </Col>
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.operations.activeUsers')}
            value={stats?.activeUsers ?? 0}
            icon={<ClockCircleOutlined aria-hidden="true" />}
            color="amber"
            loading={loading && !data}
          />
        </Col>
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.operations.avgLoadFactor')}
            value={stats?.avgLoadFactor ?? 0}
            icon={<ExclamationCircleOutlined aria-hidden="true" />}
            color="red"
            loading={loading && !data}
          />
        </Col>
      </Row>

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
                  <ThunderboltOutlined style={{ color: '#4F46E5' }} aria-hidden="true" />
                  {t('admin.operations.liveOrderStream')}
                </Space>
              }
              className={styles.orderTableCard}
              extra={
                <Tag color="blue">
                  {t('admin.operations.recordCount', { count: data?.recentOrders.length ?? 0 })}
                </Tag>
              }
            >
              {loading && !data ? (
                <LoadingSpinner tip={t('common.loading')} fullscreen={false} />
              ) : error && !data ? (
                <ErrorState
                  title={t('admin.operations.errorTitle')}
                  description={t('admin.operations.errorDesc')}
                  onRetry={handleManualRefresh}
                  retryText={t('common.retry')}
                />
              ) : data && data.recentOrders.length > 0 ? (
                <Table
                  dataSource={data.recentOrders}
                  rowKey="id"
                  columns={columns as never}
                  size="small"
                  pagination={{ pageSize: 10, itemRender: pageItemRender }}
                />
              ) : (
                <EmptyState
                  title={t('common.noData')}
                  description={t('admin.operations.emptyDesc')}
                />
              )}
            </Card>
          </motion.div>
        </Col>
        <Col xs={24} lg={8}>
          <motion.div
            initial={{ opacity: 0, y: 10 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.3, delay: 0.05 }}
          >
            <LiveEventStream events={events} height={420} />
          </motion.div>
        </Col>
      </Row>
    </div>
  );
};

export default OperationsDashboard;

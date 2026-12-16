import React, { useState, useEffect, useMemo, useRef } from 'react';
import { Card, Typography, Table, Tag, Button, Input, Select, Space, DatePicker, Alert, message, Popconfirm } from 'antd';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { SearchOutlined, DownloadOutlined, ReloadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { getMyOrders, cancelOrder } from '../api/orders';
import { refreshOrderPaymentStatus } from '../api/payment';
import type { OrderVO } from '../types';
import { spendingSummary } from '../utils/orderSpending';
import dayjs, { Dayjs } from 'dayjs';
import { logger } from '../utils/logger';
import { cabinLabel } from '../utils/cabin';
import { useEntityLocalization } from '../hooks/useEntityLocalization';
const OrderStatsChart = React.lazy(() => import('../components/OrderStatsChart'));
import LoadingSpinner from '../components/LoadingSpinner';
import ListSkeleton from '../components/ListSkeleton';
import EmptyState from '../components/EmptyState';
import styles from './MyOrdersPage.module.css';
import { formatPageTitle } from '../hooks/useDocumentTitle';

const { Title, Text } = Typography;
const { RangePicker } = DatePicker;

type SortKey = 'createdDesc' | 'createdAsc' | 'priceDesc' | 'priceAsc' | 'departureAsc';
type FilterStatus = 'PENDING' | 'PAID' | 'CANCELLED' | 'REFUNDED' | 'CHANGED' | 'REFUND_PENDING';

const statusColors: Record<string, string> = {
  PENDING: 'orange', PAID: 'green', CANCELLED: 'red', REFUNDED: 'blue', CHANGED: 'purple', REFUND_PENDING: 'gold',
};

const ALL_STATUSES: FilterStatus[] = ['PENDING', 'PAID', 'CANCELLED', 'REFUNDED', 'CHANGED', 'REFUND_PENDING'];

// Local error boundary: if the statistics chart throws during render (e.g.
// recharts choking on malformed data), swallow it and render nothing so the
// order list below keeps working instead of taking down the whole page.
class ChartErrorBoundary extends React.Component<
  { children: React.ReactNode },
  { hasError: boolean }
> {
  state = { hasError: false };
  static getDerivedStateFromError() { return { hasError: true }; }
  componentDidUpdate(prevProps: { children: React.ReactNode }) {
    // Reset on parent re-render (new children) so the chart can retry once the
    // underlying data changes.
    if (this.state.hasError && prevProps.children !== this.props.children) {
      this.setState({ hasError: false });
    }
  }
  componentDidCatch(error: unknown) {
    logger.error('OrderStatsChart render failed', error instanceof Error ? error : undefined);
  }
  render() {
    if (this.state.hasError) return null;
    return this.props.children;
  }
}

const MyOrdersPage: React.FC = () => {
  const navigate = useNavigate();
  const { t } = useTranslation();
  const { cityName } = useEntityLocalization();
  const [searchParams, setSearchParams] = useSearchParams();
  const [orders, setOrders] = useState<OrderVO[]>([]);
  const [loading, setLoading] = useState(true);
  const [refreshing, setRefreshing] = useState(false);
  const [loadError, setLoadError] = useState<string | null>(null);

  // Payment success banner: shown when redirected from Alipay return_url with
  // paid=1&orderNo=... query params. State is initialized from the URL so the
  // banner survives a refresh; closing the banner clears the URL params so it
  // doesn't reappear on subsequent navigation.
  const paidOrderNo = searchParams.get('orderNo') || '';
  const [showPaidAlert, setShowPaidAlert] = useState(searchParams.get('paid') === '1');

  // On-demand payment status refresh: which row is currently refreshing, plus
  // a per-row throttle map so repeated clicks within 5s are ignored.
  const [refreshingOrderId, setRefreshingOrderId] = useState<number | null>(null);
  const lastRefreshAtRef = useRef<Record<number, number>>({});

  // Filters
  const [keyword, setKeyword] = useState('');
  const [statusFilter, setStatusFilter] = useState<FilterStatus[]>([]);
  const [dateRange, setDateRange] = useState<[Dayjs | null, Dayjs | null] | null>(null);
  const [sortBy, setSortBy] = useState<SortKey>('createdDesc');

  useEffect(() => { document.title = formatPageTitle(t('order.pageTitle')); }, [t]);

  const getStatusLabel = (status: string) => {
    switch (status) {
      case 'PENDING': return t('order.pending');
      case 'PAID': return t('order.paid');
      case 'CANCELLED': return t('order.cancelled');
      case 'REFUNDED': return t('order.refunded');
      case 'CHANGED': return t('order.changed');
      case 'REFUND_PENDING': return t('order.refundPending') || t('order.refunded');
      default: return status;
    }
  };

  const loadOrders = async (isRefresh = false) => {
    if (isRefresh) setRefreshing(true);
    else setLoading(true);
    setLoadError(null);
    try {
      const res = await getMyOrders();
      if (res.code === 200) {
        setOrders(res.data || []);
      }
    } catch (err) {
      logger.error('Failed to load orders', err instanceof Error ? err : undefined);
      setLoadError(t('order.fetchFailed'));
    } finally {
      setLoading(false);
      setRefreshing(false);
    }
  };

  // On-demand payment status refresh handler. Pushes the backend to re-query
  // the gateway for a single order and updates the row locally on success.
  // Throttled per row: one effective call per 5s.
  const handleRefreshPaymentStatus = async (orderId: number) => {
    const now = Date.now();
    if (now - (lastRefreshAtRef.current[orderId] ?? 0) < 5000) return;
    lastRefreshAtRef.current[orderId] = now;
    setRefreshingOrderId(orderId);
    try {
      const res = await refreshOrderPaymentStatus(orderId);
      if (res.code === 200 && res.data) {
        if (res.data.status === 'SUCCESS') {
          message.success(t('order.orderStatusUpdatedToPaid'));
          await loadOrders(true);
        } else {
          message.warning(t('order.noPaymentRecordRetry'));
        }
      } else {
        message.warning(t('order.noPaymentRecordRetry'));
      }
    } catch (err) {
      logger.error('Failed to refresh payment status', err instanceof Error ? err : undefined);
      message.error(t('order.noPaymentRecordRetry'));
    } finally {
      setRefreshingOrderId(null);
    }
  };

  // Cancel an unpaid (PENDING) order; on success update the row status locally.
  const handleCancelOrder = async (orderId: number) => {
    try {
      const res = await cancelOrder(orderId);
      if (res.code === 200) {
        message.success(t('order.cancelSuccess'));
        setOrders(prev => prev.map(o => o.id === orderId ? { ...o, status: 'CANCELLED' } : o));
      } else {
        message.error(res.message || t('order.cancelFailed'));
      }
    } catch (err) {
      logger.error('Failed to cancel order', err instanceof Error ? err : undefined);
      message.error(t('order.cancelFailed'));
    }
  };

  useEffect(() => { loadOrders(); }, []);

  // Filtered & sorted orders
  const filteredOrders = useMemo(() => {
    let result = orders;
    if (keyword.trim()) {
      const kw = keyword.trim().toLowerCase();
      result = result.filter(o =>
        (o.orderNo || '').toLowerCase().includes(kw) ||
        (o.flightNo || '').toLowerCase().includes(kw) ||
        (o.passengerName || '').toLowerCase().includes(kw)
      );
    }
    if (statusFilter.length > 0) {
      result = result.filter(o => statusFilter.includes(o.status as FilterStatus));
    }
    if (dateRange && dateRange[0] && dateRange[1]) {
      const start = dateRange[0].startOf('day');
      const end = dateRange[1].endOf('day');
      result = result.filter(o => {
        const t = dayjs(o.createdAt);
        return t.isAfter(start) && t.isBefore(end);
      });
    }
    const sorted = [...result];
    switch (sortBy) {
      case 'createdAsc':
        sorted.sort((a, b) => dayjs(a.createdAt).valueOf() - dayjs(b.createdAt).valueOf());
        break;
      case 'priceDesc':
        sorted.sort((a, b) => (b.price || 0) - (a.price || 0));
        break;
      case 'priceAsc':
        sorted.sort((a, b) => (a.price || 0) - (b.price || 0));
        break;
      case 'departureAsc':
        sorted.sort((a, b) => dayjs(a.departureTime).valueOf() - dayjs(b.departureTime).valueOf());
        break;
      case 'createdDesc':
      default:
        sorted.sort((a, b) => dayjs(b.createdAt).valueOf() - dayjs(a.createdAt).valueOf());
    }
    return sorted;
  }, [orders, keyword, statusFilter, dateRange, sortBy]);

  // Summary stats (over the full list, not filtered)
  const stats = useMemo(() => {
    const total = orders.length;
    const paid = orders.filter(o => o.status === 'PAID').length;
    const pending = orders.filter(o => o.status === 'PENDING').length;
    return { total, paid, pending, ...spendingSummary(orders) };
  }, [orders]);

  // Group multi-passenger orders by groupOrderNo so the list can show a
  // "同行 N 人" badge and an expandable companion list without extra requests.
  const groupMap = useMemo(() => {
    const map = new Map<string, OrderVO[]>();
    for (const o of orders) {
      if (o.groupOrderNo) {
        const arr = map.get(o.groupOrderNo) || [];
        arr.push(o);
        map.set(o.groupOrderNo, arr);
      }
    }
    return map;
  }, [orders]);

  // 只有存在同行订单时才开启展开列：否则表格会多出一个空的展开单元格，
  // 触发 axe 的 td-has-header（该列没有对应表头）。
  const hasGroupOrders = useMemo(
    () => Array.from(groupMap.values()).some(arr => arr.length > 1),
    [groupMap]
  );

  // Sub-table shown when a group order row is expanded.
  const renderCompanions = (record: OrderVO) => {
    const members = record.groupOrderNo ? groupMap.get(record.groupOrderNo) || [] : [];
    const others = members.filter(m => m.id !== record.id);
    if (others.length === 0) {
      return <Text type="secondary">{t('order.companions')}：—</Text>;
    }
    return (
      <Table<OrderVO>
        dataSource={others}
        rowKey="id"
        size="small"
        pagination={false}
        style={{ margin: '4px 0' }}
        columns={[
          { title: t('order.passenger'), dataIndex: 'passengerName', key: 'passengerName' },
          { title: t('order.seatNo'), dataIndex: 'seatNo', key: 'seatNo' },
          { title: t('order.ticketType'), dataIndex: 'ticketType', key: 'ticketType' },
          {
            title: t('order.status'),
            dataIndex: 'status',
            key: 'status',
            render: (v: string) => <Tag data-testid="order-status-tag" color={statusColors[v] || 'default'}>{getStatusLabel(v)}</Tag>,
          },
        ]}
      />
    );
  };

  const handleResetFilters = () => {
    setKeyword('');
    setStatusFilter([]);
    setDateRange(null);
    setSortBy('createdDesc');
  };

  const handleExport = () => {
    // Build a CSV from the filtered orders and trigger a download
    const headers = [
      t('order.orderNo'),
      t('order.flightNo'),
      t('order.route'),
      t('order.departureTime'),
      t('order.passengerName'),
      t('order.seatNo'),
      t('order.cabin'),
      t('order.amount'),
      t('order.status'),
      t('order.orderTime'),
    ];
    const rows = filteredOrders.map(o => [
      o.orderNo,
      o.flightNo,
      `${cityName(o.departureCity)}→${cityName(o.arrivalCity)}`,
      dayjs(o.departureTime).format('YYYY-MM-DD HH:mm'),
      o.passengerName,
      o.seatNo,
      cabinLabel(o.cabinClassName, t),
      o.price,
      getStatusLabel(o.status),
      dayjs(o.createdAt).format('YYYY-MM-DD HH:mm'),
    ]);
    const csv = '\uFEFF' + [headers, ...rows]
      .map(r => r.map(cell => `"${String(cell ?? '').replace(/"/g, '""')}"`).join(','))
      .join('\n');
    const blob = new Blob([csv], { type: 'text/csv;charset=utf-8;' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `orders_${dayjs().format('YYYYMMDD_HHmmss')}.csv`;
    a.click();
    URL.revokeObjectURL(url);
  };

  const renderMobileCard = (o: OrderVO) => (
    <Card key={o.id} className={styles.mobileCard} size="small">
      <div className={styles.mobileCardHeader}>
        <span className={styles.mobileCardRoute}>{cityName(o.departureCity)} → {cityName(o.arrivalCity)}</span>
        <Tag data-testid="order-status-tag" color={statusColors[o.status] || 'default'}>{getStatusLabel(o.status)}</Tag>
      </div>
      <div className={styles.mobileCardRow}>
        <span className={styles.mobileCardLabel}>{t('order.orderNo')}</span>
        <Text code className={styles.mobileCardValue}>{o.orderNo}</Text>
      </div>
      <div className={styles.mobileCardRow}>
        <span className={styles.mobileCardLabel}>{t('order.flightNo')}</span>
        <span className={styles.mobileCardValue}>{o.flightNo}</span>
      </div>
      <div className={styles.mobileCardRow}>
        <span className={styles.mobileCardLabel}>{t('order.passenger')}</span>
        <span className={styles.mobileCardValue}>{o.passengerName}</span>
      </div>
      {o.groupOrderNo && (groupMap.get(o.groupOrderNo)?.length ?? 1) > 1 && (
        <div className={styles.mobileCardRow}>
          <span className={styles.mobileCardLabel}>{t('order.groupBooking')}</span>
          <Tag color="blue">{t('order.companionCount', { count: groupMap.get(o.groupOrderNo)!.length })}</Tag>
        </div>
      )}
      <div className={styles.mobileCardRow}>
        <span className={styles.mobileCardLabel}>{t('order.departureTime')}</span>
        <span className={styles.mobileCardValue}>{dayjs(o.departureTime).format('MM-DD HH:mm')}</span>
      </div>
      <div className={styles.mobileCardRow}>
        <span className={styles.mobileCardLabel}>{t('order.orderTime')}</span>
        <span className={styles.mobileCardValue}>{dayjs(o.createdAt).format('MM-DD HH:mm')}</span>
      </div>
      <div className={styles.mobileCardRow}>
        <span className={styles.mobileCardLabel}>{t('order.amount')}</span>
        <span className={styles.mobileCardPrice}>¥{o.price}</span>
      </div>
      {o.status === 'PENDING' && (
        <div className={styles.mobileCardAction}>
          <Space>
            <Button size="small" onClick={() => navigate(`/orders/${o.id}`)}>
              {t('order.detail')}
            </Button>
            <Button type="primary" size="small" onClick={() => navigate(`/payment/${o.id}`)}>
              {t('order.goToPay')}
            </Button>
            <Popconfirm
              title={t('order.confirmCancel')}
              description={t('order.cancelDesc')}
              okText={t('order.confirm')}
              cancelText={t('order.reconsider')}
              okButtonProps={{ danger: true }}
              onConfirm={() => handleCancelOrder(o.id)}
            >
              <Button size="small" danger>
                {t('order.cancelOrder')}
              </Button>
            </Popconfirm>
          </Space>
        </div>
      )}
      {o.status !== 'PENDING' && (
        <div className={styles.mobileCardAction}>
          <Button size="small" onClick={() => navigate(`/orders/${o.id}`)}>
            {t('order.detail')}
          </Button>
        </div>
      )}
    </Card>
  );

  const columns = [
    { title: t('order.orderNo'), dataIndex: 'orderNo', key: 'orderNo', width: 170, render: (v: string) => <Text code>{v}</Text> },
    { title: t('order.flightNo'), dataIndex: 'flightNo', key: 'flightNo', width: 90, render: (v: string) => <span className={styles.mono}>{v}</span> },
    { title: t('order.route'), key: 'route', width: 150, render: (_: unknown, r: OrderVO) => `${cityName(r.departureCity)} → ${cityName(r.arrivalCity)}` },
    { title: t('order.departureTime'), dataIndex: 'departureTime', key: 'departureTime', width: 120, render: (v: string) => dayjs(v).format('MM-DD HH:mm') },
    // 金额与状态前移：这两列是用户最关心的信息，之前排在末位导致首屏被横向滚动隐藏
    { title: t('order.amount'), dataIndex: 'price', key: 'price', width: 90, render: (v: number) => <Text strong className={styles.money}>¥{v}</Text> },
    { title: t('order.status'), dataIndex: 'status', key: 'status', width: 90, render: (v: string) => <Tag data-testid="order-status-tag" color={statusColors[v] || 'default'}>{getStatusLabel(v)}</Tag> },
    { title: t('order.passenger'), dataIndex: 'passengerName', key: 'passenger', width: 90 },
    { title: t('order.seatNo'), dataIndex: 'seatNo', key: 'seat', width: 80 },
    { title: t('order.cabin'), dataIndex: 'cabinClassName', key: 'cabin', width: 80, render: (v: string) => cabinLabel(v, t) },
    {
      title: t('order.groupBooking'),
      key: 'group',
      width: 100,
      render: (_: unknown, r: OrderVO) => {
        const n = r.groupOrderNo ? groupMap.get(r.groupOrderNo)?.length ?? 1 : 1;
        return n > 1 ? <Tag color="blue">{t('order.companionCount', { count: n })}</Tag> : null;
      },
    },
    { title: t('order.orderTime'), dataIndex: 'createdAt', key: 'createdAt', width: 120, render: (v: string) => dayjs(v).format('MM-DD HH:mm') },
    {
      title: t('order.actions'),
      key: 'actions',
      width: 180,
      fixed: 'right' as const,
      render: (_: unknown, r: OrderVO) => (
        <Space size="small">
          <Button size="small" onClick={() => navigate(`/orders/${r.id}`)}>
            {t('order.detail')}
          </Button>
          {r.status === 'PENDING' && (
            <Button type="primary" size="small" onClick={() => navigate(`/payment/${r.id}`)}>
              {t('order.goToPay')}
            </Button>
          )}
          {r.status === 'PENDING' && (
            <Button
              size="small"
              loading={refreshingOrderId === r.id}
              onClick={() => handleRefreshPaymentStatus(r.id)}
            >
              {t('order.refreshStatus')}
            </Button>
          )}
          {r.status === 'PENDING' && (
            <Popconfirm
              title={t('order.confirmCancel')}
              description={t('order.cancelDesc')}
              okText={t('order.confirm')}
              cancelText={t('order.reconsider')}
              okButtonProps={{ danger: true }}
              onConfirm={() => handleCancelOrder(r.id)}
            >
              <Button size="small" danger>
                {t('order.cancelOrder')}
              </Button>
            </Popconfirm>
          )}
        </Space>
      ),
    },
  ];

  return (
    <div className={styles.page}>
      {showPaidAlert && paidOrderNo && (
        <Alert
          type="success"
          showIcon
          closable
          message={t('order.paymentSuccessAlert', { orderNo: paidOrderNo })}
          style={{ marginBottom: 16 }}
          onClose={() => {
            setShowPaidAlert(false);
            // Clean URL params so the banner doesn't reappear after navigation
            setSearchParams({}, { replace: true });
          }}
        />
      )}
      <header className={styles.pageHeader}>
        <div className={styles.pageHeaderText}>
          <span className={styles.kicker}>{t('order.kicker')}</span>
          <Title level={2} className={styles.pageTitle}>{t('order.myOrders')}</Title>
          <p className={styles.subtitle}>{t('order.totalCount', { current: filteredOrders.length, total: orders.length })}</p>
        </div>
        <Space wrap>
          <Button icon={<ReloadOutlined spin={refreshing} />} onClick={() => loadOrders(true)} loading={refreshing}>{t('common.refresh')}</Button>
          <Button icon={<DownloadOutlined />} onClick={handleExport} disabled={filteredOrders.length === 0}>{t('order.exportCsv')}</Button>
        </Space>
      </header>

      {/* Summary stats */}
      <div className={styles.statsSection}>
        {loading ? (
          <div className={styles.statsGrid}>
            {Array.from({ length: 4 }).map((_, i) => (
              <div key={i} className={styles.statCard}>
                <div className={styles.statsSkeletonTitle} />
                <div className={styles.statsSkeletonValue} />
              </div>
            ))}
          </div>
        ) : orders.length > 0 ? (
          <div className={styles.statsGrid}>
            {[
              { key: 'total', label: t('order.summary.total'), value: String(stats.total), tone: styles.statNeutral },
              { key: 'paid', label: t('order.summary.paid'), value: String(stats.paid), tone: styles.statPaid },
              { key: 'pending', label: t('order.summary.pending'), value: String(stats.pending), tone: styles.statPending },
              { key: 'spent', label: t('order.summary.totalSpent'), value: `¥${stats.totalSpent.toLocaleString()}`, tone: styles.statSpent },
            ].map(s => (
              <div key={s.key} className={`${styles.statCard} ${s.tone}`}>
                <span className={styles.statLabel}>{s.label}</span>
                <span className={styles.statValue}>{s.value}</span>
                {s.key === 'spent' && stats.pendingRefund > 0 && (
                  <small>{t('order.summary.pendingRefund', { amount: stats.pendingRefund.toLocaleString() })}</small>
                )}
              </div>
            ))}
          </div>
        ) : null}
      </div>

      {/* Order statistics charts */}
      <div className={styles.chartSection}>
        {loading ? (
          <div className={styles.chartSkeleton} aria-busy="true" aria-label={t('common.loading')}>
            <div className={styles.chartSkeletonBar} style={{ height: '40%' }} />
            <div className={styles.chartSkeletonBar} style={{ height: '70%' }} />
            <div className={styles.chartSkeletonBar} style={{ height: '55%' }} />
            <div className={styles.chartSkeletonBar} style={{ height: '85%' }} />
            <div className={styles.chartSkeletonBar} style={{ height: '60%' }} />
            <div className={styles.chartSkeletonBar} style={{ height: '45%' }} />
          </div>
        ) : orders.length > 0 ? (
          <ChartErrorBoundary>
            <React.Suspense fallback={<LoadingSpinner tip={t('common.loading')} fullscreen={false} />}>
              <OrderStatsChart orders={orders} loading={loading} />
            </React.Suspense>
          </ChartErrorBoundary>
        ) : null}
      </div>

      {/* Filters */}
      <Card size="small" className={styles.filterCard}>
        <Space wrap size={[12, 12]} style={{ width: '100%' }}>
          <Input
            placeholder={t('order.searchPlaceholder')}
            allowClear
            prefix={<SearchOutlined />}
            value={keyword}
            onChange={e => setKeyword(e.target.value)}
            style={{ width: 240 }}
          />
          <Select
            mode="multiple"
            placeholder={t('order.orderStatus')}
            aria-label={t('order.orderStatus')}
            value={statusFilter}
            onChange={setStatusFilter}
            style={{ minWidth: 200 }}
            allowClear
            maxTagCount="responsive"
            options={ALL_STATUSES.map(s => ({ value: s, label: getStatusLabel(s) }))}
          />
          <RangePicker
            value={dateRange}
            onChange={(dates) => setDateRange(dates as [Dayjs | null, Dayjs | null] | null)}
            placeholder={[t('common.startDate'), t('common.endDate')]}
            allowClear
          />
          <Select
            value={sortBy}
            onChange={setSortBy}
            style={{ width: 160 }}
            aria-label={t('order.sortBy')}
            options={[
              { value: 'createdDesc', label: t('order.sort.createdDesc') },
              { value: 'createdAsc', label: t('order.sort.createdAsc') },
              { value: 'priceDesc', label: t('order.sort.priceDesc') },
              { value: 'priceAsc', label: t('order.sort.priceAsc') },
              { value: 'departureAsc', label: t('order.sort.departureAsc') },
            ]}
          />
          <Button onClick={handleResetFilters}>{t('common.reset')}</Button>
        </Space>
      </Card>

      {loading ? (
        <div style={{ padding: '8px 0' }}>
          <ListSkeleton rows={5} showHeader />
        </div>
      ) :
        loadError ? (
          <Alert
            type="error"
            message={loadError}
            showIcon
            action={
              <Button size="small" onClick={() => loadOrders()}>
                {t('common.refresh')}
              </Button>
            }
          />
        ) :
        filteredOrders.length === 0 ? (
          <EmptyState
            title={orders.length === 0 ? t('order.noOrders') : t('order.noFilteredOrders')}
            description={orders.length === 0 ? t('order.noOrdersDesc') : undefined}
            actionText={orders.length === 0 ? t('order.goSearchFlight') : t('order.clearFilters')}
            onAction={orders.length === 0 ? () => navigate('/search') : handleResetFilters}
          />
        ) :
        <>
          <div className={styles.desktopOnly}>
            <Table
              className={styles.table}
              dataSource={filteredOrders}
              columns={columns}
              rowKey="id"
              size="middle"
              scroll={{ x: 1000 }}
              expandable={hasGroupOrders ? {
                expandedRowRender: (record) => renderCompanions(record),
                rowExpandable: (record) =>
                  !!(record.groupOrderNo && (groupMap.get(record.groupOrderNo)?.length ?? 0) > 1),
              } : undefined}
              pagination={{
                pageSize: 10,
                showTotal: (total) => t('order.totalOrders', { total }),
                showSizeChanger: true,
                pageSizeOptions: ['10', '20', '50'],
                // 页码默认渲染为无 href 的 <a>，会被判定为不可抓取链接；改用 button
                itemRender: (page, type, originalElement) =>
                  type === 'page'
                    ? <button type="button" className={styles.pageBtn}>{page}</button>
                    : originalElement,
              }}
            />
          </div>
          <div className={styles.mobileOnly}>
            {filteredOrders.map(renderMobileCard)}
          </div>
        </>
      }
    </div>
  );
};

export default MyOrdersPage;

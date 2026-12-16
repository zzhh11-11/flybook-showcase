import React, { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Card,
  Row,
  Col,
  Table,
  Form,
  Input,
  Select,
  DatePicker,
  Button,
  Drawer,
  Tag,
  Space,
  Modal,
  message,
  Typography,
  Descriptions,
  Radio,
  Alert,
  Skeleton,
  Empty,
  Segmented,
  Divider,
  InputNumber,
  List,
  Timeline,
  Collapse,
  Tooltip,
} from 'antd';
import {
  ShoppingCartOutlined,
  EyeOutlined,
  CheckCircleOutlined,
  CloseCircleOutlined,
  ClockCircleOutlined,
  ReloadOutlined,
  FileSearchOutlined,
  WalletOutlined,
  RollbackOutlined,
  ExclamationCircleOutlined,
  LineChartOutlined,
  DownloadOutlined,
  CommentOutlined,
  DollarOutlined,
  GiftOutlined,
  TagOutlined,
} from '@ant-design/icons';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import {
  ResponsiveContainer,
  ComposedChart,
  Bar,
  Line,
  XAxis,
  YAxis,
  CartesianGrid,
  Tooltip as ReTooltip,
  Legend,
} from 'recharts';
import {
  AdminOrderStatus,
  AdminOrderVO,
  AdminOrderDetailVO,
  OrderStatsVO,
  OrderQuery,
  PaymentRecordVO,
  ChangeRefundVO,
  getAdminOrders,
  getAdminOrderDetail,
  getAdminOrderStats,
  auditRefund,
  getOrderTrend,
  getAbnormalOrders,
  getOrderTimeline,
  getOrderLogs,
  getGroupOrders,
  exportOrderDetail,
  forceCancelOrder,
  updateOrderRemark,
  batchCancelOrders,
  batchExportOrders,
  type OrderTrendItem,
  type AbnormalOrderVO,
  type OrderTimelineItem,
  type OrderLogVO,
  type GroupOrderVO,
  type BatchOperationResultVO,
} from '../../api/admin';
import RealtimeKpiCard from '../../components/RealtimeKpiCard';
import LoadingSpinner from '../../components/LoadingSpinner';
import EmptyState from '../../components/EmptyState';
import { usePersistedFilters } from '../../hooks/usePersistedFilters';
import { useDocumentTitle } from '../../hooks/useDocumentTitle';
import { logger } from '../../utils/logger';
import { useEntityLocalization } from '../../hooks/useEntityLocalization';
import { cabinLabel } from '../../utils/cabin';
import { pageItemRender } from '../../utils/pagination';
import styles from './OrderManagement.module.css';
import AdminPageHeader from '../../components/AdminPageHeader';

const { RangePicker } = DatePicker;
const { Text } = Typography;
const { Option } = Select;
const { TextArea } = Input;

const getStatusCount = (stats: OrderStatsVO | null, status: string) =>
  stats?.statusCounts?.[status] ?? 0;

interface FilterFormValues {
  orderNo?: string;
  keyword?: string;
  status?: AdminOrderStatus | '';
  dateRange?: [dayjs.Dayjs, dayjs.Dayjs];
  minAmount?: number;
  maxAmount?: number;
  airline?: string;
  // v2 advanced filters (Task 6.2)
  flightNo?: string;
  depCity?: string;
  arrCity?: string;
  paymentChannel?: string;
  couponUsed?: boolean | null;
  contactKeyword?: string;
}

const DEFAULT_FILTERS: FilterFormValues = {};

// dayjs 对象无法直接 JSON 序列化，需在存取 sessionStorage 时做转换
const serializeOrderFilters = (v: FilterFormValues): string =>
  JSON.stringify({
    ...v,
    dateRange: v.dateRange
      ? [v.dateRange[0]?.toISOString(), v.dateRange[1]?.toISOString()]
      : undefined,
  });

const deserializeOrderFilters = (s: string): FilterFormValues => {
  const parsed = JSON.parse(s);
  return {
    ...parsed,
    dateRange:
      Array.isArray(parsed.dateRange) && parsed.dateRange.length === 2
        ? [dayjs(parsed.dateRange[0]), dayjs(parsed.dateRange[1])]
        : undefined,
  } as FilterFormValues;
};

const STATUS_OPTIONS: { value: AdminOrderStatus; label: string; color: string }[] = [
  { value: 'PENDING', label: 'admin.orderStatus.PENDING', color: 'blue' },
  { value: 'PROCESSING', label: 'admin.orderStatus.PROCESSING', color: 'processing' },
  { value: 'PAID', label: 'admin.orderStatus.PAID', color: 'green' },
  { value: 'CANCELLED', label: 'admin.orderStatus.CANCELLED', color: 'red' },
  { value: 'CHANGED', label: 'admin.orderStatus.CHANGED', color: 'purple' },
  { value: 'REFUND_PENDING', label: 'admin.orderStatus.REFUND_PENDING', color: 'orange' },
  { value: 'REFUNDED', label: 'admin.orderStatus.REFUNDED', color: 'default' },
  { value: 'REFUND_REJECTED', label: 'admin.orderStatus.REFUND_REJECTED', color: 'volcano' },
];

const getStatusLabel = (status?: string) =>
  STATUS_OPTIONS.find((s) => s.value === status)?.label || status || '-';

const getStatusColor = (status?: string) =>
  STATUS_OPTIONS.find((s) => s.value === status)?.color || 'default';

const getTimelineColor = (eventType: string): string => {
  if (eventType === 'CREATED') return 'blue';
  if (eventType === 'PAID') return 'green';
  if (eventType.startsWith('REFUND_REQUESTED')) return 'orange';
  if (eventType.startsWith('REFUND_APPROVED') || eventType === 'REFUNDED') return 'green';
  if (eventType.startsWith('REFUND_REJECTED')) return 'red';
  if (eventType.startsWith('CHANGE_')) return 'purple';
  if (eventType === 'CANCELLED') return 'red';
  return 'gray';
};

const formatAmount = (amount?: number) =>
  amount != null ? `¥${amount.toLocaleString()}` : '-';

/** 脱敏乘客姓名：取首字 + "**"，如 "张**"；null/空显示 "-"。 */
const maskPassengerName = (name?: string | null): string => {
  if (!name) return '-';
  const first = name.charAt(0);
  return `${first}**`;
};

/** 脱敏手机号：前 3 + 后 4，中间 ****，如 "138****1234"；null/空显示 "-"。 */
const maskPhone = (phone?: string | null): string => {
  if (!phone) return '-';
  const s = String(phone);
  if (s.length < 7) return s;
  return `${s.slice(0, 3)}****${s.slice(-4)}`;
};

const OrderManagement: React.FC = () => {
  const { t } = useTranslation();
  const { localize } = useEntityLocalization();
  useDocumentTitle('admin.order.pageTitle', '订单管理 - FlyBook');
  const [form] = Form.useForm<FilterFormValues>();
  const [refundForm] = Form.useForm<{ approved: boolean | null; remark: string }>();

  // ── Stats ──────────────────────────────────────────────────────────────────
  const [stats, setStats] = useState<OrderStatsVO | null>(null);
  const [statsLoading, setStatsLoading] = useState(false);
  const [, setStatsError] = useState<string | null>(null);

  // ── List ───────────────────────────────────────────────────────────────────
  const [orders, setOrders] = useState<AdminOrderVO[]>([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [size, setSize] = useState(10);
  const [listLoading, setListLoading] = useState(false);
  const [listError, setListError] = useState<string | null>(null);
  const [filters, updateFilters, resetFilters] = usePersistedFilters<FilterFormValues>(
    'admin:orders:filters',
    DEFAULT_FILTERS,
    { serialize: serializeOrderFilters, deserialize: deserializeOrderFilters },
  );

  // ── Detail ─────────────────────────────────────────────────────────────────
  const [detailId, setDetailId] = useState<number | null>(null);
  const [detail, setDetail] = useState<AdminOrderDetailVO | null>(null);
  const [detailLoading, setDetailLoading] = useState(false);
  const [timelineData, setTimelineData] = useState<OrderTimelineItem[]>([]);
  const [timelineLoading, setTimelineLoading] = useState(false);
  const [logsData, setLogsData] = useState<OrderLogVO[]>([]);
  const [logsLoading, setLogsLoading] = useState(false);
  const [logsExpanded, setLogsExpanded] = useState(false);
  const [groupOrdersData, setGroupOrdersData] = useState<GroupOrderVO[]>([]);
  const [groupOrdersLoading, setGroupOrdersLoading] = useState(false);
  const [detailExporting, setDetailExporting] = useState(false);

  // ── Refund review ──────────────────────────────────────────────────────────
  const [refundOrder, setRefundOrder] = useState<AdminOrderVO | null>(null);
  const [refundSubmitting, setRefundSubmitting] = useState(false);

  // ── Trend ──────────────────────────────────────────────────────────────────
  const [trendData, setTrendData] = useState<OrderTrendItem[]>([]);
  const [trendDays, setTrendDays] = useState<number>(7);
  const [trendLoading, setTrendLoading] = useState(false);

  // ── Abnormal ─────────────────────────────────────────────────────────────────
  const [abnormalOrders, setAbnormalOrders] = useState<AbnormalOrderVO[]>([]);
  const [abnormalLoading, setAbnormalLoading] = useState(false);

  // ── Export ───────────────────────────────────────────────────────────────────
  const [exporting, setExporting] = useState(false);

  // ── Batch operations (Task 8) ───────────────────────────────────────────────
  const [selectedRowKeys, setSelectedRowKeys] = useState<React.Key[]>([]);

  // ── Admin remark editing (Task 7.3) ─────────────────────────────────────────
  const [remarkEditing, setRemarkEditing] = useState('');
  const [remarkSaving, setRemarkSaving] = useState(false);

  const fetchStats = useCallback(async () => {
    setStatsLoading(true);
    setStatsError(null);
    try {
      const data = await getAdminOrderStats();
      setStats(data || null);
    } catch (err) {
      logger.error('Failed to fetch order stats', err instanceof Error ? err : undefined);
      const msg = t('admin.order.fetchStatsFailed', { defaultValue: '获取订单统计失败' });
      setStatsError(msg);
      message.error(msg);
    } finally {
      setStatsLoading(false);
    }
  }, [t]);

  const fetchOrders = useCallback(async () => {
    setListLoading(true);
    setListError(null);
    try {
      const params: OrderQuery = {
        page,
        size,
      };
      if (filters.orderNo) params.orderNo = filters.orderNo;
      if (filters.keyword) params.keyword = filters.keyword;
      if (filters.status) params.status = filters.status;
      if (filters.dateRange && filters.dateRange.length === 2) {
        params.startDate = filters.dateRange[0].format('YYYY-MM-DD');
        params.endDate = filters.dateRange[1].format('YYYY-MM-DD');
      }
      if (filters.minAmount != null) params.minAmount = filters.minAmount;
      if (filters.maxAmount != null) params.maxAmount = filters.maxAmount;
      if (filters.airline) params.airline = filters.airline;
      // v2 advanced filters (Task 5.3)
      if (filters.flightNo) params.flightNo = filters.flightNo;
      if (filters.depCity) params.depCity = filters.depCity;
      if (filters.arrCity) params.arrCity = filters.arrCity;
      if (filters.paymentChannel) params.paymentChannel = filters.paymentChannel;
      if (filters.couponUsed != null) params.couponUsed = filters.couponUsed;
      if (filters.contactKeyword) params.contactKeyword = filters.contactKeyword;

      const pageData = await getAdminOrders(params);
      setOrders(pageData.records);
      setTotal(pageData.total);
    } catch (err) {
      logger.error('Failed to fetch admin orders', err instanceof Error ? err : undefined);
      const msg = t('admin.order.fetchListFailed', { defaultValue: '获取订单列表失败' });
      setListError(msg);
      message.error(msg);
    } finally {
      setListLoading(false);
    }
  }, [page, size, filters, t]);

  const fetchDetail = useCallback(async (id: number) => {
    setDetailLoading(true);
    setTimelineLoading(true);
    setLogsLoading(true);
    setGroupOrdersLoading(true);
    try {
      const [detailData, timelineRes, logs, groupOrders] = await Promise.all([
        getAdminOrderDetail(id),
        getOrderTimeline(id).catch(() => ({ items: [] })),
        getOrderLogs(id).catch(() => []),
        getGroupOrders(id).catch(() => []),
      ]);
      setDetail(detailData || null);
      setTimelineData(timelineRes?.items || []);
      setLogsData(logs || []);
      setGroupOrdersData(groupOrders || []);
      // Initialize admin remark editor with current value (Task 7.3)
      setRemarkEditing(detailData?.adminRemark ?? '');
    } catch (err) {
      logger.error('Failed to fetch order detail', err instanceof Error ? err : undefined);
      message.error(t('admin.order.fetchDetailFailed', { defaultValue: '获取订单详情失败' }));
    } finally {
      setDetailLoading(false);
      setTimelineLoading(false);
      setLogsLoading(false);
      setGroupOrdersLoading(false);
    }
  }, [t]);

  const fetchTrend = useCallback(async () => {
    setTrendLoading(true);
    try {
      const data = await getOrderTrend(trendDays);
      setTrendData(data?.items || []);
    } catch (err) {
      logger.error('Failed to fetch order trend', err instanceof Error ? err : undefined);
    } finally {
      setTrendLoading(false);
    }
  }, [trendDays]);

  const fetchAbnormal = useCallback(async () => {
    setAbnormalLoading(true);
    try {
      const data = await getAbnormalOrders();
      setAbnormalOrders(data || []);
    } catch (err) {
      logger.error('Failed to fetch abnormal orders', err instanceof Error ? err : undefined);
    } finally {
      setAbnormalLoading(false);
    }
  }, []);

  const handleExport = useCallback(async () => {
    setExporting(true);
    try {
      const params = new URLSearchParams();
      if (filters.orderNo) params.set('orderNo', filters.orderNo);
      if (filters.keyword) params.set('keyword', filters.keyword);
      if (filters.status) params.set('status', filters.status);
      if (filters.dateRange && filters.dateRange.length === 2) {
        params.set('startDate', filters.dateRange[0].format('YYYY-MM-DD'));
        params.set('endDate', filters.dateRange[1].format('YYYY-MM-DD'));
      }
      if (filters.minAmount != null) params.set('minAmount', String(filters.minAmount));
      if (filters.maxAmount != null) params.set('maxAmount', String(filters.maxAmount));
      if (filters.airline) params.set('airline', filters.airline);
      // v2 advanced filters (Task 5.3)
      if (filters.flightNo) params.set('flightNo', filters.flightNo);
      if (filters.depCity) params.set('depCity', filters.depCity);
      if (filters.arrCity) params.set('arrCity', filters.arrCity);
      if (filters.paymentChannel) params.set('paymentChannel', filters.paymentChannel);
      if (filters.couponUsed != null) params.set('couponUsed', String(filters.couponUsed));
      if (filters.contactKeyword) params.set('contactKeyword', filters.contactKeyword);
      const res = await fetch(`/api/admin/orders/export?${params.toString()}`, { credentials: 'include' });
      if (!res.ok) throw new Error(`Export failed: ${res.status}`);
      const blob = await res.blob();
      const url = window.URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = `orders-filtered-${dayjs().format('YYYY-MM-DD')}.csv`;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      window.URL.revokeObjectURL(url);
      message.success(t('admin.order.exportSuccess', { defaultValue: '导出成功' }));
    } catch (err) {
      logger.error('Failed to export orders', err instanceof Error ? err : undefined);
      message.error(t('admin.order.exportFailed', { defaultValue: '导出失败' }));
    } finally {
      setExporting(false);
    }
  }, [filters, t]);

  const handleExportDetail = useCallback(async () => {
    if (!detail) return;
    setDetailExporting(true);
    try {
      await exportOrderDetail(detail.id, detail.orderNo);
      message.success(t('admin.order.exportSuccess', { defaultValue: '导出成功' }));
    } catch (err) {
      logger.error('Failed to export order detail', err instanceof Error ? err : undefined);
      message.error(t('admin.order.exportFailed', { defaultValue: '导出失败' }));
    } finally {
      setDetailExporting(false);
    }
  }, [detail, t]);

  useEffect(() => {
    fetchStats();
  }, [fetchStats]);

  useEffect(() => {
    fetchOrders();
  }, [fetchOrders]);

  useEffect(() => {
    fetchTrend();
  }, [fetchTrend]);

  useEffect(() => {
    fetchAbnormal();
  }, [fetchAbnormal]);

  // 切回页面时将持久化的搜索条件回填到表单
  useEffect(() => {
    form.setFieldsValue(filters);
  }, [filters, form]);

  useEffect(() => {
    if (detailId != null) {
      fetchDetail(detailId);
    } else {
      setDetail(null);
    }
  }, [detailId, fetchDetail]);

  const handleSearch = useCallback((values: FilterFormValues) => {
    setPage(1);
    updateFilters(values);
  }, [updateFilters]);

  const handleReset = useCallback(() => {
    form.resetFields();
    setPage(1);
    resetFilters();
  }, [form, resetFilters]);

  const handleRefresh = useCallback(() => {
    fetchStats();
    fetchOrders();
    fetchTrend();
    fetchAbnormal();
  }, [fetchStats, fetchOrders, fetchTrend, fetchAbnormal]);

  const openDetail = useCallback((id: number) => {
    setDetailId(id);
  }, []);

  const closeDetail = useCallback(() => {
    setDetailId(null);
    setTimelineData([]);
    setLogsData([]);
    setLogsExpanded(false);
    setGroupOrdersData([]);
  }, []);

  const openRefundModal = useCallback((order: AdminOrderVO) => {
    setRefundOrder(order);
    refundForm.resetFields();
    refundForm.setFieldsValue({ approved: null, remark: '' });
  }, [refundForm]);

  const closeRefundModal = useCallback(() => {
    setRefundOrder(null);
  }, []);

  const handleRefundSubmit = useCallback(async () => {
    if (!refundOrder) return;
    try {
      const values = await refundForm.validateFields();
      const confirmContent = values.approved
        ? t('admin.order.refundApproveConfirm', {
            orderNo: refundOrder.orderNo,
            amount: formatAmount(refundOrder.price),
            defaultValue: `同意订单 ${refundOrder.orderNo}（金额 ${formatAmount(refundOrder.price)}）的退款申请？此操作将原路退回款项，且不可撤销。`,
          })
        : t('admin.order.refundRejectConfirm', {
            orderNo: refundOrder.orderNo,
            defaultValue: `拒绝订单 ${refundOrder.orderNo} 的退款申请？此操作将终止退款流程，且不可撤销。`,
          });

      const confirmed = await new Promise<boolean>((resolve) => {
        Modal.confirm({
          title: t('admin.order.reviewRefundTitle', { defaultValue: '审核退款' }),
          icon: <ExclamationCircleOutlined />,
          content: confirmContent,
          okText: t('common.confirm', { defaultValue: '确认' }),
          cancelText: t('common.cancel', { defaultValue: '取消' }),
          okButtonProps: { danger: !values.approved },
          onOk: () => resolve(true),
          onCancel: () => resolve(false),
        });
      });
      if (!confirmed) return;

      setRefundSubmitting(true);
      const result = await auditRefund(refundOrder.id, {
        approved: values.approved as boolean,
        remark: values.remark || '',
      });
      if ((result as { code?: number })?.code === 200) {
        message.success(
          values.approved
            ? t('admin.order.refundApproved', { defaultValue: '已同意退款申请' })
            : t('admin.order.refundRejected', { defaultValue: '已拒绝退款申请' }),
        );
        closeRefundModal();
        fetchOrders();
        fetchStats();
      } else {
        message.error(
          (result as { message?: string })?.message ||
            t('admin.order.refundFailed', { defaultValue: '审核退款失败' }),
        );
      }
    } catch (err) {
      if ((err as Error)?.message !== 'validateFields') {
        logger.error('Failed to review refund', err instanceof Error ? err : undefined);
        message.error(t('admin.order.refundFailed', { defaultValue: '审核退款失败' }));
      }
    } finally {
      setRefundSubmitting(false);
    }
  }, [refundOrder, refundForm, fetchOrders, fetchStats, closeRefundModal, t]);

  // ── Admin remark save (Task 7.3) ────────────────────────────────────────────
  const handleSaveRemark = useCallback(async () => {
    if (!detail) return;
    setRemarkSaving(true);
    try {
      await updateOrderRemark(detail.id, remarkEditing || '');
      message.success(t('admin.order.remarkSaved', { defaultValue: '备注已保存' }));
      // Refresh detail so adminRemark reflects the saved value.
      await fetchDetail(detail.id);
      fetchOrders();
    } catch (err) {
      logger.error('Failed to save order remark', err instanceof Error ? err : undefined);
      message.error(t('admin.order.remarkSaveFailed', { defaultValue: '保存备注失败' }));
    } finally {
      setRemarkSaving(false);
    }
  }, [detail, remarkEditing, fetchDetail, fetchOrders, t]);

  // ── Batch export (Task 8.3) ─────────────────────────────────────────────────
  const handleBatchExport = useCallback(async () => {
    if (selectedRowKeys.length === 0) return;
    if (selectedRowKeys.length > 200) {
      message.warning(t('admin.order.batchExportLimit', { defaultValue: '一次最多导出 200 条' }));
      return;
    }
    try {
      const blob = await batchExportOrders(selectedRowKeys.map((k) => Number(k)));
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = `orders-batch-${Date.now()}.csv`;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      URL.revokeObjectURL(url);
      message.success(t('admin.order.exportSuccess', { defaultValue: '导出成功' }));
    } catch (err) {
      logger.error('Failed to batch export orders', err instanceof Error ? err : undefined);
      message.error(t('admin.order.exportFailed', { defaultValue: '导出失败' }));
    }
  }, [selectedRowKeys, t]);

  // ── Batch cancel (Task 8.4) ─────────────────────────────────────────────────
  const handleBatchCancel = useCallback(() => {
    if (selectedRowKeys.length === 0) return;
    if (selectedRowKeys.length > 50) {
      message.warning(t('admin.order.batchCancelLimit', { defaultValue: '一次最多取消 50 条' }));
      return;
    }
    let reason = '';
    Modal.confirm({
      title: t('admin.order.batchCancelTitle', { defaultValue: '批量取消订单' }),
      content: (
        <div>
          <p>
            {t('admin.order.batchCancelConfirm', {
              count: selectedRowKeys.length,
              defaultValue: `将取消选中的 ${selectedRowKeys.length} 个订单，请输入取消原因：`,
            })}
          </p>
          <TextArea
            rows={3}
            maxLength={200}
            showCount
            onChange={(e) => {
              reason = e.target.value;
            }}
            placeholder={t('admin.order.batchCancelReasonPlaceholder', { defaultValue: '取消原因（2-200字符）' })}
          />
        </div>
      ),
      onOk: async () => {
        if (!reason || reason.length < 2 || reason.length > 200) {
          message.error(t('admin.order.reasonLengthError', { defaultValue: '原因长度必须在2-200字符之间' }));
          return Promise.reject();
        }
        try {
          const result = await batchCancelOrders(
            selectedRowKeys.map((k) => Number(k)),
            reason,
          );
          const data = result as BatchOperationResultVO;
          if (data.failCount === 0) {
            message.success(
              t('admin.order.batchCancelSuccess', {
                count: data.successCount,
                defaultValue: `成功取消 ${data.successCount} 笔订单`,
              }),
            );
          } else {
            Modal.info({
              title: t('admin.order.batchCancelResultTitle', { defaultValue: '批量取消结果' }),
              content: (
                <div style={{ whiteSpace: 'pre-wrap' }}>
                  {`${t('admin.order.batchCancelSummary', {
                    success: data.successCount,
                    fail: data.failCount,
                    defaultValue: `成功 ${data.successCount} 笔，失败 ${data.failCount} 笔：`,
                  })}\n${data.failures
                    .map((f) =>
                      t('admin.order.batchCancelFailureLine', {
                        orderId: f.orderId,
                        reason: f.reason,
                        defaultValue: `订单 ${f.orderId}: ${f.reason}`,
                      }),
                    )
                    .join('\n')}`}
                </div>
              ),
            });
          }
          setSelectedRowKeys([]);
          fetchOrders();
          fetchStats();
        } catch (err) {
          logger.error('Failed to batch cancel orders', err instanceof Error ? err : undefined);
          message.error(t('admin.order.batchCancelFailed', { defaultValue: '批量取消失败' }));
          return Promise.reject();
        }
      },
    });
  }, [selectedRowKeys, fetchOrders, fetchStats, t]);

  // ── Force cancel single order (Task 9) ──────────────────────────────────────
  const handleForceCancel = useCallback(() => {
    if (!detail) return;
    const currentDetail = detail;
    let reason = '';
    Modal.confirm({
      title: t('admin.order.forceCancelTitle', { defaultValue: '强制取消订单' }),
      content: (
        <div>
          <p>
            {t('admin.order.forceCancelConfirm', {
              orderNo: currentDetail.orderNo,
              defaultValue: `将强制取消订单 ${currentDetail.orderNo}，此操作不可逆，请输入原因：`,
            })}
          </p>
          <TextArea
            rows={3}
            maxLength={200}
            showCount
            onChange={(e) => {
              reason = e.target.value;
            }}
            placeholder={t('admin.order.forceCancelReasonPlaceholder', { defaultValue: '取消原因（2-200字符）' })}
          />
        </div>
      ),
      okButtonProps: { danger: true },
      onOk: async () => {
        if (!reason || reason.length < 2 || reason.length > 200) {
          message.error(t('admin.order.reasonLengthError', { defaultValue: '原因长度必须在2-200字符之间' }));
          return Promise.reject();
        }
        try {
          await forceCancelOrder(currentDetail.id, reason);
          message.success(t('admin.order.forceCancelSuccess', { defaultValue: '强制取消成功' }));
          if (currentDetail.status === 'PAID') {
            message.warning(
              t('admin.order.forceCancelPaidHint', {
                defaultValue: '已支付订单请前往退款审核流程处理退款',
              }),
            );
          }
          // Refresh detail + list
          fetchDetail(currentDetail.id);
          fetchOrders();
          fetchStats();
        } catch (err) {
          logger.error('Failed to force cancel order', err instanceof Error ? err : undefined);
          message.error(t('admin.order.forceCancelFailed', { defaultValue: '强制取消失败' }));
          return Promise.reject();
        }
      },
    });
  }, [detail, fetchDetail, fetchOrders, fetchStats, t]);

  const columns = useMemo(
    () => [
      {
        title: t('admin.order.orderNo', { defaultValue: '订单号' }),
        dataIndex: 'orderNo',
        width: 170,
        render: (v: string, record: AdminOrderVO) => (
          <Space size={4}>
            <Button type="link" style={{ padding: 0 }} onClick={() => openDetail(record.id)}>
              {v}
            </Button>
            {record.adminRemark ? (
              <Tooltip title={record.adminRemark} placement="top">
                <CommentOutlined style={{ marginLeft: 4, color: '#faad14' }} aria-hidden="true" />
              </Tooltip>
            ) : null}
          </Space>
        ),
      },
      {
        title: t('admin.order.user', { defaultValue: '用户信息' }),
        width: 160,
        render: (_: unknown, record: AdminOrderVO) => (
          <Space direction="vertical" size={0}>
            <Text>{record.username || t('admin.order.userWithId', { id: record.userId, defaultValue: '用户 #{{id}}' })}</Text>
            {record.realName && <Text type="secondary" style={{ fontSize: 12 }}>{record.realName}</Text>}
            {record.phone && <Text type="secondary" style={{ fontSize: 12 }}>{record.phone}</Text>}
          </Space>
        ),
      },
      {
        title: t('admin.order.colPassengerName', { defaultValue: '乘客姓名' }),
        width: 100,
        render: (_: unknown, record: AdminOrderVO) => maskPassengerName(record.passengerName),
      },
      {
        title: t('admin.order.colContactPhone', { defaultValue: '联系人手机' }),
        width: 130,
        render: (_: unknown, record: AdminOrderVO) => maskPhone(record.contactPhone),
      },
      {
        title: t('admin.order.flight', { defaultValue: '航班信息' }),
        width: 220,
        render: (_: unknown, record: AdminOrderVO) => (
          <Space direction="vertical" size={0}>
            <Text strong>{record.flightNo || '-'}</Text>
            <Text type="secondary" style={{ fontSize: 12 }}>
              {localize(record).airlineName || ''}
            </Text>
            <Text type="secondary" style={{ fontSize: 12 }}>
              {record.departureCity && record.arrivalCity
                ? `${localize(record).departureCity} → ${localize(record).arrivalCity}`
                : '-'}
            </Text>
            {record.departureTime && (
              <Text type="secondary" style={{ fontSize: 12 }}>
                {dayjs(record.departureTime).format('YYYY-MM-DD HH:mm')}
              </Text>
            )}
          </Space>
        ),
      },
      {
        title: t('admin.order.colCabinSeat', { defaultValue: '舱位座位' }),
        width: 130,
        render: (_: unknown, record: AdminOrderVO) => {
          const cabin = record.cabinClassName ? cabinLabel(record.cabinClassName, t) : '';
          const seat = record.seatNo;
          if (!cabin && !seat) return '-';
          return `${cabin || ''} ${seat || ''}`.trim();
        },
      },
      {
        title: t('admin.order.amount', { defaultValue: '订单金额' }),
        dataIndex: 'price',
        width: 120,
        render: (v: number) => formatAmount(v),
      },
      {
        title: t('admin.order.colCoupon', { defaultValue: '优惠券' }),
        width: 100,
        render: (_: unknown, record: AdminOrderVO) =>
          record.couponAmount && record.couponAmount > 0 ? (
            <Tag color="orange">-¥{record.couponAmount}</Tag>
          ) : (
            '-'
          ),
      },
      {
        title: t('admin.order.status', { defaultValue: '状态' }),
        dataIndex: 'status',
        width: 110,
        render: (v: AdminOrderStatus) => <Tag color={getStatusColor(v)}>{t(getStatusLabel(v), { defaultValue: v })}</Tag>,
      },
      {
        title: t('admin.order.createdAt', { defaultValue: '创建时间' }),
        dataIndex: 'createdAt',
        width: 160,
        render: (v: string) => (v ? dayjs(v).format('YYYY-MM-DD HH:mm:ss') : '-'),
      },
      {
        title: t('admin.order.operation', { defaultValue: '操作' }),
        key: 'action',
        width: 140,
        fixed: 'right' as const,
        render: (_: unknown, record: AdminOrderVO) => (
          <Space size="small">
            <Button
              type="text"
              size="small"
              icon={<EyeOutlined />}
              onClick={() => openDetail(record.id)}
            >
              {t('admin.order.view', { defaultValue: '查看' })}
            </Button>
            {record.status === 'REFUND_PENDING' && (
              <Button
                type="primary"
                size="small"
                danger
                icon={<RollbackOutlined />}
                onClick={() => openRefundModal(record)}
              >
                {t('admin.order.reviewRefund', { defaultValue: '审核退款' })}
              </Button>
            )}
          </Space>
        ),
      },
    ],
    [openDetail, openRefundModal, t, localize],
  );

  return (
    <div
      className={styles.page}
      role="region"
      aria-label={t('admin.order.title', { defaultValue: '订单管理' })}
    >
      <AdminPageHeader
        icon={<FileSearchOutlined aria-hidden="true" />}
        title={t('admin.order.title', { defaultValue: '订单管理' })}
        subtitle={t('admin.order.subtitle', { defaultValue: '查询、审核与管理平台订单' })}
        eyebrow={t('admin.order.eyebrow', { defaultValue: 'Order Control' })}
        extra={
          <Button icon={<ReloadOutlined />} onClick={handleRefresh} loading={listLoading}>
            {t('admin.order.refresh', { defaultValue: '刷新' })}
          </Button>
        }
      />

      {/* ── Stats cards ── */}
      <Row gutter={[16, 16]} style={{ marginBottom: 16 }}>
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.order.pendingCount', { defaultValue: '待支付' })}
            value={getStatusCount(stats, 'PENDING')}
            icon={<ClockCircleOutlined aria-hidden="true" />}
            color="blue"
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.order.paidCount', { defaultValue: '已支付' })}
            value={getStatusCount(stats, 'PAID')}
            icon={<CheckCircleOutlined aria-hidden="true" />}
            color="green"
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.order.cancelledCount', { defaultValue: '已取消' })}
            value={getStatusCount(stats, 'CANCELLED')}
            icon={<CloseCircleOutlined aria-hidden="true" />}
            color="red"
            betterDirection="down"
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.order.refundPendingCount', { defaultValue: '退款中' })}
            value={getStatusCount(stats, 'REFUND_PENDING')}
            icon={<RollbackOutlined aria-hidden="true" />}
            color="amber"
            betterDirection="down"
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.order.refundedCount', { defaultValue: '已退款' })}
            value={getStatusCount(stats, 'REFUNDED')}
            icon={<WalletOutlined aria-hidden="true" />}
            color="blue"
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.order.todayOrderCount', { defaultValue: '今日订单数' })}
            value={stats?.todayNewOrders ?? 0}
            icon={<ShoppingCartOutlined aria-hidden="true" />}
            color="purple"
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.order.todayPaidAmount', { defaultValue: '今日支付金额' })}
            value={stats?.todayPaidAmount ?? 0}
            icon={<WalletOutlined aria-hidden="true" />}
            color="cyan"
            format={(n) => formatAmount(n)}
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.order.todayRefundAmount', { defaultValue: '今日退款金额' })}
            value={stats?.todayRefundAmount ?? 0}
            icon={<RollbackOutlined aria-hidden="true" />}
            color="amber"
            format={(n) => formatAmount(n)}
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.order.pendingRefundCount', { defaultValue: '待审核退款' })}
            value={stats?.pendingRefundCount ?? 0}
            icon={<RollbackOutlined aria-hidden="true" />}
            color="amber"
            betterDirection="down"
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.order.totalRefundAmount', { defaultValue: '退款总额' })}
            value={stats?.totalRefundAmount ?? 0}
            icon={<WalletOutlined aria-hidden="true" />}
            color="red"
            format={(n) => formatAmount(n)}
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.order.refundApprovalRate', { defaultValue: '退款率' })}
            value={stats?.refundApprovalRate ?? 0}
            icon={<ExclamationCircleOutlined aria-hidden="true" />}
            color="red"
            format={(n) => `${Number(n).toFixed(1)}%`}
            betterDirection="down"
            loading={statsLoading && !stats}
          />
        </Col>
        {/* v2 KPI cards (Task 6.5) */}
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.order.avgOrderAmount', { defaultValue: '平均客单价' })}
            value={stats?.avgOrderAmount ?? 0}
            icon={<DollarOutlined aria-hidden="true" />}
            color="amber"
            format={(n) => formatAmount(Number(n))}
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.order.paymentConversionRate', { defaultValue: '支付转化率' })}
            value={stats?.paymentConversionRate ?? 0}
            icon={<CheckCircleOutlined aria-hidden="true" />}
            color="green"
            format={(n) => `${Number(n).toFixed(1)}%`}
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.order.cancellationRate', { defaultValue: '取消率' })}
            value={stats?.cancellationRate ?? 0}
            icon={<CloseCircleOutlined aria-hidden="true" />}
            color="red"
            format={(n) => `${Number(n).toFixed(1)}%`}
            betterDirection="down"
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.order.couponUsageCount', { defaultValue: '优惠券使用数' })}
            value={stats?.couponUsageCount ?? 0}
            icon={<GiftOutlined aria-hidden="true" />}
            color="purple"
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={8} lg={6}>
          <RealtimeKpiCard
            title={t('admin.order.couponDeductionAmount', { defaultValue: '优惠券抵扣总额' })}
            value={stats?.couponDeductionAmount ?? 0}
            icon={<TagOutlined aria-hidden="true" />}
            color="cyan"
            format={(n) => formatAmount(Number(n))}
            loading={statsLoading && !stats}
          />
        </Col>
      </Row>

      {/* ── Order trend chart ── */}
      <Card
        className={styles.orderCard}
        title={
          <Space>
            <LineChartOutlined style={{ color: '#4F46E5' }} aria-hidden="true" />
            {t('admin.order.trendTitle', { defaultValue: '订单趋势' })}
          </Space>
        }
        extra={
          <Segmented
            value={trendDays}
            onChange={(value) => setTrendDays(Number(value))}
            options={[
              { label: t('admin.order.rangeDays', { count: 7, defaultValue: '{{count}}天' }), value: 7 },
              { label: t('admin.order.rangeDays', { count: 14, defaultValue: '{{count}}天' }), value: 14 },
              { label: t('admin.order.rangeDays', { count: 30, defaultValue: '{{count}}天' }), value: 30 },
            ]}
            size="small"
          />
        }
        style={{ marginBottom: 16 }}
      >
        {trendLoading ? (
          <LoadingSpinner tip={t('common.loading', { defaultValue: '加载中...' })} />
        ) : trendData.length > 0 ? (
          <ResponsiveContainer width="100%" height={280}>
            <ComposedChart data={trendData} margin={{ top: 16, right: 16, bottom: 8, left: 8 }}>
              <CartesianGrid strokeDasharray="3 3" vertical={false} />
              <XAxis dataKey="date" tick={{ fontSize: 12 }} />
              <YAxis yAxisId="left" tick={{ fontSize: 12 }} />
              <YAxis yAxisId="right" orientation="right" tick={{ fontSize: 12 }} tickFormatter={(v) => `¥${(v / 1000).toFixed(0)}k`} />
              <ReTooltip
                formatter={(value, name) => {
                  if (name === 'amount') return [formatAmount(Number(value)), t('admin.order.amount', { defaultValue: '金额' })];
                  return [value, t('admin.order.count', { defaultValue: '订单数' })];
                }}
              />
              <Legend />
              <Bar yAxisId="left" dataKey="count" name={t('admin.order.count', { defaultValue: '订单数' })} fill="#4F46E5" radius={[4, 4, 0, 0]} barSize={20} />
              <Line yAxisId="right" type="monotone" dataKey="amount" name={t('admin.order.amount', { defaultValue: '金额' })} stroke="#f59e0b" strokeWidth={2} />
            </ComposedChart>
          </ResponsiveContainer>
        ) : (
          <Empty description={t('admin.order.noTrendData', { defaultValue: '暂无趋势数据' })} />
        )}
      </Card>

      {/* ── Abnormal order alerts ── */}
      {abnormalOrders.length > 0 && (
        <Card
          className={styles.orderCard}
          title={
            <Space>
              <ExclamationCircleOutlined style={{ color: '#ff4d4f' }} aria-hidden="true" />
              {t('admin.order.abnormalTitle', { defaultValue: '异常订单预警' })}
              <Tag color="red">{abnormalOrders.length}</Tag>
            </Space>
          }
          style={{ marginBottom: 16 }}
        >
          {abnormalLoading ? (
            <LoadingSpinner tip={t('common.loading', { defaultValue: '加载中...' })} />
          ) : (
            <List
              dataSource={abnormalOrders.slice(0, 5)}
              renderItem={(item) => (
                <List.Item
                  actions={[
                    <Button type="link" size="small" onClick={() => openDetail(item.id)}>
                      {t('admin.order.view', { defaultValue: '查看' })}
                    </Button>,
                  ]}
                >
                  <List.Item.Meta
                    avatar={
                      <Tag color={item.abnormalType === 'LONG_PENDING' ? 'orange' : 'red'}>
                        {item.abnormalType === 'LONG_PENDING' ? t('admin.order.longPending', { defaultValue: '长时间待支付' }) : t('admin.order.highAmount', { defaultValue: '高金额' })}
                      </Tag>
                    }
                    title={
                      <Space>
                        <Text strong>{item.orderNo}</Text>
                        <Text type="secondary">{item.username || t('admin.order.userWithId', { id: item.userId, defaultValue: '用户 #{{id}}' })}</Text>
                      </Space>
                    }
                    description={
                      <Space split={<Divider type="vertical" />}>
                        <Text type="secondary">{item.abnormalDesc}</Text>
                        <Text>{formatAmount(item.price)}</Text>
                        <Text type="secondary">{item.createdAt ? dayjs(item.createdAt).format('YYYY-MM-DD HH:mm') : '-'}</Text>
                      </Space>
                    }
                  />
                </List.Item>
              )}
            />
          )}
        </Card>
      )}

      {/* ── Filter & list ── */}
      <Card
        className={styles.orderCard}
        title={
          <Space>
            <FileSearchOutlined style={{ color: '#4F46E5' }} aria-hidden="true" />
            {t('admin.order.list', { defaultValue: '订单列表' })}
          </Space>
        }
      >
        <Form
          form={form}
          layout="inline"
          onFinish={handleSearch}
          className={styles.filterForm}
        >
          <Form.Item name="orderNo" label={t('admin.order.orderNo', { defaultValue: '订单号' })}>
            <Input placeholder={t('admin.order.orderNoPlaceholder', { defaultValue: '输入订单号' })} allowClear />
          </Form.Item>
          <Form.Item name="keyword" label={t('admin.order.keyword', { defaultValue: '用户关键词' })}>
            <Input placeholder={t('admin.order.keywordPlaceholder', { defaultValue: '用户名/姓名/手机' })} allowClear />
          </Form.Item>
          <Form.Item name="status" label={t('admin.order.status', { defaultValue: '状态' })}>
            <Select
              placeholder={t('admin.order.statusPlaceholder', { defaultValue: '全部状态' })}
              allowClear
              style={{ minWidth: 120 }}
            >
              {STATUS_OPTIONS.map((s) => (
                <Option key={s.value} value={s.value}>
                  <Tag color={s.color}>{t(s.label, { defaultValue: s.value })}</Tag>
                </Option>
              ))}
            </Select>
          </Form.Item>
          <Form.Item name="dateRange" label={t('admin.order.createdAt', { defaultValue: '创建时间' })}>
            <RangePicker allowClear />
          </Form.Item>
          <Form.Item label={t('admin.order.amountRange', { defaultValue: '金额范围' })}>
            <Space>
              <InputNumber
                placeholder={t('admin.order.minAmountPlaceholder', { defaultValue: '最小' })}
                min={0}
                style={{ width: 100 }}
                onChange={(value) => {
                  form.setFieldValue('minAmount', value);
                }}
              />
              <span>-</span>
              <InputNumber
                placeholder={t('admin.order.maxAmountPlaceholder', { defaultValue: '最大' })}
                min={0}
                style={{ width: 100 }}
                onChange={(value) => {
                  form.setFieldValue('maxAmount', value);
                }}
              />
            </Space>
          </Form.Item>
          <Form.Item name="airline" label={t('admin.order.airline', { defaultValue: '航空公司' })}>
            <Input placeholder={t('admin.order.airlinePlaceholder', { defaultValue: '航司代码(如CA)' })} allowClear style={{ width: 150 }} />
          </Form.Item>
          {/* v2 advanced filters (Task 6.1) */}
          <div style={{ width: '100%' }}>
            <Collapse
              ghost
              defaultActiveKey={[]}
              items={[
                {
                  key: 'advanced',
                  label: t('admin.order.advancedFilters', { defaultValue: '高级筛选' }),
                  children: (
                    <Space wrap size={[12, 12]}>
                      <Form.Item name="flightNo" label={t('admin.order.flightNo', { defaultValue: '航班号' })}>
                        <Input placeholder={t('admin.order.flightNoPlaceholder', { defaultValue: '航班号' })} allowClear style={{ width: 150 }} />
                      </Form.Item>
                      <Form.Item name="depCity" label={t('admin.order.depCity', { defaultValue: '出发城市' })}>
                        <Input placeholder={t('admin.order.depCityPlaceholder', { defaultValue: '出发城市' })} allowClear style={{ width: 150 }} />
                      </Form.Item>
                      <Form.Item name="arrCity" label={t('admin.order.arrCity', { defaultValue: '到达城市' })}>
                        <Input placeholder={t('admin.order.arrCityPlaceholder', { defaultValue: '到达城市' })} allowClear style={{ width: 150 }} />
                      </Form.Item>
                      <Form.Item name="paymentChannel" label={t('admin.order.paymentChannel', { defaultValue: '支付渠道' })}>
                        <Select
                          placeholder={t('admin.order.paymentChannelPlaceholder', { defaultValue: '全部渠道' })}
                          allowClear
                          style={{ minWidth: 120 }}
                        >
                          <Option value="ALIPAY">{t('admin.order.channelAlipay', { defaultValue: '支付宝' })}</Option>
                          <Option value="WECHAT">{t('admin.order.channelWechat', { defaultValue: '微信' })}</Option>
                          <Option value="FREE">{t('admin.order.channelFree', { defaultValue: '免费' })}</Option>
                        </Select>
                      </Form.Item>
                      <Form.Item name="couponUsed" label={t('admin.order.couponUsed', { defaultValue: '优惠券' })}>
                        <Select
                          placeholder={t('admin.order.couponAllPlaceholder', { defaultValue: '全部' })}
                          allowClear
                          style={{ minWidth: 100 }}
                        >
                          <Option value={true as boolean}>{t('admin.order.optionYes', { defaultValue: '是' })}</Option>
                          <Option value={false as boolean}>{t('admin.order.optionNo', { defaultValue: '否' })}</Option>
                        </Select>
                      </Form.Item>
                      <Form.Item name="contactKeyword" label={t('admin.order.contactKeyword', { defaultValue: '联系人' })}>
                        <Input placeholder={t('admin.order.contactKeywordPlaceholder', { defaultValue: '联系人姓名/手机' })} allowClear style={{ width: 180 }} />
                      </Form.Item>
                    </Space>
                  ),
                },
              ]}
            />
          </div>
          <Form.Item>
            <Space>
              <Button type="primary" htmlType="submit" loading={listLoading}>
                {t('admin.order.search', { defaultValue: '查询' })}
              </Button>
              <Button onClick={handleReset}>
                {t('admin.order.reset', { defaultValue: '重置' })}
              </Button>
              <Button
                icon={<DownloadOutlined />}
                loading={exporting}
                onClick={handleExport}
              >
                {t('admin.order.exportCsv', { defaultValue: '导出当前筛选' })}
              </Button>
            </Space>
          </Form.Item>
        </Form>

        {listError && (
          <Alert
            type="error"
            message={listError}
            action={
              <Button size="small" onClick={fetchOrders} loading={listLoading}>
                {t('common.retry', { defaultValue: '重试' })}
              </Button>
            }
            style={{ marginBottom: 16 }}
          />
        )}
        {/* v2 batch operation bar (Task 8.2) */}
        {selectedRowKeys.length > 0 && (
          <div
            style={{
              marginBottom: 16,
              padding: '8px 16px',
              background: '#e6f7ff',
              borderRadius: 4,
              display: 'flex',
              alignItems: 'center',
              gap: 12,
            }}
          >
            <span>
              {t('admin.order.selectedCount', {
                count: selectedRowKeys.length,
                defaultValue: `已选择 ${selectedRowKeys.length} 项`,
              })}
            </span>
            <Button icon={<DownloadOutlined />} onClick={handleBatchExport}>
              {t('admin.order.batchExport', { defaultValue: '批量导出' })}
            </Button>
            <Button danger icon={<CloseCircleOutlined />} onClick={handleBatchCancel}>
              {t('admin.order.batchCancel', { defaultValue: '批量取消' })}
            </Button>
            <Button type="link" onClick={() => setSelectedRowKeys([])}>
              {t('admin.order.clearSelection', { defaultValue: '清空选择' })}
            </Button>
          </div>
        )}
        {listLoading && orders.length === 0 ? (
          <LoadingSpinner tip={t('common.loading', { defaultValue: '加载中...' })} />
        ) : (
          <Table<AdminOrderVO>
            dataSource={orders}
            rowKey="id"
            columns={columns}
            size="small"
            loading={listLoading}
            scroll={{ x: 1500 }}
            rowSelection={{
              selectedRowKeys,
              onChange: (keys) => setSelectedRowKeys(keys),
              // 行选择框默认没有任何可访问名，屏幕阅读器只会读出一个复选框。
              // getCheckboxProps 的返回值会透传到内部 <input>，用订单号作为名字。
              getCheckboxProps: (record: { orderNo?: string }) => ({
                'aria-label': t('admin.order.selectRow', {
                  orderNo: record.orderNo ?? '',
                  defaultValue: `选择订单 ${record.orderNo ?? ''}`,
                }),
              }) as never,
            }}
            locale={{
              emptyText: (
                <Empty description={t('admin.order.empty', { defaultValue: '暂无订单' })} />
              ),
            }}
            pagination={{
              current: page,
              pageSize: size,
              total,
              showSizeChanger: true,
              pageSizeOptions: [10, 20, 50],
              showTotal: (pageTotal) => t('admin.order.total', { total: pageTotal, defaultValue: `共 ${pageTotal} 条` }) as string,
              onChange: (p, ps) => {
                setPage(p);
                if (ps) setSize(ps);
              },
              // 页码默认渲染成没有 href 的 <a>，无法 Tab 聚焦，也会被判为不可抓取链接
              itemRender: pageItemRender,
            }}
          />
        )}
      </Card>

      {/* ── Detail drawer ── */}
      <Drawer
        title={
          <Space>
            <FileSearchOutlined />
            {t('admin.order.detailTitle', { defaultValue: '订单详情' })}
            {detail && <Tag color={getStatusColor(detail.status)}>{t(getStatusLabel(detail.status), { defaultValue: detail.status })}</Tag>}
          </Space>
        }
        extra={
          detail && (
            <Button
              icon={<DownloadOutlined />}
              size="small"
              loading={detailExporting}
              onClick={handleExportDetail}
            >
              {t('admin.order.exportCsvDetail', { defaultValue: '导出 CSV' })}
            </Button>
          )
        }
        width={720}
        open={detailId != null}
        onClose={closeDetail}
      >
        {detailLoading && !detail ? (
          <Space direction="vertical" style={{ width: '100%' }} size="large">
            <Skeleton active paragraph={{ rows: 4 }} />
            <Skeleton active paragraph={{ rows: 6 }} />
            <Skeleton active paragraph={{ rows: 3 }} />
          </Space>
        ) : !detail ? (
          <EmptyState
            title={t('common.noData', { defaultValue: '暂无数据' })}
            description={t('admin.order.noDetail', { defaultValue: '无法加载订单详情' })}
          />
        ) : (
          <Space direction="vertical" style={{ width: '100%' }} size="large">
            <Card size="small" title={t('admin.order.basicInfo', { defaultValue: '基本信息' })}>
              <Descriptions column={2} size="small">
                <Descriptions.Item label={t('admin.order.orderNo', { defaultValue: '订单号' })}>
                  {detail.orderNo}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.order.amount', { defaultValue: '订单金额' })}>
                  {formatAmount(detail.price)}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.order.status', { defaultValue: '状态' })}>
                  <Tag color={getStatusColor(detail.status)}>{t(getStatusLabel(detail.status), { defaultValue: detail.status })}</Tag>
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.order.createdAt', { defaultValue: '创建时间' })}>
                  {detail.createdAt ? dayjs(detail.createdAt).format('YYYY-MM-DD HH:mm:ss') : '-'}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.order.paidAt', { defaultValue: '支付时间' })}>
                  {detail.paidAt ? dayjs(detail.paidAt).format('YYYY-MM-DD HH:mm:ss') : '-'}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.order.refundedAt', { defaultValue: '退款时间' })}>
                  {detail.refundedAt ? dayjs(detail.refundedAt).format('YYYY-MM-DD HH:mm:ss') : '-'}
                </Descriptions.Item>
              </Descriptions>
            </Card>

            <Card size="small" title={t('admin.order.userInfo', { defaultValue: '用户信息' })}>
              <Descriptions column={2} size="small">
                <Descriptions.Item label={t('admin.order.userId', { defaultValue: '用户ID' })}>
                  {detail.userId}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.order.username', { defaultValue: '用户名' })}>
                  {detail.buyerUsername || detail.username || '-'}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.order.realName', { defaultValue: '姓名' })}>
                  {detail.passengerName || '-'}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.order.phone', { defaultValue: '手机号' })}>
                  {detail.buyerPhone || detail.phone || detail.passengerPhone || '-'}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.order.email', { defaultValue: '邮箱' })}>
                  {detail.buyerEmail || detail.email || '-'}
                </Descriptions.Item>
              </Descriptions>
            </Card>

            {/* v2 联系人信息卡 (Task 7.1) */}
            {detail.contactName && (
              <Card size="small" title={t('admin.order.contactInfo', { defaultValue: '联系人信息' })} style={{ marginBottom: 0 }}>
                <Descriptions column={1} size="small">
                  <Descriptions.Item label={t('admin.order.contactNameLabel', { defaultValue: '姓名' })}>{detail.contactName}</Descriptions.Item>
                  <Descriptions.Item label={t('admin.order.contactPhoneLabel', { defaultValue: '手机' })}>{detail.contactPhone || '-'}</Descriptions.Item>
                  {detail.contactEmail && (
                    <Descriptions.Item label={t('admin.order.contactEmailLabel', { defaultValue: '邮箱' })}>{detail.contactEmail}</Descriptions.Item>
                  )}
                </Descriptions>
              </Card>
            )}

            <Card size="small" title={t('admin.order.flightInfo', { defaultValue: '航班信息' })}>
              <Descriptions column={2} size="small">
                <Descriptions.Item label={t('admin.order.flightNo', { defaultValue: '航班号' })}>
                  {detail.flightNo || '-'}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.order.airline', { defaultValue: '航空公司' })}>
                  {localize(detail).airlineName || '-'}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.order.route', { defaultValue: '航线' })}>
                  {detail.departureCity && detail.arrivalCity
                    ? `${localize(detail).departureCity} → ${localize(detail).arrivalCity}`
                    : '-'}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.order.cabin', { defaultValue: '舱位' })}>
                  {cabinLabel(detail.cabinClassName, t)}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.order.seatNo', { defaultValue: '座位号' })}>
                  {detail.seatNo || '-'}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.order.departureTime', { defaultValue: '出发时间' })}>
                  {detail.departureTime ? dayjs(detail.departureTime).format('YYYY-MM-DD HH:mm') : '-'}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.order.arrivalTime', { defaultValue: '到达时间' })}>
                  {detail.arrivalTime ? dayjs(detail.arrivalTime).format('YYYY-MM-DD HH:mm') : '-'}
                </Descriptions.Item>
              </Descriptions>
            </Card>

            {/* v2 价格与优惠卡 (Task 7.2) */}
            <Card size="small" title={t('admin.order.priceAndDiscount', { defaultValue: '价格与优惠' })} style={{ marginBottom: 0 }}>
              <Descriptions column={1} size="small">
                <Descriptions.Item label={t('admin.order.originalPrice', { defaultValue: '原价' })}>¥{(detail.originalPrice ?? 0).toFixed(2)}</Descriptions.Item>
                {(detail.discount ?? 0) > 0 && (
                  <Descriptions.Item label={t('admin.order.memberDiscount', { defaultValue: '会员折扣' })}>-¥{(detail.discount ?? 0).toFixed(2)}</Descriptions.Item>
                )}
                {(detail.couponAmount ?? 0) > 0 && (
                  <Descriptions.Item label={t('admin.order.couponDeduction', { defaultValue: '优惠券抵扣' })}>-¥{(detail.couponAmount ?? 0).toFixed(2)}</Descriptions.Item>
                )}
                <Descriptions.Item label={t('admin.order.actualAmount', { defaultValue: '实付金额' })}>¥{(detail.price ?? 0).toFixed(2)}</Descriptions.Item>
              </Descriptions>
            </Card>

            <Card size="small" title={t('admin.order.passengers', { defaultValue: '乘客名单' })}>
              {detail.passengerName ? (
                <Table
                  dataSource={[
                    {
                      name: detail.passengerName,
                      idCard: detail.passengerIdCard,
                      phone: detail.passengerPhone,
                      ticketType: detail.ticketType,
                      cabinClassName: detail.cabinClassName,
                      seatNo: detail.seatNo,
                    },
                  ]}
                  rowKey={(_p, idx) => String(idx)}
                  size="small"
                  pagination={false}
                  columns={[
                    { title: t('admin.order.passengerName', { defaultValue: '姓名' }), dataIndex: 'name' },
                    { title: t('admin.order.idCard', { defaultValue: '证件号' }), dataIndex: 'idCard' },
                    { title: t('admin.order.phone', { defaultValue: '手机号' }), dataIndex: 'phone' },
                    { title: t('admin.order.ticketType', { defaultValue: '票种' }), dataIndex: 'ticketType' },
                    { title: t('admin.order.cabin', { defaultValue: '舱位' }), dataIndex: 'cabinClassName', render: (v: string) => cabinLabel(v, t) },
                    { title: t('admin.order.seatNo', { defaultValue: '座位号' }), dataIndex: 'seatNo' },
                  ]}
                />
              ) : (
                <EmptyState
                  title={t('common.noData', { defaultValue: '暂无数据' })}
                  description={t('admin.order.noPassengers', { defaultValue: '暂无乘客信息' })}
                />
              )}
            </Card>

            <Card size="small" title={t('admin.order.payments', { defaultValue: '支付记录' })}>
              {detail.payments && detail.payments.length > 0 ? (
                <Table<PaymentRecordVO>
                  dataSource={detail.payments}
                  rowKey={(p, idx) => `${p.transactionNo ?? idx}-${idx}`}
                  size="small"
                  pagination={false}
                  columns={[
                    { title: t('admin.order.transactionNo', { defaultValue: '流水号' }), dataIndex: 'transactionNo' },
                    {
                      title: t('admin.order.amount', { defaultValue: '金额' }),
                      dataIndex: 'amount',
                      render: (v: number) => formatAmount(v),
                    },
                    { title: t('admin.order.channel', { defaultValue: '支付渠道' }), dataIndex: 'channel' },
                    { title: t('admin.order.status', { defaultValue: '状态' }), dataIndex: 'status' },
                    {
                      title: t('admin.order.paidAt', { defaultValue: '支付时间' }),
                      dataIndex: 'paidAt',
                      render: (v: string) => (v ? dayjs(v).format('YYYY-MM-DD HH:mm:ss') : '-'),
                    },
                  ]}
                />
              ) : (
                <EmptyState
                  title={t('common.noData', { defaultValue: '暂无数据' })}
                  description={t('admin.order.noPayments', { defaultValue: '暂无支付记录' })}
                />
              )}
            </Card>

            <Card size="small" title={t('admin.order.refunds', { defaultValue: '退改签记录' })}>
              {detail.changeRefunds && detail.changeRefunds.length > 0 ? (
                <Table<ChangeRefundVO>
                  dataSource={detail.changeRefunds}
                  rowKey={(r, idx) => String(r.id ?? idx)}
                  size="small"
                  pagination={false}
                  columns={[
                    {
                      title: t('admin.order.amount', { defaultValue: '金额' }),
                      dataIndex: 'refundAmount',
                      render: (v?: number) => formatAmount(v),
                    },
                    { title: t('admin.order.type', { defaultValue: '类型' }), dataIndex: 'type' },
                    { title: t('admin.order.reason', { defaultValue: '原因' }), dataIndex: 'reason' },
                    { title: t('admin.order.status', { defaultValue: '状态' }), dataIndex: 'status' },
                    {
                      title: t('admin.order.createdAt', { defaultValue: '申请时间' }),
                      dataIndex: 'createdAt',
                      render: (v?: string) => (v ? dayjs(v).format('YYYY-MM-DD HH:mm:ss') : '-'),
                    },
                  ]}
                />
              ) : (
                <EmptyState
                  title={t('common.noData', { defaultValue: '暂无数据' })}
                  description={t('admin.order.noRefunds', { defaultValue: '暂无退改签记录' })}
                />
              )}
            </Card>

            <Card size="small" title={t('admin.order.timelineTitle', { defaultValue: '状态时间轴' })}>
              {timelineLoading ? (
                <Skeleton active paragraph={{ rows: 3 }} />
              ) : timelineData.length > 0 ? (
                <Timeline
                  items={timelineData.map((item) => ({
                    color: getTimelineColor(item.eventType),
                    children: (
                      <div>
                        <div style={{ fontWeight: 500 }}>{item.eventDesc}</div>
                        <div style={{ fontSize: 12, color: '#888' }}>
                          {item.eventTime ? dayjs(item.eventTime).format('YYYY-MM-DD HH:mm:ss') : '-'}
                          {item.operator && <span style={{ marginLeft: 8 }}>{t('admin.order.operatorLabel', { defaultValue: '操作人' })}: {item.operator}</span>}
                        </div>
                      </div>
                    ),
                  }))}
                />
              ) : (
                <EmptyState title={t('admin.order.noTimeline', { defaultValue: '暂无时间轴数据' })} description="" />
              )}
            </Card>

            <Card size="small" title={t('admin.order.operationLogs', { defaultValue: '操作日志' })}>
              {logsLoading ? (
                <Skeleton active paragraph={{ rows: 3 }} />
              ) : logsData.length > 0 ? (
                <>
                  <Table
                    size="small"
                    rowKey="id"
                    dataSource={logsExpanded ? logsData : logsData.slice(0, 5)}
                    columns={[
                      {
                        title: t('admin.order.logAction', { defaultValue: '操作类型' }),
                        dataIndex: 'action',
                        width: 140,
                        render: (v: string) => <Tag color="blue">{v}</Tag>,
                      },
                      { title: t('admin.order.operatorLabel', { defaultValue: '操作人' }), dataIndex: 'username', width: 100 },
                      {
                        title: t('admin.order.logDetail', { defaultValue: '详情' }),
                        dataIndex: 'detail',
                        ellipsis: true,
                      },
                      { title: 'IP', dataIndex: 'ipAddress', width: 130 },
                      {
                        title: t('admin.order.logTime', { defaultValue: '时间' }),
                        dataIndex: 'createdAt',
                        width: 160,
                        render: (v: string) => (v ? dayjs(v).format('YYYY-MM-DD HH:mm:ss') : '-'),
                      },
                    ]}
                    pagination={false}
                  />
                  {logsData.length > 5 && (
                    <Button type="link" size="small" onClick={() => setLogsExpanded(!logsExpanded)} style={{ marginTop: 8 }}>
                      {logsExpanded ? t('admin.order.collapse', { defaultValue: '收起' }) : t('admin.order.viewMore', { count: logsData.length, defaultValue: '查看更多 ({{count}} 条)' })}
                    </Button>
                  )}
                </>
              ) : (
                <EmptyState title={t('admin.order.noLogs', { defaultValue: '暂无操作日志' })} description="" />
              )}
            </Card>

            <Card size="small" title={t('admin.order.groupOrders', { defaultValue: '同组订单' })}>
              {groupOrdersLoading ? (
                <Skeleton active paragraph={{ rows: 2 }} />
              ) : groupOrdersData.length > 0 ? (
                <Table
                  size="small"
                  rowKey="id"
                  dataSource={groupOrdersData}
                  columns={[
                    {
                      title: t('admin.order.groupOrderNo', { defaultValue: '订单号' }),
                      dataIndex: 'orderNo',
                      render: (v: string, record: GroupOrderVO) => (
                        <Button type="link" size="small" style={{ padding: 0 }} onClick={() => openDetail(record.id)}>
                          {v}
                        </Button>
                      ),
                    },
                    { title: t('admin.order.colPassengerName', { defaultValue: '乘客姓名' }), dataIndex: 'passengerName' },
                    {
                      title: t('admin.order.groupStatus', { defaultValue: '状态' }),
                      dataIndex: 'status',
                      width: 100,
                      render: (v: string) => <Tag color={getStatusColor(v)}>{t(getStatusLabel(v), { defaultValue: v })}</Tag>,
                    },
                    {
                      title: t('admin.order.groupAmount', { defaultValue: '金额' }),
                      dataIndex: 'price',
                      width: 100,
                      render: (v: number) => formatAmount(v),
                    },
                    {
                      title: t('admin.order.groupCreatedAt', { defaultValue: '创建时间' }),
                      dataIndex: 'createdAt',
                      width: 160,
                      render: (v: string) => (v ? dayjs(v).format('YYYY-MM-DD HH:mm:ss') : '-'),
                    },
                  ]}
                  pagination={false}
                />
              ) : (
                <EmptyState title={t('admin.order.independentOrder', { defaultValue: '该订单为独立订单' })} description="" />
              )}
            </Card>

            {/* v2 管理员备注卡 (Task 7.3) */}
            <Card size="small" title={t('admin.order.adminRemark', { defaultValue: '管理员备注' })} style={{ marginBottom: 0 }}>
              <TextArea
                rows={3}
                maxLength={500}
                showCount
                value={remarkEditing}
                onChange={(e) => setRemarkEditing(e.target.value)}
                placeholder={t('admin.order.adminRemarkPlaceholder', { defaultValue: '可添加管理员备注，最长500字符' })}
              />
              <Button
                type="primary"
                size="small"
                style={{ marginTop: 8 }}
                onClick={handleSaveRemark}
                loading={remarkSaving}
              >
                {t('admin.order.saveRemark', { defaultValue: '保存备注' })}
              </Button>
            </Card>

            {detail.status === 'REFUND_PENDING' && (
              <Button
                type="primary"
                danger
                block
                icon={<RollbackOutlined />}
                onClick={() => {
                  closeDetail();
                  openRefundModal(detail);
                }}
              >
                {t('admin.order.reviewRefund', { defaultValue: '审核退款' })}
              </Button>
            )}

            {/* v2 强制取消按钮 (Task 9.1) */}
            {detail && ['PENDING', 'PAID', 'REFUND_PENDING'].includes(detail.status) && (
              <Button danger block onClick={handleForceCancel}>
                {t('admin.order.forceCancel', { defaultValue: '强制取消' })}
              </Button>
            )}
          </Space>
        )}
      </Drawer>

      {/* ── Refund review modal ── */}
      <Modal
        title={t('admin.order.reviewRefundTitle', { defaultValue: '审核退款' })}
        open={refundOrder != null}
        onCancel={closeRefundModal}
        onOk={handleRefundSubmit}
        confirmLoading={refundSubmitting}
        okText={t('admin.order.submit', { defaultValue: '提交' })}
        cancelText={t('common.cancel', { defaultValue: '取消' })}
      >
        <Form form={refundForm} layout="vertical">
          <Form.Item
            name="approved"
            label={t('admin.order.reviewDecision', { defaultValue: '审核结果' })}
            rules={[
              {
                required: true,
                message: t('admin.order.reviewDecisionRequired', { defaultValue: '请选择审核结果' }),
              },
            ]}
          >
            <Radio.Group>
              <Radio value={true}>{t('admin.order.approve', { defaultValue: '同意' })}</Radio>
              <Radio value={false}>{t('admin.order.reject', { defaultValue: '拒绝' })}</Radio>
            </Radio.Group>
          </Form.Item>
          <Form.Item
            name="remark"
            label={t('admin.order.remark', { defaultValue: '备注' })}
            dependencies={['approved']}
            rules={[
              ({ getFieldValue }) => ({
                required: getFieldValue('approved') === false,
                message: t('admin.order.rejectRemarkRequired', { defaultValue: '拒绝时备注必填' }),
              }),
            ]}
          >
            <TextArea rows={4} placeholder={t('admin.order.remarkPlaceholder', { defaultValue: '请输入审核备注' })} />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
};

export default OrderManagement;

import React, { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Card,
  Row,
  Col,
  Table,
  Form,
  Input,
  Select,
  Button,
  Drawer,
  Tag,
  Space,
  Modal,
  message,
  Typography,
  Descriptions,
  Alert,
  Skeleton,
  Empty,
  Affix,
  Segmented,
  InputNumber,
} from 'antd';
import {
  TeamOutlined,
  UserOutlined,
  EyeOutlined,
  ReloadOutlined,
  FileSearchOutlined,
  SafetyOutlined,
  StopOutlined,
  CheckCircleOutlined,
  CloseCircleOutlined,
  ExclamationCircleOutlined,
  KeyOutlined,
  BarChartOutlined,
  DownloadOutlined,
  UserAddOutlined,
  CalendarOutlined,
  ThunderboltOutlined,
  CrownOutlined,
  LineChartOutlined,
} from '@ant-design/icons';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import {
  ResponsiveContainer,
  ComposedChart,
  Bar as ReBar,
  Line as ReLine,
  XAxis,
  YAxis,
  CartesianGrid,
  Tooltip as ReTooltip,
  Legend,
} from 'recharts';
import {
  AdminUserVO,
  AdminUserDetailVO,
  AdminUserOrderVO,
  AdminUserAuditLogVO,
  AdminUserStatsVO,
  AdminUserQuery,
  AdminUserRole,
  AdminUserRoleFilter,
  AdminUserStatusFilter,
  getAdminUsers,
  getAdminUserDetail,
  getAdminUserStats,
  updateAdminUserRole,
  updateAdminUserStatus,
  resetUserPassword,
  getUserGrowthTrend,
  getUserBehavior,
  batchUpdateUserStatus,
  type UserGrowthTrendItem,
  type UserBehaviorVO,
  type UserBehaviorQuery,
} from '../../api/admin';
import RealtimeKpiCard from '../../components/RealtimeKpiCard';
import LoadingSpinner from '../../components/LoadingSpinner';
import EmptyState from '../../components/EmptyState';
import { usePersistedFilters } from '../../hooks/usePersistedFilters';
import { logger } from '../../utils/logger';
import { pageItemRender } from '../../utils/pagination';
import styles from './UserManagement.module.css';
import { formatPageTitle } from '../../hooks/useDocumentTitle';
import AdminPageHeader from '../../components/AdminPageHeader';

const { Text } = Typography;
const { Option } = Select;

interface FilterFormValues {
  keyword?: string;
  role?: AdminUserRoleFilter | undefined;
  status?: AdminUserStatusFilter | undefined;
}

const DEFAULT_FILTERS: FilterFormValues = {};

const ROLE_OPTIONS: { value: AdminUserRoleFilter; label: string }[] = [
  { value: 'ALL', label: 'admin.user.roleAll' },
  { value: 'USER', label: 'admin.user.roleUser' },
  { value: 'ADMIN', label: 'admin.user.roleAdmin' },
  { value: 'SUPER_ADMIN', label: 'admin.user.roleSuperAdmin' },
];

const STATUS_OPTIONS: { value: AdminUserStatusFilter; label: string }[] = [
  { value: 'ALL', label: 'admin.user.statusAll' },
  { value: 'ENABLED', label: 'admin.user.statusEnabled' },
  { value: 'DISABLED', label: 'admin.user.statusDisabled' },
];

const ROLE_COLORS: Record<string, string> = {
  ADMIN: 'red',
  USER: 'blue',
};

const formatDateTime = (v?: string) =>
  v ? dayjs(v).format('YYYY-MM-DD HH:mm:ss') : '-';

const UserManagement: React.FC = () => {
  const { t } = useTranslation();
  const [form] = Form.useForm<FilterFormValues>();

  // ── Stats ──────────────────────────────────────────────────────────────────
  const [stats, setStats] = useState<AdminUserStatsVO | null>(null);
  const [statsLoading, setStatsLoading] = useState(false);
  const [, setStatsError] = useState<string | null>(null);

  // ── List ───────────────────────────────────────────────────────────────────
  const [users, setUsers] = useState<AdminUserVO[]>([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [size, setSize] = useState(20);
  const [listLoading, setListLoading] = useState(false);
  const [listError, setListError] = useState<string | null>(null);
  const [filters, updateFilters, resetFilters] = usePersistedFilters<FilterFormValues>(
    'admin:users:filters',
    DEFAULT_FILTERS,
  );

  // ── Detail ─────────────────────────────────────────────────────────────────
  const [detailId, setDetailId] = useState<number | null>(null);
  const [detail, setDetail] = useState<AdminUserDetailVO | null>(null);
  const [detailLoading, setDetailLoading] = useState(false);

  // ── Role change ────────────────────────────────────────────────────────────
  const [roleUser, setRoleUser] = useState<AdminUserVO | null>(null);
  const [roleSubmitting, setRoleSubmitting] = useState(false);
  const [roleForm] = Form.useForm<{ role: AdminUserRole }>();

  // ── Growth trend ───────────────────────────────────────────────────────────
  const [trendData, setTrendData] = useState<UserGrowthTrendItem[]>([]);
  const [trendDays, setTrendDays] = useState<number>(30);
  const [trendLoading, setTrendLoading] = useState(false);

  // ── Behavior analysis ──────────────────────────────────────────────────────
  const [behaviorOpen, setBehaviorOpen] = useState(false);
  const [behaviorData, setBehaviorData] = useState<UserBehaviorVO[]>([]);
  const [behaviorTotal, setBehaviorTotal] = useState(0);
  const [behaviorPage, setBehaviorPage] = useState(1);
  const [behaviorSize] = useState(20);
  const [behaviorLoading, setBehaviorLoading] = useState(false);
  const [behaviorFilters, setBehaviorFilters] = useState<{
    minOrderCount?: number;
    minSpend?: number;
    sortBy?: 'orderCount' | 'totalSpend' | 'lastOrderTime';
    sortOrder?: 'asc' | 'desc';
  }>({});
  const [behaviorForm] = Form.useForm<{
    minOrderCount?: number;
    minSpend?: number;
  }>();

  // ── Batch operations ───────────────────────────────────────────────────────
  const [selectedRowKeys, setSelectedRowKeys] = useState<number[]>([]);
  const [batchLoading, setBatchLoading] = useState(false);

  // ── CSV export ─────────────────────────────────────────────────────────────
  const [exporting, setExporting] = useState(false);

  const fetchStats = useCallback(async () => {
    setStatsLoading(true);
    setStatsError(null);
    try {
      const data = await getAdminUserStats();
      setStats(data || null);
    } catch (err) {
      logger.error('Failed to fetch user stats', err instanceof Error ? err : undefined);
      const msg = t('admin.user.fetchStatsFailed', { defaultValue: '获取用户统计失败' });
      setStatsError(msg);
      message.error(msg);
    } finally {
      setStatsLoading(false);
    }
  }, [t]);

  const fetchUsers = useCallback(async () => {
    setListLoading(true);
    setListError(null);
    try {
      const params: AdminUserQuery = { page, size };
      if (filters.keyword) params.keyword = filters.keyword;
      if (filters.role && filters.role !== 'ALL') params.role = filters.role;
      if (filters.status && filters.status !== 'ALL') params.status = filters.status;

      const pageData = await getAdminUsers(params);
      setUsers(pageData.records);
      setTotal(pageData.total);
    } catch (err) {
      logger.error('Failed to fetch admin users', err instanceof Error ? err : undefined);
      const msg = t('admin.user.fetchListFailed', { defaultValue: '获取用户列表失败' });
      setListError(msg);
      message.error(msg);
    } finally {
      setListLoading(false);
    }
  }, [page, size, filters, t]);

  const fetchDetail = useCallback(async (id: number) => {
    setDetailLoading(true);
    try {
      const data = await getAdminUserDetail(id);
      setDetail(data || null);
    } catch (err) {
      logger.error('Failed to fetch user detail', err instanceof Error ? err : undefined);
      message.error(t('admin.user.fetchDetailFailed', { defaultValue: '获取用户详情失败' }));
    } finally {
      setDetailLoading(false);
    }
  }, [t]);

  const fetchTrend = useCallback(async () => {
    setTrendLoading(true);
    try {
      const data = await getUserGrowthTrend(trendDays);
      setTrendData(data?.items || []);
    } catch (err) {
      logger.error('Failed to fetch user growth trend', err instanceof Error ? err : undefined);
    } finally {
      setTrendLoading(false);
    }
  }, [trendDays]);

  const fetchBehavior = useCallback(async () => {
    setBehaviorLoading(true);
    try {
      const query: UserBehaviorQuery = {
        page: behaviorPage,
        size: behaviorSize,
      };
      if (behaviorFilters.minOrderCount != null) {
        query.minOrderCount = behaviorFilters.minOrderCount;
      }
      if (behaviorFilters.minSpend != null) {
        query.minSpend = behaviorFilters.minSpend;
      }
      if (behaviorFilters.sortBy) query.sortBy = behaviorFilters.sortBy;
      if (behaviorFilters.sortOrder) query.sortOrder = behaviorFilters.sortOrder;
      const data = await getUserBehavior(query);
      setBehaviorData(data.records);
      setBehaviorTotal(data.total);
    } catch (err) {
      logger.error('Failed to fetch user behavior', err instanceof Error ? err : undefined);
      message.error(t('admin.user.fetchBehaviorFailed', { defaultValue: '获取用户行为数据失败' }));
    } finally {
      setBehaviorLoading(false);
    }
  }, [behaviorPage, behaviorSize, behaviorFilters, t]);

  useEffect(() => {
    document.title = formatPageTitle(t('admin.user.pageTitle', { defaultValue: '用户管理' }));
  }, [t]);

  useEffect(() => {
    fetchStats();
  }, [fetchStats]);

  useEffect(() => {
    fetchUsers();
  }, [fetchUsers]);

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

  // 趋势图：监听 trendDays 变化重新拉取
  useEffect(() => {
    fetchTrend();
  }, [fetchTrend]);

  // 行为分析：抽屉打开时或分页/筛选变化时拉取
  useEffect(() => {
    if (behaviorOpen) {
      fetchBehavior();
    }
  }, [behaviorOpen, fetchBehavior]);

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
    fetchUsers();
    fetchTrend();
  }, [fetchStats, fetchUsers, fetchTrend]);

  const openDetail = useCallback((id: number) => {
    setDetailId(id);
  }, []);

  const closeDetail = useCallback(() => {
    setDetailId(null);
  }, []);

  const openRoleModal = useCallback((user: AdminUserVO) => {
    setRoleUser(user);
    roleForm.setFieldsValue({ role: user.role as AdminUserRole });
  }, [roleForm]);

  const closeRoleModal = useCallback(() => {
    setRoleUser(null);
  }, []);

  const handleRoleSubmit = useCallback(async () => {
    if (!roleUser) return;
    try {
      const values = await roleForm.validateFields();
      if (values.role === roleUser.role) {
        closeRoleModal();
        return;
      }
      const confirmContent = t('admin.user.confirmRoleContent', {
        username: roleUser.username,
        role: values.role,
        defaultValue: `确定将用户 "${roleUser.username}" 的角色设为 ${values.role} 吗？此操作将影响该用户的权限，且不可撤销。`,
      });
      const confirmed = await new Promise<boolean>((resolve) => {
        Modal.confirm({
          title: t('admin.user.confirmRoleTitle', { defaultValue: '确认修改角色' }),
          icon: <ExclamationCircleOutlined />,
          content: confirmContent,
          okText: t('common.confirm', { defaultValue: '确认' }),
          cancelText: t('common.cancel', { defaultValue: '取消' }),
          okButtonProps: { danger: values.role === 'ADMIN' },
          onOk: () => resolve(true),
          onCancel: () => resolve(false),
        });
      });
      if (!confirmed) return;

      setRoleSubmitting(true);
      const result = await updateAdminUserRole(roleUser.id, { role: values.role });
      if ((result as { code?: number })?.code === 200) {
        message.success(t('admin.user.roleUpdateSuccess', { defaultValue: '角色已更新' }));
        closeRoleModal();
        fetchUsers();
        fetchStats();
        if (detailId === roleUser.id) {
          fetchDetail(roleUser.id);
        }
      } else {
        message.error(
          (result as { message?: string })?.message ||
            t('admin.user.roleUpdateFailed', { defaultValue: '角色更新失败' }),
        );
      }
    } catch (err) {
      if ((err as Error)?.message !== 'validateFields') {
        logger.error('Failed to update user role', err instanceof Error ? err : undefined);
        message.error(t('admin.user.roleUpdateFailed', { defaultValue: '角色更新失败' }));
      }
    } finally {
      setRoleSubmitting(false);
    }
  }, [roleUser, roleForm, fetchUsers, fetchStats, detailId, fetchDetail, closeRoleModal, t]);

  const handleToggleStatus = useCallback((user: AdminUserVO) => {
    const nextEnabled = !user.enabled;
    const actionText = nextEnabled
      ? t('admin.user.enableAction', { defaultValue: '启用' })
      : t('admin.user.disableAction', { defaultValue: '禁用' });

    if (!nextEnabled && user.role === 'ADMIN') {
      message.warning(t('admin.user.cannotDisableAdmin', { defaultValue: '不能禁用管理员账号' }));
      return;
    }

    Modal.confirm({
      title: t('admin.user.confirmStatusTitle', { action: actionText, defaultValue: `确认${actionText}账号` }),
      content: t('admin.user.confirmStatusContent', {
        username: user.username,
        action: actionText,
        defaultValue: `确认${actionText}用户 "${user.username}" 吗？`,
      }),
      okText: t('common.confirm', { defaultValue: '确认' }),
      cancelText: t('common.cancel', { defaultValue: '取消' }),
      onOk: async () => {
        try {
          const result = await updateAdminUserStatus(user.id, { enabled: nextEnabled });
          if ((result as { code?: number })?.code === 200) {
            message.success(
              nextEnabled
                ? t('admin.user.enabledSuccess', { defaultValue: '账号已启用' })
                : t('admin.user.disabledSuccess', { defaultValue: '账号已禁用' }),
            );
            fetchUsers();
            fetchStats();
            if (detailId === user.id) {
              fetchDetail(user.id);
            }
          } else {
            message.error(
              (result as { message?: string })?.message ||
                t('admin.user.statusUpdateFailed', { defaultValue: '状态更新失败' }),
            );
          }
        } catch (err) {
          logger.error('Failed to update user status', err instanceof Error ? err : undefined);
          message.error(t('admin.user.statusUpdateFailed', { defaultValue: '状态更新失败' }));
        }
      },
    });
  }, [detailId, fetchDetail, fetchStats, fetchUsers, t]);

  const handleResetPassword = useCallback((user: AdminUserVO) => {
    Modal.confirm({
      title: t('admin.user.confirmResetPasswordTitle', { defaultValue: '确认重置密码' }),
      icon: <ExclamationCircleOutlined />,
      content: t('admin.user.confirmResetPasswordContent', {
        username: user.username,
        defaultValue: `确定重置用户 "${user.username}" 的密码？系统会生成新的临时密码并直接显示给你，请自行通过安全渠道转告用户。`,
      }),
      okText: t('common.confirm', { defaultValue: '确认' }),
      cancelText: t('common.cancel', { defaultValue: '取消' }),
      okButtonProps: { danger: true },
      onOk: async () => {
        try {
          const result = await resetUserPassword(user.id);

          // Show the temporary password to the administrator. Nothing else delivers it:
          // NotificationService only writes an in-app row and logs a line -- there is no mail
          // or SMS gateway -- so the old code's "已发送给用户" toast was false and the plaintext
          // (which it deliberately discarded) existed nowhere. The user was left locked out,
          // unable to use either the old password or the new one.
          // It is shown once, with a copy button, and never logged.
          Modal.info({
            title: t('admin.user.resetPasswordDoneTitle', { defaultValue: '密码已重置' }),
            width: 520,
            okText: t('common.confirm', { defaultValue: '我已记录' }),
            content: (
              <div>
                <p>
                  {t('admin.user.resetPasswordDoneContent', {
                    defaultValue: '临时密码（仅显示这一次，请立即复制）：',
                  })}
                </p>
                <Text copyable={{ text: result.tempPassword }} code style={{ fontSize: 16 }}>
                  {result.tempPassword}
                </Text>
                <p style={{ color: '#8c8c8c', fontSize: 12, marginTop: 12 }}>
                  {t('admin.user.resetPasswordDoneHint', {
                    defaultValue:
                      '系统不会发送邮件或短信。请通过安全渠道告知用户，并提示其登录后立即修改密码。该用户此前签发的所有登录令牌已失效。',
                  })}
                </p>
              </div>
            ),
          });

          // If viewing this user's detail, refresh to show the new audit log entry
          if (detailId === user.id) {
            fetchDetail(user.id);
          }
        } catch (err) {
          logger.error(
            'Failed to reset user password',
            err instanceof Error ? err : undefined,
          );
          message.error(
            t('admin.user.resetPasswordFailed', { defaultValue: '重置密码失败' }),
          );
        }
      },
    });
  }, [detailId, fetchDetail, t]);

  // ── Behavior analysis drawer handlers ──────────────────────────────────────
  const openBehaviorDrawer = useCallback(() => {
    setBehaviorPage(1);
    setBehaviorFilters({});
    behaviorForm.resetFields();
    setBehaviorOpen(true);
  }, [behaviorForm]);

  const closeBehaviorDrawer = useCallback(() => {
    setBehaviorOpen(false);
  }, []);

  const handleBehaviorSearch = useCallback(() => {
    const values = behaviorForm.getFieldsValue();
    setBehaviorPage(1);
    setBehaviorFilters((prev) => ({
      ...prev,
      minOrderCount: values.minOrderCount,
      minSpend: values.minSpend,
    }));
  }, [behaviorForm]);

  const handleBehaviorReset = useCallback(() => {
    behaviorForm.resetFields();
    setBehaviorPage(1);
    setBehaviorFilters({});
  }, [behaviorForm]);

  // ── Batch status update ────────────────────────────────────────────────────
  const handleBatchStatus = useCallback(
    (enabled: boolean) => {
      if (selectedRowKeys.length === 0) {
        message.warning(t('admin.user.batchSelectFirst', { defaultValue: '请先选择用户' }));
        return;
      }
      const actionText = enabled
        ? t('admin.user.enableAction', { defaultValue: '启用' })
        : t('admin.user.disableAction', { defaultValue: '禁用' });
      Modal.confirm({
        title: t('admin.user.confirmBatchTitle', {
          // 词条含 {{action}} 占位符，必须显式传参，否则命中词条后原样输出
          action: actionText,
          defaultValue: `确认批量${actionText}账号`,
        }),
        icon: <ExclamationCircleOutlined />,
        content: t('admin.user.confirmBatchContent', {
          action: actionText,
          count: selectedRowKeys.length,
          defaultValue: `确认批量${actionText} ${selectedRowKeys.length} 个账号？管理员账号与当前登录账号将被自动跳过。`,
        }),
        okText: t('common.confirm', { defaultValue: '确认' }),
        cancelText: t('common.cancel', { defaultValue: '取消' }),
        okButtonProps: { danger: !enabled },
        onOk: async () => {
          setBatchLoading(true);
          try {
            const result = await batchUpdateUserStatus({
              userIds: selectedRowKeys,
              enabled,
            });
            message.success(
              t('admin.user.batchSuccess', {
                successCount: result.successCount,
                skippedCount: result.skippedCount,
                defaultValue: `成功 ${result.successCount} 个，跳过 ${result.skippedCount} 个`,
              }),
            );
            setSelectedRowKeys([]);
            fetchUsers();
            fetchStats();
          } catch (err) {
            logger.error(
              'Failed to batch update user status',
              err instanceof Error ? err : undefined,
            );
            message.error(t('admin.user.batchFailed', { defaultValue: '批量操作失败' }));
          } finally {
            setBatchLoading(false);
          }
        },
      });
    },
    [selectedRowKeys, fetchUsers, fetchStats, t],
  );

  // ── CSV export ─────────────────────────────────────────────────────────────
  const handleExport = useCallback(async () => {
    setExporting(true);
    try {
      const params = new URLSearchParams();
      if (filters.keyword) params.set('keyword', filters.keyword);
      if (filters.role && filters.role !== 'ALL') params.set('role', filters.role);
      if (filters.status && filters.status !== 'ALL') params.set('status', filters.status);
      const res = await fetch(`/api/admin/users/export?${params.toString()}`, {
        credentials: 'include',
      });
      if (!res.ok) throw new Error(`Export failed: ${res.status}`);
      const blob = await res.blob();
      const url = window.URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = `users-filtered-${dayjs().format('YYYY-MM-DD')}.csv`;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      window.URL.revokeObjectURL(url);
      message.success(t('admin.user.exportSuccess', { defaultValue: '导出成功' }));
    } catch (err) {
      logger.error('Failed to export users', err instanceof Error ? err : undefined);
      message.error(t('admin.user.exportFailed', { defaultValue: '导出失败' }));
    } finally {
      setExporting(false);
    }
  }, [filters, t]);

  const columns = useMemo(
    () => [
      {
        title: t('admin.user.id', { defaultValue: '用户ID' }),
        dataIndex: 'id',
        width: 80,
      },
      {
        title: t('admin.user.username', { defaultValue: '用户名' }),
        dataIndex: 'username',
        width: 140,
        render: (v: string, record: AdminUserVO) => (
          <Button type="link" style={{ padding: 0 }} onClick={() => openDetail(record.id)}>
            {v}
          </Button>
        ),
      },
      {
        title: t('admin.user.phone', { defaultValue: '手机号' }),
        dataIndex: 'phone',
        width: 130,
        render: (v?: string) => v || '-',
      },
      {
        title: t('admin.user.role', { defaultValue: '角色' }),
        dataIndex: 'role',
        width: 100,
        render: (v: string) => <Tag color={ROLE_COLORS[v] || 'default'}>{v}</Tag>,
      },
      {
        title: t('admin.user.status', { defaultValue: '状态' }),
        dataIndex: 'enabled',
        width: 100,
        render: (v: boolean) =>
          v ? (
            <Tag color="success">
              <CheckCircleOutlined /> {t('admin.user.enabled', { defaultValue: '启用' })}
            </Tag>
          ) : (
            <Tag color="error">
              <CloseCircleOutlined /> {t('admin.user.disabled', { defaultValue: '禁用' })}
            </Tag>
          ),
      },
      {
        title: t('admin.user.memberLevel', { defaultValue: '会员等级' }),
        dataIndex: 'memberLevel',
        width: 110,
        render: (v?: string) => v || '-',
      },
      {
        title: t('admin.user.createdAt', { defaultValue: '注册时间' }),
        dataIndex: 'createdAt',
        width: 160,
        render: (v?: string) => formatDateTime(v),
      },
      {
        title: t('admin.user.operation', { defaultValue: '操作' }),
        key: 'action',
        width: 260,
        fixed: 'right' as const,
        render: (_: unknown, record: AdminUserVO) => (
          <Space size="small" wrap>
            <Button
              type="text"
              size="small"
              icon={<EyeOutlined />}
              onClick={() => openDetail(record.id)}
            >
              {t('admin.user.view', { defaultValue: '查看详情' })}
            </Button>
            <Button
              type="text"
              size="small"
              icon={<SafetyOutlined />}
              onClick={() => openRoleModal(record)}
            >
              {t('admin.user.role', { defaultValue: '修改角色' })}
            </Button>
            <Button
              type="text"
              size="small"
              danger={record.enabled}
              icon={record.enabled ? <StopOutlined /> : <CheckCircleOutlined />}
              onClick={() => handleToggleStatus(record)}
            >
              {record.enabled
                ? t('admin.user.disable', { defaultValue: '禁用' })
                : t('admin.user.enable', { defaultValue: '启用' })}
            </Button>
            <Button
              type="text"
              size="small"
              icon={<KeyOutlined />}
              onClick={() => handleResetPassword(record)}
            >
              {t('admin.user.resetPassword', { defaultValue: '重置密码' })}
            </Button>
          </Space>
        ),
      },
    ],
    [openDetail, openRoleModal, handleToggleStatus, handleResetPassword, t],
  );

  const behaviorColumns = useMemo(
    () => [
      {
        title: t('admin.user.id', { defaultValue: '用户ID' }),
        dataIndex: 'userId',
        width: 80,
      },
      {
        title: t('admin.user.username', { defaultValue: '用户名' }),
        dataIndex: 'username',
        width: 140,
      },
      {
        title: t('admin.user.memberLevel', { defaultValue: '会员等级' }),
        dataIndex: 'memberLevel',
        width: 110,
        render: (v?: string) => (v ? <Tag color="purple">{v}</Tag> : '-'),
      },
      {
        title: t('admin.user.orderCount', { defaultValue: '订单数' }),
        dataIndex: 'orderCount',
        width: 100,
        sorter: true,
      },
      {
        title: t('admin.user.paidOrderCount', { defaultValue: '付费订单数' }),
        dataIndex: 'paidOrderCount',
        width: 120,
        sorter: true,
      },
      {
        title: t('admin.user.totalSpend', { defaultValue: '累计消费' }),
        dataIndex: 'totalSpend',
        width: 130,
        sorter: true,
        render: (v: number) => `¥${(v ?? 0).toLocaleString()}`,
      },
      {
        title: t('admin.user.lastOrderTime', { defaultValue: '最近下单时间' }),
        dataIndex: 'lastOrderTime',
        width: 170,
        sorter: true,
        render: (v?: string) => formatDateTime(v),
      },
      {
        title: t('admin.user.status', { defaultValue: '状态' }),
        dataIndex: 'enabled',
        width: 100,
        render: (v: boolean) =>
          v ? (
            <Tag color="success">
              <CheckCircleOutlined /> {t('admin.user.enabled', { defaultValue: '启用' })}
            </Tag>
          ) : (
            <Tag color="error">
              <CloseCircleOutlined /> {t('admin.user.disabled', { defaultValue: '禁用' })}
            </Tag>
          ),
      },
    ],
    [t],
  );

  type BehaviorSortField = 'orderCount' | 'totalSpend' | 'lastOrderTime';

  const handleBehaviorTableChange = useCallback(
    // antd Table onChange 的 sorter 类型较为复杂（含 SortOrder union），这里用宽松签名并在内部做类型断言
    (_pagination: unknown, _filters: unknown, sorter: { field?: unknown; order?: string | null } | Array<{ field?: unknown; order?: string | null }>) => {
      const s = Array.isArray(sorter) ? sorter[0] : sorter;
      const field = s?.field as BehaviorSortField | undefined;
      if (field && s?.order) {
        setBehaviorFilters((prev) => ({
          ...prev,
          sortBy: field,
          sortOrder: s.order === 'ascend' ? 'asc' : 'desc',
        }));
      } else {
        setBehaviorFilters((prev) => {
          const next = { ...prev };
          delete next.sortBy;
          delete next.sortOrder;
          return next;
        });
      }
      setBehaviorPage(1);
    },
    [],
  );

  return (
    <div
      className={styles.page}
      role="region"
      aria-label={t('admin.user.title', { defaultValue: '用户管理' })}
    >
      <AdminPageHeader
        icon={<TeamOutlined aria-hidden="true" />}
        title={t('admin.user.title', { defaultValue: '用户管理' })}
        subtitle={t('admin.user.subtitle', { defaultValue: '管理平台注册用户及其权限' })}
        eyebrow={t('admin.user.eyebrow', { defaultValue: 'Passengers & Access' })}
        extra={
          <Space>
            <Button icon={<DownloadOutlined />} onClick={handleExport} loading={exporting}>
              {t('admin.user.exportCsv', { defaultValue: '导出 CSV' })}
            </Button>
            <Button icon={<BarChartOutlined />} onClick={openBehaviorDrawer}>
              {t('admin.user.behaviorAnalysis', { defaultValue: '行为分析' })}
            </Button>
            <Button icon={<ReloadOutlined />} onClick={handleRefresh} loading={listLoading}>
              {t('admin.user.refresh', { defaultValue: '刷新' })}
            </Button>
          </Space>
        }
      />

      {/* ── Stats cards ── */}
      <Row gutter={[16, 16]} style={{ marginBottom: 16 }}>
        <Col xs={12} sm={6}>
          <RealtimeKpiCard
            title={t('admin.user.totalUsers', { defaultValue: '总用户数' })}
            value={stats?.total ?? 0}
            icon={<TeamOutlined aria-hidden="true" />}
            color="blue"
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={6}>
          <RealtimeKpiCard
            title={t('admin.user.adminCount', { defaultValue: '管理员数' })}
            value={stats?.adminCount ?? 0}
            icon={<SafetyOutlined aria-hidden="true" />}
            color="red"
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={6}>
          <RealtimeKpiCard
            title={t('admin.user.disabledCount', { defaultValue: '禁用账号数' })}
            value={stats?.disabledCount ?? 0}
            icon={<StopOutlined aria-hidden="true" />}
            color="amber"
            betterDirection="down"
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={6}>
          <RealtimeKpiCard
            title={t('admin.user.todayNew', { defaultValue: '今日新增' })}
            value={stats?.todayNew ?? 0}
            icon={<UserOutlined aria-hidden="true" />}
            color="green"
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={6}>
          <RealtimeKpiCard
            title={t('admin.user.weeklyNew', { defaultValue: '周新增' })}
            value={stats?.weeklyNew ?? 0}
            icon={<UserAddOutlined aria-hidden="true" />}
            color="cyan"
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={6}>
          <RealtimeKpiCard
            title={t('admin.user.monthlyNew', { defaultValue: '月新增' })}
            value={stats?.monthlyNew ?? 0}
            icon={<CalendarOutlined aria-hidden="true" />}
            color="purple"
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={6}>
          <RealtimeKpiCard
            title={t('admin.user.activeUsers7d', { defaultValue: '近 7 日活跃' })}
            value={stats?.activeUsers7d ?? 0}
            icon={<ThunderboltOutlined aria-hidden="true" />}
            color="green"
            loading={statsLoading && !stats}
          />
        </Col>
        <Col xs={12} sm={6}>
          <RealtimeKpiCard
            title={t('admin.user.payingUsers', { defaultValue: '付费用户' })}
            value={stats?.payingUsers ?? 0}
            icon={<CrownOutlined aria-hidden="true" />}
            color="amber"
            loading={statsLoading && !stats}
          />
        </Col>
      </Row>

      {/* ── Growth trend chart ── */}
      <Card
        className={styles.userCard}
        title={
          <Space>
            <LineChartOutlined style={{ color: '#4F46E5' }} aria-hidden="true" />
            {t('admin.user.growthTrend', { defaultValue: '用户增长趋势' })}
          </Space>
        }
        extra={
          <Segmented
            value={trendDays}
            onChange={(value) => setTrendDays(Number(value))}
            options={[
              { label: t('admin.user.rangeDays', { count: 7, defaultValue: '{{count}}天' }), value: 7 },
              { label: t('admin.user.rangeDays', { count: 30, defaultValue: '{{count}}天' }), value: 30 },
              { label: t('admin.user.rangeDays', { count: 90, defaultValue: '{{count}}天' }), value: 90 },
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
              <YAxis yAxisId="right" orientation="right" tick={{ fontSize: 12 }} />
              <ReTooltip />
              <Legend />
              <ReBar
                yAxisId="left"
                dataKey="newCount"
                name={t('admin.user.newCount', { defaultValue: '日新增' })}
                fill="#4F46E5"
                radius={[4, 4, 0, 0]}
                barSize={20}
              />
              <ReLine
                yAxisId="right"
                type="monotone"
                dataKey="cumulativeTotal"
                name={t('admin.user.cumulativeTotal', { defaultValue: '累计总数' })}
                stroke="#f59e0b"
                strokeWidth={2}
              />
            </ComposedChart>
          </ResponsiveContainer>
        ) : (
          <Empty description={t('admin.user.noTrendData', { defaultValue: '暂无趋势数据' })} />
        )}
      </Card>

      {/* ── Filter & list ── */}
      <Card
        className={styles.userCard}
        title={
          <Space>
            <FileSearchOutlined style={{ color: '#4F46E5' }} aria-hidden="true" />
            {t('admin.user.list', { defaultValue: '用户列表' })}
          </Space>
        }
      >
        <Form
          form={form}
          layout="inline"
          onFinish={handleSearch}
          className={styles.filterForm}
        >
          <Form.Item name="keyword" label={t('admin.user.keyword', { defaultValue: '关键词' })}>
            <Input
              placeholder={t('admin.user.keywordPlaceholder', { defaultValue: '用户名/邮箱/手机' })}
              allowClear
            />
          </Form.Item>
          <Form.Item name="role" label={t('admin.user.role', { defaultValue: '角色' })}>
            <Select
              placeholder={t('admin.user.rolePlaceholder', { defaultValue: '全部角色' })}
              allowClear
              style={{ minWidth: 120 }}
            >
              {ROLE_OPTIONS.map((r) => (
                <Option key={r.value} value={r.value}>
                  {t(r.label, { defaultValue: r.value })}
                </Option>
              ))}
            </Select>
          </Form.Item>
          <Form.Item name="status" label={t('admin.user.status', { defaultValue: '状态' })}>
            <Select
              placeholder={t('admin.user.statusPlaceholder', { defaultValue: '全部状态' })}
              allowClear
              style={{ minWidth: 120 }}
            >
              {STATUS_OPTIONS.map((s) => (
                <Option key={s.value} value={s.value}>
                  {t(s.label, { defaultValue: s.value })}
                </Option>
              ))}
            </Select>
          </Form.Item>
          <Form.Item>
            <Space>
              <Button type="primary" htmlType="submit" loading={listLoading}>
                {t('admin.user.search', { defaultValue: '查询' })}
              </Button>
              <Button onClick={handleReset}>
                {t('admin.user.reset', { defaultValue: '重置' })}
              </Button>
            </Space>
          </Form.Item>
        </Form>

        {listError && (
          <Alert
            type="error"
            message={listError}
            action={
              <Button size="small" onClick={fetchUsers} loading={listLoading}>
                {t('common.retry', { defaultValue: '重试' })}
              </Button>
            }
            style={{ marginBottom: 16 }}
          />
        )}
        {listLoading && users.length === 0 ? (
          <LoadingSpinner tip={t('common.loading', { defaultValue: '加载中...' })} />
        ) : (
          <Table<AdminUserVO>
            dataSource={users}
            rowKey="id"
            columns={columns}
            size="small"
            loading={listLoading}
            scroll={{ x: 900 }}
            rowSelection={{
              selectedRowKeys,
              onChange: (keys) => setSelectedRowKeys(keys as number[]),
              // 行选择框默认没有可访问名，屏幕阅读器只会读出一个复选框
              getCheckboxProps: (record: { username?: string }) => ({
                'aria-label': t('admin.user.selectRow', {
                  username: record.username ?? '',
                  defaultValue: `选择用户 ${record.username ?? ''}`,
                }),
              }) as never,
            }}
            locale={{
              emptyText: (
                <Empty description={t('admin.user.empty', { defaultValue: '暂无用户' })} />
              ),
            }}
            pagination={{
              current: page,
              pageSize: size,
              total,
              showSizeChanger: true,
              pageSizeOptions: [10, 20, 50],
              showTotal: (pageTotal) =>
                t('admin.user.total', { total: pageTotal, defaultValue: `共 ${pageTotal} 条` }) as string,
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
            <EyeOutlined />
            {t('admin.user.detailTitle', { defaultValue: '用户详情' })}
            {detail && (
              <Tag color={detail.enabled ? 'success' : 'error'}>
                {detail.enabled
                  ? t('admin.user.enabled', { defaultValue: '启用' })
                  : t('admin.user.disabled', { defaultValue: '禁用' })}
              </Tag>
            )}
          </Space>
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
            description={t('admin.user.noDetail', { defaultValue: '无法加载用户详情' })}
          />
        ) : (
          <Space direction="vertical" style={{ width: '100%' }} size="large">
            <Card size="small" title={t('admin.user.basicInfo', { defaultValue: '基本信息' })}>
              <Descriptions column={2} size="small">
                <Descriptions.Item label={t('admin.user.id', { defaultValue: '用户ID' })}>
                  {detail.id}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.user.username', { defaultValue: '用户名' })}>
                  {detail.username}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.user.realName', { defaultValue: '真实姓名' })}>
                  {detail.realName || '-'}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.user.idCard', { defaultValue: '身份证号' })}>
                  {detail.idCard || '-'}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.user.phone', { defaultValue: '手机号' })}>
                  {detail.phone || '-'}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.user.email', { defaultValue: '邮箱' })}>
                  {detail.email || '-'}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.user.role', { defaultValue: '角色' })}>
                  <Tag color={ROLE_COLORS[detail.role] || 'default'}>{detail.role}</Tag>
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.user.memberLevel', { defaultValue: '会员等级' })}>
                  {detail.memberLevel || '-'}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.user.miles', { defaultValue: '里程' })}>
                  {detail.miles != null ? detail.miles.toLocaleString() : '-'}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.user.createdAt', { defaultValue: '注册时间' })}>
                  {formatDateTime(detail.createdAt)}
                </Descriptions.Item>
              </Descriptions>
            </Card>

            <Card size="small" title={t('admin.user.recentOrders', { defaultValue: '最近订单' })}>
              {detail.recentOrders && detail.recentOrders.length > 0 ? (
                <Table<AdminUserOrderVO>
                  dataSource={detail.recentOrders}
                  rowKey="orderId"
                  size="small"
                  pagination={false}
                  columns={[
                    { title: t('admin.user.orderNo', { defaultValue: '订单号' }), dataIndex: 'orderNo' },
                    { title: t('admin.user.orderStatus', { defaultValue: '状态' }), dataIndex: 'status' },
                    {
                      title: t('admin.user.orderAmount', { defaultValue: '金额' }),
                      dataIndex: 'totalAmount',
                      render: (v: number) => `¥${v.toLocaleString()}`,
                    },
                    {
                      title: t('admin.user.orderCreatedAt', { defaultValue: '下单时间' }),
                      dataIndex: 'createdAt',
                      render: (v: string) => formatDateTime(v),
                    },
                  ]}
                />
              ) : (
                <EmptyState
                  title={t('common.noData', { defaultValue: '暂无数据' })}
                  description={t('admin.user.noOrders', { defaultValue: '暂无最近订单' })}
                />
              )}
            </Card>

            <Card size="small" title={t('admin.user.recentAuditLogs', { defaultValue: '最近操作日志' })}>
              {detail.recentAuditLogs && detail.recentAuditLogs.length > 0 ? (
                <Table<AdminUserAuditLogVO>
                  dataSource={detail.recentAuditLogs}
                  rowKey="id"
                  size="small"
                  pagination={false}
                  columns={[
                    { title: t('admin.user.auditAction', { defaultValue: '操作' }), dataIndex: 'action' },
                    { title: t('admin.user.auditTarget', { defaultValue: '对象类型' }), dataIndex: 'targetType' },
                    {
                      title: t('admin.user.auditDetail', { defaultValue: '详情' }),
                      dataIndex: 'detail',
                      render: (v?: string) => v || '-',
                    },
                    {
                      title: t('admin.user.auditCreatedAt', { defaultValue: '时间' }),
                      dataIndex: 'createdAt',
                      render: (v: string) => formatDateTime(v),
                    },
                  ]}
                />
              ) : (
                <EmptyState
                  title={t('common.noData', { defaultValue: '暂无数据' })}
                  description={t('admin.user.noAuditLogs', { defaultValue: '暂无操作日志' })}
                />
              )}
            </Card>
          </Space>
        )}
      </Drawer>

      {/* ── Role change modal ── */}
      <Modal
        title={t('admin.user.changeRoleTitle', { defaultValue: '修改用户角色' })}
        open={roleUser != null}
        onCancel={closeRoleModal}
        onOk={handleRoleSubmit}
        confirmLoading={roleSubmitting}
        okText={t('common.confirm', { defaultValue: '确认' })}
        cancelText={t('common.cancel', { defaultValue: '取消' })}
      >
        <Form form={roleForm} layout="vertical">
          <Form.Item
            name="role"
            label={t('admin.user.role', { defaultValue: '角色' })}
            rules={[
              {
                required: true,
                message: t('admin.user.roleRequired', { defaultValue: '请选择角色' }),
              },
            ]}
          >
            <Select placeholder={t('admin.user.rolePlaceholder', { defaultValue: '请选择角色' })}>
              <Option value="USER">USER</Option>
              <Option value="ADMIN">ADMIN</Option>
              <Option value="SUPER_ADMIN">SUPER_ADMIN</Option>
            </Select>
          </Form.Item>
        </Form>
      </Modal>

      {/* ── Batch operations floating bar ── */}
      {selectedRowKeys.length > 0 && (
        <Affix offsetBottom={20}>
          <Card size="small">
            <Space>
              <Text>
                {t('admin.user.batchSelected', {
                  count: selectedRowKeys.length,
                  defaultValue: `已选 ${selectedRowKeys.length} 项`,
                })}
              </Text>
              <Button
                danger
                icon={<StopOutlined />}
                loading={batchLoading}
                onClick={() => handleBatchStatus(false)}
              >
                {t('admin.user.batchDisable', { defaultValue: '批量禁用' })}
              </Button>
              <Button
                icon={<CheckCircleOutlined />}
                loading={batchLoading}
                onClick={() => handleBatchStatus(true)}
              >
                {t('admin.user.batchEnable', { defaultValue: '批量启用' })}
              </Button>
              <Button onClick={() => setSelectedRowKeys([])}>
                {t('admin.user.batchCancel', { defaultValue: '取消选择' })}
              </Button>
            </Space>
          </Card>
        </Affix>
      )}

      {/* ── Behavior analysis drawer ── */}
      <Drawer
        title={t('admin.user.behaviorTitle', { defaultValue: '用户行为分析' })}
        width={1100}
        open={behaviorOpen}
        onClose={closeBehaviorDrawer}
      >
        <Form form={behaviorForm} layout="inline" style={{ marginBottom: 16 }}>
          <Form.Item
            name="minOrderCount"
            label={t('admin.user.minOrderCount', { defaultValue: '最低订单数' })}
          >
            <InputNumber min={0} placeholder="0" />
          </Form.Item>
          <Form.Item
            name="minSpend"
            label={t('admin.user.minSpend', { defaultValue: '最低消费' })}
          >
            <InputNumber min={0} step={100} placeholder="0" />
          </Form.Item>
          <Form.Item>
            <Space>
              <Button type="primary" onClick={handleBehaviorSearch} loading={behaviorLoading}>
                {t('admin.user.search', { defaultValue: '查询' })}
              </Button>
              <Button onClick={handleBehaviorReset}>
                {t('admin.user.reset', { defaultValue: '重置' })}
              </Button>
            </Space>
          </Form.Item>
        </Form>
        <Table<UserBehaviorVO>
          dataSource={behaviorData}
          rowKey="userId"
          columns={behaviorColumns}
          size="small"
          loading={behaviorLoading}
          scroll={{ x: 1000 }}
          onChange={handleBehaviorTableChange}
          pagination={{
            current: behaviorPage,
            pageSize: behaviorSize,
            total: behaviorTotal,
            showSizeChanger: false,
            onChange: (p) => setBehaviorPage(p),
            itemRender: pageItemRender,
          }}
        />
      </Drawer>
    </div>
  );
};

export default UserManagement;
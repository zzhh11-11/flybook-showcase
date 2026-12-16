import React, { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Card,
  Table,
  Form,
  Input,
  DatePicker,
  Button,
  Drawer,
  Tag,
  Space,
  Typography,
  Descriptions,
  message,
  Alert,
  Modal,
  Empty,
} from 'antd';
import {
  SafetyCertificateOutlined,
  FileSearchOutlined,
  EyeOutlined,
  ReloadOutlined,
  CodeOutlined,
  DownloadOutlined,
} from '@ant-design/icons';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import {
  AdminAuditLogVO,
  AdminAuditLogQuery,
  getAdminAuditLogs,
  exportAuditLogs,
} from '../../api/admin';
import { logger } from '../../utils/logger';
import LoadingSpinner from '../../components/LoadingSpinner';
import EmptyState from '../../components/EmptyState';
import { usePersistedFilters } from '../../hooks/usePersistedFilters';
import { pageItemRender } from '../../utils/pagination';
import AdminPageHeader from '../../components/AdminPageHeader';
import styles from './AuditLogManagement.module.css';
import { formatPageTitle } from '../../hooks/useDocumentTitle';

const { RangePicker } = DatePicker;
const { Text } = Typography;

interface FilterFormValues {
  userId?: string;
  action?: string;
  dateRange?: [dayjs.Dayjs, dayjs.Dayjs];
}

const DEFAULT_FILTERS: FilterFormValues = {};

// dayjs 对象无法直接 JSON 序列化，需在存取 sessionStorage 时做转换
const serializeAuditLogFilters = (v: FilterFormValues): string =>
  JSON.stringify({
    ...v,
    dateRange: v.dateRange
      ? [v.dateRange[0]?.toISOString(), v.dateRange[1]?.toISOString()]
      : undefined,
  });

const deserializeAuditLogFilters = (s: string): FilterFormValues => {
  const parsed = JSON.parse(s);
  return {
    ...parsed,
    dateRange:
      Array.isArray(parsed.dateRange) && parsed.dateRange.length === 2
        ? [dayjs(parsed.dateRange[0]), dayjs(parsed.dateRange[1])]
        : undefined,
  } as FilterFormValues;
};

const AUDIT_LOG_EXPORT_LIMIT = 10000;

const getStatusColor = (status?: string) => {
  if (!status) return 'default';
  const upper = status.toUpperCase();
  if (['SUCCESS', 'OK', '成功', 'PASSED'].includes(upper)) return 'success';
  if (['FAILURE', 'FAIL', '失败', 'ERROR', 'REJECTED'].includes(upper)) return 'error';
  if (['PENDING', '处理中'].includes(upper)) return 'warning';
  return 'default';
};

const getActionColor = (action?: string) => {
  if (!action) return 'default';
  const upper = action.toUpperCase();
  if (upper.includes('CREATE') || upper.includes('ADD')) return 'blue';
  if (upper.includes('UPDATE') || upper.includes('EDIT')) return 'orange';
  if (upper.includes('DELETE') || upper.includes('REMOVE')) return 'red';
  if (upper.includes('LOGIN') || upper.includes('LOGOUT')) return 'cyan';
  return 'purple';
};

const formatTarget = (record: AdminAuditLogVO) => {
  const { targetType, targetId } = record;
  if (targetType && targetId != null) return `${targetType} #${targetId}`;
  if (targetType) return targetType;
  if (targetId != null) return `#${targetId}`;
  return '-';
};

const AuditLogManagement: React.FC = () => {
  const { t } = useTranslation();

  const formatOperator = useCallback(
    (record: AdminAuditLogVO) => {
      if (record.username) return record.username;
      if (record.userId != null) {
        return t('admin.auditLog.userWithId', { id: record.userId, defaultValue: '用户 #{{id}}' });
      }
      return t('admin.auditLog.systemOperator', { defaultValue: '系统' });
    },
    [t],
  );

  const [form] = Form.useForm<FilterFormValues>();

  const [logs, setLogs] = useState<AdminAuditLogVO[]>([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [size, setSize] = useState(20);
  const [loading, setLoading] = useState(false);
  const [listError, setListError] = useState<string | null>(null);
  const [filters, updateFilters, resetFilters] = usePersistedFilters<FilterFormValues>(
    'admin:audit-logs:filters',
    DEFAULT_FILTERS,
    { serialize: serializeAuditLogFilters, deserialize: deserializeAuditLogFilters },
  );

  const [detail, setDetail] = useState<AdminAuditLogVO | null>(null);
  const [drawerOpen, setDrawerOpen] = useState(false);
  const [jsonModalOpen, setJsonModalOpen] = useState(false);
  const [jsonModalField, setJsonModalField] = useState<'beforeValue' | 'afterValue'>('beforeValue');
  const [exporting, setExporting] = useState(false);

  useEffect(() => {
    document.title = formatPageTitle(t('admin.auditLog.pageTitle', {
      defaultValue: '审计日志管理',
    }));
  }, [t]);

  const fetchLogs = useCallback(async () => {
    setLoading(true);
    setListError(null);
    try {
      const params: AdminAuditLogQuery = {
        page,
        size,
      };
      if (filters.userId) {
        const userId = Number(filters.userId);
        if (!Number.isNaN(userId)) params.userId = userId;
      }
      if (filters.action) params.action = filters.action;
      if (filters.dateRange && filters.dateRange.length === 2) {
        params.startDate = filters.dateRange[0].format('YYYY-MM-DD');
        params.endDate = filters.dateRange[1].format('YYYY-MM-DD');
      }

      const pageData = await getAdminAuditLogs(params);
      setLogs(pageData.records);
      setTotal(pageData.total);
    } catch (err) {
      logger.error(
        'Failed to fetch audit logs',
        err instanceof Error ? err : undefined,
      );
      const msg = t('admin.auditLog.fetchFailed', { defaultValue: '获取审计日志失败' });
      setListError(msg);
      message.error(msg);
    } finally {
      setLoading(false);
    }
  }, [page, size, filters, t]);

  useEffect(() => {
    fetchLogs();
  }, [fetchLogs]);

  // 切回页面时将持久化的搜索条件回填到表单
  useEffect(() => {
    form.setFieldsValue(filters);
  }, [filters, form]);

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
    fetchLogs();
  }, [fetchLogs]);

  const handleExport = useCallback(async () => {
    setExporting(true);
    try {
      const params: AdminAuditLogQuery = {};
      if (filters.userId) {
        const userId = Number(filters.userId);
        if (!Number.isNaN(userId)) params.userId = userId;
      }
      if (filters.action) params.action = filters.action;
      if (filters.dateRange && filters.dateRange.length === 2) {
        params.startDate = filters.dateRange[0].format('YYYY-MM-DD');
        params.endDate = filters.dateRange[1].format('YYYY-MM-DD');
      }
      await exportAuditLogs(params);
      message.success(
        t('admin.auditLog.exportSuccess', { defaultValue: '审计日志已导出' }),
      );
      if (total > AUDIT_LOG_EXPORT_LIMIT) {
        message.warning(
          t('admin.auditLog.exportTruncated', {
            limit: AUDIT_LOG_EXPORT_LIMIT,
            total,
            defaultValue: `导出数据已截断，仅包含前 ${AUDIT_LOG_EXPORT_LIMIT} 条（共 ${total} 条匹配记录）`,
          }),
        );
      }
    } catch (err) {
      logger.error(
        'Failed to export audit logs',
        err instanceof Error ? err : undefined,
      );
      message.error(
        t('admin.auditLog.exportFailed', { defaultValue: '导出审计日志失败' }),
      );
    } finally {
      setExporting(false);
    }
  }, [filters, total, t]);

  const openDetail = useCallback((record: AdminAuditLogVO) => {
    setDetail(record);
    setDrawerOpen(true);
  }, []);

  const closeDetail = useCallback(() => {
    setDrawerOpen(false);
    setDetail(null);
  }, []);

  const openJsonModal = useCallback((field: 'beforeValue' | 'afterValue') => {
    setJsonModalField(field);
    setJsonModalOpen(true);
  }, []);

  const closeJsonModal = useCallback(() => {
    setJsonModalOpen(false);
  }, []);

  const formatJsonValue = useCallback((value?: string | null) => {
    if (value == null || value === '') return '';
    try {
      return JSON.stringify(JSON.parse(value), null, 2);
    } catch {
      return value;
    }
  }, []);

  const columns = useMemo(
    () => [
      {
        title: t('admin.auditLog.operator', { defaultValue: '操作人' }),
        dataIndex: 'username',
        width: 140,
        render: (_: unknown, record: AdminAuditLogVO) => (
          <Space direction="vertical" size={0}>
            <Text>{formatOperator(record)}</Text>
            {record.userId != null && record.username && (
              <Text type="secondary" style={{ fontSize: 12 }}>
                ID: {record.userId}
              </Text>
            )}
          </Space>
        ),
      },
      {
        title: t('admin.auditLog.action', { defaultValue: '操作类型' }),
        dataIndex: 'action',
        width: 140,
        render: (value: string) => (
          <Tag color={getActionColor(value)}>{value}</Tag>
        ),
      },
      {
        title: t('admin.auditLog.target', { defaultValue: '操作对象' }),
        width: 160,
        render: (_: unknown, record: AdminAuditLogVO) => formatTarget(record),
      },
      {
        title: t('admin.auditLog.detail', { defaultValue: '操作详情' }),
        dataIndex: 'detail',
        ellipsis: true,
        render: (value?: string) => value || '-',
      },
      {
        title: t('admin.auditLog.createdAt', { defaultValue: '操作时间' }),
        dataIndex: 'createdAt',
        width: 170,
        render: (value: string) =>
          value ? dayjs(value).format('YYYY-MM-DD HH:mm:ss') : '-',
      },
      {
        title: t('admin.auditLog.status', { defaultValue: '结果状态' }),
        dataIndex: 'status',
        width: 110,
        render: (value?: string) => (
          <Tag color={getStatusColor(value)}>{value || '-'}</Tag>
        ),
      },
      {
        title: t('admin.auditLog.ipAddress', { defaultValue: 'IP地址' }),
        dataIndex: 'ipAddress',
        width: 130,
        render: (value?: string) => value || '-',
      },
      {
        title: t('admin.auditLog.operation', { defaultValue: '操作' }),
        key: 'action',
        width: 90,
        fixed: 'right' as const,
        render: (_: unknown, record: AdminAuditLogVO) => (
          <Button
            type="text"
            size="small"
            icon={<EyeOutlined />}
            onClick={() => openDetail(record)}
          >
            {t('admin.auditLog.view', { defaultValue: '查看' })}
          </Button>
        ),
      },
    ],
    [openDetail, formatOperator, t],
  );

  return (
    <div
      className={styles.page}
      role="region"
      aria-label={t('admin.auditLog.title', { defaultValue: '审计日志' })}
    >
      <AdminPageHeader
        icon={<SafetyCertificateOutlined aria-hidden="true" />}
        title={t('admin.auditLog.title', { defaultValue: '审计日志' })}
        subtitle={t('admin.auditLog.subtitle', {
          defaultValue: '查询与追踪管理员及用户的操作记录',
        })}
        eyebrow={t('admin.auditLog.eyebrow', { defaultValue: 'Audit Trail' })}
        extra={
          <Space>
            <Button
              icon={<DownloadOutlined />}
              onClick={handleExport}
              loading={exporting}
            >
              {t('admin.auditLog.export', { defaultValue: '导出 CSV' })}
            </Button>
            <Button icon={<ReloadOutlined />} onClick={handleRefresh} loading={loading}>
              {t('admin.refresh', { defaultValue: '刷新' })}
            </Button>
          </Space>
        }
      />

      <Card
        className={styles.auditCard}
        title={
          <Space>
            <SafetyCertificateOutlined style={{ color: '#4F46E5' }} aria-hidden="true" />
            {t('admin.auditLog.list', { defaultValue: '日志列表' })}
          </Space>
        }
      >
        <Form
          form={form}
          layout="inline"
          onFinish={handleSearch}
          className={styles.filterForm}
        >
          <Form.Item
            name="userId"
            label={t('admin.auditLog.userId', { defaultValue: '用户ID' })}
          >
            <Input
              type="number"
              placeholder={t('admin.auditLog.userIdPlaceholder', {
                defaultValue: '输入用户ID',
              })}
              allowClear
              style={{ minWidth: 120 }}
            />
          </Form.Item>
          <Form.Item
            name="action"
            label={t('admin.auditLog.action', { defaultValue: '操作类型' })}
          >
            <Input
              placeholder={t('admin.auditLog.actionPlaceholder', {
                defaultValue: '输入操作类型',
              })}
              allowClear
              style={{ minWidth: 140 }}
            />
          </Form.Item>
          <Form.Item
            name="dateRange"
            label={t('admin.auditLog.dateRange', { defaultValue: '操作时间' })}
          >
            <RangePicker allowClear />
          </Form.Item>
          <Form.Item>
            <Space>
              <Button type="primary" htmlType="submit" loading={loading}>
                {t('admin.search', { defaultValue: '查询' })}
              </Button>
              <Button onClick={handleReset}>
                {t('admin.reset', { defaultValue: '重置' })}
              </Button>
            </Space>
          </Form.Item>
        </Form>

        {listError && (
          <Alert
            type="error"
            message={listError}
            action={
              <Button size="small" onClick={fetchLogs} loading={loading}>
                {t('common.retry', { defaultValue: '重试' })}
              </Button>
            }
            style={{ marginBottom: 16 }}
          />
        )}
        {loading && logs.length === 0 ? (
          <LoadingSpinner tip={t('common.loading', { defaultValue: '加载中...' })} />
        ) : (
          <Table<AdminAuditLogVO>
            dataSource={logs}
            rowKey="id"
            columns={columns}
            size="small"
            loading={loading}
            scroll={{ x: 1000 }}
            locale={{
              emptyText: (
                <Empty description={t('admin.auditLog.empty', { defaultValue: '暂无审计日志' })} />
              ),
            }}
            pagination={{
              current: page,
              pageSize: size,
              total,
              showSizeChanger: true,
              pageSizeOptions: [10, 20, 50],
              showTotal: (pageTotal) =>
                t('admin.auditLog.total', {
                  total: pageTotal,
                  defaultValue: `共 ${pageTotal} 条`,
                }) as string,
              onChange: (p, ps) => {
                setPage(p);
                if (ps) setSize(ps);
              },
              itemRender: pageItemRender,
            }}
          />
        )}
      </Card>

      <Drawer
        title={
          <Space>
            <FileSearchOutlined />
            {t('admin.auditLog.detailTitle', { defaultValue: '日志详情' })}
            {detail && <Tag color={getActionColor(detail.action)}>{detail.action}</Tag>}
          </Space>
        }
        width={720}
        open={drawerOpen}
        onClose={closeDetail}
      >
        {!detail ? (
          <EmptyState
            title={t('common.noData', { defaultValue: '暂无数据' })}
            description={t('admin.auditLog.noDetail', {
              defaultValue: '无法加载日志详情',
            })}
          />
        ) : (
          <Space direction="vertical" style={{ width: '100%' }} size="large">
            <Card size="small" title={t('admin.auditLog.basicInfo', { defaultValue: '基本信息' })}>
              <Descriptions column={2} size="small">
                <Descriptions.Item label={t('admin.auditLog.id', { defaultValue: '日志ID' })}>
                  {detail.id}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.auditLog.operator', { defaultValue: '操作人' })}>
                  {formatOperator(detail)}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.auditLog.userId', { defaultValue: '用户ID' })}>
                  {detail.userId ?? '-'}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.auditLog.action', { defaultValue: '操作类型' })}>
                  <Tag color={getActionColor(detail.action)}>{detail.action}</Tag>
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.auditLog.target', { defaultValue: '操作对象' })}>
                  {formatTarget(detail)}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.auditLog.status', { defaultValue: '结果状态' })}>
                  <Tag color={getStatusColor(detail.status)}>{detail.status || '-'}</Tag>
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.auditLog.ipAddress', { defaultValue: 'IP地址' })}>
                  {detail.ipAddress || '-'}
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.auditLog.createdAt', { defaultValue: '操作时间' })}>
                  {detail.createdAt
                    ? dayjs(detail.createdAt).format('YYYY-MM-DD HH:mm:ss')
                    : '-'}
                </Descriptions.Item>
              </Descriptions>
            </Card>

            <Card size="small" title={t('admin.auditLog.detail', { defaultValue: '操作详情' })}>
              <Text style={{ whiteSpace: 'pre-wrap' }}>
                {detail.detail || t('common.noData', { defaultValue: '暂无数据' })}
              </Text>
            </Card>

            {(detail.beforeValue || detail.afterValue) && (
              <Card
                size="small"
                title={t('admin.auditLog.changeDiff', { defaultValue: '变更对比' })}
              >
                <Space direction="vertical" style={{ width: '100%' }} size="middle">
                  {detail.beforeValue != null && (
                    <div>
                      <Space style={{ justifyContent: 'space-between', width: '100%' }}>
                        <Text type="secondary" strong>
                          {t('admin.auditLog.beforeValue', { defaultValue: '变更前' })}
                        </Text>
                        <Button
                          type="link"
                          size="small"
                          icon={<CodeOutlined />}
                          onClick={() => openJsonModal('beforeValue')}
                        >
                          {t('admin.auditLog.viewJson', { defaultValue: '查看 JSON' })}
                        </Button>
                      </Space>
                      <pre className={styles.diffBlock}>{detail.beforeValue}</pre>
                    </div>
                  )}
                  {detail.afterValue != null && (
                    <div>
                      <Space style={{ justifyContent: 'space-between', width: '100%' }}>
                        <Text type="secondary" strong>
                          {t('admin.auditLog.afterValue', { defaultValue: '变更后' })}
                        </Text>
                        <Button
                          type="link"
                          size="small"
                          icon={<CodeOutlined />}
                          onClick={() => openJsonModal('afterValue')}
                        >
                          {t('admin.auditLog.viewJson', { defaultValue: '查看 JSON' })}
                        </Button>
                      </Space>
                      <pre className={styles.diffBlock}>{detail.afterValue}</pre>
                    </div>
                  )}
                </Space>
              </Card>
            )}
          </Space>
        )}
      </Drawer>

      {/* ── JSON viewer modal ── */}
      <Modal
        title={
          jsonModalField === 'beforeValue'
            ? t('admin.auditLog.beforeValue', { defaultValue: '变更前' })
            : t('admin.auditLog.afterValue', { defaultValue: '变更后' })
        }
        open={jsonModalOpen}
        onCancel={closeJsonModal}
        footer={[
          <Button key="close" onClick={closeJsonModal}>
            {t('common.close', { defaultValue: '关闭' })}
          </Button>,
        ]}
        width={640}
      >
        {detail ? (
          <pre
            style={{
              maxHeight: 480,
              overflow: 'auto',
              background: '#f5f5f5',
              padding: 12,
              borderRadius: 4,
              fontSize: 12,
              margin: 0,
            }}
          >
            {formatJsonValue(detail[jsonModalField]) ||
              t('common.noData', { defaultValue: '暂无数据' })}
          </pre>
        ) : null}
      </Modal>
    </div>
  );
};

export default AuditLogManagement;
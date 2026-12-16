import React, { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Card,
  Table,
  Select,
  Button,
  Tag,
  Space,
  message,
  Modal,
  Form,
  Input,
  Typography,
} from 'antd';
import {
  CheckCircleOutlined,
  CloseCircleOutlined,
  CustomerServiceOutlined,
} from '@ant-design/icons';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import {
  getAfterSalesTickets,
  auditRefund,
  auditChange,
  type AfterSalesTicket,
  type AfterSalesType,
  type AfterSalesStatus,
} from '../../api/admin';
import { logger } from '../../utils/logger';
import LoadingSpinner from '../../components/LoadingSpinner';
import { formatPageTitle } from '../../hooks/useDocumentTitle';

const { Title } = Typography;
const { Option } = Select;
const { TextArea } = Input;

const AfterSalesManagement: React.FC = () => {
  const { t } = useTranslation();

  const [records, setRecords] = useState<AfterSalesTicket[]>([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [size, setSize] = useState(20);
  const [loading, setLoading] = useState(false);
  const [typeFilter, setTypeFilter] = useState<AfterSalesType>('ALL');
  const [statusFilter, setStatusFilter] = useState<AfterSalesStatus>('ALL');

  const [modalOpen, setModalOpen] = useState(false);
  const [modalAction, setModalAction] = useState<'approve' | 'reject' | null>(null);
  const [selectedRecord, setSelectedRecord] = useState<AfterSalesTicket | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [form] = Form.useForm();

  useEffect(() => {
    document.title = formatPageTitle(t('admin.afterSales.pageTitle', { defaultValue: '售后工单管理' }));
  }, [t]);

  const fetchTickets = useCallback(async () => {
    setLoading(true);
    try {
      const data = await getAfterSalesTickets({
        page,
        size,
        type: typeFilter,
        status: statusFilter,
      });
      setRecords(data.records);
      setTotal(data.total);
    } catch (err) {
      logger.error(
        'Failed to fetch after-sales tickets',
        err instanceof Error ? err : undefined,
      );
      message.error(
        t('admin.afterSales.fetchFailed', { defaultValue: '获取售后工单失败' }),
      );
    } finally {
      setLoading(false);
    }
  }, [page, size, typeFilter, statusFilter, t]);

  useEffect(() => {
    fetchTickets();
  }, [fetchTickets]);

  const openAuditModal = useCallback(
    (record: AfterSalesTicket, action: 'approve' | 'reject') => {
      setSelectedRecord(record);
      setModalAction(action);
      form.resetFields();
      setModalOpen(true);
    },
    [form],
  );

  const handleModalCancel = useCallback(() => {
    setModalOpen(false);
    setSelectedRecord(null);
    setModalAction(null);
  }, []);

  const handleAuditSubmit = useCallback(async () => {
    if (!selectedRecord || !modalAction) return;
    try {
      const values = await form.validateFields();
      setSubmitting(true);
      const approved = modalAction === 'approve';
      const auditFn = selectedRecord.type === 'CHANGE' ? auditChange : auditRefund;
      const res = await auditFn(selectedRecord.orderId, {
        approved,
        remark: values.remark || '',
      });
      if ((res as { code?: number })?.code === 200) {
        const typeLabel = getTypeLabel(selectedRecord.type);
        message.success(
          approved
            ? t('admin.afterSales.approveSuccess', {
                defaultValue: '已同意退款申请',
                type: typeLabel,
              })
            : t('admin.afterSales.rejectSuccess', {
                defaultValue: '已拒绝退款申请',
                type: typeLabel,
              }),
        );
        handleModalCancel();
        fetchTickets();
      } else {
        message.error(
          (res as { message?: string })?.message ||
            t('admin.afterSales.auditFailed', { defaultValue: '审核失败' }),
        );
      }
    } catch (err) {
      if (err instanceof Error && err.name !== 'ValidateError') {
        logger.error('Failed to audit refund', err);
        message.error(
          t('admin.afterSales.auditFailed', { defaultValue: '审核失败' }),
        );
      }
    } finally {
      setSubmitting(false);
    }
  }, [selectedRecord, modalAction, form, fetchTickets, handleModalCancel, t]);


  const getTypeLabel = (type: AfterSalesTicket['type']) =>
    type === 'REFUND'
      ? t('admin.afterSales.typeRefund', { defaultValue: '退款' })
      : t('admin.afterSales.typeChange', { defaultValue: '改签' });

  const getStatusColor = (status: AfterSalesTicket['status']) => {
    switch (status) {
      case 'PENDING':
        return 'warning';
      case 'APPROVED':
        return 'success';
      case 'REJECTED':
        return 'error';
      default:
        return 'default';
    }
  };

  const columns = useMemo(
    () => [
      {
        title: t('admin.afterSales.applicant', { defaultValue: '申请人' }),
        dataIndex: 'applicantUsername',
        render: (value: string, record: AfterSalesTicket) => (
          <div>
            <div>{value || '-'}</div>
            {record.applicantEmail && (
              <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                {record.applicantEmail}
              </Typography.Text>
            )}
          </div>
        ),
      },
      {
        title: t('admin.afterSales.orderNo', { defaultValue: '订单号' }),
        dataIndex: 'orderNo',
      },
      {
        title: t('admin.afterSales.type', { defaultValue: '售后类型' }),
        dataIndex: 'type',
        render: (value: AfterSalesTicket['type']) => (
          <Tag color={value === 'REFUND' ? 'blue' : 'purple'}>
            {value === 'REFUND'
              ? t('admin.afterSales.typeRefund', { defaultValue: '退款' })
              : t('admin.afterSales.typeChange', { defaultValue: '改签' })}
          </Tag>
        ),
      },
      {
        title: t('admin.afterSales.applicationTime', { defaultValue: '申请时间' }),
        dataIndex: 'applicationTime',
        render: (value?: string) =>
          value ? dayjs(value).format('YYYY-MM-DD HH:mm') : '-',
      },
      {
        title: t('admin.afterSales.status', { defaultValue: '状态' }),
        dataIndex: 'status',
        render: (value: AfterSalesTicket['status']) => (
          <Tag color={getStatusColor(value)}>{value}</Tag>
        ),
      },
      {
        title: t('admin.afterSales.remark', { defaultValue: '处理结果/备注' }),
        dataIndex: 'remark',
        render: (value?: string) => value || '-',
      },
      {
        title: t('admin.afterSales.operation', { defaultValue: '操作' }),
        render: (_: unknown, record: AfterSalesTicket) =>
          record.status === 'PENDING' ? (
            <Space>
              <Button
                type="link"
                size="small"
                icon={<CheckCircleOutlined />}
                onClick={() => openAuditModal(record, 'approve')}
              >
                {t('admin.afterSales.approve', { defaultValue: '同意' })}
              </Button>
              <Button
                type="link"
                size="small"
                danger
                icon={<CloseCircleOutlined />}
                onClick={() => openAuditModal(record, 'reject')}
              >
                {t('admin.afterSales.reject', { defaultValue: '拒绝' })}
              </Button>
            </Space>
          ) : (
            '-'
          ),
      },
    ],
    [t, openAuditModal],
  );

  return (
    <div style={{ maxWidth: 1280, margin: '0 auto', padding: '24px 16px' }}>
      <Title level={3} style={{ marginBottom: 16 }}>
        <CustomerServiceOutlined style={{ marginRight: 8, color: '#4F46E5' }} />
        {t('admin.afterSales.title', { defaultValue: '售后工单' })}
      </Title>

      <Card
        title={t('admin.afterSales.listTitle', { defaultValue: '工单列表' })}
        extra={
          <Space>
            <Select<AfterSalesType>
              value={typeFilter}
              style={{ width: 120 }}
              onChange={(value) => {
                setTypeFilter(value);
                setPage(1);
              }}
            >
              <Option value="ALL">
                {t('admin.afterSales.typeAll', { defaultValue: '全部类型' })}
              </Option>
              <Option value="REFUND">
                {t('admin.afterSales.typeRefund', { defaultValue: '退款' })}
              </Option>
              <Option value="CHANGE">
                {t('admin.afterSales.typeChange', { defaultValue: '改签' })}
              </Option>
            </Select>
            <Select<AfterSalesStatus>
              value={statusFilter}
              style={{ width: 120 }}
              onChange={(value) => {
                setStatusFilter(value);
                setPage(1);
              }}
            >
              <Option value="ALL">
                {t('admin.afterSales.statusAll', { defaultValue: '全部状态' })}
              </Option>
              <Option value="PENDING">
                {t('admin.afterSales.statusPending', { defaultValue: '待处理' })}
              </Option>
              <Option value="APPROVED">
                {t('admin.afterSales.statusApproved', {
                  defaultValue: '已通过',
                })}
              </Option>
              <Option value="REJECTED">
                {t('admin.afterSales.statusRejected', {
                  defaultValue: '已拒绝',
                })}
              </Option>
            </Select>
          </Space>
        }
      >
        {loading && records.length === 0 ? (
          <LoadingSpinner
            tip={t('common.loading', { defaultValue: '加载中...' })}
          />
        ) : (
          <Table<AfterSalesTicket>
            rowKey="id"
            dataSource={records}
            columns={columns}
            loading={loading}
            size="small"
            pagination={{
              current: page,
              pageSize: size,
              total,
              showSizeChanger: true,
              pageSizeOptions: [10, 20, 50],
              onChange: (p, ps) => {
                setPage(p);
                if (ps) setSize(ps);
              },
            }}
          />
        )}
      </Card>

      <Modal
        open={modalOpen}
        title={
          modalAction === 'approve'
            ? t('admin.afterSales.approveTitle', {
                defaultValue: '同意退款申请',
              })
            : t('admin.afterSales.rejectTitle', {
                defaultValue: '拒绝退款申请',
              })
        }
        onCancel={handleModalCancel}
        onOk={handleAuditSubmit}
        confirmLoading={submitting}
        okText={
          modalAction === 'approve'
            ? t('admin.afterSales.confirmApprove', {
                defaultValue: '确认同意',
              })
            : t('admin.afterSales.confirmReject', {
                defaultValue: '确认拒绝',
              })
        }
        cancelText={t('common.cancel', { defaultValue: '取消' })}
      >
        <Form form={form} layout="vertical">
          <Form.Item
            name="remark"
            label={t('admin.afterSales.remarkLabel', { defaultValue: '备注' })}
            rules={[
              {
                required: modalAction === 'reject',
                message: t('admin.afterSales.rejectRemarkRequired', {
                  defaultValue: '请填写拒绝原因',
                }),
              },
            ]}
          >
            <TextArea
              rows={3}
              placeholder={
                modalAction === 'approve'
                  ? t('admin.afterSales.approveRemarkPlaceholder', {
                      defaultValue: '可选：填写备注',
                    })
                  : t('admin.afterSales.rejectRemarkPlaceholder', {
                      defaultValue: '请填写拒绝原因',
                    })
              }
              maxLength={500}
              showCount
            />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
};

export default AfterSalesManagement;

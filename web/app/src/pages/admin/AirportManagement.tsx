import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Card, Table, Form, Input, Button, Modal, Tag, Space, Typography, message,
} from 'antd';
import {
  EnvironmentOutlined, PlusOutlined, ReloadOutlined, EditOutlined, DeleteOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import {
  getAdminAirports, createAdminAirport, updateAdminAirport,
  deleteAdminAirport, getAirportRelatedFlights,
  type AdminAirportVO,
} from '../../api/admin';
import { logger } from '../../utils/logger';
import { useEntityLocalization } from '../../hooks/useEntityLocalization';
import LoadingSpinner from '../../components/LoadingSpinner';
import { pageItemRender } from '../../utils/pagination';
import AdminPageHeader from '../../components/AdminPageHeader';
import styles from './AirportManagement.module.css';
import { formatPageTitle } from '../../hooks/useDocumentTitle';

const { Text } = Typography;

interface AirportFormValues {
  code: string;
  name: string;
  city: string;
}

const AirportManagement: React.FC = () => {
  const { t } = useTranslation();
  const { cityName, airportName } = useEntityLocalization();
  const [loading, setLoading] = useState(true);
  const [data, setData] = useState<AdminAirportVO[]>([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const [keyword, setKeyword] = useState('');
  const [searchText, setSearchText] = useState('');

  // Create / Edit modal
  const [modalOpen, setModalOpen] = useState(false);
  const [editingAirport, setEditingAirport] = useState<AdminAirportVO | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [form] = Form.useForm<AirportFormValues>();

  // Delete
  const [deleting, setDeleting] = useState(false);
  const [deleteCheckOpen, setDeleteCheckOpen] = useState(false);
  const [deleteTarget, setDeleteTarget] = useState<AdminAirportVO | null>(null);
  const [relatedFlightCount, setRelatedFlightCount] = useState(0);
  const [checkingFlights, setCheckingFlights] = useState(false);
  const abortControllerRef = useRef<AbortController | null>(null);

  const fetchData = useCallback(async (p: number, ps: number, kw: string) => {
    setLoading(true);
    try {
      const res = await getAdminAirports({ keyword: kw || undefined, page: p, size: ps });
      setData(res.records);
      setTotal(res.total);
    } catch (err) {
      logger.error('Failed to fetch airports', err instanceof Error ? err : undefined);
      message.error(t('admin.airport.loadError'));
    } finally {
      setLoading(false);
    }
  }, [t]);

  useEffect(() => {
    document.title = formatPageTitle(t('admin.airport.title'));
    fetchData(1, pageSize, '');
  }, []);

  const handleSearch = () => {
    setPage(1);
    fetchData(1, pageSize, searchText.trim());
    setKeyword(searchText.trim());
  };

  const handlePageChange = (p: number, ps: number) => {
    setPage(p);
    setPageSize(ps);
    fetchData(p, ps, keyword);
  };

  // ── Create ──
  const openCreate = () => {
    setEditingAirport(null);
    form.resetFields();
    setModalOpen(true);
  };

  // ── Edit ──
  const openEdit = (record: AdminAirportVO) => {
    setEditingAirport(record);
    form.setFieldsValue({ code: record.code, name: record.name, city: record.city || '' });
    setModalOpen(true);
  };

  const handleSubmit = async () => {
    try {
      const values = await form.validateFields();
      setSubmitting(true);
      if (editingAirport) {
        await updateAdminAirport(editingAirport.id, values);
        message.success(t('admin.airport.updateSuccess'));
      } else {
        await createAdminAirport(values);
        message.success(t('admin.airport.createSuccess'));
      }
      setModalOpen(false);
      fetchData(page, pageSize, keyword);
    } catch (err) {
      if (err && typeof err === 'object' && 'errorFields' in err) return; // form validation
      const msg = (err as { response?: { data?: { message?: string } } })?.response?.data?.message;
      message.error(msg || t('admin.airport.saveError'));
    } finally {
      setSubmitting(false);
    }
  };

  // ── Delete with relationship check ──
  const openDeleteCheck = async (record: AdminAirportVO) => {
    setRelatedFlightCount(0);
    setDeleteTarget(record);
    setDeleteCheckOpen(true);
    setCheckingFlights(true);
    if (abortControllerRef.current) {
      abortControllerRef.current.abort();
    }
    const controller = new AbortController();
    abortControllerRef.current = controller;
    try {
      const res = await getAirportRelatedFlights(record.id, controller.signal);
      if (!controller.signal.aborted) {
        setRelatedFlightCount(res.count);
      }
    } catch (err: unknown) {
      const e = err as { name?: string } | null | undefined;
      if (controller.signal.aborted || e?.name === 'AbortError') return;
      setRelatedFlightCount(0);
    } finally {
      if (!controller.signal.aborted) {
        setCheckingFlights(false);
      }
    }
  };

  const handleDelete = async () => {
    if (!deleteTarget) return;
    setDeleting(true);
    try {
      await deleteAdminAirport(deleteTarget.id);
      message.success(t('admin.airport.deleteSuccess'));
      setDeleteCheckOpen(false);
      fetchData(page, pageSize, keyword);
    } catch (err) {
      const msg = (err as { response?: { data?: { message?: string } } })?.response?.data?.message;
      message.error(msg || t('admin.airport.deleteError'));
    } finally {
      setDeleting(false);
    }
  };

  const columns = useMemo(() => [
    {
      title: t('admin.airport.code'),
      dataIndex: 'code',
      width: 120,
      render: (v: string) => <Tag color="blue">{v}</Tag>,
    },
    {
      title: t('admin.airport.name'),
      dataIndex: 'name',
      ellipsis: true,
      render: (_: string, r: AdminAirportVO) => airportName(r.code, r.name),
    },
    {
      title: t('admin.airport.city'),
      dataIndex: 'city',
      width: 180,
      render: (v: string) => cityName(v) || <Text type="secondary">-</Text>,
    },
    {
      title: t('admin.airport.createdAt'),
      dataIndex: 'createdAt',
      width: 180,
      render: (v: string) => v || '-',
    },
    {
      title: t('admin.airport.actions'),
      width: 160,
      render: (_: unknown, record: AdminAirportVO) => (
        <Space>
          <Button type="link" size="small" icon={<EditOutlined />} onClick={() => openEdit(record)}>
            {t('common.edit')}
          </Button>
          <Button type="link" danger size="small" icon={<DeleteOutlined />} onClick={() => openDeleteCheck(record)}>
            {t('common.delete')}
          </Button>
        </Space>
      ),
    },
  ], [t, cityName, airportName]);

  return (
    <div className={styles.page}>
      <AdminPageHeader
        title={t('admin.airport.title')}
        subtitle={t('admin.airport.subtitle', { defaultValue: '机场三字码、城市与时区档案' })}
        icon={<EnvironmentOutlined aria-hidden="true" />}
      />
      <Card
        title={
          <Space>
            <EnvironmentOutlined style={{ color: '#4F46E5' }} />
            {t('admin.airport.title')}
          </Space>
        }
        extra={
          <Space>
            <Input.Search
              placeholder={t('admin.airport.searchPlaceholder')}
              value={searchText}
              onChange={e => setSearchText(e.target.value)}
              onSearch={handleSearch}
              style={{ width: 260 }}
              allowClear
            />
            <Button icon={<ReloadOutlined />} onClick={() => { setSearchText(''); setKeyword(''); setPage(1); fetchData(1, pageSize, ''); }}>
              {t('common.refresh')}
            </Button>
            <Button type="primary" icon={<PlusOutlined />} onClick={openCreate}>
              {t('admin.airport.add')}
            </Button>
          </Space>
        }
      >
        <Table
          dataSource={data}
          columns={columns}
          rowKey="id"
          loading={loading}
          pagination={{
            current: page,
            pageSize,
            total,
            showSizeChanger: true,
            showTotal: (t2) => t('admin.airport.totalRecords', { count: t2 }),
            onChange: handlePageChange,
            itemRender: pageItemRender,
          }}
          size="middle"
          locale={{ emptyText: t('admin.airport.noData') }}
        />
      </Card>

      {/* Create / Edit Modal */}
      <Modal
        title={editingAirport ? t('admin.airport.edit') : t('admin.airport.add')}
        open={modalOpen}
        onOk={handleSubmit}
        onCancel={() => setModalOpen(false)}
        confirmLoading={submitting}
        destroyOnClose
      >
        <Form form={form} layout="vertical" style={{ marginTop: 16 }}>
          <Form.Item
            name="code"
            label={t('admin.airport.code')}
            rules={[
              { required: true, message: t('admin.airport.codeRequired') },
              { pattern: /^[A-Za-z]{3}$/, message: t('admin.airport.codeFormat') },
            ]}
          >
            <Input
              placeholder={t('admin.airport.codePlaceholder')}
              maxLength={3}
              style={{ textTransform: 'uppercase' }}
              onChange={e => form.setFieldValue('code', e.target.value.toUpperCase())}
            />
          </Form.Item>
          <Form.Item
            name="name"
            label={t('admin.airport.name')}
            rules={[{ required: true, message: t('admin.airport.nameRequired') }]}
          >
            <Input placeholder={t('admin.airport.namePlaceholder')} />
          </Form.Item>
          <Form.Item name="city" label={t('admin.airport.city')}>
            <Input placeholder={t('admin.airport.cityPlaceholder')} />
          </Form.Item>
        </Form>
      </Modal>

      {/* Delete Confirmation with relationship check */}
      <Modal
        title={t('admin.airport.deleteConfirmTitle')}
        open={deleteCheckOpen}
        onOk={handleDelete}
        onCancel={() => setDeleteCheckOpen(false)}
        confirmLoading={deleting}
        okButtonProps={{ danger: true, disabled: relatedFlightCount > 0 || checkingFlights }}
        okText={relatedFlightCount > 0 && !checkingFlights ? t('admin.airport.cannotDelete') : t('common.delete')}
      >
        {deleteTarget && (
          <div style={{ marginBottom: 16 }}>
            <Text>
              {t('admin.airport.deleteConfirmMsg', { code: deleteTarget.code, name: deleteTarget.name })}
            </Text>
          </div>
        )}
        {checkingFlights ? (
          <LoadingSpinner tip={t('admin.airport.checkingFlights')} />
        ) : relatedFlightCount > 0 ? (
          <div style={{ background: '#FFF2F0', border: '1px solid #FFCCC7', borderRadius: 8, padding: 12 }}>
            <Text type="danger">
              {t('admin.airport.hasRelatedFlights', { count: relatedFlightCount })}
            </Text>
          </div>
        ) : (
          <Text type="secondary">{t('admin.airport.safeToDelete')}</Text>
        )}
      </Modal>
    </div>
  );
};

export default AirportManagement;
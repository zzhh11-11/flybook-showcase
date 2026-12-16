import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { Card, Table, Button, Space, Modal, Form, Input, Select, InputNumber, Tag, message, Typography, Popconfirm, Switch } from 'antd';
import { NodeIndexOutlined, PlusOutlined, ReloadOutlined, EditOutlined, DeleteOutlined, SaveOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useDocumentTitle } from '../../hooks/useDocumentTitle';
import { getAdminRoutes, createAdminRoute, updateAdminRoute, updateAdminRouteStatus, updateAdminRoutePriority, deleteAdminRoute, type AdminRouteVO } from '../../api/admin';
import { pageItemRender } from '../../utils/pagination';
import styles from './RouteManagement.module.css';

const { Text } = Typography;

interface RouteFormValues {
  fromCode: string;
  toCode: string;
  enabled: boolean;
  dailyMinFlights: number;
  priority: number;
}

interface RouteFilters {
  fromCode: string;
  toCode: string;
  enabled: 'all' | 'enabled' | 'disabled';
  keyword: string;
}

const EMPTY_FILTERS: RouteFilters = { fromCode: '', toCode: '', enabled: 'all', keyword: '' };

const sourceTag = (s: string) => (s === 'SEED' ? 'blue' : s === 'MANUAL' ? 'green' : 'default');

const PriorityEditor: React.FC<{ value: number; label?: string; saving: boolean; onSave: (v: number) => void }> = ({ value, label, saving, onSave }) => {
  const { t } = useTranslation();
  const [val, setVal] = useState<number>(value);
  useEffect(() => { setVal(value); }, [value]);
  return (
    <Space>
      <InputNumber
        min={0}
        value={val}
        onChange={(v) => setVal(typeof v === 'number' ? v : 0)}
        size="small"
        style={{ width: 80 }}
        aria-label={label}
      />
      <Button size="small" icon={<SaveOutlined />} disabled={val === value} loading={saving} onClick={() => onSave(val)}>
        {t('common.save')}
      </Button>
    </Space>
  );
};

const RouteManagement: React.FC = () => {
  // DEFECT D-12: 本页此前完全没有设置 document.title，浏览器标签停留在默认标题。
  useDocumentTitle('admin.routeManagement', '航线管理');
  const { t } = useTranslation();
  const [data, setData] = useState<AdminRouteVO[]>([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const [filters, setFilters] = useState<RouteFilters>(EMPTY_FILTERS);
  const [loading, setLoading] = useState(true);
  const [modalOpen, setModalOpen] = useState(false);
  const [editing, setEditing] = useState<AdminRouteVO | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [togglingId, setTogglingId] = useState<number | null>(null);
  const [savingPriorityId, setSavingPriorityId] = useState<number | null>(null);
  const [form] = Form.useForm<RouteFormValues>();

  useEffect(() => { fetchData(1, pageSize, EMPTY_FILTERS); }, []);

  const sourceLabel = (s: AdminRouteVO['source']) =>
    s === 'SEED' ? t('admin.routeMgmt.sourceSEED') : s === 'MANUAL' ? t('admin.routeMgmt.sourceMANUAL') : t('admin.routeMgmt.sourceNO_DIRECT');

  const fetchData = useCallback(async (p: number, ps: number, f: RouteFilters) => {
    setLoading(true);
    try {
      const res = await getAdminRoutes({
        page: p, size: ps,
        fromCode: f.fromCode.trim().toUpperCase() || undefined,
        toCode: f.toCode.trim().toUpperCase() || undefined,
        enabled: f.enabled === 'all' ? undefined : f.enabled === 'enabled',
        keyword: f.keyword.trim() || undefined,
      });
      setData(res.records); setTotal(res.total);
    } catch { message.error(t('admin.routeMgmt.loadFailed')); }
    finally { setLoading(false); }
  }, [t]);

  const handleSearch = () => {
    setPage(1);
    fetchData(1, pageSize, filters);
  };

  const handleReset = () => {
    setFilters(EMPTY_FILTERS);
    setPage(1);
    fetchData(1, pageSize, EMPTY_FILTERS);
  };

  const handleToggle = async (r: AdminRouteVO, checked: boolean) => {
    setTogglingId(r.id);
    try {
      await updateAdminRouteStatus(r.id, checked);
      message.success(t('admin.routeMgmt.statusUpdated'));
      fetchData(page, pageSize, filters);
    } catch (err: unknown) {
      const e = err as { response?: { data?: { message?: string } }; message?: string } | null | undefined;
      message.error(e?.response?.data?.message || e?.message || t('admin.routeMgmt.statusUpdateFailed'));
    }
    finally { setTogglingId(null); }
  };

  const handlePrioritySave = async (r: AdminRouteVO, v: number) => {
    setSavingPriorityId(r.id);
    try {
      await updateAdminRoutePriority(r.id, v);
      message.success(t('admin.routeMgmt.priorityUpdated'));
      fetchData(page, pageSize, filters);
    } catch (err: unknown) {
      const e = err as { response?: { data?: { message?: string } }; message?: string } | null | undefined;
      message.error(e?.response?.data?.message || e?.message || t('admin.routeMgmt.priorityUpdateFailed'));
    }
    finally { setSavingPriorityId(null); }
  };

  const openCreate = () => {
    setEditing(null);
    form.resetFields();
    form.setFieldsValue({ fromCode: '', toCode: '', enabled: true, dailyMinFlights: 0, priority: 0 });
    setModalOpen(true);
  };

  const openEdit = (r: AdminRouteVO) => {
    setEditing(r);
    form.setFieldsValue({ fromCode: r.fromCode, toCode: r.toCode, enabled: r.enabled, dailyMinFlights: r.dailyMinFlights, priority: r.priority });
    setModalOpen(true);
  };

  const handleSubmit = async () => {
    try {
      const values = await form.validateFields();
      setSubmitting(true);
      if (editing) {
        await updateAdminRoute(editing.id, { enabled: values.enabled, dailyMinFlights: values.dailyMinFlights, priority: values.priority });
        message.success(t('admin.routeMgmt.updated'));
      } else {
        await createAdminRoute({
          fromCode: values.fromCode.trim().toUpperCase(),
          toCode: values.toCode.trim().toUpperCase(),
          enabled: values.enabled,
          dailyMinFlights: values.dailyMinFlights,
          priority: values.priority,
        });
        message.success(t('admin.routeMgmt.created'));
      }
      setModalOpen(false);
      fetchData(page, pageSize, filters);
    } catch (err: unknown) {
      const e = err as { errorFields?: unknown; response?: { data?: { message?: string } }; message?: string } | null | undefined;
      if (e?.errorFields) return; // form validation error, not a backend error
      const msg = e?.response?.data?.message || e?.message || t('admin.routeMgmt.saveFailed');
      message.error(msg);
    }
    finally { setSubmitting(false); }
  };

  const handleDelete = async (r: AdminRouteVO) => {
    try {
      await deleteAdminRoute(r.id);
      message.success(t('admin.routeMgmt.deleted'));
      fetchData(page, pageSize, filters);
    } catch (err: unknown) {
      const e = err as { response?: { data?: { message?: string } }; message?: string } | null | undefined;
      const msg = e?.response?.data?.message || e?.message || t('admin.routeMgmt.deleteFailed');
      message.error(msg);
    }
  };

  const cols = useMemo(() => [
    {
      title: t('admin.routeMgmt.route'), width: 170,
      render: (_: unknown, r: AdminRouteVO) => (
        <Space>
          <Tag color="blue">{r.fromCode}</Tag>
          <span>→</span>
          <Tag color="blue">{r.toCode}</Tag>
        </Space>
      ),
    },
    {
      title: t('admin.routeMgmt.enabled'), dataIndex: 'enabled', width: 90,
      render: (v: boolean, r: AdminRouteVO) => (
        <Switch
          checked={v}
          loading={togglingId === r.id}
          aria-label={t('admin.routeMgmt.enabledAria', {
            route: `${r.fromCode}-${r.toCode}`,
            defaultValue: `启用航线 ${r.fromCode}-${r.toCode}`,
          })}
          onChange={(checked) => handleToggle(r, checked)}
        />
      ),
    },
    {
      title: t('admin.routeMgmt.dailyMinFlights'), dataIndex: 'dailyMinFlights', width: 130,
      render: (v: number) => (v === 0 ? <Tag>{t('admin.routeMgmt.globalDefault')}</Tag> : <Text>{v}</Text>),
    },
    {
      title: t('admin.routeMgmt.priority'), dataIndex: 'priority', width: 170,
      render: (_: unknown, r: AdminRouteVO) => (
        <PriorityEditor
          value={r.priority}
          label={t('admin.routeMgmt.priorityAria', {
            route: `${r.fromCode}-${r.toCode}`,
            defaultValue: `航线 ${r.fromCode}-${r.toCode} 的优先级`,
          })}
          saving={savingPriorityId === r.id}
          onSave={(v) => handlePrioritySave(r, v)}
        />
      ),
    },
    {
      title: t('admin.routeMgmt.source'), dataIndex: 'source', width: 110,
      render: (v: AdminRouteVO['source']) => <Tag color={sourceTag(v)}>{sourceLabel(v)}</Tag>,
    },
    {
      title: t('admin.routeMgmt.actions'), width: 170,
      render: (_: unknown, r: AdminRouteVO) => (
        <Space>
          <Button size="small" icon={<EditOutlined />} onClick={() => openEdit(r)}>{t('common.edit')}</Button>
          <Popconfirm
            title={t('admin.routeMgmt.deleteConfirm')}
            description={t('admin.routeMgmt.deleteHint')}
            okButtonProps={{ danger: true }}
            onConfirm={() => handleDelete(r)}
          >
            <Button size="small" danger icon={<DeleteOutlined />}>{t('common.delete')}</Button>
          </Popconfirm>
        </Space>
      ),
    },
  ], [t, page, pageSize, filters, togglingId, savingPriorityId]);

  return (
    <div className={styles.page}>
      <Card title={<Space><NodeIndexOutlined style={{ color: '#4F46E5' }} />{t('admin.routeMgmt.title')}</Space>}
        extra={<Button type="primary" icon={<PlusOutlined />} onClick={openCreate}>{t('admin.routeMgmt.add')}</Button>}>
        <Typography.Text type="secondary" style={{ display: 'block', marginBottom: 16 }}>
          {t('admin.routeMgmt.subtitle')}
        </Typography.Text>

        <Space wrap style={{ marginBottom: 16 }}>
          <Input
            placeholder={t('admin.routeMgmt.fromPlaceholder')}
            value={filters.fromCode}
            onChange={(e) => setFilters((f) => ({ ...f, fromCode: e.target.value.toUpperCase() }))}
            maxLength={3} style={{ width: 120 }} allowClear
          />
          <Input
            placeholder={t('admin.routeMgmt.toPlaceholder')}
            value={filters.toCode}
            onChange={(e) => setFilters((f) => ({ ...f, toCode: e.target.value.toUpperCase() }))}
            maxLength={3} style={{ width: 120 }} allowClear
          />
          <Select
            value={filters.enabled}
            onChange={(v) => setFilters((f) => ({ ...f, enabled: v }))}
            style={{ width: 100 }}
            aria-label={t('admin.routeMgmt.filterStatusAria', { defaultValue: '按启用状态筛选' })}
            options={[
              { value: 'all', label: t('admin.routeMgmt.filterAll') },
              { value: 'enabled', label: t('admin.routeMgmt.filterEnabled') },
              { value: 'disabled', label: t('admin.routeMgmt.filterDisabled') },
            ]}
          />
          <Input.Search
            placeholder={t('admin.routeMgmt.keywordPlaceholder')}
            value={filters.keyword}
            onChange={(e) => setFilters((f) => ({ ...f, keyword: e.target.value }))}
            onSearch={handleSearch}
            style={{ width: 220 }} allowClear
          />
          <Button icon={<ReloadOutlined />} onClick={handleReset}>{t('common.reset')}</Button>
        </Space>

        <Table dataSource={data} columns={cols} rowKey="id" loading={loading}
          pagination={{ current: page, pageSize, total, showSizeChanger: true, itemRender: pageItemRender, onChange: (p, ps) => { setPage(p); setPageSize(ps); fetchData(p, ps, filters); } }}
          size="middle" />
      </Card>

      <Modal title={editing ? t('admin.routeMgmt.edit') : t('admin.routeMgmt.add')} open={modalOpen} onOk={handleSubmit}
        onCancel={() => setModalOpen(false)} confirmLoading={submitting} destroyOnClose width={560}>
        <Form form={form} layout="vertical" style={{ marginTop: 16 }}>
          <Form.Item name="fromCode" label={t('admin.routeMgmt.fromCode')} normalize={(v: string) => (v || '').toUpperCase()} rules={[
            { required: true },
            { pattern: /^[A-Z]{3}$/, message: t('admin.routeMgmt.codeFormat') },
          ]}>
            <Input maxLength={3} placeholder={t('admin.routeMgmt.codePlaceholder')} disabled={!!editing} style={{ textTransform: 'uppercase' }} />
          </Form.Item>
          <Form.Item name="toCode" label={t('admin.routeMgmt.toCode')} normalize={(v: string) => (v || '').toUpperCase()} rules={[
            { required: true },
            { pattern: /^[A-Z]{3}$/, message: t('admin.routeMgmt.codeFormat') },
          ]}>
            <Input maxLength={3} placeholder={t('admin.routeMgmt.codePlaceholder')} disabled={!!editing} style={{ textTransform: 'uppercase' }} />
          </Form.Item>
          <Space size="large" style={{ width: '100%' }}>
            <Form.Item name="enabled" label={t('admin.routeMgmt.enabled')} valuePropName="checked">
              <Switch />
            </Form.Item>
            <Form.Item name="dailyMinFlights" label={t('admin.routeMgmt.dailyMinFlights')} extra={t('admin.routeMgmt.dailyMinFlightsHint')}>
              <InputNumber min={0} style={{ width: 140 }} />
            </Form.Item>
            <Form.Item name="priority" label={t('admin.routeMgmt.priority')}>
              <InputNumber min={0} style={{ width: 140 }} />
            </Form.Item>
          </Space>
        </Form>
      </Modal>
    </div>
  );
};

export default RouteManagement;

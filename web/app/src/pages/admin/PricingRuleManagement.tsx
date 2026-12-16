import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { Card, Table, Button, Space, Modal, Form, Input, Select, InputNumber, Tag, message, Typography, Popconfirm, Switch, DatePicker, TimePicker } from 'antd';
import { PercentageOutlined, PlusOutlined, ReloadOutlined, EditOutlined, DeleteOutlined, SaveOutlined, CalculatorOutlined, SearchOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useDocumentTitle } from '../../hooks/useDocumentTitle';
import dayjs, { Dayjs } from 'dayjs';
import {
  getAdminPricingRules,
  createAdminPricingRule,
  updateAdminPricingRule,
  updateAdminPricingRuleStatus,
  updateAdminPricingRulePriority,
  deleteAdminPricingRule,
  previewAdminPricingRule,
  type AdminPricingRuleVO,
  type AdminPricePreviewVO,
  type PricingRuleUpsertPayload,
} from '../../api/admin';
import { pageItemRender } from '../../utils/pagination';
import styles from './PricingRuleManagement.module.css';

const { Text } = Typography;

interface PricingRuleFormValues {
  name: string;
  fromCode?: string;
  toCode?: string;
  adjustPercent: number;
  dateRange?: [Dayjs | null, Dayjs | null] | null;
  priority: number;
  remark?: string;
  enabled: boolean;
}

interface PreviewFormValues {
  fromCode: string;
  toCode: string;
  date: Dayjs;
  depTime?: Dayjs;
  airlineCode?: string;
  aircraftType?: string;
}

interface PricingRuleFilters {
  keyword: string;
  fromCode: string;
  toCode: string;
  enabled: 'all' | 'enabled' | 'disabled';
}

const EMPTY_FILTERS: PricingRuleFilters = { keyword: '', fromCode: '', toCode: '', enabled: 'all' };

const adjustTagColor = (v: number) => (v > 0 ? 'green' : v < 0 ? 'red' : undefined);

const formatAdjust = (v: number) => `${v > 0 ? '+' : ''}${v.toFixed(2)}%`;

const PriorityEditor: React.FC<{ value: number; saving: boolean; onSave: (v: number) => void }> = ({ value, saving, onSave }) => {
  const { t } = useTranslation();
  const [val, setVal] = useState<number>(value);
  useEffect(() => { setVal(value); }, [value]);
  return (
    <Space>
      <InputNumber min={0} value={val} onChange={(v) => setVal(typeof v === 'number' ? v : 0)} size="small" style={{ width: 80 }} />
      <Button size="small" icon={<SaveOutlined />} disabled={val === value} loading={saving} onClick={() => onSave(val)}>
        {t('common.save')}
      </Button>
    </Space>
  );
};

const PricingRuleManagement: React.FC = () => {
  // DEFECT D-12: 本页此前完全没有设置 document.title，浏览器标签停留在默认标题。
  useDocumentTitle('admin.pricingRuleManagement', '定价规则');
  const { t } = useTranslation();
  const [data, setData] = useState<AdminPricingRuleVO[]>([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const [filters, setFilters] = useState<PricingRuleFilters>(EMPTY_FILTERS);
  const [loading, setLoading] = useState(true);
  const [modalOpen, setModalOpen] = useState(false);
  const [editing, setEditing] = useState<AdminPricingRuleVO | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [togglingId, setTogglingId] = useState<number | null>(null);
  const [savingPriorityId, setSavingPriorityId] = useState<number | null>(null);
  const [previewOpen, setPreviewOpen] = useState(false);
  const [previewSubmitting, setPreviewSubmitting] = useState(false);
  const [previewResult, setPreviewResult] = useState<AdminPricePreviewVO | null>(null);
  const [form] = Form.useForm<PricingRuleFormValues>();
  const [previewForm] = Form.useForm<PreviewFormValues>();

  useEffect(() => { fetchData(1, pageSize, EMPTY_FILTERS); }, []);

  const fetchData = useCallback(async (p: number, ps: number, f: PricingRuleFilters) => {
    setLoading(true);
    try {
      const res = await getAdminPricingRules({
        page: p, size: ps,
        fromCode: f.fromCode.trim().toUpperCase() || undefined,
        toCode: f.toCode.trim().toUpperCase() || undefined,
        enabled: f.enabled === 'all' ? undefined : f.enabled === 'enabled',
        keyword: f.keyword.trim() || undefined,
      });
      setData(res.records); setTotal(res.total);
    } catch { message.error(t('admin.pricingRuleMgmt.loadFailed')); }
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

  const handleToggle = async (r: AdminPricingRuleVO, checked: boolean) => {
    setTogglingId(r.id);
    try {
      await updateAdminPricingRuleStatus(r.id, checked);
      message.success(t('admin.pricingRuleMgmt.statusUpdated'));
      fetchData(page, pageSize, filters);
    } catch (err: unknown) {
      const e = err as { response?: { data?: { message?: string } }; message?: string } | null | undefined;
      message.error(e?.response?.data?.message || e?.message || t('admin.pricingRuleMgmt.statusUpdateFailed'));
    }
    finally { setTogglingId(null); }
  };

  const handlePrioritySave = async (r: AdminPricingRuleVO, v: number) => {
    setSavingPriorityId(r.id);
    try {
      try {
        await updateAdminPricingRulePriority(r.id, v);
      } catch {
        // No dedicated priority endpoint in the finalized contract: fall back
        // to the full-replacement update carrying the row's current values.
        await updateAdminPricingRule(r.id, {
          name: r.name,
          fromCode: r.fromCode,
          toCode: r.toCode,
          adjustPercent: r.adjustPercent,
          startDate: r.startDate,
          endDate: r.endDate,
          priority: v,
          enabled: r.enabled,
          remark: r.remark,
        });
      }
      message.success(t('admin.pricingRuleMgmt.priorityUpdated'));
      fetchData(page, pageSize, filters);
    } catch (err: unknown) {
      const e = err as { response?: { data?: { message?: string } }; message?: string } | null | undefined;
      message.error(e?.response?.data?.message || e?.message || t('admin.pricingRuleMgmt.priorityUpdateFailed'));
    }
    finally { setSavingPriorityId(null); }
  };

  const openCreate = () => {
    setEditing(null);
    form.resetFields();
    form.setFieldsValue({ name: '', fromCode: '', toCode: '', adjustPercent: 0, dateRange: undefined, priority: 0, remark: '', enabled: true });
    setModalOpen(true);
  };

  const openEdit = (r: AdminPricingRuleVO) => {
    setEditing(r);
    form.setFieldsValue({
      name: r.name,
      fromCode: r.fromCode || '',
      toCode: r.toCode || '',
      adjustPercent: r.adjustPercent,
      dateRange: r.startDate || r.endDate
        ? [r.startDate ? dayjs(r.startDate) : null, r.endDate ? dayjs(r.endDate) : null]
        : undefined,
      priority: r.priority,
      remark: r.remark || '',
      enabled: r.enabled,
    });
    setModalOpen(true);
  };

  const handleSubmit = async () => {
    try {
      const values = await form.validateFields();
      setSubmitting(true);
      const payload: PricingRuleUpsertPayload = {
        name: values.name.trim(),
        fromCode: values.fromCode?.trim() ? values.fromCode.trim().toUpperCase() : null,
        toCode: values.toCode?.trim() ? values.toCode.trim().toUpperCase() : null,
        adjustPercent: values.adjustPercent,
        startDate: values.dateRange?.[0] ? values.dateRange[0].format('YYYY-MM-DD') : null,
        endDate: values.dateRange?.[1] ? values.dateRange[1].format('YYYY-MM-DD') : null,
        priority: values.priority,
        enabled: values.enabled,
        remark: values.remark?.trim() ? values.remark.trim() : null,
      };
      if (editing) {
        await updateAdminPricingRule(editing.id, payload);
        message.success(t('admin.pricingRuleMgmt.updated'));
      } else {
        await createAdminPricingRule(payload);
        message.success(t('admin.pricingRuleMgmt.created'));
      }
      setModalOpen(false);
      fetchData(page, pageSize, filters);
    } catch (err: unknown) {
      const e = err as { errorFields?: unknown; response?: { data?: { message?: string } }; message?: string } | null | undefined;
      if (e?.errorFields) return; // form validation error, not a backend error
      const msg = e?.response?.data?.message || e?.message || t('admin.pricingRuleMgmt.saveFailed');
      message.error(msg);
    }
    finally { setSubmitting(false); }
  };

  const handleDelete = async (r: AdminPricingRuleVO) => {
    try {
      await deleteAdminPricingRule(r.id);
      message.success(t('admin.pricingRuleMgmt.deleted'));
      fetchData(page, pageSize, filters);
    } catch (err: unknown) {
      const e = err as { response?: { data?: { message?: string } }; message?: string } | null | undefined;
      const msg = e?.response?.data?.message || e?.message || t('admin.pricingRuleMgmt.deleteFailed');
      message.error(msg);
    }
  };

  const openPreview = (r: AdminPricingRuleVO) => {
    setPreviewResult(null);
    previewForm.resetFields();
    previewForm.setFieldsValue({
      fromCode: r.fromCode || '',
      toCode: r.toCode || '',
      date: dayjs(),
      depTime: dayjs().hour(12).minute(0),
    });
    setPreviewOpen(true);
  };

  const handlePreviewSubmit = async () => {
    try {
      const values = await previewForm.validateFields();
      setPreviewSubmitting(true);
      const res = await previewAdminPricingRule({
        fromCode: values.fromCode.trim().toUpperCase(),
        toCode: values.toCode.trim().toUpperCase(),
        date: values.date.format('YYYY-MM-DD'),
        depTime: values.depTime ? values.depTime.format('HH:mm') : undefined,
        airlineCode: values.airlineCode?.trim() ? values.airlineCode.trim().toUpperCase() : undefined,
        aircraftType: values.aircraftType?.trim() || undefined,
      });
      setPreviewResult(res);
    } catch (err: unknown) {
      const e = err as { errorFields?: unknown; response?: { data?: { message?: string } }; message?: string } | null | undefined;
      if (e?.errorFields) return; // form validation error, not a backend error
      message.error(e?.response?.data?.message || e?.message || t('admin.pricingRuleMgmt.previewFailed'));
    }
    finally { setPreviewSubmitting(false); }
  };

  const cols = useMemo(() => [
    {
      title: t('admin.pricingRuleMgmt.name'), dataIndex: 'name', width: 150, ellipsis: true,
    },
    {
      title: t('admin.pricingRuleMgmt.route'), width: 190,
      render: (_: unknown, r: AdminPricingRuleVO) => {
        if (!r.fromCode && !r.toCode) return <Tag>{t('admin.pricingRuleMgmt.global')}</Tag>;
        return (
          <Space>
            <Tag color="blue">{r.fromCode || '*'}</Tag>
            <span>→</span>
            <Tag color="blue">{r.toCode || '*'}</Tag>
          </Space>
        );
      },
    },
    {
      title: t('admin.pricingRuleMgmt.adjustPercent'), dataIndex: 'adjustPercent', width: 110,
      render: (v: number) => <Tag color={adjustTagColor(v)}>{formatAdjust(v)}</Tag>,
    },
    {
      title: t('admin.pricingRuleMgmt.dateWindow'), width: 200,
      render: (_: unknown, r: AdminPricingRuleVO) => {
        if (!r.startDate && !r.endDate) return <Text type="secondary">{t('admin.pricingRuleMgmt.longTerm')}</Text>;
        const start = r.startDate ? r.startDate.slice(0, 10) : '';
        const end = r.endDate ? r.endDate.slice(0, 10) : '';
        return <Text>{start && end ? `${start} ~ ${end}` : start ? `${start} ~` : `~ ${end}`}</Text>;
      },
    },
    {
      title: t('admin.pricingRuleMgmt.priority'), dataIndex: 'priority', width: 180,
      render: (_: unknown, r: AdminPricingRuleVO) => (
        <PriorityEditor value={r.priority} saving={savingPriorityId === r.id} onSave={(v) => handlePrioritySave(r, v)} />
      ),
    },
    {
      title: t('admin.pricingRuleMgmt.enabled'), dataIndex: 'enabled', width: 90,
      render: (v: boolean, r: AdminPricingRuleVO) => (
        <Switch checked={v} loading={togglingId === r.id} onChange={(checked) => handleToggle(r, checked)} />
      ),
    },
    {
      title: t('admin.pricingRuleMgmt.remark'), dataIndex: 'remark', ellipsis: true,
      render: (v: string | null) => <Text type={v ? undefined : 'secondary'}>{v || '-'}</Text>,
    },
    {
      title: t('admin.pricingRuleMgmt.actions'), width: 250,
      render: (_: unknown, r: AdminPricingRuleVO) => (
        <Space>
          <Button size="small" icon={<EditOutlined />} onClick={() => openEdit(r)}>{t('common.edit')}</Button>
          <Button size="small" icon={<CalculatorOutlined />} onClick={() => openPreview(r)}>{t('admin.pricingRuleMgmt.preview')}</Button>
          <Popconfirm
            title={t('admin.pricingRuleMgmt.deleteConfirm')}
            description={t('admin.pricingRuleMgmt.deleteHint')}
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
      <Card title={<Space><PercentageOutlined style={{ color: '#4F46E5' }} />{t('admin.pricingRuleMgmt.title')}</Space>}
        extra={<Button type="primary" icon={<PlusOutlined />} onClick={openCreate}>{t('admin.pricingRuleMgmt.add')}</Button>}>
        <Typography.Text type="secondary" style={{ display: 'block', marginBottom: 8 }}>
          {t('admin.pricingRuleMgmt.subtitle')}
        </Typography.Text>
        <Typography.Text type="warning" style={{ display: 'block', marginBottom: 16 }}>
          {t('admin.pricingRuleMgmt.adjustHint')}
        </Typography.Text>

        <Space wrap style={{ marginBottom: 16 }}>
          <Input
            placeholder={t('admin.pricingRuleMgmt.keywordPlaceholder')}
            value={filters.keyword}
            onChange={(e) => setFilters((f) => ({ ...f, keyword: e.target.value }))}
            style={{ width: 200 }} allowClear
          />
          <Input
            placeholder={t('admin.pricingRuleMgmt.fromPlaceholder')}
            value={filters.fromCode}
            onChange={(e) => setFilters((f) => ({ ...f, fromCode: e.target.value.toUpperCase() }))}
            maxLength={3} style={{ width: 120 }} allowClear
          />
          <Input
            placeholder={t('admin.pricingRuleMgmt.toPlaceholder')}
            value={filters.toCode}
            onChange={(e) => setFilters((f) => ({ ...f, toCode: e.target.value.toUpperCase() }))}
            maxLength={3} style={{ width: 120 }} allowClear
          />
          <Select
            value={filters.enabled}
            onChange={(v) => setFilters((f) => ({ ...f, enabled: v }))}
            style={{ width: 100 }}
            aria-label={t('admin.pricingRuleMgmt.filterStatusAria', { defaultValue: '按启用状态筛选' })}
            options={[
              { value: 'all', label: t('admin.pricingRuleMgmt.filterAll') },
              { value: 'enabled', label: t('admin.pricingRuleMgmt.filterEnabled') },
              { value: 'disabled', label: t('admin.pricingRuleMgmt.filterDisabled') },
            ]}
          />
          {/* The filter inputs and the reset button were already here, and handleSearch was
              already written -- the search button itself was simply never added, so the only
              thing the filter bar could do was clear itself. lint caught it as an unused
              handler; the real defect was a filter panel with no way to filter. */}
          <Button type="primary" icon={<SearchOutlined />} onClick={handleSearch}>
            {t('common.search')}
          </Button>
          <Button icon={<ReloadOutlined />} onClick={handleReset}>{t('common.reset')}</Button>
        </Space>

        <Table dataSource={data} columns={cols} rowKey="id" loading={loading}
          pagination={{ current: page, pageSize, total, showSizeChanger: true, itemRender: pageItemRender, onChange: (p, ps) => { setPage(p); setPageSize(ps); fetchData(p, ps, filters); } }}
          size="middle" />
      </Card>

      <Modal title={editing ? t('admin.pricingRuleMgmt.edit') : t('admin.pricingRuleMgmt.add')} open={modalOpen} onOk={handleSubmit}
        onCancel={() => setModalOpen(false)} confirmLoading={submitting} destroyOnClose width={560}>
        <Form form={form} layout="vertical" style={{ marginTop: 16 }}>
          <Form.Item name="name" label={t('admin.pricingRuleMgmt.name')} rules={[
            { required: true, message: t('admin.pricingRuleMgmt.nameRequired') },
          ]}>
            <Input placeholder={t('admin.pricingRuleMgmt.namePlaceholder')} maxLength={50} />
          </Form.Item>
          <Space size="large" style={{ width: '100%' }}>
            <Form.Item name="fromCode" label={t('admin.pricingRuleMgmt.fromCode')} normalize={(v: string) => (v || '').toUpperCase()} rules={[
              { pattern: /^[A-Z]{3}$/, message: t('admin.pricingRuleMgmt.codeFormat') },
            ]}>
              <Input maxLength={3} placeholder={t('admin.pricingRuleMgmt.wildcardPlaceholder')} allowClear style={{ textTransform: 'uppercase', width: 160 }} />
            </Form.Item>
            <Form.Item name="toCode" label={t('admin.pricingRuleMgmt.toCode')} normalize={(v: string) => (v || '').toUpperCase()} rules={[
              { pattern: /^[A-Z]{3}$/, message: t('admin.pricingRuleMgmt.codeFormat') },
            ]}>
              <Input maxLength={3} placeholder={t('admin.pricingRuleMgmt.wildcardPlaceholder')} allowClear style={{ textTransform: 'uppercase', width: 160 }} />
            </Form.Item>
          </Space>
          <Form.Item name="adjustPercent" label={t('admin.pricingRuleMgmt.adjustPercent')} rules={[
            { required: true, message: t('admin.pricingRuleMgmt.adjustPercentRequired') },
          ]}>
            <InputNumber min={-50} max={50} step={0.5} addonAfter="%" style={{ width: 160 }} />
          </Form.Item>
          <Form.Item name="dateRange" label={t('admin.pricingRuleMgmt.dateWindow')} extra={t('admin.pricingRuleMgmt.dateRangeHint')}>
            <DatePicker.RangePicker allowEmpty={[true, true]} style={{ width: '100%' }} />
          </Form.Item>
          <Space size="large" style={{ width: '100%' }}>
            <Form.Item name="priority" label={t('admin.pricingRuleMgmt.priority')} extra={t('admin.pricingRuleMgmt.priorityHint')}>
              <InputNumber min={0} style={{ width: 140 }} />
            </Form.Item>
            <Form.Item name="enabled" label={t('admin.pricingRuleMgmt.enabled')} valuePropName="checked">
              <Switch />
            </Form.Item>
          </Space>
          <Form.Item name="remark" label={t('admin.pricingRuleMgmt.remark')}>
            <Input placeholder={t('admin.pricingRuleMgmt.remarkPlaceholder')} maxLength={200} />
          </Form.Item>
        </Form>
      </Modal>

      <Modal title={t('admin.pricingRuleMgmt.previewTitle')} open={previewOpen}
        onCancel={() => setPreviewOpen(false)} footer={null} width={560}>
        <Form form={previewForm} layout="vertical" style={{ marginTop: 16 }} onFinish={handlePreviewSubmit}>
          <Space size="large" style={{ width: '100%', flexWrap: 'wrap' }}>
            <Form.Item name="fromCode" label={t('admin.pricingRuleMgmt.fromCode')} normalize={(v: string) => (v || '').toUpperCase()} rules={[
              { required: true },
              { pattern: /^[A-Z]{3}$/, message: t('admin.pricingRuleMgmt.codeFormat') },
            ]}>
              <Input maxLength={3} placeholder={t('admin.pricingRuleMgmt.codePlaceholder')} style={{ textTransform: 'uppercase', width: 120 }} />
            </Form.Item>
            <Form.Item name="toCode" label={t('admin.pricingRuleMgmt.toCode')} normalize={(v: string) => (v || '').toUpperCase()} rules={[
              { required: true },
              { pattern: /^[A-Z]{3}$/, message: t('admin.pricingRuleMgmt.codeFormat') },
            ]}>
              <Input maxLength={3} placeholder={t('admin.pricingRuleMgmt.codePlaceholder')} style={{ textTransform: 'uppercase', width: 120 }} />
            </Form.Item>
            <Form.Item name="date" label={t('admin.pricingRuleMgmt.previewDate')} rules={[
              { required: true, message: t('admin.pricingRuleMgmt.previewDateRequired') },
            ]}>
              <DatePicker style={{ width: 140 }} />
            </Form.Item>
            <Form.Item name="depTime" label={t('admin.pricingRuleMgmt.previewDepTime')}>
              <TimePicker format="HH:mm" minuteStep={5} style={{ width: 100 }} />
            </Form.Item>
          </Space>
          <Space size="large" style={{ width: '100%', flexWrap: 'wrap' }}>
            <Form.Item name="airlineCode" label={t('admin.pricingRuleMgmt.previewAirline')} normalize={(v: string) => (v || '').toUpperCase()}>
              <Input maxLength={3} placeholder={t('admin.pricingRuleMgmt.optional')} style={{ textTransform: 'uppercase', width: 120 }} />
            </Form.Item>
            <Form.Item name="aircraftType" label={t('admin.pricingRuleMgmt.previewAircraft')}>
              <Input maxLength={10} placeholder={t('admin.pricingRuleMgmt.optional')} style={{ width: 120 }} />
            </Form.Item>
          </Space>
          <Button type="primary" htmlType="submit" loading={previewSubmitting}>{t('admin.pricingRuleMgmt.previewSubmit')}</Button>
        </Form>

        {previewResult && (
          <div style={{ marginTop: 24 }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 16, flexWrap: 'wrap' }}>
              <div>
                <Text type="secondary" style={{ display: 'block', fontSize: 12 }}>{t('admin.pricingRuleMgmt.priceBeforeLabel')}</Text>
                <Text type="secondary" style={{ fontSize: 20 }}>¥{previewResult.priceBefore}</Text>
              </div>
              <Text style={{ fontSize: 20 }}>×</Text>
              <Tag color="blue" style={{ fontSize: 16, padding: '4px 10px' }}>{previewResult.ruleFactor}</Tag>
              <Text style={{ fontSize: 20 }}>=</Text>
              <div>
                <Text type="secondary" style={{ display: 'block', fontSize: 12 }}>{t('admin.pricingRuleMgmt.priceAfterLabel')}</Text>
                <Text strong style={{ fontSize: 28, color: '#4F46E5' }}>¥{previewResult.priceAfter}</Text>
              </div>
            </div>
            <Typography.Text type="secondary" style={{ display: 'block', marginTop: 8, fontSize: 12 }}>
              {t('admin.pricingRuleMgmt.roundingHint')}
            </Typography.Text>

            <Typography.Text strong style={{ display: 'block', marginTop: 16 }}>
              {t('admin.pricingRuleMgmt.matchedRules')}
            </Typography.Text>
            {previewResult.matchedRules.length === 0 ? (
              <Text type="secondary">{t('admin.pricingRuleMgmt.noMatchedRules')}</Text>
            ) : (
              previewResult.matchedRules.map((m) => (
                <div key={m.id} style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', padding: '6px 0', borderBottom: '1px solid rgba(128,128,128,0.2)' }}>
                  <Text>{m.name}</Text>
                  <Space>
                    <Tag color={adjustTagColor(m.adjustPercent)}>{formatAdjust(m.adjustPercent)}</Tag>
                    <Text type="secondary">{t('admin.pricingRuleMgmt.priority')}: {m.priority}</Text>
                  </Space>
                </div>
              ))
            )}
          </div>
        )}
      </Modal>
    </div>
  );
};

export default PricingRuleManagement;

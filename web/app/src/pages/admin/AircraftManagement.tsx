import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { Card, Table, Button, Space, Modal, Form, Input, Select, InputNumber, Tag, message, Typography, Row, Col, Statistic, Progress } from 'antd';
import { RocketOutlined, PlusOutlined, ReloadOutlined, EditOutlined, DeleteOutlined, BarChartOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useDocumentTitle } from '../../hooks/useDocumentTitle';
import { getAdminAircraft, createAdminAircraft, updateAdminAircraft, deleteAdminAircraft, getAircraftStats, type AdminAircraftVO, type AircraftStatVO } from '../../api/admin';
import { pageItemRender } from '../../utils/pagination';
import AdminPageHeader from '../../components/AdminPageHeader';
import styles from './AircraftManagement.module.css';

const { Text } = Typography;
const CATEGORIES = ['NARROW_BODY', 'WIDE_BODY', 'REGIONAL'];

interface AircraftFormValues { code: string; manufacturer: string; model: string; category: string; economySeats: number; businessSeats: number; firstSeats: number; maxRangeKm?: number; cruiseSpeedKmh?: number; }

const AircraftManagement: React.FC = () => {
  // DEFECT D-12: 本页此前完全没有设置 document.title，浏览器标签停留在默认标题。
  useDocumentTitle('admin.aircraftManagement', '机型管理');
  const { t } = useTranslation();
  const [data, setData] = useState<AdminAircraftVO[]>([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const [keyword, setKeyword] = useState('');
  const [searchText, setSearchText] = useState('');
  const [loading, setLoading] = useState(true);
  const [modalOpen, setModalOpen] = useState(false);
  const [editing, setEditing] = useState<AdminAircraftVO | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [form] = Form.useForm<AircraftFormValues>();
  const [stats, setStats] = useState<AircraftStatVO[]>([]);

  useEffect(() => { fetchData(1, pageSize, ''); getAircraftStats().then(setStats).catch(() => {}); }, []);

  const maxCount = Math.max(1, ...stats.map(s => s.flight_count));
  const totalFlights = stats.reduce((s, a) => s + a.flight_count, 0);

  const categoryTag = (c: string) => c === 'WIDE_BODY' ? 'purple' : c === 'NARROW_BODY' ? 'blue' : 'green';
  const categoryLabel = (c: string) => c === 'WIDE_BODY' ? t('admin.aircraft.wide') : c === 'NARROW_BODY' ? t('admin.aircraft.narrow') : t('admin.aircraft.regional');
  const seatsDisplay = (r: AdminAircraftVO) => {
    const parts: string[] = [];
    if (r.economySeats) parts.push(`${t('admin.aircraft.econ')}:${r.economySeats}`);
    if (r.businessSeats) parts.push(`${t('admin.aircraft.biz')}:${r.businessSeats}`);
    if (r.firstSeats) parts.push(`${t('admin.aircraft.first')}:${r.firstSeats}`);
    return parts.join(' / ') || '-';
  };

  const fetchData = useCallback(async (p: number, ps: number, kw: string) => {
    setLoading(true);
    try {
      const res = await getAdminAircraft({ keyword: kw || undefined, page: p, size: ps });
      setData(res.records); setTotal(res.total);
    } catch { message.error(t('admin.aircraft.loadFailed')); }
    finally { setLoading(false); }
  }, [t]);

  const handleSearch = (value: string) => {
    const kw = value.trim();
    setPage(1);
    setKeyword(kw);
    fetchData(1, pageSize, kw);
  };

  const openCreate = () => { setEditing(null); form.resetFields(); form.setFieldsValue({ category: 'NARROW_BODY', economySeats: 150, businessSeats: 8, firstSeats: 0 }); setModalOpen(true); };
  const openEdit = (r: AdminAircraftVO) => { setEditing(r); form.setFieldsValue(r); setModalOpen(true); };

  const handleSubmit = async () => {
    try {
      const values = await form.validateFields();
      setSubmitting(true);
      if (editing) { await updateAdminAircraft(editing.id, values); message.success(t('admin.aircraft.updated')); }
      else { await createAdminAircraft(values); message.success(t('admin.aircraft.created')); }
      setModalOpen(false);
      fetchData(page, pageSize, keyword);
    } catch (err: unknown) {
      const e = err as { errorFields?: unknown; response?: { data?: { message?: string } }; message?: string } | null | undefined;
      if (e?.errorFields) return; // form validation error, not a backend error
      const msg = e?.response?.data?.message || e?.message || t('admin.aircraft.saveFailed');
      message.error(msg);
    }
    finally { setSubmitting(false); }
  };

  const handleDelete = (r: AdminAircraftVO) => {
    Modal.confirm({
      title: t('admin.aircraft.deleteConfirm'), content: `${r.code} ${r.model}`, okButtonProps: { danger: true },
      onOk: async () => {
        try {
          await deleteAdminAircraft(r.id);
          message.success(t('admin.aircraft.deleted'));
          fetchData(page, pageSize, keyword);
        } catch (err: unknown) {
          const e = err as { response?: { data?: { message?: string } }; message?: string } | null | undefined;
          const msg = e?.response?.data?.message || e?.message || t('admin.aircraft.deleteFailed', { defaultValue: '删除失败' });
          message.error(msg);
          throw err;
        }
      },
    });
  };

  const cols = useMemo(() => [
    { title: t('admin.aircraft.code'), dataIndex: 'code', width: 80, render: (v: string) => <Tag color="blue">{v}</Tag> },
    { title: t('admin.aircraft.manufacturer'), dataIndex: 'manufacturer', width: 90 },
    { title: t('admin.aircraft.model'), dataIndex: 'model', width: 140 },
    { title: t('admin.aircraft.category'), dataIndex: 'category', width: 100, render: (v: string) => <Tag color={categoryTag(v)}>{categoryLabel(v)}</Tag> },
    { title: t('admin.aircraft.seats'), width: 200, render: (_: unknown, r: AdminAircraftVO) => <Text>{seatsDisplay(r)}</Text> },
    { title: t('admin.aircraft.range'), dataIndex: 'maxRangeKm', width: 90, render: (v?: number) => v ? `${v.toLocaleString()}km` : '-' },
    { title: t('admin.aircraft.speed'), dataIndex: 'cruiseSpeedKmh', width: 90, render: (v?: number) => v ? `${v}km/h` : '-' },
    { title: t('admin.aircraft.actions'), width: 140, render: (_: unknown, r: AdminAircraftVO) => (
      <Space><Button size="small" icon={<EditOutlined />} onClick={() => openEdit(r)}>{t('common.edit')}</Button>
        <Button size="small" danger icon={<DeleteOutlined />} onClick={() => handleDelete(r)}>{t('common.delete')}</Button></Space>) },
  ], [t, page, pageSize, keyword]);

  return (
    <div className={styles.page}>
      <AdminPageHeader
        title={t('admin.aircraft.title')}
        subtitle={t('admin.aircraft.subtitle', { defaultValue: '机型档案、座位配置与航线使用概览' })}
        icon={<RocketOutlined aria-hidden="true" />}
      />
      <Card title={<Space><RocketOutlined style={{ color: '#4F46E5' }} />{t('admin.aircraft.title')}</Space>}
        extra={<Space>
          <Input.Search
            placeholder={t('admin.aircraft.searchPlaceholder', { defaultValue: '搜索代码/制造商/型号' })}
            value={searchText}
            onChange={e => setSearchText(e.target.value)}
            onSearch={handleSearch}
            style={{ width: 240 }}
            allowClear
          />
          <Button icon={<ReloadOutlined />} onClick={() => { setSearchText(''); setKeyword(''); setPage(1); fetchData(1, pageSize, ''); getAircraftStats().then(setStats).catch(() => {}); }}>{t('common.refresh')}</Button>
          <Button type="primary" icon={<PlusOutlined />} onClick={openCreate}>{t('admin.aircraft.add')}</Button></Space>}>

        {/* ── Usage stats ── */}
        {stats.length > 0 && (
          <Row gutter={[16, 16]} style={{ marginBottom: 16 }}>
            <Col xs={24} sm={6}><Card size="small"><Statistic title={t('admin.aircraft.totalTypes')} value={stats.length} prefix={<RocketOutlined />} /></Card></Col>
            <Col xs={24} sm={6}><Card size="small"><Statistic title={t('admin.aircraft.totalFlights')} value={totalFlights} prefix={<BarChartOutlined />} /></Card></Col>
            <Col xs={24} sm={12}>
              <Card size="small" title={t('admin.aircraft.usage')}>
                {stats.filter(s => s.flight_count > 0).slice(0, 8).map(s => (
                  <div key={s.code} style={{ display: 'flex', alignItems: 'center', marginBottom: 4, gap: 8 }}>
                    <Tag color="blue" style={{ width: 40, textAlign: 'center' }}>{s.code}</Tag>
                    <Progress percent={Math.round((s.flight_count / maxCount) * 100)} size="small"
                      aria-label={t('admin.aircraft.usageAria', {
                        code: s.code,
                        count: s.flight_count,
                        defaultValue: `机型 ${s.code} 的航班数占比（${s.flight_count} 班）`,
                      })}
                      format={() => `${s.flight_count}`} style={{ flex: 1, margin: 0 }} />
                  </div>
                ))}
              </Card>
            </Col>
          </Row>
        )}

        <Table dataSource={data} columns={cols} rowKey="id" loading={loading}
          pagination={{ current: page, pageSize, total, showSizeChanger: true, itemRender: pageItemRender, onChange: (p, ps) => { setPage(p); setPageSize(ps); fetchData(p, ps, keyword); } }}
          size="middle" />
      </Card>

      <Modal title={editing ? t('admin.aircraft.edit') : t('admin.aircraft.add')} open={modalOpen} onOk={handleSubmit}
        onCancel={() => setModalOpen(false)} confirmLoading={submitting} destroyOnClose width={560}>
        <Form form={form} layout="vertical" style={{ marginTop: 16 }}>
          <Row gutter={16}>
            <Col span={8}><Form.Item name="code" label={t('admin.aircraft.code')} rules={[
              { required: true },
              { pattern: /^[A-Z0-9-]{2,10}$/, message: t('admin.aircraft.codeFormat', { defaultValue: '2-10位大写字母、数字或连字符' }) },
            ]}><Input maxLength={10} style={{ textTransform: 'uppercase' }} /></Form.Item></Col>
            <Col span={8}><Form.Item name="manufacturer" label={t('admin.aircraft.manufacturer')} rules={[
              { required: true },
              { max: 50, message: t('common.maxLength', { defaultValue: '最多50个字符' }) },
            ]}><Input maxLength={50} /></Form.Item></Col>
            <Col span={8}><Form.Item name="model" label={t('admin.aircraft.model')} rules={[
              { required: true },
              { max: 50, message: t('common.maxLength', { defaultValue: '最多50个字符' }) },
            ]}><Input maxLength={50} /></Form.Item></Col>
          </Row>
          <Row gutter={16}>
            <Col span={8}><Form.Item name="category" label={t('admin.aircraft.category')} rules={[{ required: true }]}>
              <Select options={CATEGORIES.map(c => ({ value: c, label: categoryLabel(c) }))} /></Form.Item></Col>
            <Col span={8}><Form.Item name="maxRangeKm" label={t('admin.aircraft.range')}><InputNumber min={0} max={20000} style={{ width: '100%' }} /></Form.Item></Col>
            <Col span={8}><Form.Item name="cruiseSpeedKmh" label={t('admin.aircraft.speed')}><InputNumber min={0} max={2000} style={{ width: '100%' }} /></Form.Item></Col>
          </Row>
          <Row gutter={16}>
            <Col span={8}><Form.Item name="economySeats" label={t('admin.aircraft.economySeats')} rules={[{ required: true }]}><InputNumber min={0} max={1000} style={{ width: '100%' }} /></Form.Item></Col>
            <Col span={8}><Form.Item name="businessSeats" label={t('admin.aircraft.businessSeats')} rules={[{ required: true }]}><InputNumber min={0} max={1000} style={{ width: '100%' }} /></Form.Item></Col>
            <Col span={8}><Form.Item name="firstSeats" label={t('admin.aircraft.firstSeats')} rules={[{ required: true }]}><InputNumber min={0} max={1000} style={{ width: '100%' }} /></Form.Item></Col>
          </Row>
        </Form>
      </Modal>
    </div>
  );
};

export default AircraftManagement;

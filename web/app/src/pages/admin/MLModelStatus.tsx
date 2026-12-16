import React, { useCallback, useEffect, useRef, useState } from 'react';
import {
  Card, Row, Col, Statistic, Progress, Button, Input, Table, Tag, Space,
  DatePicker, message, Alert, Descriptions, Result,
} from 'antd';
import {
  RobotOutlined, ThunderboltOutlined, ReloadOutlined, CheckCircleOutlined,
  CloseCircleOutlined, ExperimentOutlined, GlobalOutlined, RocketOutlined,
  CalendarOutlined, PlusOutlined, DeleteOutlined, HistoryOutlined, LineChartOutlined,
} from '@ant-design/icons';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import { useDocumentTitle } from '../../hooks/useDocumentTitle';
import { Link } from 'react-router-dom';
import client from '../../api/client';
import { pageItemRender } from '../../utils/pagination';
import AdminPageHeader from '../../components/AdminPageHeader';
import styles from './MLModelStatus.module.css';

const { RangePicker } = DatePicker;
const REFRESH_INTERVAL = 15_000;
const DEFAULT_CSV = '/app/data/route_master.csv';
const CSV_PATH_KEY = 'ml_train_csv_path';

interface MlStatus {
  trained: boolean;
  flight_templates: number;
  route_models: number;
  last_trained: string | null;
}

interface TrainResponse {
  status: string;
  stats?: Record<string, unknown> & { training_time_seconds?: number; total_records?: number };
}

interface DataStats {
  training_data: { total_records?: number; unique_routes?: number; covered_airports?: number };
  models: { hmm_routes?: number; template_flights?: number; last_trained_at?: string };
}

interface ProbItem {
  route: string;
  date: string;
  flying_prob: number;
  threshold_exceeded: boolean;
  weekday: string;
  loading?: boolean;
  error?: string;
}

interface ScheduleDay {
  date: string;
  weekday: string;
  flying_prob: number;
  threshold_exceeded: boolean;
}

const MLModelStatus: React.FC = () => {
  // DEFECT D-12: 本页此前完全没有设置 document.title，浏览器标签停留在默认标题。
  useDocumentTitle('admin.mlModelStatus', 'ML 模型状态');
  const { t } = useTranslation();

  // ── Status ──
  const [status, setStatus] = useState<MlStatus | null>(null);
  const [loading, setLoading] = useState(false);
  const [training, setTraining] = useState(false);
  const [csvPath, setCsvPath] = useState(() => localStorage.getItem(CSV_PATH_KEY) || DEFAULT_CSV);
  const [trainResult, setTrainResult] = useState<TrainResponse | null>(null);
  const [dataStats, setDataStats] = useState<DataStats | null>(null);
  const [statusError, setStatusError] = useState(false);
  const abortRef = useRef<AbortController | null>(null);

  // ── Batch probability ──
  const [batchItems, setBatchItems] = useState<{ from: string; to: string; date: dayjs.Dayjs }[]>([
    { from: 'PEK', to: 'SHA', date: dayjs() },
  ]);
  const [batchResults, setBatchResults] = useState<ProbItem[]>([]);
  const [batchLoading, setBatchLoading] = useState(false);

  // ── Schedule generation ──
  const [schedRoute, setSchedRoute] = useState('PEK-SHA');
  const [schedRange, setSchedRange] = useState<[dayjs.Dayjs, dayjs.Dayjs]>([dayjs(), dayjs().add(30, 'day')]);
  const [schedDays, setSchedDays] = useState<ScheduleDay[]>([]);
  const [schedLoading, setSchedLoading] = useState(false);

  // ── Fetch status ──
  const fetchStatus = useCallback(async () => {
    setLoading(true);
    try {
      const res = await client.get('/api/admin/ml/status', {
        signal: abortRef.current?.signal,
      });
      if (res.data.code === 200) {
        setStatus(res.data.data as MlStatus);
        setStatusError(false);
      }
    } catch (err) {
      if (err instanceof Error && err.name === 'CanceledError') return;
      setStatusError(true);
    } finally { setLoading(false); }
  }, []);

  // ── Fetch data stats ──
  const fetchDataStats = useCallback(async () => {
    try {
      const res = await client.get('/api/admin/ml/data-stats', {
        signal: abortRef.current?.signal,
      });
      if (res.data.code === 200) setDataStats(res.data.data as DataStats);
    } catch { /* silent */ }
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    abortRef.current = controller;
    fetchStatus();
    fetchDataStats();
    // Refresh both status and data stats periodically
    const id = setInterval(() => {
      fetchStatus();
      fetchDataStats();
    }, REFRESH_INTERVAL);
    return () => {
      controller.abort();
      clearInterval(id);
    };
  }, [fetchStatus, fetchDataStats]);

  // ── Train ──
  const handleTrain = useCallback(async () => {
    const trimmed = csvPath.trim();
    if (!trimmed) { message.warning(t('admin.ml.csvRequired')); return; }
    setTraining(true);
    setTrainResult(null);
    try {
      const res = await client.post('/api/admin/ml/train', { csv_path: trimmed });
      if (res.data.code === 200) {
        const data = res.data.data as TrainResponse;
        setTrainResult(data);
        localStorage.setItem(CSV_PATH_KEY, trimmed);
        message.success(t('admin.ml.trainSuccess'));
        fetchStatus();
        fetchDataStats();
      } else {
        message.error(res.data.message || t('admin.ml.trainFailed'));
      }
    } catch {
      message.error(t('admin.ml.trainFailed'));
    } finally { setTraining(false); }
  }, [csvPath, fetchStatus, fetchDataStats, t]);

  // ── Batch probability ──
  const handleBatchQuery = useCallback(async () => {
    setBatchLoading(true);
    const results: ProbItem[] = [];
    for (const item of batchItems) {
      const route = `${item.from.trim().toUpperCase()}-${item.to.trim().toUpperCase()}`;
      const dateStr = item.date.format('YYYY-MM-DD');
      try {
        const res = await client.get('/api/admin/ml/schedule-probability', { params: { route, date: dateStr } });
        if (res.data.code === 200) results.push({ ...res.data.data as ProbItem, loading: false });
        else results.push({ route, date: dateStr, flying_prob: 0, threshold_exceeded: false, weekday: '', error: res.data.message });
      } catch {
        results.push({ route, date: dateStr, flying_prob: 0, threshold_exceeded: false, weekday: '', error: t('admin.ml.batchQueryFailed', { defaultValue: '查询失败' }) });
      }
    }
    setBatchResults(results);
    setBatchLoading(false);
  }, [batchItems, t]);

  // ── Schedule generation ──
  const handleGenerateSchedule = useCallback(async () => {
    setSchedLoading(true);
    try {
      const [start, end] = schedRange;
      const res = await client.get('/api/admin/ml/generate-schedule', {
        params: { route: schedRoute, start: start.format('YYYY-MM-DD'), end: end.format('YYYY-MM-DD') },
      });
      if (res.data.code === 200) {
        const data = res.data.data as { dates?: ScheduleDay[] };
        setSchedDays(data?.dates || []);
      }
    } catch { message.error(t('admin.ml.scheduleFailed')); }
    finally { setSchedLoading(false); }
  }, [schedRoute, schedRange, t]);

  // ── Derived ──
  const coveragePct = status ? (status.flight_templates > 0 ? Math.min(100, Math.round((status.route_models / status.flight_templates) * 100)) : 0) : 0;
  const isUntrained = !status?.trained && !loading && !statusError;

  // ── Batch table columns ──
  const batchCols = [
    { title: t('admin.ml.route'), dataIndex: 'route', width: 120 },
    { title: t('admin.ml.date'), dataIndex: 'date', width: 110 },
    {
      title: t('admin.ml.flyingProb'), dataIndex: 'flying_prob', width: 130,
      render: (v: number) => <Progress percent={Math.round(v * 100)} size="small" strokeColor={v > 0.5 ? '#52c41a' : '#fa8c16'} format={p => `${p}%`} />,
    },
    {
      title: t('admin.ml.willFly'), dataIndex: 'threshold_exceeded', width: 100,
      render: (v: boolean, r: ProbItem) => r.error ? <Tag color="red">{r.error}</Tag> :
        v ? <Tag color="green">{t('admin.ml.yes')}</Tag> : <Tag color="orange">{t('admin.ml.no')}</Tag>,
    },
  ];

  // ── Schedule table columns ──
  const schedCols = [
    { title: t('admin.ml.date'), dataIndex: 'date', width: 120 },
    {
      title: t('admin.ml.flyingProb'), dataIndex: 'flying_prob', width: 150,
      render: (v: number) => <Progress percent={Math.round(v * 100)} size="small" strokeColor={v > 0.5 ? '#52c41a' : '#fa8c16'} />,
    },
    {
      title: t('admin.ml.willFly'), dataIndex: 'threshold_exceeded', width: 120,
      render: (v: boolean) => v ? <Tag color="green">{t('admin.ml.willFly')}</Tag> : <Tag color="default">{t('admin.ml.mayNotFly')}</Tag>,
    },
  ];

  return (
    <div className={styles.container} role="region" aria-label={t('admin.ml.title')}>
      <AdminPageHeader
        title={t('admin.ml.title')}
        subtitle={t('admin.ml.subtitle', { defaultValue: '模型训练状态、指标与生命周期管理' })}
        icon={<RobotOutlined aria-hidden="true" />}
      />
      {/* ── First-use guide ── */}
      {isUntrained && (
        <Alert
          type="warning"
          showIcon
          icon={<RocketOutlined />}
          message={t('admin.ml.firstUseTitle')}
          description={t('admin.ml.firstUseDesc')}
          style={{ marginBottom: 16 }}
          action={
            <Button type="primary" size="small" onClick={handleTrain} loading={training}>
              {t('admin.ml.trainNow')}
            </Button>
          }
        />
      )}

      {/* ── Service unavailable ── */}
      {statusError && !loading && (
        <Alert
          type="error"
          showIcon
          message={t('admin.ml.serviceUnavailable', { defaultValue: 'ML 服务不可用' })}
          description={t('admin.ml.serviceUnavailableDesc', { defaultValue: '无法连接到 ML 模型服务，请检查服务是否正常运行' })}
          style={{ marginBottom: 16 }}
          action={
            <Button size="small" onClick={fetchStatus} loading={loading}>
              {t('common.retry', { defaultValue: '重试' })}
            </Button>
          }
        />
      )}

      {/* ── KPI cards ── */}
      <Row gutter={[16, 16]} style={{ marginBottom: 16 }}>
        <Col xs={12} sm={6}>
          <Card size="small">
            <Statistic title={t('admin.ml.trained')}
              valueRender={() => status?.trained
                ? <Tag color="green" icon={<CheckCircleOutlined />}>{t('admin.ml.trainedYes')}</Tag>
                : <Tag color="red" icon={<CloseCircleOutlined />}>{t('admin.ml.trainedNo')}</Tag>}
              prefix={<RobotOutlined />} loading={loading && !status} />
          </Card>
        </Col>
        <Col xs={12} sm={6}>
          <Card size="small">
            <Statistic title={t('admin.ml.lastTrained')}
              value={status?.last_trained ? dayjs(status.last_trained).format('MM-DD HH:mm') : '-'}
              prefix={<HistoryOutlined />} loading={loading && !status} />
          </Card>
        </Col>
        <Col xs={12} sm={6}>
          <Card size="small">
            <Statistic title={t('admin.ml.flightTemplates')} value={status?.flight_templates ?? 0}
              prefix={<ExperimentOutlined />} loading={loading && !status} />
          </Card>
        </Col>
        <Col xs={12} sm={6}>
          <Card size="small">
            <Statistic title={t('admin.ml.routeModels')} value={status?.route_models ?? 0}
              prefix={<RobotOutlined />} loading={loading && !status} />
          </Card>
        </Col>
      </Row>

      <Row gutter={[16, 16]}>
        {/* ── Training + Metrics ── */}
        <Col xs={24} lg={12}>
          <Card title={<Space><ThunderboltOutlined style={{ color: '#722ed1' }} />{t('admin.ml.trainTitle')}</Space>}
            extra={<Button icon={<ReloadOutlined />} onClick={fetchStatus} loading={loading} size="small">{t('admin.ml.refresh')}</Button>}>
            <Space.Compact style={{ width: '100%', marginBottom: 12 }}>
              <Input placeholder={t('admin.ml.csvPlaceholder')} value={csvPath}
                onChange={e => setCsvPath(e.target.value)} disabled={training} />
              <Button type="primary" icon={<ThunderboltOutlined />} onClick={handleTrain} loading={training}>
                {t('admin.ml.train')}
              </Button>
            </Space.Compact>
            {trainResult && (
              <Descriptions size="small" bordered column={2} style={{ marginTop: 12 }}>
                <Descriptions.Item label={t('admin.ml.trainStatus')}>
                  <Tag color="green">{t('admin.ml.trainDone')}</Tag>
                </Descriptions.Item>
                <Descriptions.Item label={t('admin.ml.trainTime')}>
                  {trainResult.stats?.training_time_seconds ? `${trainResult.stats.training_time_seconds}s` : '-'}
                </Descriptions.Item>
                {dataStats && (
                  <>
                    <Descriptions.Item label={t('admin.ml.totalRecords')}>
                      {dataStats.training_data?.total_records?.toLocaleString() || '-'}
                    </Descriptions.Item>
                    <Descriptions.Item label={t('admin.ml.uniqueRoutes')}>
                      {dataStats.training_data?.unique_routes?.toLocaleString() || '-'}
                    </Descriptions.Item>
                    <Descriptions.Item label={t('admin.ml.hmmRoutes')}>
                      {dataStats.models?.hmm_routes || 0}
                    </Descriptions.Item>
                    <Descriptions.Item label={t('admin.ml.templateFlights')}>
                      {dataStats.models?.template_flights || 0}
                    </Descriptions.Item>
                  </>
                )}
              </Descriptions>
            )}
            {status?.trained && (
              <div style={{ marginTop: 12 }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 4 }}>
                  <span>{t('admin.ml.routeCoverage')}</span>
                  <span>{status.route_models} / {status.flight_templates}</span>
                </div>
                <Progress
                  percent={coveragePct}
                  status={coveragePct >= 80 ? 'success' : 'active'}
                  aria-label={t('admin.ml.coverageAria', {
                    percent: coveragePct,
                    defaultValue: `航线覆盖率 ${coveragePct}%`,
                  })}
                />
              </div>
            )}
          </Card>
        </Col>

        {/* ── Batch probability ── */}
        <Col xs={24} lg={12}>
          <Card title={<Space><ExperimentOutlined style={{ color: '#fa8c16' }} />{t('admin.ml.batchProbTitle')}</Space>}
            extra={<Button type="primary" size="small" icon={<ExperimentOutlined />}
              onClick={handleBatchQuery} loading={batchLoading}>{t('admin.ml.query')}</Button>}>
            {batchItems.map((item, idx) => (
              <Space key={idx} style={{ marginBottom: 8, display: 'flex' }} wrap>
                <Input placeholder={t('admin.ml.from')} value={item.from}
                  onChange={e => { const n = [...batchItems]; n[idx] = { ...n[idx], from: e.target.value }; setBatchItems(n); }}
                  style={{ width: 90 }} />
                <Input placeholder={t('admin.ml.to')} value={item.to}
                  onChange={e => { const n = [...batchItems]; n[idx] = { ...n[idx], to: e.target.value }; setBatchItems(n); }}
                  style={{ width: 90 }} />
                <DatePicker value={item.date}
                  onChange={d => { if (d) { const n = [...batchItems]; n[idx] = { ...n[idx], date: d }; setBatchItems(n); } }} />
                {batchItems.length > 1 && (
                  <Button size="small" danger icon={<DeleteOutlined />}
                    onClick={() => setBatchItems(batchItems.filter((_, i) => i !== idx))} />
                )}
              </Space>
            ))}
            <Button size="small" icon={<PlusOutlined />} type="dashed" block
              onClick={() => setBatchItems([...batchItems, { from: 'PEK', to: 'SHA', date: dayjs() }])}>
              {t('admin.ml.addRoute')}
            </Button>
            {batchResults.length > 0 && (
              <Table dataSource={batchResults} columns={batchCols} rowKey={(r, i) => `${r.route}-${r.date}-${i}`}
                size="small" pagination={false} style={{ marginTop: 12 }} />
            )}
          </Card>
        </Col>
      </Row>

      {/* ── Schedule Generation ── */}
      <Card
        title={<Space><CalendarOutlined style={{ color: '#4F46E5' }} />{t('admin.ml.scheduleTitle')}</Space>}
        style={{ marginTop: 16 }}
        extra={
          <Space>
            <Input placeholder={t('admin.ml.routePlaceholder')} value={schedRoute}
              onChange={e => setSchedRoute(e.target.value.toUpperCase())} style={{ width: 140 }} />
            <RangePicker value={schedRange}
              onChange={d => { if (d?.[0] && d?.[1]) setSchedRange([d[0], d[1]]); }} />
            <Button type="primary" icon={<RocketOutlined />} onClick={handleGenerateSchedule} loading={schedLoading}>
              {t('admin.ml.generate')}
            </Button>
          </Space>
        }>
        {schedDays.length > 0 ? (
          <>
            <div style={{ marginBottom: 12 }}>
              <Tag color="blue">{t('admin.ml.totalDays')}: {schedDays.length}</Tag>
              <Tag color="green">{t('admin.ml.flyDays')}: {schedDays.filter(d => d.threshold_exceeded).length}</Tag>
              <Tag color="default">{t('admin.ml.noFlyDays')}: {schedDays.filter(d => !d.threshold_exceeded).length}</Tag>
            </div>
            <Table dataSource={schedDays} columns={schedCols} rowKey="date" size="small"
              pagination={{ pageSize: 14, itemRender: pageItemRender }} />
          </>
        ) : (
          <Result icon={<CalendarOutlined />} title={t('admin.ml.scheduleEmpty')}
            subTitle={t('admin.ml.scheduleEmptyDesc')} />
        )}
      </Card>

      <div style={{ marginTop: 16 }}>
        <Link to="/admin/flight-ops"><Button type="link" icon={<GlobalOutlined />}>{t('admin.goToFlightOps')}</Button></Link>
        <Link to="/admin/demand"><Button type="link" icon={<LineChartOutlined />}>{t('admin.goToDemand')}</Button></Link>
      </div>
    </div>
  );
};

export default MLModelStatus;

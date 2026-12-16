import React, { useState, useEffect, useRef, useMemo, useCallback } from 'react';
import {
  Card, Table, Tag, Button, Space, Badge, Typography, Tooltip, Input, Row, Col,
  Statistic, Switch, Drawer, Descriptions, Popconfirm,
} from 'antd';
import {
  SyncOutlined, ExclamationCircleOutlined,
  CheckCircleOutlined, WarningOutlined, ClusterOutlined, MailOutlined,
  RedoOutlined, EyeOutlined, UndoOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useDocumentTitle } from '../../hooks/useDocumentTitle';
import client from '../../api/client';
import LoadingSpinner from '../../components/LoadingSpinner';
import EmptyState from '../../components/EmptyState';
import ErrorState from '../../components/ErrorState';
import AdminPageHeader from '../../components/AdminPageHeader';
import styles from './MqMonitorPanel.module.css';

const { Text, Paragraph } = Typography;

interface QueueInfo {
  name: string;
  vhost?: string;
  messages: number;
  messagesReady?: number;
  messagesUnacked?: number;
  consumers: number;
  state: string;
  dlqName: string;
  dlqMessages: number;
  status: 'healthy' | 'warning' | 'critical' | string;
  publishRate?: number;
  deliverRate?: number;
  isOrphanDlq?: boolean;
}

interface MessageItem {
  payloadBytes?: number;
  redelivered?: boolean;
  messageCount?: number;
  payload?: string;
  contentType?: string;
  messageId?: string;
  timestamp?: string;
  deathReason?: string;
  deathQueue?: string;
  deathTime?: string;
}

interface Overview {
  queues: QueueInfo[];
  totalQueues: number;
  totalMessages: number;
  totalConsumers: number;
  totalDlqMessages: number;
  healthyCount: number;
  warningCount: number;
  criticalCount: number;
  clusterName: string;
  rabbitmqVersion: string;
}

const MqMonitorPanel: React.FC = () => {
  // DEFECT D-12: 本页此前完全没有设置 document.title，浏览器标签停留在默认标题。
  useDocumentTitle('admin.mqMonitor', '消息队列监控');
  const { t } = useTranslation();

  // ── State ──
  const [loading, setLoading] = useState(true);
  const [overview, setOverview] = useState<Overview | null>(null);
  const [fetchError, setFetchError] = useState(false);
  const [autoRefresh, setAutoRefresh] = useState(false);
  const [searchText, setSearchText] = useState('');
  const [alertThreshold, setAlertThreshold] = useState(50);
  const timerRef = useRef<ReturnType<typeof setInterval> | null>(null);

  // Message preview drawer
  const [peekOpen, setPeekOpen] = useState(false);
  const [peekQueue, setPeekQueue] = useState('');
  const [peekMessages, setPeekMessages] = useState<MessageItem[]>([]);
  const [peekLoading, setPeekLoading] = useState(false);

  // Single retry
  const [retryingIdx, setRetryingIdx] = useState<number | null>(null);
  const [retryingAll, setRetryingAll] = useState<Set<string>>(new Set());

  // ── Fetch ──
  const fetchOverview = useCallback(async () => {
    try {
      const res = await client.get('/api/admin/mq/overview');
      if (res.data?.code === 200 && res.data?.data) {
        setOverview(res.data.data);
        setFetchError(false);
      } else {
        setFetchError(true);
      }
    } catch {
      setFetchError(true);
    }
  }, []);

  const fetchData = useCallback(async () => {
    setLoading(true);
    await fetchOverview();
    setLoading(false);
  }, [fetchOverview]);

  useEffect(() => { fetchData(); }, [fetchData]);

  // Auto-refresh
  useEffect(() => {
    if (autoRefresh) {
      timerRef.current = setInterval(fetchOverview, 10000);
    } else {
      if (timerRef.current) { clearInterval(timerRef.current); timerRef.current = null; }
    }
    return () => { if (timerRef.current) clearInterval(timerRef.current); };
  }, [autoRefresh, fetchOverview]);

  // ── Peek messages ──
  const handlePeek = useCallback(async (queueName: string) => {
    setPeekQueue(queueName);
    setPeekOpen(true);
    setPeekLoading(true);
    try {
      const res = await client.get(`/api/admin/mq/queue/${queueName}/peek?count=15`);
      if (res.data?.code === 200) {
        setPeekMessages(res.data.data?.messages || []);
      }
    } catch {
      setPeekMessages([]);
    } finally {
      setPeekLoading(false);
    }
  }, []);

  // ── Retry single DLQ message ──
  const handleRetrySingle = useCallback(async (dlqName: string, index: number) => {
    setRetryingIdx(index);
    try {
      await client.post(`/api/admin/mq/dlq/${dlqName}/retry/${index}`);
      fetchOverview();
    } catch { /* ignore */ }
    finally { setRetryingIdx(null); }
  }, [fetchOverview]);

  // ── Retry all DLQ ──
  const handleRetryAll = useCallback(async (dlqName: string) => {
    setRetryingAll(prev => new Set(prev).add(dlqName));
    try {
      await client.post(`/api/admin/mq/dlq/${dlqName}/retry`);
      fetchOverview();
    } catch { /* ignore */ }
    finally { setRetryingAll(prev => {
      const next = new Set(prev);
      next.delete(dlqName);
      return next;
    }); }
  }, [fetchOverview]);

  // ── Filter & sort ──
  const filteredQueues = useMemo(() => {
    if (!overview?.queues) return [];
    const qs = overview.queues.filter(q =>
      !searchText || q.name.toLowerCase().includes(searchText.toLowerCase())
    );
    return qs.sort((a, b) => {
      // Critical first, then warning, then healthy
      const order: Record<string, number> = { critical: 0, warning: 1, healthy: 2 };
      return (order[a.status] ?? 3) - (order[b.status] ?? 3);
    });
  }, [overview, searchText]);

  // ── DLQ list ──
  const dlqList = useMemo(() => {
    if (!overview?.queues) return [];
    return overview.queues
      .filter(q => q.name.endsWith('.dlq'))
      .map(q => ({ dlqName: q.name, dlqMessages: q.dlqMessages || q.messages, sourceQueue: q.name.replace('.dlq', '.queue') }));
  }, [overview]);

  const totalDlqMessages = overview?.totalDlqMessages ?? dlqList.reduce((s, d) => s + d.dlqMessages, 0);

  // ── Status helpers ──
  const statusDef = (status: string) => {
    switch (status) {
      case 'healthy': return { color: 'green', icon: <CheckCircleOutlined />, label: t('admin.mq.healthy') };
      case 'warning': return { color: 'orange', icon: <WarningOutlined />, label: t('admin.mq.warning') };
      case 'critical': return { color: 'red', icon: <ExclamationCircleOutlined />, label: t('admin.mq.critical') };
      default: return { color: 'default', icon: null, label: status };
    }
  };

  const msgColor = (n: number) => n > alertThreshold ? 'red' : n > alertThreshold / 2 ? 'orange' : 'green';

  // ── Queue table columns ──
  const queueColumns = [
    {
      title: t('admin.mq.queueName'), dataIndex: 'name', width: 220, ellipsis: true,
      render: (v: string, r: QueueInfo) => (
        <Space size={4}>
          {r.isOrphanDlq && <Tag color="red" style={{ fontSize: 10 }}>DLQ</Tag>}
          <Text strong>{v}</Text>
        </Space>
      ),
    },
    {
      title: t('admin.mq.messageCount'), dataIndex: 'messages', width: 90,
      render: (v: number) => <Tag color={msgColor(v)}>{v}</Tag>,
    },
    { title: t('admin.mq.ready'), dataIndex: 'messagesReady', width: 70, render: (v?: number) => v ?? 0 },
    { title: t('admin.mq.unacked'), dataIndex: 'messagesUnacked', width: 70, render: (v?: number) => v ?? 0 },
    {
      title: t('admin.mq.consumerCount'), dataIndex: 'consumers', width: 70,
      render: (v: number, r: QueueInfo) => v === 0 && !r.isOrphanDlq ? <Tag color="red">{v}</Tag> : v,
    },
    {
      title: t('admin.mq.state'), dataIndex: 'state', width: 90,
      render: (v: string) => v === 'running' ? <Tag color="green">{v}</Tag> : <Tag color="red">{v}</Tag>,
    },
    {
      title: t('admin.mq.dlq'), dataIndex: 'dlqMessages', width: 70,
      render: (v: number) => v > 0 ? <Badge count={v} size="small" color="red" /> : <Text type="secondary">0</Text>,
    },
    {
      title: t('admin.mq.status'), dataIndex: 'status', width: 80,
      render: (v: string) => {
        const d = statusDef(v);
        return <Tag color={d.color} icon={d.icon}>{d.label}</Tag>;
      },
    },
    {
      title: t('admin.mq.actions'), width: 100,
      render: (_: unknown, r: QueueInfo) => (
        <Space size="small">
          <Tooltip title={t('admin.mq.peekMessages')}>
            <Button size="small" icon={<EyeOutlined />} onClick={() => handlePeek(r.name)} />
          </Tooltip>
        </Space>
      ),
    },
  ];

  return (
    <div className={styles.page} role="region" aria-label={t('admin.mq.title')} aria-busy={loading}>
      {/* Header */}
      <AdminPageHeader
        icon={<ClusterOutlined aria-hidden="true" />}
        title={t('admin.mq.title')}
        subtitle={t('admin.mq.subtitle')}
        eyebrow={t('admin.mq.eyebrow', { defaultValue: 'Message Brokers' })}
        extra={
          <Space>
            {overview && (
              <Text type="secondary" style={{ fontSize: 12, color: 'rgba(255,255,255,0.8)' }}>
                {overview.clusterName} v{overview.rabbitmqVersion}
              </Text>
            )}
            <Button icon={<SyncOutlined />} onClick={fetchData} loading={loading}>{t('admin.mq.refresh')}</Button>
            <Switch
              checked={autoRefresh}
              onChange={setAutoRefresh}
              checkedChildren={t('admin.mq.autoOn')}
              unCheckedChildren={t('admin.mq.autoOff')}
            />
          </Space>
        }
      />

      {loading && !overview ? (
        <LoadingSpinner />
      ) : fetchError ? (
        <ErrorState title={t('admin.mq.fetchFailed')} description={t('admin.mq.fetchFailedDesc')} onRetry={fetchData} />
      ) : overview ? (
        <>
          {/* KPI cards */}
          <Row gutter={[16, 16]} style={{ marginBottom: 16 }}>
            <Col xs={12} sm={6}>
              <Card size="small">
                <Statistic title={t('admin.mq.totalQueues')} value={overview.totalQueues}
                  prefix={<ClusterOutlined />} valueStyle={{ color: '#4F46E5' }} />
              </Card>
            </Col>
            <Col xs={12} sm={6}>
              <Card size="small">
                <Statistic title={t('admin.mq.totalMessages')} value={overview.totalMessages}
                  prefix={<MailOutlined />} valueStyle={{ color: overview.totalMessages > alertThreshold ? '#ef4444' : '#4F46E5' }} />
              </Card>
            </Col>
            <Col xs={12} sm={6}>
              <Card size="small">
                <Statistic title={t('admin.mq.totalConsumers')} value={overview.totalConsumers}
                  prefix={<CheckCircleOutlined />} valueStyle={{ color: overview.totalConsumers > 0 ? '#10b981' : '#ef4444' }} />
              </Card>
            </Col>
            <Col xs={12} sm={6}>
              <Card size="small">
                <Statistic title={t('admin.mq.totalDlq')} value={totalDlqMessages}
                  prefix={totalDlqMessages > 0 ? <WarningOutlined /> : <CheckCircleOutlined />}
                  valueStyle={{ color: totalDlqMessages > 0 ? '#ef4444' : '#10b981' }} />
              </Card>
            </Col>
          </Row>

          {/* Status summary */}
          <div style={{ marginBottom: 12, display: 'flex', gap: 12, flexWrap: 'wrap', alignItems: 'center' }}>
            <Tag color="green">{t('admin.mq.healthy')}: {overview.healthyCount}</Tag>
            <Tag color="orange">{t('admin.mq.warning')}: {overview.warningCount}</Tag>
            <Tag color="red">{t('admin.mq.critical')}: {overview.criticalCount}</Tag>
            <Input.Search
              placeholder={t('admin.mq.searchPlaceholder')}
              value={searchText}
              onChange={e => setSearchText(e.target.value)}
              style={{ width: 240 }}
              allowClear
            />
            <Text type="secondary" style={{ fontSize: 12 }}>{t('admin.mq.alertThreshold')}: </Text>
            <Tooltip title={t('admin.mq.alertThresholdHint')}>
              <Tag
                color="blue"
                style={{ cursor: 'pointer' }}
                onClick={() => setAlertThreshold(alertThreshold === 50 ? 100 : alertThreshold === 100 ? 200 : 50)}
              >
                {alertThreshold}
              </Tag>
            </Tooltip>
          </div>

          {/* Active Queues */}
          <Card
            title={<Space><ClusterOutlined style={{ color: '#4F46E5' }} />{t('admin.mq.activeQueues')}</Space>}
            size="small" style={{ marginBottom: 12 }}
          >
            <Table
              dataSource={filteredQueues}
              rowKey="name"
              columns={queueColumns}
              size="small"
              pagination={false}
              locale={{ emptyText: <EmptyState title={t('admin.mq.noQueues')} /> }}
            />
          </Card>

          {/* DLQ */}
          <Card
            title={<Space><WarningOutlined style={{ color: '#ef4444' }} />{t('admin.mq.dlqTitle')}
              {totalDlqMessages > 0 && <Badge count={totalDlqMessages} overflowCount={999} />}</Space>}
            extra={totalDlqMessages > 0 && (
              <Popconfirm
                title={t('admin.mq.retryAllConfirm')}
                onConfirm={() => {
                  dlqList.filter(d => d.dlqMessages > 0).forEach(d => handleRetryAll(d.dlqName));
                }}
              >
                <Button size="small" type="primary" danger icon={<UndoOutlined />} loading={retryingAll.size > 0}>
                  {t('admin.mq.retryAll')}
                </Button>
              </Popconfirm>
            )}
            size="small"
          >
            {dlqList.length === 0 ? (
              <EmptyState title={t('admin.mq.noDlq')} description={t('admin.mq.noDlqDesc')} />
            ) : (
              <Table
                dataSource={dlqList}
                rowKey="dlqName"
                size="small"
                pagination={false}
                columns={[
                  { title: t('admin.mq.dlqName'), dataIndex: 'dlqName', width: 220 },
                  { title: t('admin.mq.sourceQueue'), dataIndex: 'sourceQueue', width: 200 },
                  {
                    title: t('admin.mq.messageCount'), dataIndex: 'dlqMessages', width: 90,
                    render: (v: number) => v > 0 ? <Tag color="red">{v}</Tag> : <Tag color="green">0</Tag>,
                  },
                  {
                    title: t('admin.mq.actions'), width: 200,
                    render: (_: unknown, r: typeof dlqList[0]) => (
                      <Space size="small">
                        <Button size="small" icon={<EyeOutlined />} onClick={() => handlePeek(r.dlqName)}
                          disabled={r.dlqMessages === 0}>{t('admin.mq.view')}</Button>
                        <Button size="small" icon={<RedoOutlined />}
                          onClick={() => handleRetryAll(r.dlqName)}
                          loading={retryingAll.has(r.dlqName)}
                          disabled={r.dlqMessages === 0}>{t('admin.mq.retry')}</Button>
                      </Space>
                    ),
                  },
                ]}
              />
            )}
          </Card>
        </>
      ) : null}

      {/* Message Peek Drawer */}
      <Drawer
        title={`${t('admin.mq.peekTitle')}: ${peekQueue}`}
        open={peekOpen}
        onClose={() => setPeekOpen(false)}
        width={600}
      >
        {peekLoading ? <LoadingSpinner /> : peekMessages.length === 0 ? (
          <EmptyState title={t('admin.mq.noMessages')} />
        ) : (
          <div className={styles.msgList}>
            {peekMessages.map((msg, idx) => (
              <Card key={idx} size="small" className={styles.msgCard}
                title={
                  <Space size={4} wrap>
                    <Tag color="blue">#{idx}</Tag>
                    {msg.redelivered && <Tag color="orange">{t('admin.mq.redelivered')}</Tag>}
                    {msg.deathReason && <Tag color="red">{msg.deathReason}</Tag>}
                    <Text type="secondary" style={{ fontSize: 11 }}>{msg.contentType}</Text>
                    <Text type="secondary" style={{ fontSize: 11 }}>{msg.payloadBytes} bytes</Text>
                  </Space>
                }
                extra={
                  peekQueue.endsWith('.dlq') && (
                    <Button size="small" type="primary" danger icon={<RedoOutlined />}
                      loading={retryingIdx === idx}
                      onClick={() => handleRetrySingle(peekQueue, idx)}>
                      {t('admin.mq.retry')}
                    </Button>
                  )
                }
              >
                {msg.deathReason && (
                  <Descriptions size="small" column={2} style={{ marginBottom: 8 }}>
                    <Descriptions.Item label={t('admin.mq.deathReason')}>{msg.deathReason}</Descriptions.Item>
                    <Descriptions.Item label={t('admin.mq.deathQueue')}>{msg.deathQueue}</Descriptions.Item>
                  </Descriptions>
                )}
                <Paragraph
                  code
                  ellipsis={{ rows: 6, expandable: true, symbol: t('admin.mq.expand') }}
                  style={{ fontSize: 12, margin: 0, whiteSpace: 'pre-wrap', wordBreak: 'break-all' }}
                >
                  {msg.payload || t('admin.mq.emptyPayload')}
                </Paragraph>
              </Card>
            ))}
          </div>
        )}
      </Drawer>
    </div>
  );
};

export default MqMonitorPanel;

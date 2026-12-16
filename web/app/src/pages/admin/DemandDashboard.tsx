import React, { useState, useEffect, useCallback, useRef } from 'react';
import { Card, Row, Col, Statistic, Table, DatePicker, Select, message, Button, Alert, Skeleton } from 'antd';
import { LineChartOutlined, ThunderboltOutlined, ReloadOutlined } from '@ant-design/icons';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import { useDocumentTitle } from '../../hooks/useDocumentTitle';
import client from '../../api/client';
import { getDemandRoutes, DemandRoute } from '../../api/admin';
import EmptyState from '../../components/EmptyState';
import AdminPageHeader from '../../components/AdminPageHeader';
import styles from './DemandDashboard.module.css';
import { pageItemRender } from '../../utils/pagination';

const { RangePicker } = DatePicker;
const { Option } = Select;

interface DemandPoint {
  date: string;
  demand: number;
  lower_bound: number;
  upper_bound: number;
}

const DemandDashboard: React.FC = () => {
  // DEFECT D-12: 本页此前完全没有设置 document.title，浏览器标签停留在默认标题。
  useDocumentTitle('admin.demand.pageTitle', '需求预测');
  const { t } = useTranslation();
  const [loading, setLoading] = useState(false);
  const [demandData, setDemandData] = useState<DemandPoint[]>([]);
  const [route, setRoute] = useState('PEK-SHA');
  const [dateRange, setDateRange] = useState<[dayjs.Dayjs, dayjs.Dayjs]>([
    dayjs().startOf('month'),
    dayjs().endOf('month'),
  ]);
  const [emptyMessage, setEmptyMessage] = useState('');
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [routes, setRoutes] = useState<DemandRoute[]>([]);
  const abortRef = useRef<AbortController | null>(null);

  // Load available routes dynamically
  useEffect(() => {
    let cancelled = false;
    getDemandRoutes()
      .then(data => {
        if (!cancelled && data.length > 0) {
          setRoutes(data);
          // Ensure current route is valid
          if (!data.some(r => r.routeKey === route)) {
            setRoute(data[0].routeKey);
          }
        }
      })
      .catch(() => { /* ignore — fallback to default route */ });
    return () => { cancelled = true; };
  }, []);

  const fetchDemand = useCallback(async () => {
    // Cancel any in-flight request to prevent race conditions
    if (abortRef.current) {
      abortRef.current.abort();
    }
    const controller = new AbortController();
    abortRef.current = controller;

    setLoading(true);
    setEmptyMessage('');
    setErrorMsg(null);
    try {
      const [startDate, endDate] = dateRange;
      const res = await client.get('/api/optimize/demand', {
        params: {
          route,
          start_date: startDate.format('YYYY-MM-DD'),
          end_date: endDate.format('YYYY-MM-DD'),
        },
        signal: controller.signal,
      });
      if (res.data.code === 200) {
        const data = res.data.data || [];
        setDemandData(data);
        if (data.length === 0) {
          setEmptyMessage(t('admin.demand.modelLoading'));
        }
      } else {
        setDemandData([]);
        setEmptyMessage(res.data.message || t('admin.demand.fetchFailed'));
        setErrorMsg(res.data.message || t('admin.demand.fetchFailed'));
        message.warning(res.data.message || t('admin.demand.fetchFailed'));
      }
    } catch (err) {
      // Ignore abort errors (request was superseded)
      if (err instanceof Error && err.name === 'CanceledError') return;
      const msg = t('admin.demand.serviceUnavailable');
      message.error(msg);
      setDemandData([]);
      setEmptyMessage(msg);
      setErrorMsg(msg);
    } finally {
      if (abortRef.current === controller) {
        setLoading(false);
      }
    }
  }, [route, dateRange, t]);

  useEffect(() => {
    fetchDemand();
    return () => {
      if (abortRef.current) {
        abortRef.current.abort();
      }
    };
  }, [fetchDemand]);

  // Disable past dates and limit range to 30 days
  const disabledDate = useCallback((current: dayjs.Dayjs) => {
    if (!current) return false;
    // Disable past dates
    if (current.isBefore(dayjs(), 'day')) return true;
    return false;
  }, []);

  const onCalendarChange = useCallback((dates: [dayjs.Dayjs | null, dayjs.Dayjs | null] | null) => {
    if (dates && dates[0] && dates[1]) {
      // Limit range to 30 days
      if (dates[1].diff(dates[0], 'day') > 30) {
        message.warning(t('admin.demand.rangeLimitExceeded', { defaultValue: '日期范围不能超过 30 天' }));
        return;
      }
      setDateRange([dates[0], dates[1]]);
    }
  }, [t]);

  const handleRefresh = useCallback(() => {
    fetchDemand();
  }, [fetchDemand]);

  const totalDemand = Number(demandData.reduce((s, d) => s + d.demand, 0).toFixed(2));
  const avgDemand = demandData.length > 0 ? Math.round(totalDemand / demandData.length) : 0;
  const peakDemand = demandData.length > 0 ? Number(Math.max(...demandData.map(d => d.demand)).toFixed(2)) : 0;

  const columns = [
    { title: t('admin.demand.date'), dataIndex: 'date', width: 120 },
    { title: t('admin.demand.predictedDemand'), dataIndex: 'demand', width: 120, render: (v: number) => Math.round(v) },
    { title: t('admin.demand.lowerBound'), dataIndex: 'lower_bound', width: 100, render: (v: number) => Math.round(v) },
    { title: t('admin.demand.upperBound'), dataIndex: 'upper_bound', width: 100, render: (v: number) => Math.round(v) },
  ];

  return (
    <div className={styles.page} role="region" aria-label={t('admin.demand.title')} aria-busy={loading}>
      <AdminPageHeader
        icon={<LineChartOutlined aria-hidden="true" />}
        title={t('admin.demand.title')}
        subtitle={t('admin.demand.subtitle', { defaultValue: '航线需求预测与可视化' })}
        eyebrow={t('admin.demand.eyebrow', { defaultValue: 'Demand Forecast' })}
        extra={
          <Button icon={<ReloadOutlined />} onClick={handleRefresh} loading={loading}>
            {t('admin.demand.refresh', { defaultValue: '刷新' })}
          </Button>
        }
      />

      <Row gutter={[16, 16]} style={{ marginBottom: 16 }}>
        <Col xs={24} sm={8}>
          <Card size="small">
            {loading && demandData.length === 0 ? (
              <Skeleton active paragraph={{ rows: 1 }} />
            ) : (
              <Statistic
                title={t('admin.demand.totalDemand')}
                value={totalDemand}
                prefix={<LineChartOutlined aria-hidden="true" />}
                loading={loading}
              />
            )}
          </Card>
        </Col>
        <Col xs={24} sm={8}>
          <Card size="small">
            {loading && demandData.length === 0 ? (
              <Skeleton active paragraph={{ rows: 1 }} />
            ) : (
              <Statistic
                title={t('admin.demand.avgDemand')}
                value={avgDemand}
                prefix={<ThunderboltOutlined aria-hidden="true" />}
                loading={loading}
              />
            )}
          </Card>
        </Col>
        <Col xs={24} sm={8}>
          <Card size="small">
            {loading && demandData.length === 0 ? (
              <Skeleton active paragraph={{ rows: 1 }} />
            ) : (
              <Statistic
                title={t('admin.demand.peakDemand')}
                value={peakDemand}
                loading={loading}
              />
            )}
          </Card>
        </Col>
      </Row>

      <Card
        title={t('admin.demand.title')}
        extra={
          <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
            <Select
              value={route}
              onChange={setRoute}
              style={{ width: 140 }}
              aria-label={t('admin.demand.routeSelector')}
            >
              {routes.length > 0
                ? routes.map(r => <Option key={r.routeKey} value={r.routeKey}>{r.routeKey}</Option>)
                : <Option value={route}>{route}</Option>}
            </Select>
            <RangePicker
              value={dateRange}
              disabledDate={disabledDate}
              onCalendarChange={onCalendarChange}
              onChange={(dates) => {
                if (dates && dates[0] && dates[1]) {
                  setDateRange([dates[0], dates[1]]);
                }
              }}
              aria-label={t('admin.demand.dateRangeSelector')}
            />
          </div>
        }
      >
        {errorMsg && demandData.length === 0 ? (
          <Alert
            type="error"
            message={errorMsg}
            action={
              <Button size="small" onClick={handleRefresh} loading={loading}>
                {t('common.retry', { defaultValue: '重试' })}
              </Button>
            }
          />
        ) : loading ? (
          <Skeleton active paragraph={{ rows: 6 }} />
        ) : demandData.length > 0 ? (
          <Table
            dataSource={demandData}
            rowKey="date"
            columns={columns}
            size="small"
            pagination={{ pageSize: 10, itemRender: pageItemRender }}
          />
        ) : (
          <EmptyState
            title={t('admin.demand.emptyTitle')}
            description={emptyMessage || t('admin.demand.emptyDesc')}
          />
        )}
      </Card>
    </div>
  );
};

export default DemandDashboard;

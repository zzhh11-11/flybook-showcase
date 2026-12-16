import React, { useState, useEffect, useRef } from 'react';
import {
  Card,
  Form,
  Input,
  Button,
  Space,
  Timeline,
  Tag,
  Typography,
  Row,
  Col,
  Statistic,
  message,
  Alert,
  Descriptions,
} from 'antd';
import {
  AimOutlined,
  SwapOutlined,
  ClockCircleOutlined,
  EnvironmentOutlined,
  InfoCircleOutlined,
  FieldTimeOutlined,
  CheckCircleOutlined,
  SyncOutlined,
  WarningOutlined,
} from '@ant-design/icons';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import { useEntityLocalization } from '../hooks/useEntityLocalization';
import client from '../api/client';
import LoadingSpinner from '../components/LoadingSpinner';
import EmptyState from '../components/EmptyState';
import { useSearchParams } from 'react-router-dom';
import { formatPageTitle } from '../hooks/useDocumentTitle';
import { getApiErrorMessage } from '../utils/error';
import styles from './FlightTrackerPage.module.css';

const { Text, Paragraph } = Typography;

/**
 * Flight Status Types
 */
type FlightStatus = 'SCHEDULED' | 'BOARDING' | 'DEPARTED' | 'IN_AIR' | 'LANDED' | 'ARRIVED' | 'DELAYED' | 'CANCELLED';

interface FlightTrackingResult {
  flightNo: string;
  airline: string;
  status: FlightStatus;
  statusText: string;
  departure: {
    airport: string;
    airportName: string;
    city: string;
    scheduledTime: string;
    actualTime?: string;
    estimatedTime?: string;
    terminal?: string;
    gate?: string;
    delay?: number;
  };
  arrival: {
    airport: string;
    airportName: string;
    city: string;
    scheduledTime: string;
    actualTime?: string;
    estimatedTime?: string;
    terminal?: string;
    belt?: string;
    delay?: number;
  };
  aircraft?: string;
  progress?: number;
  currentPosition?: {
    latitude: number;
    longitude: number;
    altitude: number;
    groundSpeed: number;
  };
  events: {
    time: string;
    event: string;
    location?: string;
    description: string;
  }[];
}

/**
 * Flight Tracker Page
 */
const FlightTrackerPage: React.FC = () => {
  const { t } = useTranslation();
  const { cityName, airportName } = useEntityLocalization();
  const [searchLoading, setSearchLoading] = useState(false);
  const [trackingResult, setTrackingResult] = useState<FlightTrackingResult | null>(null);
  const [form] = Form.useForm();
  const [autoRefresh, setAutoRefresh] = useState(false);
  const handleTrackFlightRef = useRef<((flightNo?: string) => void) | null>(null);
  const [urlSearchParams] = useSearchParams();

  useEffect(() => {
    document.title = formatPageTitle(t('flightTracker.pageTitle'));
  }, [t]);

  // 从 URL 读取航班号参数，自动填入表单并触发查询（支持 AI 客服跳转和管理后台跳转）
  useEffect(() => {
    const flightNoParam = urlSearchParams.get('flightNo');
    if (flightNoParam) {
      form.setFieldValue('flightNo', flightNoParam);
      handleTrackFlight(flightNoParam);
    }
    // 只在 mount 时执行一次
  }, []);

  // Auto refresh every 30 seconds. Uses a ref to always call the latest
  // handleTrackFlight without re-creating the interval on every render.
  useEffect(() => {
    let interval: NodeJS.Timeout;
    if (autoRefresh && trackingResult) {
      interval = setInterval(() => {
        handleTrackFlightRef.current?.(trackingResult.flightNo);
      }, 30000);
    }
    return () => clearInterval(interval);
  }, [autoRefresh, trackingResult]);

  const handleTrackFlight = async (flightNo?: string) => {
    const queryFlightNo = flightNo || form.getFieldValue('flightNo');
    if (!queryFlightNo) {
      message.warning(t('flightTracker.inputRequired'));
      return;
    }

    setSearchLoading(true);
    try {
      const response = await client.get(`/api/flights/track/${queryFlightNo}`);
      if (response.data.code === 200) {
        setTrackingResult(normalizeTrackingData(response.data.data));
      } else {
        message.error(response.data.message || t('flightTracker.notFound'));
        setTrackingResult(null);
      }
    } catch (err) {
      // D-11 之后「航班不存在」这类业务失败返回真实 HTTP 404，axios 会走 reject 分支。
      // 这里必须取后端 message，否则用户从「航班不存在」退化成泛化的「查询失败」。
      message.error(getApiErrorMessage(err, t('flightTracker.searchFailed')));
      setTrackingResult(null);
    } finally {
      setSearchLoading(false);
    }
  };
  handleTrackFlightRef.current = handleTrackFlight;

  /**
   * Adapt backend flat flight payload to the nested FlightTrackingResult
   * expected by this page. Backend returns:
   *   { flightNo, departureAirport, arrivalAirport, departureTime,
   *     arrivalTime, status: "NORMAL"|..., aircraftType }
   * The page renders nested `departure`/`arrival` objects and an `events` list,
   * so missing fields would crash the render (DEFECT-008).
   */
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- normalizing arbitrary API response shape
  const normalizeTrackingData = (raw: any): FlightTrackingResult => {
    const depTime = raw.departureTime || raw.scheduledDepartureTime;
    const arrTime = raw.arrivalTime || raw.scheduledArrivalTime;
    const depCode = raw.departureAirport || raw.departure?.airport || '-';
    const arrCode = raw.arrivalAirport || raw.arrival?.airport || '-';
    const aircraft = raw.aircraftType || raw.aircraft;

    // Map backend status (NORMAL/DELAYED/CANCELLED/...) to UI enum.
    const rawStatus = (raw.status || 'SCHEDULED').toUpperCase();
    let status: FlightStatus;
    if (rawStatus === 'CANCELLED') status = 'CANCELLED';
    else if (rawStatus === 'DELAYED') status = 'DELAYED';
    else if (rawStatus === 'ARRIVED' || rawStatus === 'LANDED') status = 'ARRIVED';
    else if (rawStatus === 'DEPARTED' || rawStatus === 'IN_AIR') status = 'DEPARTED';
    else if (rawStatus === 'BOARDING') status = 'BOARDING';
    else status = 'SCHEDULED';

    const statusTextMap: Record<FlightStatus, string> = {
      SCHEDULED: t('flightTracker.statusScheduled'),
      BOARDING: t('flightTracker.statusBoarding'),
      DEPARTED: t('flightTracker.statusDeparted'),
      IN_AIR: t('flightTracker.statusInAir'),
      LANDED: t('flightTracker.statusLanded'),
      ARRIVED: t('flightTracker.statusArrived'),
      DELAYED: t('flightTracker.statusDelayed'),
      CANCELLED: t('flightTracker.statusCancelled'),
    };

    const now = Date.now();
    const depMs = depTime ? new Date(depTime).getTime() : 0;
    const arrMs = arrTime ? new Date(arrTime).getTime() : 0;
    let progress = 0;
    if (depMs && arrMs) {
      if (now <= depMs) progress = 0;
      else if (now >= arrMs) progress = 100;
      else progress = Math.round(((now - depMs) / (arrMs - depMs)) * 100);
    }

    // The backend exposes a static schedule status (commonly "NORMAL"), it does not
    // advance with the clock. Reconcile it with the time-derived progress so a flight
    // that has already departed/landed is not shown as "计划中" while its progress
    // bar reads 100%. Explicit terminal/disrupted statuses stay authoritative.
    if (status === 'SCHEDULED' && depMs && arrMs) {
      if (now >= arrMs) status = 'ARRIVED';
      else if (now >= depMs) status = 'DEPARTED';
    }

    return {
      flightNo: raw.flightNo || '',
      airline: raw.airline || '',
      status,
      statusText: raw.statusText || statusTextMap[status],
      departure: {
        airport: depCode,
        airportName: raw.departureAirportName || raw.departure?.airportName || depCode,
        city: raw.departureCity || raw.departure?.city || depCode,
        scheduledTime: depTime,
        actualTime: raw.departure?.actualTime,
        estimatedTime: raw.departure?.estimatedTime,
        terminal: raw.departure?.terminal,
        gate: raw.departure?.gate,
        delay: raw.departure?.delay,
      },
      arrival: {
        airport: arrCode,
        airportName: raw.arrivalAirportName || raw.arrival?.airportName || arrCode,
        city: raw.arrivalCity || raw.arrival?.city || arrCode,
        scheduledTime: arrTime,
        actualTime: raw.arrival?.actualTime,
        estimatedTime: raw.arrival?.estimatedTime,
        terminal: raw.arrival?.terminal,
        belt: raw.arrival?.belt,
        delay: raw.arrival?.delay,
      },
      aircraft,
      progress,
      events: raw.events && Array.isArray(raw.events) && raw.events.length > 0
        ? raw.events
        : [
            { time: depTime, event: t('flightTracker.eventTakeoff'), location: depCode, description: t('flightTracker.eventTakeoffDesc', { airport: depCode }) },
            { time: arrTime, event: t('flightTracker.eventArrival'), location: arrCode, description: t('flightTracker.eventArrivalDesc', { airport: arrCode }) },
          ],
    };
  };

  const getStatusColor = (status: FlightStatus) => {
    const colors: Record<FlightStatus, string> = {
      SCHEDULED: 'blue',
      BOARDING: 'cyan',
      DEPARTED: 'processing',
      IN_AIR: 'purple',
      LANDED: 'green',
      ARRIVED: 'green',
      DELAYED: 'orange',
      CANCELLED: 'red',
    };
    return colors[status] || 'default';
  };

  const getStatusIcon = (status: FlightStatus) => {
    const icons: Record<FlightStatus, React.ReactNode> = {
      SCHEDULED: <ClockCircleOutlined />,
      BOARDING: <InfoCircleOutlined />,
      DEPARTED: <SwapOutlined />,
      IN_AIR: <SyncOutlined spin />,
      LANDED: <CheckCircleOutlined />,
      ARRIVED: <CheckCircleOutlined />,
      DELAYED: <WarningOutlined />,
      CANCELLED: <WarningOutlined />,
    };
    return icons[status] || <InfoCircleOutlined />;
  };

  const formatTime = (time: string) => {
    return dayjs(time).format('HH:mm');
  };

  const formatDateTime = (time: string) => {
    return dayjs(time).format('MM/DD HH:mm');
  };

  return (
    <div className={`${styles.page} flight-tracker-page`}>
      <div className={styles.pageHeader}>
        <div className={styles.pageHeaderText}>
          <span className={styles.kicker}>{t('flightTracker.pageTitle', { defaultValue: '航班追踪' })}</span>
          <h1 className={styles.pageTitle}>{t('flightTracker.title', { defaultValue: '航班追踪' })}</h1>
          <p className={styles.subtitle}>
            {t('flightTracker.pageSubtitle', { defaultValue: '实时掌握航班动态与延误信息' })}
          </p>
        </div>
      </div>

      <Card
        className={styles.searchCard}
        styles={{ body: { padding: '28px 28px 24px' } }}
      >
        <Form form={form} layout="horizontal" style={{ marginBottom: 0 }}>
          <Space.Compact style={{ width: '100%' }}>
            <Form.Item name="flightNo" rules={[{ required: true, message: t('flightTracker.inputRequired') }]} style={{ flex: 1, marginBottom: 0 }}>
              <Input
                placeholder={t('flightTracker.flightNoPlaceholder')}
                size="large"
                prefix={<AimOutlined />}
                maxLength={10}
                onPressEnter={() => handleTrackFlight()}
              />
            </Form.Item>
            <Button
              type="primary"
              size="large"
              onClick={() => handleTrackFlight()}
              loading={searchLoading}
            >
              {t('flightTracker.search')}
            </Button>
          </Space.Compact>
        </Form>

        {searchLoading ? (
          <div style={{ marginTop: 20 }}>
            <LoadingSpinner tip={t('flightTracker.loadingTip')} />
          </div>
        ) : trackingResult ? (
          <div className="tracking-result">
            <Alert
              className={styles.trackInfo}
              type="info"
              showIcon
              icon={<SyncOutlined />}
              message={t('flightTracker.trackingInfo')}
              description={t('flightTracker.autoRefreshHint', { airline: trackingResult.airline })}
              style={{ marginBottom: 16 }}
              action={
                <Button
                  size="small"
                  type={autoRefresh ? 'primary' : 'default'}
                  onClick={() => setAutoRefresh(!autoRefresh)}
                >
                  {autoRefresh ? t('flightTracker.autoRefreshOn') : t('flightTracker.autoRefreshOff')}
                </Button>
              }
            />

            {/* Flight Header */}
            <Card className={styles.resultCard} style={{ marginBottom: 16 }}>
              <Row gutter={16} align="middle">
                <Col span={8}>
                  <Statistic
                    title={t('flightTracker.flightNoLabel')}
                    value={trackingResult.flightNo}
                    prefix={<AimOutlined />}
                    valueStyle={{ fontSize: '1.5rem' }}
                  />
                </Col>
                <Col span={8}>
                  <Statistic
                    title={t('flightTracker.progress')}
                    value={trackingResult.progress || 0}
                    suffix="%"
                    prefix={<SwapOutlined />}
                    valueStyle={{ color: '#4F46E5', fontSize: '1.5rem' }}
                  />
                </Col>
                <Col span={8}>
                  <Tag
                    color={getStatusColor(trackingResult.status)}
                    icon={getStatusIcon(trackingResult.status)}
                    style={{ fontSize: '1rem', padding: '8px 16px', marginLeft: 16 }}
                  >
                    {trackingResult.statusText}
                  </Tag>
                </Col>
              </Row>

              {trackingResult.currentPosition && (
                <Alert
                  type="success"
                  style={{ marginTop: 16 }}
                  message={
                    <Space>
                      <EnvironmentOutlined />
                      <span>
                        {t('flightTracker.currentPosition')}: {trackingResult.currentPosition.latitude.toFixed(4)}°N,{' '}
                        {trackingResult.currentPosition.longitude.toFixed(4)}°E
                      </span>
                      <Tag>{t('flightTracker.altitude', { value: trackingResult.currentPosition.altitude.toFixed(0) })}</Tag>
                      <Tag>{t('flightTracker.speed', { value: trackingResult.currentPosition.groundSpeed.toFixed(0) })}</Tag>
                    </Space>
                  }
                />
              )}
            </Card>

            <Row gutter={16}>
              {/* Departure */}
              <Col xs={24} md={12}>
                <Card className={`${styles.resultCard} ${styles.legCard}`} title={t('flightTracker.departure')} style={{ height: '100%' }}>
                  <Descriptions column={1} size="small">
                    <Descriptions.Item label={t('flightTracker.airport')}>
                      <Text strong>{trackingResult.departure.airport}</Text>
                      <Text type="secondary" style={{ marginLeft: 8 }}>
                        {airportName(trackingResult.departure.airport, trackingResult.departure.airportName)}
                      </Text>
                    </Descriptions.Item>
                    <Descriptions.Item label={t('flightTracker.city')}>{cityName(trackingResult.departure.city)}</Descriptions.Item>
                    <Descriptions.Item label={t('flightTracker.terminal')}>
                      {trackingResult.departure.terminal || '-'}
                    </Descriptions.Item>
                    <Descriptions.Item label={t('flightTracker.gate')}>
                      {trackingResult.departure.gate || '-'}
                    </Descriptions.Item>
                  </Descriptions>

                  <div style={{ marginTop: 16 }}>
                    <Row gutter={16}>
                      <Col span={12}>
                        <Text type="secondary" className={styles.legTimeLabel}>{t('flightTracker.scheduledDeparture')}</Text>
                        <div className={styles.legTime}>{formatTime(trackingResult.departure.scheduledTime)}</div>
                      </Col>
                      <Col span={12}>
                        <Text type="secondary" className={styles.legTimeLabel}>{t('flightTracker.actualDeparture')}</Text>
                        <div className={`${styles.legTime} ${trackingResult.departure.delay && trackingResult.departure.delay > 0 ? styles.legTimeDelayed : styles.legTimeOk}`}>
                          {trackingResult.departure.actualTime ? formatTime(trackingResult.departure.actualTime) : '-'}
                        </div>
                      </Col>
                    </Row>
                    {trackingResult.departure.delay && trackingResult.departure.delay > 0 && (
                      <Tag color="orange" style={{ marginTop: 8 }}>
                        {t('flightTracker.delayMinutes', { delay: trackingResult.departure.delay })}
                      </Tag>
                    )}
                  </div>
                </Card>
              </Col>

              {/* Arrival */}
              <Col xs={24} md={12}>
                <Card className={`${styles.resultCard} ${styles.legCard}`} title={t('flightTracker.arrival')} style={{ height: '100%' }}>
                  <Descriptions column={1} size="small">
                    <Descriptions.Item label={t('flightTracker.airport')}>
                      <Text strong>{trackingResult.arrival.airport}</Text>
                      <Text type="secondary" style={{ marginLeft: 8 }}>
                        {airportName(trackingResult.arrival.airport, trackingResult.arrival.airportName)}
                      </Text>
                    </Descriptions.Item>
                    <Descriptions.Item label={t('flightTracker.city')}>{cityName(trackingResult.arrival.city)}</Descriptions.Item>
                    <Descriptions.Item label={t('flightTracker.terminal')}>
                      {trackingResult.arrival.terminal || '-'}
                    </Descriptions.Item>
                    <Descriptions.Item label={t('flightTracker.belt')}>
                      {trackingResult.arrival.belt || '-'}
                    </Descriptions.Item>
                  </Descriptions>

                  <div style={{ marginTop: 16 }}>
                    <Row gutter={16}>
                      <Col span={12}>
                        <Text type="secondary" className={styles.legTimeLabel}>{t('flightTracker.scheduledArrival')}</Text>
                        <div className={styles.legTime}>{formatTime(trackingResult.arrival.scheduledTime)}</div>
                      </Col>
                      <Col span={12}>
                        <Text type="secondary" className={styles.legTimeLabel}>{t('flightTracker.estimatedArrival')}</Text>
                        <div className={`${styles.legTime} ${trackingResult.arrival.delay && trackingResult.arrival.delay > 0 ? styles.legTimeDelayed : ''}`}>
                          {trackingResult.arrival.estimatedTime ? formatTime(trackingResult.arrival.estimatedTime) : formatTime(trackingResult.arrival.scheduledTime)}
                        </div>
                      </Col>
                    </Row>
                    {trackingResult.arrival.delay && trackingResult.arrival.delay > 0 && (
                      <Tag color="orange" style={{ marginTop: 8 }}>
                        {t('flightTracker.delayMinutes', { delay: trackingResult.arrival.delay })}
                      </Tag>
                    )}
                  </div>
                </Card>
              </Col>
            </Row>

            {/* Flight Timeline */}
            <Card className={styles.resultCard} title={t('flightTracker.timelineTitle')} style={{ marginTop: 16 }}>
              <Timeline
                mode="left"
                items={trackingResult.events.map((event, index) => ({
                  color: index === 0 ? 'blue' : index === trackingResult.events.length - 1 ? 'green' : 'gray',
                  dot: index === 0 ? <FieldTimeOutlined /> : index === trackingResult.events.length - 1 ? <CheckCircleOutlined /> : undefined,
                  children: (
                    <div>
                      <Space>
                        <Text strong>{formatDateTime(event.time)}</Text>
                        <Tag>{event.event}</Tag>
                      </Space>
                      {event.location && (
                        <Text type="secondary" style={{ marginLeft: 8 }}>
                          <EnvironmentOutlined /> {event.location}
                        </Text>
                      )}
                      <Paragraph type="secondary" style={{ marginBottom: 0, marginTop: 4 }}>
                        {event.description}
                      </Paragraph>
                    </div>
                  ),
                }))}
              />
            </Card>
          </div>
        ) : (
          <EmptyState
            icon={<AimOutlined style={{ fontSize: 64, color: '#E5E7EB' }} />}
            title={t('flightTracker.emptyTitle')}
            description={t('flightTracker.emptyDescription')}
          />
        )}
      </Card>
    </div>
  );
};

export default FlightTrackerPage;

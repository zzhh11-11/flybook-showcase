import React, { useCallback, useEffect, useRef, useState } from 'react';
import { Card, Tag, Tooltip, Button, Space, Typography, Badge, message as antdMessage } from 'antd';
import { ReloadOutlined, ClockCircleOutlined, EnvironmentOutlined, CheckCircleOutlined, ExclamationCircleOutlined, ThunderboltOutlined } from '@ant-design/icons';
import { motion, AnimatePresence } from 'framer-motion';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { FlightVO } from '../types';
import styles from './FlightTracker.module.css';

const { Text } = Typography;

interface FlightTrackerProps {
  flight: FlightVO;
  /** Polling interval in ms (default 30000 = 30s) */
  pollInterval?: number;
  /** Optional async loader returning a status snapshot */
  loadStatus?: () => Promise<TrackerStatus | null>;
  /** Maximum number of consecutive failed polls before surfacing an error UI.
   * Defaults to 3. */
  maxRetries?: number;
}

export interface TrackerStatus {
  status: 'SCHEDULED' | 'NORMAL' | 'DELAYED' | 'CANCELLED' | 'BOARDING' | 'DEPARTED' | 'ARRIVED';
  delayMinutes?: number;
  newDepartureTime?: string;
  newArrivalTime?: string;
  gate?: string;
  terminal?: string;
  message?: string;
  updatedAt: string;
}

const STATUS_LABELS: Record<TrackerStatus['status'], { labelKey: string; color: string }> = {
  SCHEDULED: { labelKey: 'flightTracker.statusScheduled', color: 'blue' },
  NORMAL: { labelKey: 'flightTracker.statusNormal', color: 'green' },
  DELAYED: { labelKey: 'flightTracker.statusDelayed', color: 'orange' },
  CANCELLED: { labelKey: 'flightTracker.statusCancelled', color: 'red' },
  BOARDING: { labelKey: 'flightTracker.statusBoarding', color: 'blue' },
  DEPARTED: { labelKey: 'flightTracker.statusDeparted', color: 'cyan' },
  ARRIVED: { labelKey: 'flightTracker.statusArrived', color: 'green' },
};

/**
 * Build a synthetic tracker snapshot from a FlightVO. The backend may not yet
 * expose a real-time status endpoint, so this fallback derives a meaningful
 * status from the scheduled times and flight.status field.
 */
function buildStatusFromFlight(flight: FlightVO): TrackerStatus {
  const now = dayjs();
  const dep = dayjs(flight.departureTime);
  const arr = dayjs(flight.arrivalTime);
  let status: TrackerStatus['status'] = 'SCHEDULED';
  if (flight.status === 'CANCELLED') status = 'CANCELLED';
  else if (flight.status === 'DELAYED') status = 'DELAYED';
  else if (now.isAfter(arr)) status = 'ARRIVED';
  else if (now.isAfter(dep)) status = 'DEPARTED';
  else if (now.isAfter(dep.subtract(30, 'minute')) && now.isBefore(dep)) status = 'BOARDING';
  return { status, updatedAt: new Date().toISOString() };
}

const FlightTracker: React.FC<FlightTrackerProps> = ({
  flight,
  pollInterval = 30000,
  loadStatus,
  maxRetries = 3,
}) => {
  const { t } = useTranslation();
  const [status, setStatus] = useState<TrackerStatus>(() => buildStatusFromFlight(flight));
  const [loading, setLoading] = useState(false);
  const [lastUpdate, setLastUpdate] = useState<string>(new Date().toISOString());
  const [isLive, setIsLive] = useState(!!loadStatus);
  const [consecutiveErrors, setConsecutiveErrors] = useState(0);
  const [showError, setShowError] = useState(false);
  const previousStatusRef = useRef<TrackerStatus['status']>(status.status);

  const fetchStatus = useCallback(async () => {
    if (loading) return;
    setLoading(true);
    try {
      let next: TrackerStatus | null = null;
      if (loadStatus) {
        next = await loadStatus();
      }
      if (!next) {
        next = buildStatusFromFlight(flight);
      }
      // Detect change to trigger animation
      if (next.status !== previousStatusRef.current) {
        previousStatusRef.current = next.status;
      }
      setStatus(next);
      setLastUpdate(new Date().toISOString());
      setConsecutiveErrors(0);
      setShowError(false);
    } catch (err) {
      // Use the synthetic fallback so the UI never goes blank, but track
      // failures so we can surface them after `maxRetries` consecutive errors.
      setStatus(buildStatusFromFlight(flight));
      setLastUpdate(new Date().toISOString());
      setConsecutiveErrors((prev) => {
        const next = prev + 1;
        if (next >= maxRetries) {
          setShowError(true);
        }
        return next;
      });
      if (consecutiveErrors + 1 >= maxRetries) {
        antdMessage.warning(t('flightTracker.fetchFailedWarning'));
      }
      // Still report the failure through the console for diagnosis without
      // surprising the user on every poll.
      // eslint-disable-next-line no-console
      console.warn('FlightTracker fetch failed:', err instanceof Error ? err.message : err);
    } finally {
      setLoading(false);
    }
  }, [flight, loadStatus, loading, maxRetries, consecutiveErrors]);

  useEffect(() => {
    if (!isLive) return;
    const timer = setInterval(() => {
      fetchStatus();
    }, pollInterval);
    return () => clearInterval(timer);
  }, [isLive, pollInterval, fetchStatus]);

  // Reset transient error state when the user explicitly resumes.
  const handleToggle = useCallback(() => {
    setIsLive((prev) => {
      if (prev) {
        // Going from live -> paused: nothing to clean up beyond the timer.
      } else {
        // Resuming: clear error state and trigger an immediate fetch.
        setConsecutiveErrors(0);
        setShowError(false);
        fetchStatus();
      }
      return !prev;
    });
  }, [fetchStatus]);

  const handleManualRefresh = useCallback(() => {
    fetchStatus();
  }, [fetchStatus]);

  const cfg = STATUS_LABELS[status.status] || STATUS_LABELS.NORMAL;
  const depTime = status.newDepartureTime || flight.departureTime;
  const arrTime = status.newArrivalTime || flight.arrivalTime;
  const isStale = dayjs().diff(dayjs(lastUpdate), 'minute') > 5;

  return (
    <Card
      className={styles.card}
      size="small"
      title={
        <Space>
          <Badge
            status={showError ? 'error' : isLive ? 'processing' : 'default'}
          />
          <ThunderboltOutlined style={{ color: '#007583' }} aria-hidden="true" />
          <Text strong>{t('flightTracker.realtimeDynamic')}</Text>
          <Tag color={cfg.color} className={styles.statusTag}>{t(cfg.labelKey)}</Tag>
          {status.status === 'DELAYED' && status.delayMinutes != null && status.delayMinutes > 0 && (
            <Tag color="orange" className={styles.statusTag}>
              {t('flightTracker.delayedMinutes', { minutes: status.delayMinutes })}
            </Tag>
          )}
        </Space>
      }
      extra={
        <Space size={4}>
          <Tooltip title={isLive ? t('flightTracker.autoRefreshSeconds', { seconds: Math.round(pollInterval / 1000) }) : t('flightTracker.paused')}>
            <Button
              type="text"
              size="small"
              icon={<ReloadOutlined spin={loading} aria-hidden="true" />}
              onClick={handleManualRefresh}
              loading={loading}
              aria-label={t('flightTracker.refreshNowAria')}
            >
              {t('flightTracker.refresh')}
            </Button>
          </Tooltip>
          <Tooltip title={isLive ? t('flightTracker.pauseAutoRefresh') : t('flightTracker.resumeAutoRefresh')}>
            <Button
              type="text"
              size="small"
              onClick={handleToggle}
              aria-label={isLive ? t('flightTracker.pauseAutoRefresh') : t('flightTracker.resumeAutoRefresh')}
            >
              {isLive ? t('flightTracker.pause') : t('flightTracker.resume')}
            </Button>
          </Tooltip>
        </Space>
      }
    >
      <AnimatePresence mode="wait">
        <motion.div
          key={status.status}
          initial={{ opacity: 0, y: 4 }}
          animate={{ opacity: 1, y: 0 }}
          exit={{ opacity: 0, y: -4 }}
          transition={{ duration: 0.25 }}
        >
          {/* Timeline */}
          <div className={styles.timeline}>
            <TimelineNode
              icon={<EnvironmentOutlined aria-hidden="true" />}
              label={t('flightTracker.timelineDeparture')}
              time={depTime}
              subLabel={flight.departureCity}
              active={['SCHEDULED', 'NORMAL', 'DELAYED', 'BOARDING', 'DEPARTED', 'ARRIVED'].includes(status.status)}
            />
            <div className={styles.connector} />
            <TimelineNode
              icon={status.status === 'BOARDING' ? <ClockCircleOutlined aria-hidden="true" /> : <EnvironmentOutlined aria-hidden="true" />}
              label={status.status === 'BOARDING' ? t('flightTracker.timelineBoarding') : status.status === 'SCHEDULED' ? t('flightTracker.statusScheduled') : t('flightTracker.statusInAir')}
              time={null}
              subLabel={
                status.gate ? `${status.terminal || ''} ${status.gate}`.trim() :
                (status.status === 'BOARDING' ? t('flightTracker.pleaseBoardSoon') : t('flightTracker.onTime'))
              }
              active={['BOARDING', 'DEPARTED', 'ARRIVED'].includes(status.status)}
              highlight={status.status === 'BOARDING'}
            />
            <div className={styles.connector} />
            <TimelineNode
              icon={status.status === 'ARRIVED' ? <CheckCircleOutlined aria-hidden="true" /> : <EnvironmentOutlined aria-hidden="true" />}
              label={t('flightTracker.timelineArrival')}
              time={arrTime}
              subLabel={flight.arrivalCity}
              active={status.status === 'ARRIVED'}
              highlight={status.status === 'ARRIVED'}
            />
          </div>

          {status.message && (
            <div className={styles.message}>
              <ExclamationCircleOutlined style={{ color: '#F59E0B', marginRight: 6 }} aria-hidden="true" />
              <Text type="warning">{status.message}</Text>
            </div>
          )}

          {showError && (
            <div
              className={styles.message}
              role="alert"
              aria-live="polite"
              style={{ color: '#DC2626', background: '#FEF2F2', borderRadius: 6, padding: '6px 10px' }}
            >
              <ExclamationCircleOutlined style={{ color: '#DC2626', marginRight: 6 }} aria-hidden="true" />
              <Text type="danger" style={{ fontSize: 12 }}>
                {t('flightTracker.consecutiveErrors', { count: consecutiveErrors })}
              </Text>
            </div>
          )}

          <div className={styles.footer}>
            <Text type="secondary" style={{ fontSize: 12 }}>
              {t('flightTracker.lastUpdate')}: {dayjs(lastUpdate).format('HH:mm:ss')}
              {isStale && <span className={styles.stale}> · {t('flightTracker.dataStale')}</span>}
            </Text>
          </div>
        </motion.div>
      </AnimatePresence>
    </Card>
  );
};

const TimelineNode: React.FC<{
  icon: React.ReactNode;
  label: string;
  time: string | null;
  subLabel?: string;
  active?: boolean;
  highlight?: boolean;
}> = ({ icon, label, time, subLabel, active, highlight }) => (
  <div className={`${styles.node} ${active ? styles.nodeActive : ''} ${highlight ? styles.nodeHighlight : ''}`}>
    <div className={styles.nodeIcon}>{icon}</div>
    <div className={styles.nodeContent}>
      <div className={styles.nodeLabel}>{label}</div>
      {time && <div className={styles.nodeTime}>{dayjs(time).format('MM-DD HH:mm')}</div>}
      {subLabel && <div className={styles.nodeSub}>{subLabel}</div>}
    </div>
  </div>
);

export default FlightTracker;

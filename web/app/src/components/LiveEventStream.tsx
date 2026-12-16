import React, { useEffect, useRef, useState } from 'react';
import { Empty, Tag, Tooltip, Typography } from 'antd';
import { motion, AnimatePresence } from 'framer-motion';
import { ThunderboltOutlined, CheckCircleOutlined, DollarOutlined, UserAddOutlined, RocketOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { TFunction } from 'i18next';
import styles from './LiveEventStream.module.css';

const { Text } = Typography;

export type LiveEventType = 'order' | 'payment' | 'user' | 'flight' | 'system';

export interface LiveEvent {
  id: string;
  type: LiveEventType;
  title: string;
  description?: string;
  timestamp: number;
  /** Optional color override. */
  color?: string;
}

export interface LiveEventStreamProps {
  events: LiveEvent[];
  maxItems?: number;
  height?: number;
  emptyText?: string;
}

// color 同时用于标记文字与图标，bg 是它背后的浅色底。
// 每一对都按 WCAG AA 挑过（浅底上 ≥4.5:1），否则 10px 的标签根本读不清。
const TYPE_META: Record<LiveEventType, { color: string; bg: string; icon: React.ReactNode; labelKey: string }> = {
  order: { color: '#4338CA', bg: '#EEF2FF', icon: <ThunderboltOutlined />, labelKey: 'liveEvent.order' },
  payment: { color: '#15803D', bg: '#DCFCE7', icon: <DollarOutlined />, labelKey: 'liveEvent.payment' },
  user: { color: '#B45309', bg: '#FEF3C7', icon: <UserAddOutlined />, labelKey: 'liveEvent.user' },
  flight: { color: '#6D28D9', bg: '#EDE9FE', icon: <RocketOutlined />, labelKey: 'liveEvent.flight' },
  system: { color: '#475569', bg: '#F1F5F9', icon: <CheckCircleOutlined />, labelKey: 'liveEvent.system' },
};

const formatTime = (ts: number): string => {
  const d = new Date(ts);
  const hh = `${d.getHours()}`.padStart(2, '0');
  const mm = `${d.getMinutes()}`.padStart(2, '0');
  const ss = `${d.getSeconds()}`.padStart(2, '0');
  return `${hh}:${mm}:${ss}`;
};

const formatAge = (t: TFunction, sec: number): string => {
  if (sec < 5) return t('liveEvent.justNow');
  if (sec < 60) return t('liveEvent.secondsAgo', { sec });
  if (sec < 3600) return t('liveEvent.minutesAgo', { min: Math.floor(sec / 60) });
  if (sec < 86400) return t('liveEvent.hoursAgo', { h: Math.floor(sec / 3600) });
  return t('liveEvent.daysAgo', { d: Math.floor(sec / 86400) });
};

const LiveEventStream: React.FC<LiveEventStreamProps> = ({
  events,
  maxItems = 50,
  height,
  emptyText,
}) => {
  const { t } = useTranslation();
  const resolvedEmptyText = emptyText ?? t('liveEvent.waitingEvents');
  const [now, setNow] = useState(Date.now());
  const containerRef = useRef<HTMLDivElement | null>(null);
  const lastCountRef = useRef(events.length);

  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(id);
  }, []);

  // Auto-scroll to top when new events arrive
  useEffect(() => {
    if (events.length > lastCountRef.current && containerRef.current) {
      containerRef.current.scrollTo({ top: 0, behavior: 'smooth' });
    }
    lastCountRef.current = events.length;
  }, [events.length]);

  const visible = events.slice(0, maxItems);

  const scrollable = typeof height === 'number' && height > 0;

  return (
    <div className={styles.container} style={scrollable ? { maxHeight: height } : undefined}>
      <div className={styles.header}>
        <Text strong className={styles.headerTitle}>{t('liveEvent.title')}</Text>
        <Tag color="processing" className={styles.countTag}>
          {t('liveEvent.eventCount', { count: events.length })}
        </Tag>
      </div>
      <div
        className={styles.scroll}
        ref={containerRef}
        style={scrollable ? { overflowY: 'auto' } : undefined}
      >
        {visible.length === 0 ? (
          <div className={styles.empty}>
            <Empty description={resolvedEmptyText} />
          </div>
        ) : (
          <AnimatePresence initial={false}>
            {visible.map((event) => {
              const meta = TYPE_META[event.type] || TYPE_META.system;
              const ageSec = Math.max(0, Math.floor((now - event.timestamp) / 1000));
              return (
                <motion.div
                  key={event.id}
                  layout
                  initial={{ opacity: 0, x: -16, scale: 0.96 }}
                  animate={{ opacity: 1, x: 0, scale: 1 }}
                  exit={{ opacity: 0, x: 20, scale: 0.95 }}
                  transition={{ duration: 0.25, ease: 'easeOut' }}
                  className={styles.eventRow}
                >
                  <div
                    className={styles.iconCircle}
                    style={{ background: event.color || meta.bg, color: meta.color }}
                  >
                    {meta.icon}
                  </div>
                  <div className={styles.eventBody}>
                    <div className={styles.eventHeader}>
                      <Text strong className={styles.eventTitle}>{event.title}</Text>
                      {/* 自定义色值交给 AntD 会把底色铺成实色、文字强制白色（2.14:1）。
                          这里改为浅色底 + 深色字，标签在 10px 下也读得清。 */}
                      <Tag
                        bordered={false}
                        className={styles.typeTag}
                        style={{ background: meta.bg, color: meta.color }}
                      >
                        {t(meta.labelKey)}
                      </Tag>
                    </div>
                    {event.description && (
                      <Text type="secondary" className={styles.eventDescription}>
                        {event.description}
                      </Text>
                    )}
                  </div>
                  <Tooltip title={new Date(event.timestamp).toLocaleString()}>
                    <Text type="secondary" className={styles.eventTime}>
                      {formatAge(t, ageSec)}
                      <br />
                      <span className={styles.eventTimeAbs}>{formatTime(event.timestamp)}</span>
                    </Text>
                  </Tooltip>
                </motion.div>
              );
            })}
          </AnimatePresence>
        )}
      </div>
    </div>
  );
};

export default LiveEventStream;

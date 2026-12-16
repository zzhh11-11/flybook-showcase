import React, { useMemo } from 'react';
import { Badge, Space, Tooltip, Typography } from 'antd';
import {
  CheckCircleFilled,
  LoadingOutlined,
  PauseCircleFilled,
  ReloadOutlined,
  WarningFilled,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { RefreshStatus } from '../hooks/useAutoRefresh';
import styles from './LiveDataIndicator.module.css';

const { Text } = Typography;

export interface LiveDataIndicatorProps {
  status: RefreshStatus;
  enabled: boolean;
  lastUpdate: number | null;
  /** Polling interval in milliseconds (used for relative time wording). */
  intervalMs?: number;
  onToggle?: (next: boolean) => void;
  onRefresh?: () => void;
  compact?: boolean;
}

const LiveDataIndicator: React.FC<LiveDataIndicatorProps> = ({
  status,
  enabled,
  lastUpdate,
  intervalMs = 30000,
  onToggle,
  onRefresh,
  compact = false,
}) => {
  const { t } = useTranslation();
  const [, setTick] = React.useState(0);

  // Refresh relative time display every 10 seconds
  React.useEffect(() => {
    const id = setInterval(() => setTick(v => v + 1), 10000);
    return () => clearInterval(id);
  }, []);

  const formatRelative = (ts: number | null): string => {
    if (!ts) return t('admin.live.relativeTime.never', { defaultValue: '—' });
    const diff = Math.max(0, Date.now() - ts);
    if (diff < 1000) return t('admin.live.relativeTime.justNow', { defaultValue: '刚刚' });
    const sec = Math.floor(diff / 1000);
    if (sec < 60) return t('admin.live.relativeTime.secondsAgo', { count: sec, defaultValue: `${sec} 秒前` });
    const min = Math.floor(sec / 60);
    if (min < 60) return t('admin.live.relativeTime.minutesAgo', { count: min, defaultValue: `${min} 分钟前` });
    const hr = Math.floor(min / 60);
    return t('admin.live.relativeTime.hoursAgo', { count: hr, defaultValue: `${hr} 小时前` });
  };

  const STATUS_META: Record<
    RefreshStatus,
    { color: string; label: string; icon: React.ReactNode; tooltip: string }
  > = {
    idle: {
      color: '#64748B',
      label: t('admin.live.status.idle', { defaultValue: '空闲' }),
      icon: <PauseCircleFilled />,
      tooltip: t('admin.live.status.idleTooltip', { defaultValue: '暂无数据更新' }),
    },
    fetching: {
      color: '#2563EB',
      label: t('admin.live.status.fetching', { defaultValue: '刷新中' }),
      icon: <LoadingOutlined spin />,
      tooltip: t('admin.live.status.fetchingTooltip', { defaultValue: '正在拉取最新数据' }),
    },
    success: {
      color: '#10B981',
      label: t('admin.live.status.success', { defaultValue: '已同步' }),
      icon: <CheckCircleFilled />,
      tooltip: t('admin.live.status.successTooltip', { defaultValue: '数据已是最新' }),
    },
    error: {
      color: '#EF4444',
      label: t('admin.live.status.error', { defaultValue: '同步失败' }),
      icon: <WarningFilled />,
      tooltip: t('admin.live.status.errorTooltip', { defaultValue: '请检查网络或刷新' }),
    },
  };

  const meta = STATUS_META[status];

  const intervalLabel = useMemo(() => {
    if (intervalMs >= 60000) {
      const count = Math.round(intervalMs / 60000);
      return t('admin.live.interval.minutes', { count, defaultValue: `${count} 分钟` });
    }
    const count = Math.round(intervalMs / 1000);
    return t('admin.live.interval.seconds', { count, defaultValue: `${count} 秒` });
  }, [intervalMs, t]);

  const badge = (
    <Badge
      color={enabled ? meta.color : '#64748B'}
      text={
        <Space size={6} className={styles.text}>
          <span style={{ color: enabled ? meta.color : '#64748B' }} className={styles.icon}>
            {enabled ? meta.icon : <PauseCircleFilled />}
          </span>
          <Text strong style={{ color: enabled ? meta.color : '#64748B', fontSize: 13 }}>
            {enabled
              ? meta.label
              : t('admin.live.paused', { defaultValue: '已暂停' })}
          </Text>
        </Space>
      }
    />
  );

  if (compact) {
    return (
      <Tooltip title={`${meta.tooltip} · ${t('admin.live.lastUpdate', { defaultValue: '上次更新' })}: ${formatRelative(lastUpdate)}`}>
        <span className={styles.compactWrap}>{badge}</span>
      </Tooltip>
    );
  }

  return (
    <div className={styles.container}>
      <div className={styles.statusBlock}>
        <Tooltip title={meta.tooltip}>{badge}</Tooltip>
        <Text type="secondary" className={styles.meta}>
          {t('admin.live.intervalLabel', {
            interval: intervalLabel,
            time: formatRelative(lastUpdate),
            defaultValue: `· 每 ${intervalLabel} 自动刷新 · 上次更新 ${formatRelative(lastUpdate)}`,
          })}
        </Text>
      </div>
      <Space size={4} className={styles.actions}>
        {onRefresh && (
          <Tooltip title={t('admin.live.refreshNow', { defaultValue: '立即刷新' })}>
            <button
              type="button"
              className={styles.iconBtn}
              onClick={onRefresh}
              aria-label={t('admin.live.refreshNow', { defaultValue: '立即刷新' })}
            >
              <ReloadOutlined />
            </button>
          </Tooltip>
        )}
        {onToggle && (
          <Tooltip title={enabled ? t('admin.live.pauseAutoRefresh', { defaultValue: '暂停自动刷新' }) : t('admin.live.resumeAutoRefresh', { defaultValue: '恢复自动刷新' })}>
            <button
              type="button"
              className={`${styles.iconBtn} ${enabled ? styles.iconBtnActive : ''}`}
              onClick={() => onToggle(!enabled)}
              aria-label={enabled ? t('admin.live.pauseAutoRefresh', { defaultValue: '暂停自动刷新' }) : t('admin.live.resumeAutoRefresh', { defaultValue: '恢复自动刷新' })}
            >
              {enabled ? <PauseCircleFilled /> : <CheckCircleFilled />}
            </button>
          </Tooltip>
        )}
      </Space>
    </div>
  );
};

export default LiveDataIndicator;

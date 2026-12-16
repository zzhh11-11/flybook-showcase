import React, { useState, useEffect, useCallback } from 'react';
import { Card, Tag, Button, message, Tooltip, Pagination } from 'antd';
import {
  InboxOutlined,
  CloseCircleOutlined,
  ReloadOutlined,
  NodeIndexOutlined,
  ShoppingCartOutlined,
  ProfileOutlined,
  ClockCircleOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { getMyStatus, cancel as cancelWaitlist, joinQueue } from '../api/waiting';
import { logger } from '../utils/logger';
import { pageItemRender } from '../utils/pagination';
import LoadingSpinner from '../components/LoadingSpinner';
import EmptyState from '../components/EmptyState';
import { useDocumentTitle } from '../hooks/useDocumentTitle';
import dayjs from 'dayjs';
import styles from './WaitlistPage.module.css';

interface WaitlistItem {
  /** 后端 GET /api/waiting/my-status 以 queueId 暴露队列行 id（不含实体 id） */
  queueId?: number;
  /** 兼容旧后端：部分响应可能带 id */
  id?: number;
  flightId?: number;
  flightNo?: string;
  status?: string;
  createdAt?: string;
  position?: number;
  waitingAhead?: number;
  estimatedWaitHours?: number;
  cabinClassId?: number;
  departureAirport?: string;
  arrivalAirport?: string;
  departureTime?: string;
  arrivalTime?: string;
  notifiedAt?: string | null;
  expireAt?: string | null;
  timeoutMinutes?: number;
  remainingSeconds?: number;
  /** 航班当前可售座位数（聚合所有舱位，来自 flight_seat_summary 预聚合表）。
   *  后端未返回时为 undefined，前端视为有座位（向后兼容）。 */
  availableSeats?: number;
  /** 候补用户预留座位ID（NOTIFIED 时由后端锁定写入，可为 null 兼容旧数据） */
  reservedSeatId?: number | null;
  /** 候补用户预留座位号（当 reservedSeatId 非空时为座位号，可为 null） */
  reservedSeatNo?: string | null;
}

const WaitlistPage: React.FC = () => {
  const { t } = useTranslation();
  useDocumentTitle('waitlist.pageTitle', '候补队列 - FlyBook');
  const navigate = useNavigate();
  const [loading, setLoading] = useState(true);
  const [items, setItems] = useState<WaitlistItem[]>([]);
  const [cancellingId, setCancellingId] = useState<number | null>(null);
  const [rejoiningId, setRejoiningId] = useState<number | null>(null);
  const [nowTick, setNowTick] = useState(Date.now());
  const [currentPage, setCurrentPage] = useState(1);
  const [pageSize, setPageSize] = useState(10);

  const fetchWaitlist = useCallback(async () => {
    setLoading(true);
    try {
      const data = await getMyStatus();
      setItems(data || []);
    } catch (err) {
      logger.error('Failed to fetch waitlist', err instanceof Error ? err : undefined);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    fetchWaitlist();
  }, [fetchWaitlist]);

  useEffect(() => {
    const t = setInterval(() => setNowTick(Date.now()), 1000);
    return () => clearInterval(t);
  }, []);

  useEffect(() => {
    const maxPage = Math.max(1, Math.ceil(items.length / pageSize));
    if (currentPage > maxPage) {
      setCurrentPage(maxPage);
    }
    if (items.length === 0) {
      setCurrentPage(1);
    }
  }, [items.length, pageSize, currentPage]);

  useEffect(() => {
    let timer: ReturnType<typeof setInterval> | null = null;

    const startPolling = () => {
      if (timer) return;
      timer = setInterval(fetchWaitlist, 15000);
    };

    const stopPolling = () => {
      if (timer) {
        clearInterval(timer);
        timer = null;
      }
    };

    const handleVisibilityChange = () => {
      if (document.hidden) {
        stopPolling();
      } else {
        startPolling();
        fetchWaitlist(); // 立即刷新一次
      }
    };

    startPolling();
    document.addEventListener('visibilitychange', handleVisibilityChange);

    return () => {
      stopPolling();
      document.removeEventListener('visibilitychange', handleVisibilityChange);
    };
  }, [fetchWaitlist]);

  const handleCancel = async (id: number) => {
    setCancellingId(id);
    try {
      await cancelWaitlist(id);
      message.success(t('waitlist.cancelSuccess', { defaultValue: '已取消候补' }));
      fetchWaitlist();
    } catch (err) {
      logger.error('Failed to cancel waitlist', err instanceof Error ? err : undefined);
      const axiosError = err as { response?: { data?: { message?: string } } };
      message.error(
        axiosError.response?.data?.message ||
          t('waitlist.cancelFailed', { defaultValue: '取消失败' })
      );
    } finally {
      setCancellingId(null);
    }
  };

  const handleRejoin = async (record: WaitlistItem) => {
    if (!record.flightId) return;
    setRejoiningId(record.queueId ?? record.id ?? 0);
    try {
      await joinQueue(record.flightId, record.cabinClassId);
      message.success(t('waitlist.rejoinSuccess', { defaultValue: '已重新加入候补队列' }));
      fetchWaitlist();
    } catch (err) {
      logger.error('Failed to rejoin waitlist', err instanceof Error ? err : undefined);
      const axiosError = err as { response?: { data?: { message?: string } } };
      message.error(
        axiosError.response?.data?.message ||
          t('waitlist.rejoinFailed', { defaultValue: '重新加入候补失败' })
      );
    } finally {
      setRejoiningId(null);
    }
  };

  if (loading) {
    return (
      <div className={styles.page}>
        <LoadingSpinner />
      </div>
    );
  }

  if (items.length === 0) {
    return (
      <div className={styles.page} style={{ padding: 24 }}>
        <EmptyState
          icon={<InboxOutlined />}
          title={t('waitlist.emptyTitle')}
          description={t('waitlist.emptyDesc')}
          actionText={t('waitlist.goSearch')}
          onAction={() => navigate('/search')}
        />
      </div>
    );
  }

  return (
    <div className={styles.page}>
      <div className={styles.header}>
        <h1 className={styles.title}>{t('waitlist.pageTitle', { defaultValue: '候补订单' })}</h1>
        <Tooltip title={t('common.refresh', { defaultValue: '刷新' })}>
          <Button
            icon={<ReloadOutlined />}
            onClick={fetchWaitlist}
            aria-label={t('common.refresh', { defaultValue: '刷新' })}
          />
        </Tooltip>
      </div>
      {(() => {
        const pagedItems = items.slice((currentPage - 1) * pageSize, currentPage * pageSize);
        return pagedItems.map((item) => {
          const status = item.status?.toUpperCase();
          // my-status 用 queueId 暴露队列行 id（不含 id），缺省回退 id 以兼容旧后端
          const queueId = item.queueId ?? item.id;
          const isNotified = status === 'NOTIFIED';

          // 倒计时计算
          const remaining = item.expireAt
            ? Math.max(0, Math.floor((dayjs(item.expireAt).valueOf() - nowTick) / 1000))
            : 0;
          const isUrgent = remaining < 300; // <5 分钟
          const mm = String(Math.floor(remaining / 60)).padStart(2, '0');
          const ss = String(remaining % 60).padStart(2, '0');

          // 队列位置徽章颜色
          let badgeBg: string;
          switch (status) {
            case 'WAITING':
              badgeBg = '#F59E0B';
              break;
            case 'NOTIFIED':
              badgeBg = '#22C55E';
              break;
            case 'BOOKED':
              badgeBg = '#16A34A';
              break;
            case 'EXPIRED':
              badgeBg = '#94A3B8';
              break;
            default:
              badgeBg = '#94A3B8';
          }

          // position 显示
          let display: string;
          if (item.position) {
            display = `#${item.position}`;
          } else if (item.waitingAhead != null) {
            display = t('waitlist.aheadCount', { count: item.waitingAhead, defaultValue: '前{{count}}' });
          } else {
            display = '#-';
          }

          // 状态文案
          let statusLabel: string;
          switch (status) {
            case 'WAITING':
              statusLabel = t('waitlist.statusWaiting', { defaultValue: '等待中' });
              break;
            case 'NOTIFIED':
              statusLabel = t('waitlist.notified', { defaultValue: '已通知' });
              break;
            case 'BOOKED':
              statusLabel = t('waitlist.booked', { defaultValue: '已下单' });
              break;
            case 'EXPIRED':
              statusLabel = t('waitlist.expiredTag', { defaultValue: '通知已过期' });
              break;
            default:
              statusLabel = item.status || '-';
          }

          // 座位已被抢判断逻辑：
          // 有预留座位（reservedSeatId 非空）：一律展示"前往下单"按钮
          //   预留座位是 LOCKED 状态，不计入 flight_seat_summary.available_seats，
          //   所以 availableSeats=0 时仍可下单自己的预留座位（fix-waitlist-cannot-book-reserved-seat 已放行）
          // 无预留座位时沿用 availableSeats 判断：
          //   availableSeats > 0 或 undefined（兼容旧后端）：展示"前往下单"按钮
          //   availableSeats === 0：座位已被抢，展示灰色提示，不展示"前往下单"按钮
          //   （候补记录保持 NOTIFIED，等待通知窗口过期后由 WaitlistCleanupTask 重置为 WAITING）
          const hasReservedSeat = item.reservedSeatId != null;
          const hasSeats =
            hasReservedSeat || item.availableSeats === undefined || (item.availableSeats ?? 0) > 0;

          const cardClassName = `${styles.entryCard}${isNotified ? ` ${styles.entryCardNotified}` : ''}`;

          return (
            <Card key={queueId ?? item.flightId} className={cardClassName}>
              <div className={styles.positionSection}>
                <div className={styles.positionBadge} style={{ background: badgeBg }}>
                  <span className={styles.positionNumber}>{display}</span>
                </div>
                <span className={styles.positionLabel}>
                  {t('waitlist.queuePosition', { defaultValue: '队列位置' })}
                </span>
              </div>
              <div className={styles.flightSection}>
                <div className={styles.flightHeader}>
                  <Tag color="blue" className={styles.flightNoTag}>
                    {item.flightNo || item.flightId || '-'}
                  </Tag>
                  <span className={isNotified ? styles.statusNotified : styles.statusWaiting}>
                    {statusLabel}
                  </span>
                </div>
                <div className={styles.routeRow}>
                  <span className={styles.routeText}>
                    {item.departureAirport && item.arrivalAirport
                      ? `${item.departureAirport} → ${item.arrivalAirport}`
                      : '-'}
                  </span>
                </div>
                <div className={styles.dateRow}>
                  <span className={styles.dateText}>
                    {item.departureTime
                      ? dayjs(item.departureTime).format('YYYY-MM-DD HH:mm')
                      : '-'}
                  </span>
                </div>
                <div className={styles.statsRow}>
                  <div className={styles.statItem}>
                    <span className={styles.statLabel}>
                      {t('waitlist.colJoined', { defaultValue: '加入时间' })}
                    </span>
                    <span className={styles.statValue}>
                      {item.createdAt ? dayjs(item.createdAt).format('MM-DD HH:mm') : '-'}
                    </span>
                  </div>
                  {item.notifiedAt && (
                    <div className={styles.statItem}>
                      <span className={styles.statLabel}>
                        {t('waitlist.notifiedAt', { defaultValue: '通知时间' })}
                      </span>
                      <span className={styles.statValue}>
                        {dayjs(item.notifiedAt).format('MM-DD HH:mm')}
                      </span>
                    </div>
                  )}
                  {item.estimatedWaitHours != null && (
                    <div className={styles.statItem}>
                      <span className={styles.statLabel}>
                        {t('waitlist.colEstWait', { defaultValue: '预计等待' })}
                      </span>
                      <span className={styles.statValue}>{item.estimatedWaitHours}{t('waitlist.hoursUnit', { defaultValue: '小时' })}</span>
                    </div>
                  )}
                </div>
              </div>
              <div className={styles.actionSection}>
                {status === 'WAITING' && (
                  <Button
                    danger
                    size="small"
                    icon={<CloseCircleOutlined />}
                    loading={cancellingId === queueId}
                    onClick={() => queueId != null && handleCancel(queueId)}
                  >
                    {t('waitlist.cancel', { defaultValue: '取消' })}
                  </Button>
                )}
                {status === 'NOTIFIED' && (
                  <>
                    {item.expireAt && (
                      <div className={styles.countdownBlock}>
                        <span className={styles.notifiedTip}>
                          {t('waitlist.remaining', { defaultValue: '剩余时间' })}
                        </span>
                        <div
                          className={styles.countdownTimer}
                          style={{
                            background: isUrgent ? '#FEF2F2' : undefined,
                            borderColor: isUrgent ? '#FCA5A5' : undefined,
                          }}
                        >
                          <ClockCircleOutlined
                            className={styles.countdownIcon}
                            style={{ color: isUrgent ? '#EF4444' : '#22C55E' }}
                          />
                          <span
                            className={styles.countdownText}
                            style={{ color: isUrgent ? '#EF4444' : '#16A34A' }}
                          >
                            {mm}:{ss}
                          </span>
                        </div>
                      </div>
                    )}
                    {item.reservedSeatNo && (
                      <Tag color="blue">
                        {t('waitlist.reservedSeat', {
                          seatNo: item.reservedSeatNo,
                          defaultValue: '已预留座位 {{seatNo}}',
                        })}
                      </Tag>
                    )}
                    {hasSeats ? (
                      <Button
                        type="primary"
                        size="small"
                        icon={<ShoppingCartOutlined />}
                        onClick={() => item.flightId && navigate(`/flight/${item.flightId}`)}
                      >
                        {t('waitlist.bookNow', { defaultValue: '前往下单' })}
                      </Button>
                    ) : (
                      <Tag color="default">
                        {t('waitlist.waitingReallocation', { defaultValue: '等待重新通知' })}
                      </Tag>
                    )}
                  </>
                )}
                {status === 'BOOKED' && (
                  <>
                    <Tag color="green">{t('waitlist.bookedTag', { defaultValue: '已下单' })}</Tag>
                    <Button
                      type="link"
                      size="small"
                      icon={<ProfileOutlined />}
                      onClick={() => navigate('/orders')}
                    >
                      {t('waitlist.viewOrders', { defaultValue: '查看订单' })}
                    </Button>
                  </>
                )}
                {status === 'EXPIRED' && (
                  <Button
                    type="primary"
                    size="small"
                    icon={<NodeIndexOutlined />}
                    loading={rejoiningId === queueId}
                    onClick={() => handleRejoin(item)}
                  >
                    {t('waitlist.rejoin', { defaultValue: '重新加入候补' })}
                  </Button>
                )}
              </div>
            </Card>
          );
        });
      })()}
      {items.length > pageSize && (
        <Pagination
          current={currentPage}
          pageSize={pageSize}
          total={items.length}
          showSizeChanger
          showTotal={(total) =>
            t('common.totalCount', { count: total, defaultValue: '共 {{count}} 条' })
          }
          pageSizeOptions={[10, 20, 50]}
          onChange={(page, size) => {
            setCurrentPage(page);
            setPageSize(size);
          }}
          itemRender={pageItemRender}
          style={{ marginTop: 24, textAlign: 'center' }}
        />
      )}
    </div>
  );
};

export default WaitlistPage;

import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { formatPageTitle } from '../../hooks/useDocumentTitle';
import {
  Card,
  Input,
  Button,
  Tag,
  Space,
  Modal,
  message,
  Typography,
  InputNumber,
  Popover,
  Empty,
  Spin,
  Select,
  Descriptions,
} from 'antd';
import {
  ReloadOutlined,
  SearchOutlined,
  UndoOutlined,
  ThunderboltOutlined,
  UnlockOutlined,
  LockOutlined,
  AppstoreOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import {
  AdminSeatVO,
  SeatStatus,
  SoldSeatSummaryVO,
  getAdminSeats,
  getSoldSeatSummary,
  setSeatStatus,
  releaseSeat,
  resetAllSeats,
  randomizeSeats,
} from '../../api/admin';
import LoadingSpinner from '../../components/LoadingSpinner';
import { logger } from '../../utils/logger';
import AdminPageHeader from '../../components/AdminPageHeader';
import styles from './SeatManagement.module.css';

const { Text } = Typography;

const COL_LABELS = ['A', 'B', 'C', 'D', 'E', 'F', 'G', 'H', 'J', 'K'];
const MAX_ROWS = 60;

const CABIN_ORDER = ['经济舱', 'ECONOMY', '公务舱', '商务舱', 'BUSINESS', '头等舱', 'FIRST'];

interface CabinGroup {
  cabinName: string;
  seats: AdminSeatVO[];
}

const getCabinKey = (cabinName?: string): string => {
  if (!cabinName) return 'UNKNOWN';
  const upper = cabinName.toUpperCase();
  if (upper.includes('FIRST') || upper.includes('头等')) return '头等舱';
  if (upper.includes('BUSINESS') || upper.includes('公务') || upper.includes('商务')) return '公务舱';
  if (upper.includes('ECONOMY') || upper.includes('经济')) return '经济舱';
  return cabinName;
};

const getSeatStatus = (status?: string): 'AVAILABLE' | 'SOLD' | 'LOCKED' | 'OTHER' => {
  const s = (status || '').toUpperCase();
  if (s === 'AVAILABLE') return 'AVAILABLE';
  if (s === 'SOLD') return 'SOLD';
  if (s === 'LOCKED') return 'LOCKED';
  return 'OTHER';
};

interface SeatGridCell {
  seat: AdminSeatVO | null;
  colLabel: string;
}

const SeatManagement: React.FC = () => {
  const { t } = useTranslation();
  const [flightIdInput, setFlightIdInput] = useState<string>('');
  const [flightId, setFlightId] = useState<number | null>(null);
  const [flightSearchLoading, setFlightSearchLoading] = useState(false);

  // ── Seat data ───────────────────────────────────────────────────────────────
  const [seats, setSeats] = useState<AdminSeatVO[]>([]);
  const [seatsLoading, setSeatsLoading] = useState(false);
  const [soldSummary, setSoldSummary] = useState<SoldSeatSummaryVO | null>(null);
  const [soldLoading, setSoldLoading] = useState(false);

  // ── Action tracking ─────────────────────────────────────────────────────────
  const [actionSeatId, setActionSeatId] = useState<number | null>(null);
  const [resetLoading, setResetLoading] = useState(false);
  const [randomizeLoading, setRandomizeLoading] = useState(false);
  const [randomizeRatio, setRandomizeRatio] = useState<number>(0.3);

  // ── Sold detail modal ───────────────────────────────────────────────────────
  const [soldDetailOpen, setSoldDetailOpen] = useState(false);
  const [soldDetailSeat, setSoldDetailSeat] = useState<AdminSeatVO | null>(null);

  useEffect(() => {
    document.title = formatPageTitle(t('admin.seatMgmt.pageTitle', { defaultValue: '座位管理' }));
  }, [t]);

  const fetchSeats = useCallback(async (id: number) => {
    setSeatsLoading(true);
    try {
      const result = await getAdminSeats(id);
      setSeats(result || []);
    } catch (err) {
      logger.error('Failed to fetch seats', err instanceof Error ? err : undefined);
      message.error(t('admin.seatMgmt.fetchSeatsFailed', { defaultValue: '获取座位列表失败' }));
      setSeats([]);
    } finally {
      setSeatsLoading(false);
    }
  }, [t]);

  const fetchSoldSummary = useCallback(async (id: number) => {
    setSoldLoading(true);
    try {
      const summary = await getSoldSeatSummary(id);
      setSoldSummary(summary);
    } catch (err) {
      logger.error('Failed to fetch sold summary', err instanceof Error ? err : undefined);
      message.error(t('admin.seatMgmt.fetchSoldFailed', { defaultValue: '获取已售明细失败' }));
      setSoldSummary(null);
    } finally {
      setSoldLoading(false);
    }
  }, [t]);

  const handleSearchFlight = useCallback(async () => {
    const trimmed = flightIdInput.trim();
    if (!trimmed) {
      message.warning(t('admin.seatMgmt.pleaseInputFlightId', { defaultValue: '请输入航班ID' }));
      return;
    }
    const id = Number(trimmed);
    if (!Number.isFinite(id) || id <= 0) {
      message.warning(t('admin.seatMgmt.invalidFlightId', { defaultValue: '航班ID必须为正整数' }));
      return;
    }
    setFlightSearchLoading(true);
    setFlightId(id);
    try {
      await Promise.all([fetchSeats(id), fetchSoldSummary(id)]);
    } finally {
      setFlightSearchLoading(false);
    }
  }, [flightIdInput, fetchSeats, fetchSoldSummary, t]);

  const handleRefresh = useCallback(() => {
    if (flightId == null) return;
    Promise.all([fetchSeats(flightId), fetchSoldSummary(flightId)]);
  }, [flightId, fetchSeats, fetchSoldSummary]);

  // ── Stats ───────────────────────────────────────────────────────────────────
  const stats = useMemo(() => {
    const total = seats.length;
    const sold = seats.filter((s) => getSeatStatus(s.status) === 'SOLD').length;
    const locked = seats.filter((s) => getSeatStatus(s.status) === 'LOCKED').length;
    const available = seats.filter((s) => getSeatStatus(s.status) === 'AVAILABLE').length;
    return { total, sold, locked, available };
  }, [seats]);

  // ── Cabin groups ────────────────────────────────────────────────────────────
  const cabinGroups = useMemo<CabinGroup[]>(() => {
    const map = new Map<string, AdminSeatVO[]>();
    seats.forEach((seat) => {
      const key = getCabinKey(seat.cabinClassName);
      if (!map.has(key)) map.set(key, []);
      map.get(key)!.push(seat);
    });
    // Sort cabins: FIRST → BUSINESS → ECONOMY → others
    const sorted = Array.from(map.entries()).sort((a, b) => {
      const aIdx = CABIN_ORDER.findIndex((c) => a[0].toUpperCase().includes(c));
      const bIdx = CABIN_ORDER.findIndex((c) => b[0].toUpperCase().includes(c));
      // Place FIRST first
      const aOrder = aIdx === -1 ? 99 : aIdx;
      const bOrder = bIdx === -1 ? 99 : bIdx;
      return aOrder - bOrder;
    });
    return sorted.map(([cabinName, groupSeats]) => ({ cabinName, seats: groupSeats }));
  }, [seats]);

  // ── Seat grid per cabin ─────────────────────────────────────────────────────
  const buildGrid = useCallback((cabinSeats: AdminSeatVO[]): SeatGridCell[][] => {
    const grid: SeatGridCell[][] = [];
    const maxRow = cabinSeats.reduce((max, s) => Math.max(max, s.rowNo || 0), 0);
    const colsInUse = new Set<string>();
    cabinSeats.forEach((s) => {
      // Try to derive col label from seatNo (e.g. "12A" → "A") or colNo
      const colFromName = s.seatNo.match(/([A-Z])$/i)?.[1]?.toUpperCase();
      if (colFromName) colsInUse.add(colFromName);
      else if (s.colNo > 0 && s.colNo <= COL_LABELS.length) colsInUse.add(COL_LABELS[s.colNo - 1]);
    });
    const colLabels = (colsInUse.size > 0 ? Array.from(colsInUse) : COL_LABELS.slice(0, 6)).sort();

    for (let r = 1; r <= Math.min(maxRow, MAX_ROWS); r++) {
      const row: SeatGridCell[] = colLabels.map((colLabel) => {
        const seatNo = `${r}${colLabel}`;
        const seat = cabinSeats.find((s) => s.seatNo?.toUpperCase() === seatNo) || null;
        return { seat, colLabel };
      });
      grid.push(row);
    }
    return grid;
  }, []);

  // ── Click seat ──────────────────────────────────────────────────────────────
  const handleSeatClick = useCallback(
    (seat: AdminSeatVO) => {
      const status = getSeatStatus(seat.status);
      if (status === 'SOLD') {
        // Show buyer detail modal (refresh summary for fresh data)
        setSoldDetailSeat(seat);
        setSoldDetailOpen(true);
        if (flightId != null) {
          fetchSoldSummary(flightId).catch(() => undefined);
        }
      }
      // For AVAILABLE/LOCKED, the Popover will surface the action buttons.
    },
    [flightId, fetchSoldSummary],
  );

  // ── Set seat status ─────────────────────────────────────────────────────────
  const handleSetStatus = useCallback(
    async (seat: AdminSeatVO, next: SeatStatus) => {
      if (getSeatStatus(seat.status) === next) return;
      setActionSeatId(seat.id);
      try {
        await setSeatStatus(seat.id, next);
        message.success(t('admin.seatMgmt.statusUpdateSuccess', { defaultValue: '座位状态已更新' }));
        if (flightId != null) {
          await Promise.all([fetchSeats(flightId), fetchSoldSummary(flightId)]);
        }
      } catch (err) {
        logger.error('Failed to update seat status', err instanceof Error ? err : undefined);
        message.error(t('admin.seatMgmt.statusUpdateFailed', { defaultValue: '座位状态更新失败' }));
      } finally {
        setActionSeatId(null);
      }
    },
    [flightId, fetchSeats, fetchSoldSummary, t],
  );

  // ── Release seat ────────────────────────────────────────────────────────────
  const handleReleaseSeat = useCallback(
    (seat: AdminSeatVO) => {
      Modal.confirm({
        title: t('admin.seatMgmt.confirmReleaseTitle', { defaultValue: '确认释放座位' }),
        content: (
          <Space direction="vertical" size="small">
            <div>
              {t('admin.seatMgmt.seatNo', { defaultValue: '座位号' })}: <Text strong>{seat.seatNo}</Text>
            </div>
            <div>
              {t('admin.seatMgmt.releaseHint', {
                defaultValue: '释放后座位将变为可用，但不会自动退款。该操作不可逆。',
              })}
            </div>
          </Space>
        ),
        okText: t('common.confirm', { defaultValue: '确认' }),
        cancelText: t('common.cancel', { defaultValue: '取消' }),
        okButtonProps: { danger: true },
        onOk: async () => {
          setActionSeatId(seat.id);
          try {
            await releaseSeat(seat.id);
            message.success(t('admin.seatMgmt.releaseSuccess', { defaultValue: '座位已释放' }));
            if (flightId != null) {
              await Promise.all([fetchSeats(flightId), fetchSoldSummary(flightId)]);
            }
          } catch (err) {
            logger.error('Failed to release seat', err instanceof Error ? err : undefined);
            message.error(t('admin.seatMgmt.releaseFailed', { defaultValue: '释放座位失败' }));
          } finally {
            setActionSeatId(null);
          }
        },
      });
    },
    [flightId, fetchSeats, fetchSoldSummary, t],
  );

  // ── Reset all seats ─────────────────────────────────────────────────────────
  const handleResetAll = useCallback(() => {
    if (flightId == null) return;
    Modal.confirm({
      title: t('admin.seatMgmt.confirmResetTitle', { defaultValue: '确认重置全部座位' }),
      content: (
        <Space direction="vertical" size="small">
          <div>
            {t('admin.seatMgmt.affectedSeats', { defaultValue: '影响座位数' })}:{' '}
            <Text type="danger" strong>
              {stats.total}
            </Text>
          </div>
          <div>
            {t('admin.seatMgmt.soldSeatsLabel', { defaultValue: '其中已售' })}:{' '}
            <Text type="danger" strong>
              {stats.sold}
            </Text>
          </div>
          <div>
            {t('admin.seatMgmt.resetHint', {
              defaultValue: '所有座位将变为可用状态，已售座位将丢失购买者关联。该操作不可逆。',
            })}
          </div>
        </Space>
      ),
      okText: t('common.confirm', { defaultValue: '确认' }),
      cancelText: t('common.cancel', { defaultValue: '取消' }),
      okButtonProps: { danger: true },
      onOk: async () => {
        setResetLoading(true);
        try {
          await resetAllSeats(flightId);
          message.success(t('admin.seatMgmt.resetSuccess', { defaultValue: '座位已重置' }));
          await Promise.all([fetchSeats(flightId), fetchSoldSummary(flightId)]);
        } catch (err) {
          logger.error('Failed to reset seats', err instanceof Error ? err : undefined);
          message.error(t('admin.seatMgmt.resetFailed', { defaultValue: '重置座位失败' }));
        } finally {
          setResetLoading(false);
        }
      },
    });
  }, [flightId, stats, fetchSeats, fetchSoldSummary, t]);

  // ── Randomize seats ─────────────────────────────────────────────────────────
  const handleRandomize = useCallback(() => {
    if (flightId == null) return;
    Modal.confirm({
      title: t('admin.seatMgmt.confirmRandomizeTitle', { defaultValue: '确认随机售出座位' }),
      content: (
        <Space direction="vertical" size="small">
          <div>
            {t('admin.seatMgmt.ratioLabel', { defaultValue: '售出比例' })}:{' '}
            <Text strong>{(randomizeRatio * 100).toFixed(0)}%</Text>
          </div>
          <div>
            {t('admin.seatMgmt.expectedSold', { defaultValue: '预计售出' })}:{' '}
            <Text type="danger" strong>
              {Math.round(stats.total * randomizeRatio)}
            </Text>{' '}
            {t('admin.seatMgmt.seatsUnit', { defaultValue: '个' })}
          </div>
          <div>
            {t('admin.seatMgmt.randomizeHint', {
              defaultValue: '将按比例随机设置座位为已售，原已售座位状态也会被覆盖。该操作不可逆。',
            })}
          </div>
        </Space>
      ),
      okText: t('common.confirm', { defaultValue: '确认' }),
      cancelText: t('common.cancel', { defaultValue: '取消' }),
      okButtonProps: { danger: true },
      onOk: async () => {
        setRandomizeLoading(true);
        try {
          await randomizeSeats(flightId, randomizeRatio);
          message.success(t('admin.seatMgmt.randomizeSuccess', { defaultValue: '随机售出完成' }));
          await Promise.all([fetchSeats(flightId), fetchSoldSummary(flightId)]);
        } catch (err) {
          logger.error('Failed to randomize seats', err instanceof Error ? err : undefined);
          message.error(t('admin.seatMgmt.randomizeFailed', { defaultValue: '随机售出失败' }));
        } finally {
          setRandomizeLoading(false);
        }
      },
    });
  }, [flightId, randomizeRatio, stats, fetchSeats, fetchSoldSummary, t]);

  const renderSeat = useCallback(
    (cell: SeatGridCell) => {
      const { seat } = cell;
      if (!seat) {
        return (
          <span className={styles.seat} style={{ visibility: 'hidden' }} aria-hidden="true">
            ·
          </span>
        );
      }
      const status = getSeatStatus(seat.status);
      const cls =
        status === 'AVAILABLE'
          ? styles.seatAvailable
          : status === 'SOLD'
          ? styles.seatSold
          : status === 'LOCKED'
          ? styles.seatLocked
          : styles.seatAvailable;

      const seatContent = (
        <span
          className={`${styles.seat} ${cls}`}
          onClick={() => handleSeatClick(seat)}
          onKeyDown={(e) => {
            if (e.key === 'Enter' || e.key === ' ') {
              e.preventDefault();
              handleSeatClick(seat);
            }
          }}
          role="button"
          tabIndex={0}
          aria-label={`${seat.seatNo} ${seat.status}`}
        >
          {seat.seatNo}
        </span>
      );

      if (status === 'SOLD') {
        // For SOLD seats, clicking opens the buyer detail modal directly.
        return seatContent;
      }

      // For AVAILABLE/LOCKED, show a Popover with action buttons.
      return (
        <Popover
          trigger="click"
          placement="top"
          title={
            <Space>
              <Text strong>{seat.seatNo}</Text>
              <Tag
                color={
                  status === 'AVAILABLE' ? 'success' : status === 'LOCKED' ? 'default' : 'blue'
                }
              >
                {status}
              </Tag>
            </Space>
          }
          content={
            <Space direction="vertical" size="small" style={{ minWidth: 200 }}>
              <div className={styles.soldDetailRow}>
                <Text type="secondary">{t('admin.seatMgmt.cabin', { defaultValue: '舱位' })}</Text>
                <Text>{seat.cabinClassName || '-'}</Text>
              </div>
              <div className={styles.soldDetailRow}>
                <Text type="secondary">{t('admin.seatMgmt.price', { defaultValue: '价格' })}</Text>
                <Text>¥{seat.price ?? '-'}</Text>
              </div>
              <Space size="small" style={{ marginTop: 8 }}>
                <Select
                  size="small"
                  value={status === 'LOCKED' ? 'LOCKED' : 'AVAILABLE'}
                  style={{ width: 110 }}
                  loading={actionSeatId === seat.id}
                  onChange={(next: SeatStatus) => handleSetStatus(seat, next)}
                >
                  <Select.Option value="AVAILABLE">
                    {t('admin.seatMgmt.setStatusAvailable', { defaultValue: '可用' })}
                  </Select.Option>
                  <Select.Option value="LOCKED">
                    {t('admin.seatMgmt.setStatusLocked', { defaultValue: '锁定' })}
                  </Select.Option>
                  <Select.Option value="SOLD">
                    {t('admin.seatMgmt.setStatusSold', { defaultValue: '已售' })}
                  </Select.Option>
                </Select>
              </Space>
            </Space>
          }
        >
          {seatContent}
        </Popover>
      );
    },
    [handleSeatClick, handleSetStatus, actionSeatId, t],
  );

  const renderSoldDetailContent = () => {
    if (!soldDetailSeat) return null;
    const matched = soldSummary?.seats.find((s) => s.seatId === soldDetailSeat.id);
    return (
      <Space direction="vertical" size="small" style={{ width: '100%' }}>
        <Descriptions column={1} size="small" bordered>
          <Descriptions.Item label={t('admin.seatMgmt.seatNo', { defaultValue: '座位号' })}>
            <Text strong>{soldDetailSeat.seatNo}</Text>
          </Descriptions.Item>
          <Descriptions.Item label={t('admin.seatMgmt.cabin', { defaultValue: '舱位' })}>
            {soldDetailSeat.cabinClassName || '-'}
          </Descriptions.Item>
          <Descriptions.Item label={t('admin.seatMgmt.price', { defaultValue: '价格' })}>
            ¥{soldDetailSeat.price ?? matched?.price ?? '-'}
          </Descriptions.Item>
          <Descriptions.Item label={t('admin.seatMgmt.buyerName', { defaultValue: '购买者' })}>
            {soldDetailSeat.buyerName || matched?.buyerName || '-'}
          </Descriptions.Item>
          <Descriptions.Item label={t('admin.seatMgmt.orderNo', { defaultValue: '订单号' })}>
            {soldDetailSeat.orderNo || matched?.orderNo || '-'}
          </Descriptions.Item>
        </Descriptions>
        <Space size="small" style={{ marginTop: 12 }}>
          <Button
            danger
            icon={<UnlockOutlined />}
            loading={actionSeatId === soldDetailSeat.id}
            onClick={() => {
              handleReleaseSeat(soldDetailSeat);
              setSoldDetailOpen(false);
            }}
          >
            {t('admin.seatMgmt.release', { defaultValue: '释放座位' })}
          </Button>
        </Space>
      </Space>
    );
  };

  return (
    <div
      className={styles.page}
      role="region"
      aria-label={t('admin.seatMgmt.title', { defaultValue: '座位管理' })}
    >
      <AdminPageHeader
        icon={<AppstoreOutlined aria-hidden="true" />}
        title={t('admin.seatMgmt.title', { defaultValue: '座位管理' })}
        subtitle={t('admin.seatMgmt.subtitle', { defaultValue: '查看航班座位布局、已售明细与座位状态操作' })}
        eyebrow={t('admin.seatMgmt.eyebrow', { defaultValue: 'Cabin Seating' })}
        extra={
          <Button
            icon={<ReloadOutlined />}
            onClick={handleRefresh}
            loading={seatsLoading || soldLoading}
            disabled={flightId == null}
          >
            {t('admin.seatMgmt.refresh', { defaultValue: '刷新' })}
          </Button>
        }
      />

      <Card
        className={styles.seatCard}
        title={
          <Space>
            <AppstoreOutlined style={{ color: '#4F46E5' }} aria-hidden="true" />
            {t('admin.seatMgmt.flightSelector', { defaultValue: '航班选择' })}
          </Space>
        }
        style={{ marginBottom: 16 }}
      >
        <div className={styles.selector}>
          <Input
            placeholder={t('admin.seatMgmt.flightIdPlaceholder', { defaultValue: '输入航班ID' })}
            value={flightIdInput}
            onChange={(e) => setFlightIdInput(e.target.value)}
            onPressEnter={handleSearchFlight}
            style={{ width: 200 }}
            allowClear
          />
          <Button
            type="primary"
            icon={<SearchOutlined />}
            onClick={handleSearchFlight}
            loading={flightSearchLoading}
          >
            {t('admin.seatMgmt.search', { defaultValue: '查询' })}
          </Button>
        </div>
      </Card>

      {flightId == null ? (
        <Card className={styles.seatCard}>
          <Empty
            description={t('admin.seatMgmt.emptyHint', { defaultValue: '请输入航班ID后查询座位信息' })}
          />
        </Card>
      ) : seatsLoading && seats.length === 0 ? (
        <Card className={styles.seatCard}>
          <LoadingSpinner tip={t('common.loading', { defaultValue: '加载中...' })} />
        </Card>
      ) : seats.length === 0 ? (
        <Card className={styles.seatCard}>
          <Empty
            description={t('admin.seatMgmt.noSeats', { defaultValue: '该航班暂无座位数据' })}
          />
        </Card>
      ) : (
        <>
          {/* Stats cards */}
          <div className={styles.statsRow}>
            <div className={styles.statCard}>
              <div className={styles.statValue}>{stats.total}</div>
              <div className={styles.statLabel}>
                {t('admin.seatMgmt.totalSeats', { defaultValue: '总座位' })}
              </div>
            </div>
            <div className={styles.statCard}>
              <div className={styles.statValue} style={{ color: '#991B1B' }}>
                {stats.sold}
              </div>
              <div className={styles.statLabel}>
                {t('admin.seatMgmt.soldSeats', { defaultValue: '已售' })}
              </div>
            </div>
            <div className={styles.statCard}>
              <div className={styles.statValue} style={{ color: '#166534' }}>
                {stats.available}
              </div>
              <div className={styles.statLabel}>
                {t('admin.seatMgmt.availableSeats', { defaultValue: '可用' })}
              </div>
            </div>
            <div className={styles.statCard}>
              <div className={styles.statValue} style={{ color: '#374151' }}>
                {stats.locked}
              </div>
              <div className={styles.statLabel}>
                {t('admin.seatMgmt.lockedSeats', { defaultValue: '锁定' })}
              </div>
            </div>
          </div>

          {/* Legend */}
          <div className={styles.legendRow}>
            <div className={styles.legendItem}>
              <span className={`${styles.legendDot} ${styles.seatAvailable}`} />
              {t('admin.seatMgmt.legendAvailable', { defaultValue: '可用' })}
            </div>
            <div className={styles.legendItem}>
              <span className={`${styles.legendDot} ${styles.seatSold}`} />
              {t('admin.seatMgmt.legendSold', { defaultValue: '已售（点击查看明细）' })}
            </div>
            <div className={styles.legendItem}>
              <span className={`${styles.legendDot} ${styles.seatLocked}`} />
              {t('admin.seatMgmt.legendLocked', { defaultValue: '锁定' })}
            </div>
          </div>

          <Card
            className={styles.seatCard}
            title={
              <Space>
                <AppstoreOutlined style={{ color: '#10B981' }} aria-hidden="true" />
                {t('admin.seatMgmt.seatLayout', { defaultValue: '座位布局' })}
              </Space>
            }
            extra={
              <div className={styles.toolbar} style={{ marginBottom: 0 }}>
                <InputNumber
                  min={0}
                  max={1}
                  step={0.1}
                  precision={2}
                  addonBefore={t('admin.seatMgmt.ratio', { defaultValue: '比例' })}
                  value={randomizeRatio}
                  onChange={(v) => setRandomizeRatio(v == null ? 0.3 : Number(v))}
                  style={{ width: 160 }}
                />
                <Button
                  icon={<ThunderboltOutlined />}
                  loading={randomizeLoading}
                  onClick={handleRandomize}
                >
                  {t('admin.seatMgmt.randomize', { defaultValue: '随机售出' })}
                </Button>
                <Button
                  danger
                  icon={<UndoOutlined />}
                  loading={resetLoading}
                  onClick={handleResetAll}
                >
                  {t('admin.seatMgmt.resetAll', { defaultValue: '重置全部' })}
                </Button>
              </div>
            }
          >
            {soldLoading && !soldSummary ? <Spin size="small" style={{ marginBottom: 12 }} /> : null}

            {cabinGroups.map((group) => {
              const grid = buildGrid(group.seats);
              return (
                <div key={group.cabinName} className={styles.cabinSection}>
                  <div className={styles.cabinTitle}>
                    {group.cabinName}{' '}
                    <Tag color="blue" style={{ marginLeft: 8 }}>
                      {group.seats.length}
                    </Tag>
                  </div>
                  <div className={styles.seatGrid}>
                    {grid.map((row, rIdx) => (
                      <div key={rIdx} className={styles.seatRow}>
                        <span className={styles.rowLabel}>{rIdx + 1}</span>
                        {row.map((cell, cIdx) => (
                          <React.Fragment key={`${rIdx}-${cIdx}`}>
                            {cIdx === Math.floor(row.length / 2) && (
                              <span className={styles.aisleGap} aria-hidden="true" />
                            )}
                            {renderSeat(cell)}
                          </React.Fragment>
                        ))}
                      </div>
                    ))}
                  </div>
                </div>
              );
            })}
          </Card>
        </>
      )}

      {/* ── Sold seat detail modal ── */}
      <Modal
        title={
          <Space>
            <LockOutlined />
            {t('admin.seatMgmt.soldDetailTitle', { defaultValue: '已售座位明细' })}
          </Space>
        }
        open={soldDetailOpen}
        onCancel={() => setSoldDetailOpen(false)}
        footer={[
          <Button key="close" onClick={() => setSoldDetailOpen(false)}>
            {t('common.cancel', { defaultValue: '关闭' })}
          </Button>,
        ]}
      >
        {renderSoldDetailContent()}
      </Modal>
    </div>
  );
};

export default SeatManagement;

import React, { useState, useEffect, useCallback, useRef } from 'react';
import {
  Card,
  Typography,
  Tag,
  Button,
  Descriptions,
  Space,
  Spin,
  Modal,
  Input,
  message,
  Result,
  DatePicker,
  Steps,
  Table,
  Alert,
  Divider,
  Empty,
} from 'antd';
import {
  ArrowLeftOutlined,
  ReloadOutlined,
  SwapOutlined,
  SearchOutlined,
} from '@ant-design/icons';
import { useParams, useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { useEntityLocalization } from '../hooks/useEntityLocalization';
import {
  getOrderById,
  refundOrder,
  cancelOrder,
  changeOrder,
  previewChange,
  getAvailableFlights,
  getFlightSeats,
  getOrdersByGroup,
} from '../api/orders';
import { refreshOrderPaymentStatus } from '../api/payment';
import type { OrderVO, FlightVO, SeatVO, ChangePreviewVO } from '../types';
import dayjs, { type Dayjs } from 'dayjs';
import { logger } from '../utils/logger';
import { cabinLabel } from '../utils/cabin';
import { disabledOutsideBookingWindow } from '../utils/bookingWindow';
import styles from './OrderDetailPage.module.css';
import { formatPageTitle } from '../hooks/useDocumentTitle';

const { Title, Text } = Typography;

const statusColors: Record<string, string> = {
  PENDING: 'orange',
  PAID: 'green',
  CANCELLED: 'red',
  REFUNDED: 'blue',
  REFUND_PENDING: 'gold',
  CHANGED: 'purple',
};

const OrderDetailPage: React.FC = () => {
  const { id } = useParams<{ id: string }>();
  const navigate = useNavigate();
  const { t } = useTranslation();
  const { localize } = useEntityLocalization();

  // --- Order state ---
  const [order, setOrder] = useState<OrderVO | null>(null);
  const [loading, setLoading] = useState(true);

  // --- Companion passengers in the same group booking ---
  const [companions, setCompanions] = useState<OrderVO[]>([]);

  // --- Refund state ---
  const [refundModalOpen, setRefundModalOpen] = useState(false);
  const [refundReason, setRefundReason] = useState('');
  const [refunding, setRefunding] = useState(false);

  // --- Cancel (unpaid order) state ---
  const [cancelModalOpen, setCancelModalOpen] = useState(false);
  const [cancelling, setCancelling] = useState(false);

  // --- Change (reschedule) state ---
  const [changeModalOpen, setChangeModalOpen] = useState(false);
  const [changeStep, setChangeStep] = useState(0);
  const [changeDate, setChangeDate] = useState<Dayjs | null>(null);
  const [availableFlights, setAvailableFlights] = useState<FlightVO[]>([]);
  const [loadingFlights, setLoadingFlights] = useState(false);
  const [selectedFlight, setSelectedFlight] = useState<FlightVO | null>(null);
  const [availableSeats, setAvailableSeats] = useState<SeatVO[]>([]);
  const [loadingSeats, setLoadingSeats] = useState(false);
  const [selectedSeat, setSelectedSeat] = useState<SeatVO | null>(null);
  const [changing, setChanging] = useState(false);
  // --- Change preview (改签费用明细) ---
  const [previewData, setPreviewData] = useState<ChangePreviewVO | null>(null);
  const [loadingPreview, setLoadingPreview] = useState(false);
  // --- Change reason (改签原因，可选) ---
  const [changeReason, setChangeReason] = useState('');

  // DEFECT D-14: 订单加载失败此前一律渲染成「订单不存在」(Result status=404)，
  // 把 403 无权访问、网络错误都误报成"不存在"。这里记录失败类型以便区分文案。
  const [loadErrorKind, setLoadErrorKind] = useState<'not-found' | 'forbidden' | 'error' | null>(null);

  // --- On-demand payment status refresh ---
  const [refreshingStatus, setRefreshingStatus] = useState(false);
  // Throttle: remember the last click timestamp so repeated clicks within 5s are ignored.
  const lastRefreshRef = useRef(0);

  // 展示层本地化（英文环境按 code 映射实体名）；改签搜索参数仍使用原始 order 字段。
  const lOrder = order ? localize(order) : null;
  const lSelected = selectedFlight ? localize(selectedFlight) : null;

  const orderId = Number(id);

  // --- Page title ---
  useEffect(() => {
    document.title = formatPageTitle(t('order.orderDetail'));
  }, [t]);

  // --- Load order ---
  const loadOrder = useCallback(async () => {
    if (!orderId || Number.isNaN(orderId)) {
      // DEFECT D-14: 非法 id 此前只停掉 loading 而不置错误态，页面会一直空白。
      setLoadErrorKind('not-found');
      setLoading(false);
      return;
    }
    setLoading(true);
    try {
      const res = await getOrderById(orderId);
      if (res.code === 200 && res.data) {
        setOrder(res.data);
        setLoadErrorKind(null);
      } else {
        setOrder(null);
        setLoadErrorKind(res.code === 403 ? 'forbidden' : 'not-found');
      }
    } catch (err) {
      logger.error('Failed to load order detail', err instanceof Error ? err : undefined);
      setOrder(null);
      const status = (err as { response?: { status?: number } })?.response?.status;
      setLoadErrorKind(status === 403 ? 'forbidden' : status === 404 ? 'not-found' : 'error');
    } finally {
      setLoading(false);
    }
  }, [orderId]);

  useEffect(() => {
    loadOrder();
  }, [loadOrder]);

  // --- Load companion passengers when this order belongs to a group booking ---
  useEffect(() => {
    if (!order?.groupOrderNo) {
      setCompanions([]);
      return;
    }
    let cancelled = false;
    getOrdersByGroup(order.groupOrderNo)
      .then((res) => {
        if (!cancelled && res.code === 200 && res.data) {
          setCompanions(res.data.filter((o) => o.id !== order.id));
        }
      })
      .catch((err) => {
        logger.error('Failed to load group companions', err instanceof Error ? err : undefined);
      });
    return () => {
      cancelled = true;
    };
  }, [order?.groupOrderNo, order?.id]);

  // --- Status helpers ---
  const getStatusLabel = (status: string) => {
    switch (status) {
      case 'PENDING':
        return t('order.pending');
      case 'PAID':
        return t('order.paid');
      case 'CANCELLED':
        return t('order.cancelled');
      case 'REFUNDED':
        return t('order.refunded');
      case 'REFUND_PENDING':
        return t('order.refundPending') || t('order.refunded');
      case 'CHANGED':
        return t('order.changed');
      default:
        return status;
    }
  };

  // Localise the passenger ticket type (ADULT/CHILD/INFANT) instead of showing the raw enum.
  const getTicketTypeLabel = (v?: string) => {
    switch (v) {
      case 'ADULT':
        return t('order.ticketTypeAdult');
      case 'CHILD':
        return t('order.ticketTypeChild');
      case 'INFANT':
        return t('order.ticketTypeInfant');
      default:
        return v || '-';
    }
  };

  // --- Refund handler ---
  const handleRefund = async () => {
    if (!order) return;
    setRefunding(true);
    try {
      const res = await refundOrder(order.id, refundReason);
      if (res.code === 200) {
        message.success(t('order.refundSubmitted', { defaultValue: '退票申请已提交，等待审核' }));
        setRefundModalOpen(false);
        setRefundReason('');
        loadOrder();
      } else {
        message.error(res.message || t('order.refundFailed'));
      }
    } catch (err) {
      logger.error('Refund failed', err instanceof Error ? err : undefined);
      message.error(t('order.refundFailed'));
    } finally {
      setRefunding(false);
    }
  };

  // --- Cancel (unpaid order) handler ---
  const handleCancelOrder = async () => {
    if (!order) return;
    setCancelling(true);
    try {
      const res = await cancelOrder(order.id);
      if (res.code === 200) {
        message.success(t('order.cancelSuccess'));
        setCancelModalOpen(false);
        loadOrder();
      } else {
        message.error(res.message || t('order.cancelFailed'));
      }
    } catch (err) {
      logger.error('Cancel order failed', err instanceof Error ? err : undefined);
      message.error(t('order.cancelFailed'));
    } finally {
      setCancelling(false);
    }
  };

  // --- On-demand payment status refresh handler ---
  // Lets a user who already paid on the Alipay sandbox push the backend to
  // re-query the gateway, so the order flips to PAID without waiting for the
  // 2-minute reconciliation job. Throttled to one effective call per 5s.
  const handleRefreshPaymentStatus = async () => {
    if (!order) return;
    const now = Date.now();
    if (now - lastRefreshRef.current < 5000) return;
    lastRefreshRef.current = now;
    setRefreshingStatus(true);
    try {
      const res = await refreshOrderPaymentStatus(order.id);
      if (res.code === 200 && res.data) {
        if (res.data.status === 'SUCCESS') {
          message.success(t('order.paySuccess'));
          loadOrder();
        } else {
          message.warning(t('order.noPaymentRecordContact'));
        }
      } else {
        message.warning(t('order.noPaymentRecordContact'));
      }
    } catch (err) {
      logger.error('Failed to refresh payment status', err instanceof Error ? err : undefined);
      message.error(t('order.noPaymentRecordContact'));
    } finally {
      setRefreshingStatus(false);
    }
  };

  // --- Change modal helpers ---
  const openChangeModal = () => {
    if (!order) return;
    setChangeModalOpen(true);
    setChangeStep(0);
    setChangeDate(dayjs(order.departureTime));
    setAvailableFlights([]);
    setSelectedFlight(null);
    setAvailableSeats([]);
    setSelectedSeat(null);
    setPreviewData(null);
    setLoadingPreview(false);
    setChangeReason('');
  };

  const closeChangeModal = () => {
    setChangeModalOpen(false);
    setChangeStep(0);
    setChangeDate(null);
    setAvailableFlights([]);
    setSelectedFlight(null);
    setAvailableSeats([]);
    setSelectedSeat(null);
    setPreviewData(null);
    setLoadingPreview(false);
    setChangeReason('');
  };

  // --- Step 0 -> 1: Search flights ---
  const handleSearchFlights = async () => {
    if (!order || !changeDate) return;
    setLoadingFlights(true);
    try {
      const res = await getAvailableFlights(
        order.departureAirportCode || order.departureCity,
        order.arrivalAirportCode || order.arrivalCity,
        changeDate.format('YYYY-MM-DD'),
      );
      if (res.code === 200 && res.data) {
        // The search API returns a paginated response ({ content: [...] }),
        // but the type was declared as FlightVO[]. Handle both shapes safely.
        const flights: FlightVO[] = Array.isArray(res.data)
          ? res.data
          : (res.data as unknown as { content?: FlightVO[] }).content ?? [];
        setAvailableFlights(flights);
        setChangeStep(1);
        if (flights.length === 0) {
          message.info(t('order.noAvailableFlights'));
        }
      } else {
        message.error(res.message || t('order.fetchChangeFlightsFailed'));
      }
    } catch (err) {
      logger.error('Failed to fetch change flights', err instanceof Error ? err : undefined);
      message.error(t('order.fetchChangeFlightsFailed'));
    } finally {
      setLoadingFlights(false);
    }
  };

  // --- Step 1 -> 2: Select flight and load seats ---
  const handleFlightSelect = async (flight: FlightVO) => {
    setSelectedFlight(flight);
    setSelectedSeat(null);
    setAvailableSeats([]);
    setChangeStep(2);
    setLoadingSeats(true);
    try {
      const res = await getFlightSeats(flight.id);
      if (res.code === 200 && res.data) {
        const seats = res.data.filter(
          (s) => !s.buyerName && s.status !== 'SOLD' && s.status !== 'LOCKED',
        );
        setAvailableSeats(seats);
        if (seats.length === 0) {
          message.info(t('order.noAvailableSeats') || 'No available seats for this flight');
        }
      } else {
        message.error(res.message || t('order.fetchSeatsFailed'));
      }
    } catch (err) {
      logger.error('Failed to fetch seats', err instanceof Error ? err : undefined);
      message.error(t('order.fetchSeatsFailed'));
    } finally {
      setLoadingSeats(false);
    }
  };

  // --- Step 2 -> 3: Select seat ---
  const handleSeatSelect = (seat: SeatVO) => {
    setSelectedSeat(seat);
    setChangeStep(3);
  };

  // --- Step 3: Confirm change ---
  const handleConfirmChange = async () => {
    if (!order || !selectedFlight || !selectedSeat) return;
    setChanging(true);
    try {
      const res = await changeOrder(order.id, {
        newFlightId: selectedFlight.id,
        newSeatId: selectedSeat.id,
        reason: changeReason,
      });
      if (res.code === 200) {
        message.success(t('order.changeSuccess'));
        closeChangeModal();
        loadOrder();
      } else {
        message.error(res.message || t('order.changeFailed'));
      }
    } catch (err) {
      logger.error('Change failed', err instanceof Error ? err : undefined);
      message.error(t('order.changeFailed'));
    } finally {
      setChanging(false);
    }
  };

  // --- Load change fee preview when entering the confirm step ---
  useEffect(() => {
    if (changeStep !== 3 || !order || !selectedFlight || !selectedSeat) {
      return;
    }
    let cancelled = false;
    setLoadingPreview(true);
    previewChange(order.id, selectedFlight.id, selectedSeat.id)
      .then((res) => {
        if (cancelled) return;
        if (res.code === 200 && res.data) {
          setPreviewData(res.data);
        } else {
          setPreviewData(null);
          message.error(res.message || t('order.changePreviewFailed', { defaultValue: '获取改签费用明细失败' }));
        }
      })
      .catch((err) => {
        if (cancelled) return;
        logger.error('Failed to preview change', err instanceof Error ? err : undefined);
        message.error(t('order.changePreviewFailed', { defaultValue: '获取改签费用明细失败' }));
      })
      .finally(() => {
        if (!cancelled) {
          setLoadingPreview(false);
        }
      });
    return () => {
      cancelled = true;
    };
  }, [changeStep, order, selectedFlight, selectedSeat]);

  // --- Flight table columns ---
  const flightColumns = [
    {
      title: t('order.flightNo'),
      dataIndex: 'flightNo',
      key: 'flightNo',
      width: 100,
    },
    {
      title: t('order.airline'),
      dataIndex: 'airlineName',
      key: 'airlineName',
      ellipsis: true,
      render: (_: string, r: FlightVO) => localize(r).airlineName,
    },
    {
      title: t('order.departureTime'),
      dataIndex: 'departureTime',
      key: 'departureTime',
      render: (v: string) => dayjs(v).format('MM-DD HH:mm'),
      width: 110,
    },
    {
      title: t('order.arrivalTime'),
      dataIndex: 'arrivalTime',
      key: 'arrivalTime',
      render: (v: string) => dayjs(v).format('MM-DD HH:mm'),
      width: 110,
    },
    {
      title: t('order.price'),
      dataIndex: 'economyPrice',
      key: 'price',
      render: (v: number) => <Text strong style={{ color: '#B91C1C' }}>¥{v}</Text>,
      width: 90,
    },
  ];

  // --- Group seats by cabin class ---
  const seatsByCabin = availableSeats.reduce<Record<string, SeatVO[]>>((acc, seat) => {
    const key = seat.cabinClassName || t('order.cabin');
    if (!acc[key]) acc[key] = [];
    acc[key].push(seat);
    return acc;
  }, {});

  // --- Step definitions ---
  const stepItems = [
    { title: t('order.changeStepDate') || t('order.departureTime') },
    { title: t('order.changeStepFlight') || t('order.flightNo') },
    { title: t('order.changeStepSeat') || t('order.seatNo') },
    { title: t('order.changeStepConfirm') || t('order.confirmChange') },
  ];

  // --- Change modal footer ---
  const renderChangeFooter = () => {
    return (
      <div style={{ display: 'flex', justifyContent: 'space-between', flexWrap: 'wrap', gap: 8 }}>
        <div>
          {changeStep > 0 && (
            <Button
              onClick={() => {
                if (changeStep === 1) {
                  setChangeStep(0);
                  setSelectedFlight(null);
                } else if (changeStep === 2) {
                  setChangeStep(1);
                  setSelectedSeat(null);
                } else if (changeStep === 3) {
                  setChangeStep(2);
                }
              }}
            >
              {t('common.back')}
            </Button>
          )}
        </div>
        <Space>
          <Button onClick={closeChangeModal}>{t('common.cancel')}</Button>
          {changeStep === 0 && (
            <Button
              type="primary"
              icon={<SearchOutlined />}
              loading={loadingFlights}
              disabled={!changeDate}
              onClick={handleSearchFlights}
            >
              {t('order.goSearchFlight')}
            </Button>
          )}
          {changeStep === 3 && (
            <Button
              type="primary"
              loading={changing}
              disabled={!selectedFlight || !selectedSeat}
              onClick={handleConfirmChange}
            >
              {t('order.confirmChange')}
            </Button>
          )}
        </Space>
      </div>
    );
  };

  // --- Render step content ---
  const renderChangeStepContent = () => {
    switch (changeStep) {
      // Step 0: Date picker
      case 0:
        return (
          <div style={{ textAlign: 'center', padding: '24px 0' }}>
            <Text type="secondary" style={{ display: 'block', marginBottom: 16 }}>
              {lOrder?.departureCity} → {lOrder?.arrivalCity}
            </Text>
            <DatePicker
              value={changeDate}
              onChange={(d) => setChangeDate(d)}
              style={{ width: '100%', maxWidth: 320 }}
              disabledDate={(d) => disabledOutsideBookingWindow(d)}
              placeholder={t('order.departureTime')}
              size="large"
            />
          </div>
        );

      // Step 1: Flight list
      case 1:
        if (loadingFlights) {
          return (
            <div style={{ textAlign: 'center', padding: 48 }}>
              <Spin size="large" />
              <div style={{ marginTop: 12 }}>
                <Text type="secondary">{t('order.loadingFlights')}</Text>
              </div>
            </div>
          );
        }
        if (availableFlights.length === 0) {
          return <Empty description={t('order.noAvailableFlights')} />;
        }
        return (
          <Table<FlightVO>
            dataSource={availableFlights}
            columns={flightColumns}
            rowKey="id"
            size="small"
            pagination={false}
            scroll={{ x: 'max-content' }}
            onRow={(record) => ({
              onClick: () => handleFlightSelect(record),
              style: {
                cursor: 'pointer',
                backgroundColor:
                  selectedFlight?.id === record.id ? '#e6f4ff' : undefined,
              },
            })}
            rowClassName={(record) =>
              selectedFlight?.id === record.id ? 'ant-table-row-selected' : ''
            }
          />
        );

      // Step 2: Seat selection
      case 2:
        if (loadingSeats) {
          return (
            <div style={{ textAlign: 'center', padding: 48 }}>
              <Spin size="large" />
              <div style={{ marginTop: 12 }}>
                <Text type="secondary">{t('order.loadingFlights')}</Text>
              </div>
            </div>
          );
        }
        if (availableSeats.length === 0) {
          return <Empty description={t('order.noAvailableSeats') || 'No available seats'} />;
        }
        return (
          <div>
            {selectedFlight && (
              <div style={{ marginBottom: 16 }}>
                <Text strong>
                  {selectedFlight.flightNo} - {lSelected?.departureCity} →{' '}
                  {lSelected?.arrivalCity}
                </Text>
                <Text type="secondary" style={{ marginLeft: 8 }}>
                  {dayjs(selectedFlight.departureTime).format('YYYY-MM-DD HH:mm')}
                </Text>
              </div>
            )}
            {Object.entries(seatsByCabin).map(([cabinName, seats]) => (
              <Card
                key={cabinName}
                title={
                  <Space>
                    <Text strong>{cabinLabel(cabinName, t)}</Text>
                    <Tag>{seats.length} seats</Tag>
                  </Space>
                }
                size="small"
                style={{ marginBottom: 12 }}
              >
                <div
                  style={{
                    display: 'grid',
                    gridTemplateColumns: 'repeat(auto-fill, minmax(100px, 1fr))',
                    gap: 8,
                  }}
                >
                  {seats.map((seat) => {
                    const isSelected = selectedSeat?.id === seat.id;
                    return (
                      <Button
                        key={seat.id}
                        type={isSelected ? 'primary' : 'default'}
                        onClick={() => handleSeatSelect(seat)}
                        size="middle"
                        style={{
                          height: 'auto',
                          padding: '8px 4px',
                          display: 'flex',
                          flexDirection: 'column',
                          alignItems: 'center',
                        }}
                      >
                        <Text
                          strong
                          style={{
                            fontSize: 13,
                            color: isSelected ? '#fff' : undefined,
                          }}
                        >
                          {seat.seatNo}
                        </Text>
                        <Text
                          style={{
                            fontSize: 11,
                            color: isSelected ? 'rgba(255,255,255,0.75)' : '#888',
                          }}
                        >
                          ¥{seat.price}
                        </Text>
                        {(seat.isWindow || seat.isAisle) && (
                          <Text
                            style={{
                              fontSize: 10,
                              color: isSelected ? 'rgba(255,255,255,0.65)' : '#aaa',
                            }}
                          >
                            {seat.isWindow && 'W'}
                            {seat.isWindow && seat.isAisle && '/'}
                            {seat.isAisle && 'A'}
                          </Text>
                        )}
                      </Button>
                    );
                  })}
                </div>
              </Card>
            ))}
          </div>
        );

      // Step 3: Confirmation
      case 3:
        if (!selectedFlight || !selectedSeat || !order) {
          return <Empty description={t('order.pleaseSelectFlightAndSeat')} />;
        }
        return (
          <div>
            <Descriptions column={1} bordered size="small" style={{ marginBottom: 16 }}>
              <Descriptions.Item label={t('order.originalFlight') || 'Original Flight'}>
                <div>{order.flightNo}</div>
                <div>
                  {lOrder?.departureCity} → {lOrder?.arrivalCity}
                </div>
                <div>{dayjs(order.departureTime).format('YYYY-MM-DD HH:mm')}</div>
                <div>
                  {cabinLabel(order.cabinClassName, t)} / {order.seatNo}
                </div>
                <div>
                  <Text strong>¥{order.price}</Text>
                </div>
              </Descriptions.Item>
              <Descriptions.Item label={t('order.newFlight') || 'New Flight'}>
                <div>{selectedFlight.flightNo}</div>
                <div>
                  {lSelected?.departureCity} → {lSelected?.arrivalCity}
                </div>
                <div>{dayjs(selectedFlight.departureTime).format('YYYY-MM-DD HH:mm')}</div>
                <div>
                  {cabinLabel(selectedSeat.cabinClassName, t)} / {selectedSeat.seatNo}
                </div>
                <div>
                  <Text strong>¥{selectedSeat.price}</Text>
                </div>
              </Descriptions.Item>
            </Descriptions>

            {/* 改签费用明细（来自后端 preview 接口） */}
            {loadingPreview ? (
              <div style={{ textAlign: 'center', padding: 24, marginBottom: 16 }}>
                <Spin />
                <div style={{ marginTop: 8 }}>
                  <Text type="secondary">{t('order.calculatingChangeFee', { defaultValue: '正在计算改签费用...' })}</Text>
                </div>
              </div>
            ) : previewData ? (
              <Card size="small" style={{ background: '#fafafa', marginBottom: 16 }}>
                <Descriptions column={1} size="small">
                  <Descriptions.Item label={t('order.originalPrice', { defaultValue: '原票价' })}>
                    <Text>¥{previewData.originalPrice}</Text>
                  </Descriptions.Item>
                  <Descriptions.Item label={t('order.newPrice', { defaultValue: '新票价' })}>
                    <Text>¥{previewData.newPrice}</Text>
                  </Descriptions.Item>
                  <Descriptions.Item label={t('order.priceDiff', { defaultValue: '价差' })}>
                    {previewData.priceDiff > 0 ? (
                      <Text style={{ color: '#B91C1C', fontWeight: 600 }}>
                        {t('order.payPriceDiff', { amount: previewData.priceDiff, defaultValue: '需补差价 ¥{{amount}}' })}
                      </Text>
                    ) : previewData.priceDiff < 0 ? (
                      <Text style={{ color: '#15803D', fontWeight: 600 }}>
                        {t('order.refundableAmount', { amount: Math.abs(previewData.priceDiff), defaultValue: '可退款 ¥{{amount}}' })}
                      </Text>
                    ) : (
                      <Text>¥0</Text>
                    )}
                  </Descriptions.Item>
                  <Descriptions.Item label={t('order.changeFee', { defaultValue: '改签费' })}>
                    <Text>¥{previewData.changeFee}</Text>
                  </Descriptions.Item>
                  <Descriptions.Item
                    label={
                      previewData.totalPayable > 0 ? t('order.amountPayable', { defaultValue: '应付金额' }) : t('order.amountRefundable', { defaultValue: '应退金额' })
                    }
                  >
                    {previewData.totalPayable > 0 ? (
                      <Text strong style={{ color: '#B91C1C', fontSize: 18 }}>
                        ¥{previewData.totalPayable}
                      </Text>
                    ) : (
                      <Text strong style={{ color: '#15803D', fontSize: 18 }}>
                        ¥{previewData.totalRefundable}
                      </Text>
                    )}
                  </Descriptions.Item>
                </Descriptions>
              </Card>
            ) : null}

            {/* 价差 > 0 时提示用户需支付 */}
            {previewData && previewData.totalPayable > 0 && (
              <Alert
                message={t('order.changeNewOrderPayHint', { amount: previewData.totalPayable, defaultValue: '改签后新订单需支付 ¥{{amount}}，请在新订单完成支付' })}
                type="warning"
                showIcon
                style={{ marginBottom: 16 }}
              />
            )}

            {/* 改签原因（可选） */}
            <div style={{ marginBottom: 16 }}>
              <Text strong style={{ display: 'block', marginBottom: 8 }}>
                {t('order.changeReason', { defaultValue: '改签原因' })}
              </Text>
              <Input.TextArea
                rows={3}
                value={changeReason}
                onChange={(e) => setChangeReason(e.target.value)}
                placeholder={t('order.changeReasonPlaceholder', { defaultValue: '请输入改签原因（可选）' })}
                maxLength={200}
                showCount
              />
            </div>

            <Alert
              message={t('order.refundWarning')}
              type="warning"
              showIcon
              style={{ fontSize: 13 }}
            />
          </div>
        );

      default:
        return null;
    }
  };

  // --- Render: Loading ---
  if (loading) {
    return (
      <div style={{ maxWidth: 900, margin: '0 auto', padding: '48px 16px', textAlign: 'center' }}>
        <Spin size="large" />
      </div>
    );
  }

  // --- Render: load failure (distinguish forbidden / not-found / generic) ---
  if (!order) {
    // DEFECT D-14: 403（无权访问别人的订单）与真正的 404 必须给出不同提示，
    // 否则用户看到「订单不存在」会以为订单丢了。
    const isForbidden = loadErrorKind === 'forbidden';
    const isGenericError = loadErrorKind === 'error';
    return (
      <div style={{ maxWidth: 900, margin: '0 auto', padding: '24px 16px' }}>
        <Result
          status={isForbidden ? '403' : isGenericError ? 'error' : '404'}
          title={
            isForbidden
              ? t('order.noAccessTitle', { defaultValue: '无权访问该订单' })
              : isGenericError
                ? t('order.loadErrorTitle', { defaultValue: '加载订单失败' })
                : t('app.notFound')
          }
          subTitle={
            isForbidden
              ? t('order.noAccessDesc', { defaultValue: '该订单不属于当前账号，请切换到下单账号后重试。' })
              : t('order.fetchFailed')
          }
          extra={
            <Button type="primary" onClick={() => navigate('/orders')}>
              {t('order.myOrders')}
            </Button>
          }
        />
      </div>
    );
  }

  // --- Render: Main content ---
  return (
    <div style={{ maxWidth: 900, margin: '0 auto', padding: '24px 16px' }}>
      {/* --- Header --- */}
      <div
        className={styles.pageActions}
        style={{
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'center',
          marginBottom: 16,
          flexWrap: 'wrap',
          gap: 12,
        }}
      >
        <Space wrap>
          <Button icon={<ArrowLeftOutlined />} onClick={() => navigate('/orders')}>
            {t('order.myOrders')}
          </Button>
          <Title level={4} style={{ margin: 0 }}>
            {t('order.detailTitle', { orderNo: order.orderNo })}
          </Title>
        </Space>
        <Space wrap>
          <Button icon={<ReloadOutlined />} onClick={loadOrder}>
            {t('common.refresh')}
          </Button>
          {order.status === 'PAID' && (
            <>
              <Button
                icon={<SwapOutlined />}
                onClick={openChangeModal}
              >
                {t('order.change')}
              </Button>
              <Button danger onClick={() => setRefundModalOpen(true)}>
                {t('order.refund')}
              </Button>
            </>
          )}
          {order.status === 'PENDING' && (
            <Button type="primary" onClick={() => navigate(`/payment/${order.id}`)}>
              {t('order.pay')}
            </Button>
          )}
          {order.status === 'PENDING' && (
            <Button danger onClick={() => setCancelModalOpen(true)}>
              {t('order.cancelOrder')}
            </Button>
          )}
          {order.status === 'PENDING' &&
            dayjs().diff(dayjs(order.createdAt), 'second') > 30 && (
              <Button
                loading={refreshingStatus}
                disabled={refreshingStatus}
                onClick={handleRefreshPaymentStatus}
              >
                {t('order.refreshPaymentStatus')}
              </Button>
            )}
        </Space>
      </div>

      {/* --- REFUND_PENDING alert --- */}
      {order.status === 'REFUND_PENDING' && (
        <Alert
          message={t('order.refundPendingNotice') || 'Your refund request is pending admin review.'}
          description={
            t('order.refundPendingDesc') ||
            'Your refund application has been submitted and is awaiting administrator approval. We will notify you once the review is complete.'
          }
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
        />
      )}

      {/* --- Flight info —— 登机牌样式（延续首页夜航·航空图语言） --- */}
      <div className={styles.ticket}>
        <div className={styles.ticketMain}>
          <div className={styles.ticketHead}>
            <span className={styles.ticketFlightNo}>{order.flightNo}</span>
            <Tag color={statusColors[order.status] || 'default'}>
              {getStatusLabel(order.status)}
            </Tag>
            <span className={styles.ticketAirline}>{lOrder?.airlineName}</span>
          </div>
          <div className={styles.routeRow}>
            <div className={styles.routeBlock}>
              <div className={styles.routeCity}>{lOrder?.departureCity}</div>
              <div className={styles.routeCode}>
                {order.departureAirportCode ||
                  String(lOrder?.departureCity ?? '').slice(0, 3).toUpperCase()}
              </div>
            </div>
            <span className={styles.routeArc} aria-hidden="true">
              <svg viewBox="0 0 72 30" width="72" height="30" focusable="false">
                <path
                  d="M4 24 Q 36 -4 64 20"
                  fill="none"
                  stroke="currentColor"
                  strokeWidth="1.5"
                  strokeDasharray="2.5 5"
                  strokeLinecap="round"
                />
                <g transform="translate(40 13) rotate(-30)">
                  <path
                    d="M21 16v-2l-8-5V3.5A1.5 1.5 0 0 0 11.5 2 1.5 1.5 0 0 0 10 3.5V9l-8 5v2l8-2.5V19l-2 1.5V22l3.5-1 3.5 1v-1.5L13 19v-5.5l8 2.5z"
                    fill="currentColor"
                    transform="translate(-11 -11) scale(0.55)"
                  />
                </g>
                <path d="M64 20 l-6.4 -1.4 0.9 -1.1 z M64 20 l-6 2.4 0.3 -1.3 z" fill="currentColor" />
              </svg>
            </span>
            <div className={`${styles.routeBlock} ${styles.routeBlockEnd}`}>
              <div className={styles.routeCity}>{lOrder?.arrivalCity}</div>
              <div className={styles.routeCode}>
                {order.arrivalAirportCode ||
                  String(lOrder?.arrivalCity ?? '').slice(0, 3).toUpperCase()}
              </div>
            </div>
          </div>
          <div className={styles.infoGrid}>
            <div>
              <div className={styles.infoLabel}>{t('order.departureTime')}</div>
              <div className={styles.infoValue}>
                {dayjs(order.departureTime).format('YYYY-MM-DD HH:mm')}
              </div>
            </div>
            <div>
              <div className={styles.infoLabel}>{t('order.arrivalTime')}</div>
              <div className={styles.infoValue}>
                {dayjs(order.arrivalTime).format('YYYY-MM-DD HH:mm')}
              </div>
            </div>
            <div>
              <div className={styles.infoLabel}>{t('order.seatNo')}</div>
              <div className={styles.infoValue}>{order.seatNo}</div>
            </div>
            <div>
              <div className={styles.infoLabel}>{t('order.cabin')}</div>
              <div className={styles.infoValue}>{cabinLabel(order.cabinClassName, t)}</div>
            </div>
          </div>
        </div>
        <div className={styles.ticketStub}>
          <span className={styles.stubLabel}>{t('order.boardingPass')}</span>
          <span className={styles.stubOrderNo}>{order.orderNo}</span>
          <div className={styles.stubBarcode} aria-hidden="true" />
        </div>
      </div>

      {/* --- Passenger info card --- */}
      <Card style={{ marginBottom: 16 }}>
        <Title level={5} style={{ marginBottom: 16 }}>
          {t('order.passengerName')}
        </Title>
        <Descriptions column={{ xs: 1, sm: 2 }} bordered size="small">
          <Descriptions.Item label={t('order.passengerName')}>
            {order.passengerName}
          </Descriptions.Item>
          <Descriptions.Item label={t('order.passengerIdCard')}>
            {order.passengerIdCard}
          </Descriptions.Item>
          <Descriptions.Item label={t('order.ticketType')}>
            {getTicketTypeLabel(order.ticketType)}
          </Descriptions.Item>
          {order.passengerPhone && (
            <Descriptions.Item label={t('order.passengerPhone')}>
              {order.passengerPhone}
            </Descriptions.Item>
          )}
        </Descriptions>
      </Card>

      {/* --- Contact info card (only for orders captured with a contact) --- */}
      {order.contactName && (
        <Card style={{ marginBottom: 16 }}>
          <Title level={5} style={{ marginBottom: 16 }}>
            {t('order.contactInfo', { defaultValue: '联系人信息' })}
          </Title>
          <Descriptions column={{ xs: 1, sm: 2 }} bordered size="small">
            <Descriptions.Item label={t('order.contactName', { defaultValue: '联系人姓名' })}>
              {order.contactName}
            </Descriptions.Item>
            <Descriptions.Item label={t('order.contactPhone', { defaultValue: '联系人手机号' })}>
              {order.contactPhone || '-'}
            </Descriptions.Item>
            {order.contactEmail && (
              <Descriptions.Item label={t('order.contactEmail', { defaultValue: '联系人邮箱' })}>
                {order.contactEmail}
              </Descriptions.Item>
            )}
          </Descriptions>
        </Card>
      )}

      {/* --- Amount card --- */}
      <Card style={{ marginBottom: 16 }}>
        <Title level={5} style={{ marginBottom: 16 }}>
          {t('order.amount')}
        </Title>
        <Descriptions column={{ xs: 1, sm: 2 }} bordered size="small">
          {order.originalPrice && (
            <Descriptions.Item label={t('order.price')}>
              ¥{order.originalPrice}
            </Descriptions.Item>
          )}
          {order.discount !== undefined && order.discount > 0 && (
            <Descriptions.Item label={t('order.memberDiscountLabel')}>
              -¥{order.discount}
            </Descriptions.Item>
          )}
          {order.couponAmount != null && order.couponAmount > 0 && (
            <Descriptions.Item label={<Text style={{ color: '#B91C1C' }}>{t('order.couponDiscount', { defaultValue: '优惠券抵扣' })}</Text>}>
              <Text style={{ color: '#B91C1C' }}>-¥{order.couponAmount.toFixed(2)}</Text>
            </Descriptions.Item>
          )}
          <Descriptions.Item label={t('order.amount')}>
            <Text strong style={{ color: '#B91C1C', fontSize: 18 }}>
              ¥{order.price}
            </Text>
          </Descriptions.Item>
          <Descriptions.Item label={t('order.createdAt')}>
            {dayjs(order.createdAt).format('YYYY-MM-DD HH:mm')}
          </Descriptions.Item>
          {order.paidAt && (
            <Descriptions.Item label={t('order.payTime')}>
              {dayjs(order.paidAt).format('YYYY-MM-DD HH:mm')}
            </Descriptions.Item>
          )}
          {order.refundedAt && (
            <Descriptions.Item label={t('order.refund')}>
              {dayjs(order.refundedAt).format('YYYY-MM-DD HH:mm')}
            </Descriptions.Item>
          )}
        </Descriptions>
      </Card>

      {/* --- Group order card --- */}
      {order.groupOrderNo && (
        <Card>
          <Descriptions column={1} size="small">
            <Descriptions.Item label={t('order.groupOrderNo')}>
              <Text code>{order.groupOrderNo}</Text>
            </Descriptions.Item>
            {order.passengerCount && (
              <Descriptions.Item label={t('order.passengerCount')}>
                {order.passengerCount} {t('order.passengers')}
              </Descriptions.Item>
            )}
          </Descriptions>
          {companions.length > 0 && (
            <div style={{ marginTop: 16 }}>
              <Title level={5} style={{ marginBottom: 8 }}>
                {t('order.companions')}
              </Title>
              <Table<OrderVO>
                dataSource={companions}
                rowKey="id"
                size="small"
                pagination={false}
                scroll={{ x: 'max-content' }}
                columns={[
                  { title: t('order.passenger'), dataIndex: 'passengerName', key: 'passengerName' },
                  { title: t('order.seatNo'), dataIndex: 'seatNo', key: 'seatNo' },
                  { title: t('order.ticketType'), dataIndex: 'ticketType', key: 'ticketType', render: (v: string) => getTicketTypeLabel(v) },
                  {
                    title: t('order.status'),
                    dataIndex: 'status',
                    key: 'status',
                    render: (v: string) => <Tag color={statusColors[v] || 'default'}>{getStatusLabel(v)}</Tag>,
                  },
                ]}
              />
            </div>
          )}
        </Card>
      )}

      {/* --- Cancel order modal --- */}
      <Modal
        title={t('order.confirmCancel')}
        open={cancelModalOpen}
        onCancel={() => setCancelModalOpen(false)}
        onOk={handleCancelOrder}
        confirmLoading={cancelling}
        okText={t('order.confirm')}
        cancelText={t('order.reconsider')}
        okButtonProps={{ danger: true }}
      >
        <p>{t('order.cancelDesc')}</p>
      </Modal>

      {/* --- Refund modal --- */}
      <Modal
        title={t('order.refundConfirmTitle')}
        open={refundModalOpen}
        onCancel={() => {
          setRefundModalOpen(false);
          setRefundReason('');
        }}
        onOk={handleRefund}
        confirmLoading={refunding}
        okText={t('order.confirmRefund')}
        cancelText={t('order.reconsider')}
        okButtonProps={{ danger: true }}
      >
        <Alert
          message={t('order.refundSubmitHint', { defaultValue: '提交后将进入审核流程，管理员审核通过后退票生效。' })}
          type="warning"
          showIcon
          style={{ marginBottom: 12, fontSize: 13 }}
        />
        <p>{t('order.refundReasonOptional')}</p>
        <Input.TextArea
          rows={3}
          value={refundReason}
          onChange={(e) => setRefundReason(e.target.value)}
          placeholder={t('order.pleaseEnterRefundReason')}
          maxLength={200}
          showCount
        />
      </Modal>

      {/* --- Change (reschedule) modal --- */}
      <Modal
        title={t('order.changeTitle')}
        open={changeModalOpen}
        onCancel={closeChangeModal}
        footer={renderChangeFooter()}
        width={720}
        destroyOnClose
        styles={{
          body: { minHeight: 300, maxHeight: '60vh', overflowY: 'auto' },
        }}
      >
        <Steps
          current={changeStep}
          size="small"
          items={stepItems}
          style={{ marginBottom: 24 }}
          responsive
        />
        <Divider style={{ margin: '0 0 16px 0' }} />
        {renderChangeStepContent()}
      </Modal>
    </div>
  );
};

export default OrderDetailPage;

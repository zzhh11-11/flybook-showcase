import React, { useState, useMemo } from 'react';
import { Modal, Descriptions, Row, Col, Card, List, Tag, Checkbox, Button, Typography, Space, Empty, Divider, Alert, message } from 'antd';
import { CheckCircleOutlined, SafetyCertificateOutlined, IdcardOutlined, PhoneOutlined, EnvironmentOutlined, RocketOutlined, UserSwitchOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import dayjs from 'dayjs';
import type { FlightVO, SeatVO } from '../../types';
import { maskIdCard, validateIdCard } from '../../api/passenger';
import { cabinLabel } from '../../utils/cabin';
import { useEntityLocalization } from '../../hooks/useEntityLocalization';
import ContactForm, { type ContactFormValues } from './ContactForm';
import CouponSelector from './CouponSelector';

const { Text } = Typography;

/** Passenger info carried into the confirm modal. Unified shape that covers
 *  both single manual entry and group booking entries. */
export interface PassengerInfo {
  key?: string;
  passengerId?: number;
  name: string;
  idCard: string;
  phone?: string;
  ticketType: 'ADULT' | 'CHILD' | 'INFANT';
  linkedAdultId?: number;
  linkedAdultName?: string;
}

export interface ConfirmData {
  contactName: string;
  contactPhone: string;
  contactEmail?: string;
  couponCode?: string;
  agreeTerms: boolean;
}

interface OrderConfirmModalProps {
  visible: boolean;
  flight: FlightVO | null;
  seats: SeatVO[];
  passengers: PassengerInfo[];
  memberDiscount: number;
  onClose: () => void;
  /** Returns a Promise that resolves to true on success (modal closes) or false on failure (stays open). */
  onConfirm: (data: ConfirmData) => Promise<boolean> | boolean;
}

function shortAirport(name: string) {
  return name ? name.replace(/国际机场|International Airport|机场|Airport/gi, '').trim() : '';
}

function aircraftLabel(code: string): string {
  const map: Record<string, string> = {
    B773: 'Boeing 777-300ER', B77W: 'Boeing 777-300ER', B772: 'Boeing 777-200',
    B788: 'Boeing 787-8', B789: 'Boeing 787-9', B738: 'Boeing 737-800',
    A320: 'Airbus A320', A320N: 'Airbus A320neo', A321: 'Airbus A321', A21N: 'Airbus A321neo',
    A332: 'Airbus A330-200', A333: 'Airbus A330-300', A359: 'Airbus A350-900',
    E190: 'Embraer E190', CR9: 'Canadair CRJ-900', ARJ: 'Comac ARJ21',
  };
  return map[code] || code || '-';
}

const OrderConfirmModal: React.FC<OrderConfirmModalProps> = ({
  visible,
  flight,
  seats,
  passengers,
  memberDiscount,
  onClose,
  onConfirm,
}) => {
  const { t } = useTranslation();
  const { localize } = useEntityLocalization();
  const displayFlight = useMemo(() => (flight ? localize(flight) : null), [flight, localize]);

  const [contactValues, setContactValues] = useState<ContactFormValues | null>(null);
  const [contactValid, setContactValid] = useState(false);
  const [couponCode, setCouponCode] = useState<string | null>(null);
  const [couponAmount, setCouponAmount] = useState(0);
  const [agreeTerms, setAgreeTerms] = useState(false);
  const [confirming, setConfirming] = useState(false);

  const totalSeatPrice = useMemo(() => seats.reduce((sum, s) => sum + (s.price || 0), 0), [seats]);

  // Ticket-type discount: CHILD 50%, INFANT 10%, ADULT 0%.
  // Each passenger is matched to a seat by index; the seat's original price
  // is discounted by the passenger's ticket type.
  const ticketTypeDiscount = useMemo(() => {
    if (!passengers.length || !seats.length) return 0;
    return passengers.reduce((sum, p, idx) => {
      const seat = seats[idx];
      if (!seat) return sum;
      const base = seat.price || 0;
      if (p.ticketType === 'CHILD') return sum + base * 0.5;
      if (p.ticketType === 'INFANT') return sum + base * 0.1;
      return sum;
    }, 0);
  }, [passengers, seats]);

  // Price after ticket-type discount; member discount and coupon are applied
  // on top of this discounted subtotal.
  const discountedSubtotal = totalSeatPrice - ticketTypeDiscount;
  const paidAmount = useMemo(
    () => Math.max(0, discountedSubtotal - memberDiscount - couponAmount),
    [discountedSubtotal, memberDiscount, couponAmount],
  );

  // Per-passenger ID card validation, surfaced inline so users see exactly which
  // passenger blocks submission (previously only a transient toast before submit).
  const idCardResults = useMemo(
    () => passengers.map((p) => validateIdCard((p.idCard || '').trim(), p.ticketType)),
    [passengers],
  );
  const invalidIdCardCount = idCardResults.filter((r) => !r.valid).length;

  const canConfirm = contactValid && agreeTerms && !!flight && seats.length > 0 && invalidIdCardCount === 0;

  const handleContactChange = (values: ContactFormValues, isValid: boolean) => {
    setContactValues(values);
    setContactValid(isValid);
  };

  const handleCouponChange = (code: string | null, discount: number) => {
    setCouponCode(code);
    setCouponAmount(discount);
  };

  // 使用第一个有手机号的成人乘客信息填充联系人表单
  const handleUsePassengerAsContact = () => {
    const candidate = passengers.find((p) => p.ticketType === 'ADULT' && p.phone && /^1\d{10}$/.test(p.phone));
    if (!candidate) {
      message.warning(t('booking.noPassengerWithPhone', { defaultValue: '没有可用的乘客手机号，请手动填写联系人信息' }));
      return;
    }
    setContactValues({
      contactName: candidate.name,
      contactPhone: candidate.phone as string,
      contactEmail: contactValues?.contactEmail,
    });
    setContactValid(true);
    message.success(t('booking.contactPrefilled', { defaultValue: '已使用乘客信息填充联系人' }));
  };

  const handleConfirm = async () => {
    if (!canConfirm || !contactValues) return;
    setConfirming(true);
    try {
      const data: ConfirmData = {
        contactName: contactValues.contactName,
        contactPhone: contactValues.contactPhone,
        contactEmail: contactValues.contactEmail,
        couponCode: couponCode || undefined,
        agreeTerms,
      };
      const result = await onConfirm(data);
      if (result !== false) {
        // Success: reset internal state before closing.
        setAgreeTerms(false);
        setCouponCode(null);
        setCouponAmount(0);
        setContactValues(null);
        setContactValid(false);
        onClose();
      }
    } finally {
      setConfirming(false);
    }
  };

  const handleCancel = () => {
    setAgreeTerms(false);
    setCouponCode(null);
    setCouponAmount(0);
    setContactValues(null);
    setContactValid(false);
    onClose();
  };

  return (
    <Modal
      open={visible}
      onCancel={handleCancel}
      width={800}
      destroyOnClose
      maskClosable={false}
      title={
        <Space>
          <SafetyCertificateOutlined />
          <span>{t('booking.confirmTitle', { defaultValue: '确认订单信息' })}</span>
        </Space>
      }
      footer={[
        <Button key="cancel" onClick={handleCancel}>
          {t('common.cancel', { defaultValue: '取消' })}
        </Button>,
        <Button
          key="confirm"
          type="primary"
          icon={<CheckCircleOutlined />}
          loading={confirming}
          disabled={!canConfirm}
          onClick={handleConfirm}
        >
          {t('booking.confirmSubmit', { defaultValue: '确认下单' })}
        </Button>,
      ]}
    >
      {invalidIdCardCount > 0 && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          message={t('booking.idCardInvalidAlert', {
            count: invalidIdCardCount,
            defaultValue: '有 {{count}} 位乘客的证件号缺失或格式不正确，请返回修改后再提交',
          })}
        />
      )}
      {/* --- Flight info card --- */}
      {flight && (
        <Card size="small" style={{ marginBottom: 16 }}>
          <Descriptions
            column={{ xs: 1, sm: 2 }}
            size="small"
            title={
              <Space>
                <RocketOutlined />
                <Text strong>{flight.flightNo}</Text>
                <Tag color="blue">{displayFlight?.airlineName}</Tag>
              </Space>
            }
          >
            <Descriptions.Item label={t('booking.route', { defaultValue: '航线' })}>
              <EnvironmentOutlined /> {displayFlight?.departureCity} ({shortAirport(displayFlight?.departureAirportName || '')})
              <span style={{ margin: '0 6px' }}>→</span>
              {displayFlight?.arrivalCity} ({shortAirport(displayFlight?.arrivalAirportName || '')})
            </Descriptions.Item>
            <Descriptions.Item label={t('booking.aircraft', { defaultValue: '机型' })}>
              {aircraftLabel(flight.aircraftType || '')}
            </Descriptions.Item>
            <Descriptions.Item label={t('booking.departureTime', { defaultValue: '起飞时间' })}>
              {dayjs(flight.departureTime).format('YYYY-MM-DD HH:mm')}
            </Descriptions.Item>
            <Descriptions.Item label={t('booking.arrivalTime', { defaultValue: '到达时间' })}>
              {dayjs(flight.arrivalTime).format('YYYY-MM-DD HH:mm')}
            </Descriptions.Item>
          </Descriptions>
        </Card>
      )}

      <Row gutter={16}>
        {/* --- Left: passenger list --- */}
        <Col xs={24} sm={12}>
          <Card
            size="small"
            title={t('booking.passengersTitle', { defaultValue: '乘客信息' })}
            style={{ marginBottom: 16, height: '100%' }}
          >
            {passengers.length === 0 ? (
              <Empty description={t('booking.noPassengers', { defaultValue: '暂无乘客' })} />
            ) : (
              <List
                size="small"
                dataSource={passengers}
                renderItem={(p, idx) => (
                  <List.Item>
                    <div style={{ width: '100%' }}>
                      <Space style={{ marginBottom: 4 }}>
                        <Text strong>{idx + 1}. {p.name}</Text>
                        <Tag color={p.ticketType === 'ADULT' ? 'blue' : p.ticketType === 'CHILD' ? 'gold' : 'default'}>
                          {p.ticketType === 'ADULT' ? t('passenger.ticketAdult', { defaultValue: '成人' }) : p.ticketType === 'CHILD' ? t('passenger.ticketChild', { defaultValue: '儿童' }) : p.ticketType === 'INFANT' ? t('passenger.ticketInfant', { defaultValue: '婴儿' }) : p.ticketType}
                        </Tag>
                      </Space>
                      <div style={{ fontSize: 12, color: '#64748B' }}>
                        <div>
                          <IdcardOutlined />{' '}
                          {p.idCard
                            ? maskIdCard(p.idCard)
                            : <Text type="danger">{t('booking.idCardMissing', { defaultValue: '未填写' })}</Text>}
                        </div>
                        {/* 证件号为空时上方已显示“未填写”，此处仅在“已填写但格式非法”时补错误，避免重复提示 */}
                        {p.idCard && !idCardResults[idx].valid && (
                          <div style={{ color: '#cf1322' }}>
                            {idCardResults[idx].errorKey
                              ? t(idCardResults[idx].errorKey as string, { defaultValue: idCardResults[idx].error })
                              : idCardResults[idx].error}
                          </div>
                        )}
                        {p.phone && (
                          <div>
                            <PhoneOutlined /> {p.phone}
                          </div>
                        )}
                        {p.linkedAdultName && (
                          <div>
                            {t('booking.linkedAdult', { defaultValue: '关联成人' })}: {p.linkedAdultName}
                          </div>
                        )}
                      </div>
                    </div>
                  </List.Item>
                )}
              />
            )}
          </Card>
        </Col>

        {/* --- Right: contact form --- */}
        <Col xs={24} sm={12}>
          <Card
            size="small"
            style={{ marginBottom: 16, height: '100%' }}
            title={
              <Space style={{ justifyContent: 'space-between', width: '100%' }}>
                <span>{t('booking.contactTitle', { defaultValue: '联系人信息' })}</span>
                {passengers.some((p) => p.ticketType === 'ADULT' && p.phone) && (
                  <Button
                    size="small"
                    type="link"
                    icon={<UserSwitchOutlined />}
                    onClick={handleUsePassengerAsContact}
                  >
                    {t('booking.usePassengerAsContact', { defaultValue: '使用乘客信息' })}
                  </Button>
                )}
              </Space>
            }
          >
            <ContactForm value={contactValues || undefined} onChange={handleContactChange} />
          </Card>
        </Col>
      </Row>

      {/* --- Seat info --- */}
      {seats.length > 0 && (
        <Card size="small" style={{ marginBottom: 16 }} title={t('booking.seatsTitle', { defaultValue: '座位信息' })}>
          <Descriptions column={{ xs: 1, sm: 2 }} size="small">
            <Descriptions.Item label={t('booking.seatNo', { defaultValue: '座位号' })}>
              <Space wrap>
                {seats.map((s) => (
                  <Tag color="blue" key={s.id}>{s.seatNo}</Tag>
                ))}
              </Space>
            </Descriptions.Item>
            <Descriptions.Item label={t('booking.cabin', { defaultValue: '舱位' })}>
              {seats[0]?.cabinClassName ? cabinLabel(seats[0].cabinClassName, t) : '-'}
            </Descriptions.Item>
            <Descriptions.Item label={t('booking.seatAttrs', { defaultValue: '座位属性' })}>
              <Space wrap>
                {seats.map((s) => (
                  <Space key={s.id} size={4}>
                    <Tag>{s.seatNo}</Tag>
                    {s.isWindow && <Tag color="green">{t('flightDetail.windowSeat', { defaultValue: '靠窗' })}</Tag>}
                    {s.isAisle && <Tag color="cyan">{t('flightDetail.aisleSeat', { defaultValue: '过道' })}</Tag>}
                    {s.isEmergencyExit && <Tag color="orange">{t('booking.emergencyExit', { defaultValue: '紧急出口' })}</Tag>}
                  </Space>
                ))}
              </Space>
            </Descriptions.Item>
            <Descriptions.Item label={t('booking.seatPrice', { defaultValue: '座位票价合计' })}>
              ¥{totalSeatPrice.toFixed(2)}
            </Descriptions.Item>
          </Descriptions>
        </Card>
      )}

      {/* --- Amount breakdown --- */}
      <Card size="small" style={{ marginBottom: 16 }}>
        <Descriptions column={1} size="small">
          <Descriptions.Item label={t('booking.originalAmount', { defaultValue: '原价' })}>
            ¥{totalSeatPrice.toFixed(2)}
          </Descriptions.Item>
          {ticketTypeDiscount > 0 && (
            <Descriptions.Item label={t('booking.ticketTypeDiscount', { defaultValue: '儿童/婴儿票折扣' })}>
              <Text type="success">-¥{ticketTypeDiscount.toFixed(2)}</Text>
            </Descriptions.Item>
          )}
          {memberDiscount > 0 && (
            <Descriptions.Item label={t('booking.memberDiscount', { defaultValue: '会员折扣' })}>
              <Text type="success">-¥{memberDiscount.toFixed(2)}</Text>
            </Descriptions.Item>
          )}
          {couponAmount > 0 && (
            <Descriptions.Item label={t('booking.couponDiscount', { defaultValue: '优惠券抵扣' })}>
              <Text type="success">-¥{couponAmount.toFixed(2)}</Text>
            </Descriptions.Item>
          )}
          <Descriptions.Item label={t('booking.paidAmount', { defaultValue: '实付金额' })}>
            <Text strong style={{ color: '#EF4444', fontSize: 18 }}>¥{paidAmount.toFixed(2)}</Text>
          </Descriptions.Item>
        </Descriptions>
      </Card>

      {/* --- Coupon selector --- */}
      {flight && (
        <Card size="small" style={{ marginBottom: 16 }} title={t('booking.couponTitle', { defaultValue: '优惠券' })}>
          <CouponSelector
            flightId={flight.id}
            amount={discountedSubtotal}
            onChange={handleCouponChange}
          />
        </Card>
      )}

      <Divider style={{ margin: '12px 0' }} />

      {/* --- Terms agreement --- */}
      <Checkbox checked={agreeTerms} onChange={(e) => setAgreeTerms(e.target.checked)}>
        {t('booking.agreeTermsPrefix', { defaultValue: '我已阅读并同意' })}{' '}
        <a href="#" onClick={(e) => e.preventDefault()}>
          {t('booking.termsTicketService', { defaultValue: '《机票预订服务协议》' })}
        </a>
        <a href="#" onClick={(e) => e.preventDefault()}>{' '}
          {t('booking.termsRefundPolicy', { defaultValue: '《退改签规则》' })}
        </a>
      </Checkbox>
    </Modal>
  );
};

export default OrderConfirmModal;

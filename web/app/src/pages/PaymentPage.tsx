import React, { useState, useEffect, useRef, useCallback, useMemo } from 'react';
import {
  Card,
  Button,
  Typography,
  message,
  Descriptions,
  Result,
  Space,
  Statistic,
  Tag,
  Alert,
} from 'antd';
import { AlipayOutlined, WechatOutlined, CreditCardOutlined, ClockCircleOutlined } from '@ant-design/icons';
import { useParams, useNavigate } from 'react-router-dom';
import { motion } from 'framer-motion';
import dayjs from 'dayjs';
import { getOrderById, getOrdersByGroup } from '../api/orders';
import { payOrder, getPaymentChannels, queryPaymentStatus } from '../api/payment';
import { refreshToken } from '../api/auth';
import { getMemberInfo } from '../api/member';
import type { OrderVO, PaymentStatus, MemberInfo, ChannelInfo } from '../types';
import { motionVariants } from '../theme';
import { useTranslation } from 'react-i18next';
import { logger } from '../utils/logger';
import { cabinLabel } from '../utils/cabin';
import { useEntityLocalization } from '../hooks/useEntityLocalization';
import PaymentSimulator from '../components/PaymentSimulator';
import InstallmentPayment from '../components/InstallmentPayment';
import LoadingSpinner from '../components/LoadingSpinner';
import ErrorState from '../components/ErrorState';
import { submitPaymentForm } from '../utils/submitPaymentForm';
import styles from './PaymentPage.module.css';
import { formatPageTitle } from '../hooks/useDocumentTitle';

const { Title, Text } = Typography;
const { Countdown } = Statistic;

// Only channels that can actually complete a payment. WeChat is deliberately absent:
// payment.wechat.enabled is hard-false and its callback path is rejected outright, so
// offering it here would only produce a payment that can never settle.
const FALLBACK_CHANNEL_CODES = ['ALIPAY'];
const FALLBACK_CHANNELS: ChannelInfo[] = FALLBACK_CHANNEL_CODES.map((code) => ({ code, label: code }));

const CHANNEL_CONFIG: Record<string, { icon: React.ReactNode; label: string }> = {
  ALIPAY: { icon: <AlipayOutlined />, label: 'payment.alipay' },
  WECHAT: { icon: <WechatOutlined />, label: 'payment.wechat' },
  MOCK: { icon: <CreditCardOutlined />, label: 'payment.mockPayment' },
  SIMULATED: { icon: <CreditCardOutlined />, label: 'payment.simulatedPayment' },
};


/**
 * Outcome of a payment-initiation response (POST /api/pay/{orderId}).
 *
 * Extracted from the component so the branching rules are unit-testable without
 * mounting the whole page (DEFECT D-02 regression coverage).
 *
 *   'submit-form'  → real gateway (ALIPAY/WECHAT) returned a self-submitting form
 *   'simulating'   → SIMULATED returned a payForm; render iframe + poll
 *   'redirect'     → real gateway returned a redirectUrl
 *   'success'      → already paid (legacy immediate-success shape)
 *   'degraded'     → circuit-breaker fallback / explicit gateway failure: nothing
 *                    was initiated, so tell the user why and return to the picker
 *   'processing'   → accepted, wait for the async callback via polling
 */
export type PaymentOutcome =
  | 'submit-form'
  | 'simulating'
  | 'redirect'
  | 'success'
  | 'degraded'
  | 'processing';

export interface PaymentOutcomeInput {
  success?: boolean;
  payForm?: string | null;
  redirectUrl?: string | null;
  status?: string;
  channel?: string;
}

export function resolvePaymentOutcome(data: PaymentOutcomeInput, requestedChannel: string): PaymentOutcome {
  const channel = data.channel || requestedChannel;
  const isRealGateway = channel === 'ALIPAY' || channel === 'WECHAT';

  if (data.payForm && isRealGateway) return 'submit-form';
  if (data.payForm) return 'simulating';
  if (data.redirectUrl) return 'redirect';
  if (data.success) return 'success';
  // DEFECT D-02: FALLBACK means the request never reached the gateway. Falling
  // through to polling left the user on "正在处理支付" until the countdown ran out.
  if (data.status === 'FALLBACK' || data.status === 'FAILED') return 'degraded';
  return 'processing';
}

const LEVEL_COLORS: Record<string, string> = {
  PLATINUM: 'purple',
  GOLD: 'gold',
  SILVER: 'cyan',
  BRONZE: 'default',
};

type PageState = 'loading' | 'selecting' | 'processing' | 'simulating' | 'success' | 'failed' | 'timeout';

const PaymentPage: React.FC = () => {
  const { orderId } = useParams<{ orderId: string }>();
  const navigate = useNavigate();
  const { t } = useTranslation();

  const [order, setOrder] = useState<OrderVO | null>(null);
  const { localize } = useEntityLocalization();
  const lOrder = order ? localize(order) : null;
  const [pageState, setPageState] = useState<PageState>('loading');
  // Intentionally unset: 'SIMULATED' is a dev-only channel, so defaulting to it left
  // production users with a selection the server does not offer. The list from
  // GET /api/pay/channels decides, and the confirm button stays disabled until it does.
  const [channel, setChannel] = useState('');
  const [payChannels, setPayChannels] = useState<ChannelInfo[]>(FALLBACK_CHANNELS);
  const [payResult, setPayResult] = useState<{
    transactionNo: string;
    paidAt: string;
    amount: number;
    channel: string;
    success: boolean;
    payForm?: string;
    status?: string;
  } | null>(null);
  const [countdownDeadline, setCountdownDeadline] = useState<number>(0);
  const [memberInfo, setMemberInfo] = useState<MemberInfo | null>(null);
  const [groupOrders, setGroupOrders] = useState<OrderVO[]>([]);
  const [installmentPlan, setInstallmentPlan] = useState(0); // 0 = no installment
  const [installmentAdjustedTotal, setInstallmentAdjustedTotal] = useState<number | null>(null);
  const handleInstallmentTotalChange = useCallback((t: number) => {
    setInstallmentAdjustedTotal(t);
  }, []);
  const pollTimerRef = useRef<ReturnType<typeof setInterval> | null>(null);
  const mountedRef = useRef(true);
  const retryAttemptedRef = useRef(false);

  const numOrderId = Number(orderId);

  // Stop polling helper
  const stopPolling = useCallback(() => {
    if (pollTimerRef.current) {
      clearTimeout(pollTimerRef.current);
      pollTimerRef.current = null;
    }
  }, []);

  // DEFECT D-12: 原先手动拼 ' - FlyBook' 且依赖数组为空——切换语言后标题不会更新。
  useEffect(() => {
    document.title = formatPageTitle(t('payment.confirmPayment'));
  }, [t]);

  // NOTE: no `channel` dependency. It used to be listed here, which changed this
  // callback's identity on every channel switch; the mount effect that loads the order
  // depends on this callback, so picking a payment method re-ran the whole load, reset the
  // page to 'loading' and killed the in-flight status poll. The updater form below reads
  // the previous channel without capturing it.
  const fetchChannels = useCallback(async () => {
    try {
      const res = await getPaymentChannels();
      if (res.code === 200 && Array.isArray(res.data)) {
        // An empty list is a real answer, not a failure: the server only advertises
        // channels that are configured and initialised, so "none" means nothing can take a
        // payment right now. Say that instead of substituting a hardcoded channel the
        // server never offered.
        setPayChannels(res.data);
        const channelCodes = res.data.map((ci) => ci.code);
        setChannel((prev) => (channelCodes.includes(prev) ? prev : (res.data[0]?.code ?? '')));
      } else {
        setPayChannels(FALLBACK_CHANNELS);
        setChannel((prev) => prev || FALLBACK_CHANNELS[0].code);
      }
    } catch {
      logger.warn(t('payment.fetchChannelsFailed'), { source: 'fetchChannels' });
      setPayChannels(FALLBACK_CHANNELS);
      setChannel((prev) => prev || FALLBACK_CHANNELS[0].code);
    }
  }, [t]);

  const fetchOrder = useCallback(async (id: number) => {
    setPageState('loading');
    try {
      const res = await getOrderById(id);
      if (res.code === 200) {
        if (res.data.status !== 'PENDING') {
          message.info(t('payment.noPaymentNeeded'));
          navigate('/orders');
          return;
        }
        setOrder(res.data);

        // If this order is part of a group, fetch all group members
        if (res.data.groupOrderNo) {
          try {
            const groupRes = await getOrdersByGroup(res.data.groupOrderNo);
            if (groupRes.code === 200 && Array.isArray(groupRes.data)) {
              setGroupOrders(groupRes.data);
            }
          } catch {
            setGroupOrders([res.data]);
          }
        } else {
          setGroupOrders([]);
        }

        // Fetch member info for discount display
        try {
          const memberRes = await getMemberInfo();
          if (memberRes.code === 200) {
            setMemberInfo(memberRes.data);
          }
        } catch {
          // member info is optional for display
        }

        setPageState('selecting');
      } else {
        message.error(res.message || t('order.fetchFailed'));
        navigate('/orders');
      }
    } catch {
      message.error(t('order.fetchFailed'));
      navigate('/orders');
    }
  }, [navigate, t]);

  useEffect(() => {
    if (!orderId || isNaN(numOrderId)) {
      message.error(t('payment.invalidOrder'));
      navigate('/orders');
      return;
    }
    mountedRef.current = true;
    fetchOrder(numOrderId);
    fetchChannels();
    getMemberInfo().then(r => { if (mountedRef.current && r.code === 200) setMemberInfo(r.data); }).catch((err) => {
      logger.warn('Failed to load member info for payment page', { error: err instanceof Error ? err.message : String(err) });
    });

    return () => {
      mountedRef.current = false;
      stopPolling();
    };
  }, [orderId, numOrderId, navigate, t, fetchOrder, fetchChannels, stopPolling]);

  // Start polling payment status with exponential backoff.
  // Starts at 1s, doubles each poll up to max 30s, reducing ~300 requests
  // to ~15 over the 5-minute window.
  const startPolling = useCallback(() => {
    stopPolling();
    setCountdownDeadline(Date.now() + 5 * 60 * 1000);
    const pollStartTime = Date.now();

    let delay = 1000; // initial 1s
    const MAX_DELAY = 30000; // max 30s

    const poll = async () => {
      if (!mountedRef.current) return;
      // 5 分钟超时检查
      if (Date.now() - pollStartTime >= 5 * 60 * 1000) {
        pollTimerRef.current = null;
        setPageState('timeout');
        return;
      }
      try {
        const result = await queryPaymentStatus(numOrderId);
        if (!mountedRef.current) return;

        const status: PaymentStatus | undefined = result.data?.status;
        if (status === 'SUCCESS') {
          pollTimerRef.current = null;
          setPayResult((prev) => prev ? {
            ...prev,
            success: true,
            paidAt: result.data?.paidAt || prev.paidAt,
            status: 'SUCCESS',
          } : null);
          setPageState('success');
          return;
        } else if (status === 'FAILED') {
          pollTimerRef.current = null;
          setPageState('failed');
          return;
        } else if (status === 'TIMEOUT') {
          pollTimerRef.current = null;
          setPageState('timeout');
          return;
        }
      } catch {
        // Silently retry on network errors
      }
      // Schedule next poll with exponential backoff
      delay = Math.min(delay * 2, MAX_DELAY);
      pollTimerRef.current = setTimeout(poll, delay);
    };

    // Kick off first poll
    pollTimerRef.current = setTimeout(poll, delay);
  }, [numOrderId, stopPolling]);

  const handleConfirmPayment = async () => {
    if (!order) return;
    setPageState('processing');
    try {
      const res = await payOrder(order.id, channel);
      if (res.code !== 200) {
        retryAttemptedRef.current = false;
        message.error(res.message || t('order.payFailed'));
        setPageState('selecting');
        return;
      }

      // Payment request succeeded — reset retry flag before handling result.
      retryAttemptedRef.current = false;

      const data = res.data;
      setPayResult({
        transactionNo: data.transactionNo || '',
        paidAt: data.paidAt || new Date().toISOString(),
        amount: data.amount || order.price,
        channel: data.channel || channel,
        success: data.success || false,
        payForm: data.payForm,
        status: data.status,
      });

      // Branch based on response type (rules live in resolvePaymentOutcome)
      const outcome = resolvePaymentOutcome(data, channel);
      switch (outcome) {
        case 'submit-form': {
          // 真实网关(ALIPAY/WECHAT):后端返回自提交 HTML 表单,
          // 必须在主窗口提交以使整条跳转链(支付网关 → return_url → 前端结果页)
          // 都在主窗口完成。若渲染到 iframe Modal,支付成功跳转会被困在弹窗内。
          const submitted = submitPaymentForm(data.payForm as string);
          if (!submitted) {
            message.error(t('payment.paymentFailedRetry'));
            setPageState('selecting');
            return;
          }
          startPolling();
          break;
        }
        case 'simulating':
          // SIMULATED: iframe is visual-only, the backend fires an async callback
          // and we poll /api/pay/{id}/status to detect the result.
          setPageState('simulating');
          startPolling();
          break;
        case 'redirect':
          window.location.href = data.redirectUrl as string;
          break;
        case 'success':
          setPageState('success');
          break;
        case 'degraded':
          // DEFECT D-02: 熔断降级/网关明确失败时后端不返回 payForm，
          // 此前会进入轮询，界面停在"正在处理支付"直到倒计时耗尽，
          // 用户既看不到失败原因也无法重试。显式回退到选择态并提示原因。
          message.error(data.message || t('order.payFailed'));
          setPageState('selecting');
          return;
        case 'processing':
        default:
          startPolling();
          break;
      }
    } catch (err) {
      const paymentError = err as { response?: { status?: number; data?: { message?: string } }; userMessage?: string; code?: string };
      const status = paymentError.response?.status;

      // 403 (access token expired): the global axios interceptor only
      // auto-refreshes on 401, so a 403 reaches here without a refresh
      // attempt. Manually refresh the token and retry the payment once.
      if (status === 403 && !retryAttemptedRef.current) {
        retryAttemptedRef.current = true;
        try {
          await refreshToken();
          return handleConfirmPayment();
        } catch {
          retryAttemptedRef.current = false;
          message.error(t('payment.sessionExpired'));
          setPageState('selecting');
          return;
        }
      }

      // 401 (interceptor already attempted refresh and failed) or 403 after
      // retry: the session is no longer valid.
      if (status === 401 || status === 403) {
        retryAttemptedRef.current = false;
        message.error(t('payment.sessionExpired'));
        setPageState('selecting');
        return;
      }

      // Network error / 5xx / other: fall back to selecting so the user can retry.
      retryAttemptedRef.current = false;
      const msg = paymentError.response?.data?.message || paymentError.userMessage || t('payment.payFailedRetry');
      message.error(msg);
      setPageState('selecting');
    }
  };

  const handleSimulatorSuccess = () => {
    stopPolling();
    setPageState('success');
  };

  const handleSimulatorCancel = () => {
    stopPolling();
    setPageState('selecting');
  };

  const handleRetry = () => {
    setPayResult(null);
    setPageState('selecting');
    stopPolling();
  };

  const handleDone = () => {
    navigate('/orders');
  };

  const handleViewOrder = () => {
    navigate(`/orders?orderId=${numOrderId}`);
  };

  // The amount that will actually be charged -- taken verbatim from the server, never
  // recomputed in the browser.
  //
  // OrderVO.price is ALREADY the final payable figure: OrderService applies the
  // ticket-type discount, then the member discount, then the coupon, and stores the result
  // in orders.price. The previous version subtracted member discount and coupon a second
  // time here, so the confirm button advertised a LOWER price than the gateway would
  // charge -- the customer consented to one number and was billed another, which is a
  // chargeback waiting to happen. It is also the price of the single order actually being
  // paid (order.id), not a group total: one payment covers exactly one ticket.
  const finalPayAmount = useMemo(() => order?.price ?? 0, [order?.price]);

  // --- RENDER: Loading ---
  if (pageState === 'loading') {
    return (
      <div className={styles.container}>
        <LoadingSpinner tip={t('common.loading')} fullscreen={false} />
      </div>
    );
  }

  if (!order) {
    return null;
  }

  // --- RENDER: Processing ---
  if (pageState === 'processing') {
    return (
      <div className={styles.container}>
        <motion.div
          variants={motionVariants.scaleIn}
          initial="initial"
          animate="animate"
          transition={{ duration: 0.4 }}
        >
          <Card className={styles.resultCard}>
            <div className={styles.processingWrap}>
              <div className={styles.processingSpinner}>
                <LoadingSpinner fullscreen={false} />
              </div>
              <Title level={4} className={styles.processingTitle}>
                {t('payment.processingPayment')}
              </Title>
              <Text className={styles.processingSubtitle}>
                {t('payment.connectingGateway')}
              </Text>
              <div className={styles.processingDots}>
                <span className={styles.processingDot} />
                <span className={styles.processingDot} />
                <span className={styles.processingDot} />
              </div>
              {countdownDeadline > 0 && (
                <div className={styles.countdownWrap}>
                  <ClockCircleOutlined style={{ fontSize: 16 }} />
                  <Countdown
                    value={countdownDeadline}
                    format="mm:ss"
                    valueStyle={{ fontSize: 16, color: '#2563EB' }}
                  />
                </div>
              )}
            </div>
          </Card>
        </motion.div>
      </div>
    );
  }

  // --- RENDER: Simulating (PaymentSimulator modal) ---
  if (pageState === 'simulating' && payResult?.payForm) {
    return (
      <div className={styles.container}>
        {/* Background: order summary card */}
        <motion.div
          variants={motionVariants.scaleIn}
          initial="initial"
          animate="animate"
          transition={{ duration: 0.4 }}
        >
          <Card className={styles.paymentCard} title={
            <Space>
              {groupOrders.length > 1 && <Tag color="blue">{t('payment.groupOrder')}</Tag>}
              <Title level={4} style={{ margin: 0 }}>{t('payment.confirmPayment')}</Title>
            </Space>
          }>
            <Descriptions column={1} size="small" bordered className={styles.orderSummary}>
              {groupOrders.length > 1 ? (
                <Descriptions.Item label={t('payment.groupNo')}>{order.groupOrderNo}</Descriptions.Item>
              ) : (
                <Descriptions.Item label={t('order.orderNo')}>{order.orderNo}</Descriptions.Item>
              )}
              <Descriptions.Item label={t('order.flightNo')}>{order.flightNo}</Descriptions.Item>
              <Descriptions.Item label={t('order.route')}>
                {lOrder?.departureCity} &rarr; {lOrder?.arrivalCity}
              </Descriptions.Item>
              {groupOrders.length > 1 && (
                <Descriptions.Item label={t('payment.passengersAndSeats')}>
                  {groupOrders.map((go, idx) => (
                    <Text key={go.id} style={{ fontSize: 13, display: 'block' }}>
                      {idx + 1}. {go.passengerName} &mdash; {go.seatNo} ({cabinLabel(go.cabinClassName, t)})
                    </Text>
                  ))}
                </Descriptions.Item>
              )}
              <Descriptions.Item label={t('payment.payAmount')}>
                {/* Server figures only: order.price is already discounted, and it is the
                    price of the single order being paid. */}
                <div className={styles.priceRow}>
                  {order.discount != null && order.discount > 0 && order.originalPrice != null && (
                    <>
                      <Text className={styles.originalPrice}>
                        &yen;{order.originalPrice.toFixed(2)}
                      </Text>
                      <Text className={styles.discountBadge}>
                        {t('payment.memberDiscount')} -&yen;{order.discount.toFixed(2)}
                      </Text>
                    </>
                  )}
                  <Text className={styles.priceText}>&yen;{order.price}</Text>
                </div>
              </Descriptions.Item>
            </Descriptions>
          </Card>
        </motion.div>

        <PaymentSimulator
          visible={true}
          payForm={payResult.payForm}
          orderId={numOrderId}
          onSuccess={handleSimulatorSuccess}
          onCancel={handleSimulatorCancel}
        />
      </div>
    );
  }

  // --- RENDER: Success ---
  if (pageState === 'success') {
    return (
      <div className={styles.container}>
        <motion.div
          variants={motionVariants.scaleIn}
          initial="initial"
          animate="animate"
          transition={{ duration: 0.4 }}
        >
          <Card className={`${styles.resultCard} ${styles.resultCardSuccess}`}>
            <Result
              status="success"
              title={t('payment.paySuccess')}
              subTitle={
                payResult?.transactionNo
                  ? `${t('payment.transactionNo')}: ${payResult.transactionNo}`
                  : t('payment.paySuccessDesc')
              }
              extra={
                <Space>
                  <Button type="primary" onClick={handleDone} size="large">
                    {t('payment.backToOrders')}
                  </Button>
                  <Button onClick={handleViewOrder}>{t('payment.viewOrderDetail')}</Button>
                </Space>
              }
            />
            <Descriptions
              column={1}
              size="small"
              bordered
              className={styles.statusDetails}
              style={{ margin: '0 24px 24px' }}
            >
              {payResult?.transactionNo && (
                <Descriptions.Item label={t('payment.transactionNo')}>{payResult.transactionNo}</Descriptions.Item>
              )}
              <Descriptions.Item label={t('payment.channel')}>
                {t(CHANNEL_CONFIG[payResult?.channel || channel]?.label) || payResult?.channel || channel}
              </Descriptions.Item>
              <Descriptions.Item label={t('payment.payAmount')}>
                <Text className={styles.resultAmount}>
                  &yen;{payResult?.amount || order.price}
                </Text>
              </Descriptions.Item>
              {payResult?.paidAt && (
                <Descriptions.Item label={t('order.payTime')}>
                  {dayjs(payResult.paidAt).format('YYYY-MM-DD HH:mm:ss')}
                </Descriptions.Item>
              )}
            </Descriptions>
          </Card>
        </motion.div>
      </div>
    );
  }

  // --- RENDER: Failed ---
  if (pageState === 'failed') {
    return (
      <div className={styles.container}>
        <motion.div
          variants={motionVariants.scaleIn}
          initial="initial"
          animate="animate"
          transition={{ duration: 0.4 }}
        >
          <Card className={`${styles.resultCard} ${styles.resultCardError}`}>
            <ErrorState
              title={t('payment.payFailed')}
              description={t('payment.payFailedDesc')}
              onRetry={handleRetry}
              onBack={handleDone}
              retryText={t('payment.retryPayment')}
              backText={t('payment.backToOrders')}
            />
          </Card>
        </motion.div>
      </div>
    );
  }

  // --- RENDER: Timeout ---
  if (pageState === 'timeout') {
    return (
      <div className={styles.container}>
        <motion.div
          variants={motionVariants.scaleIn}
          initial="initial"
          animate="animate"
          transition={{ duration: 0.4 }}
        >
          <Card className={`${styles.resultCard} ${styles.resultCardWarning}`}>
            <Result
              status="warning"
              title={t('payment.pollTimeout')}
              subTitle={t('paymentResult.timeoutSubtitle')}
              extra={
                <Space>
                  <Button type="primary" onClick={() => navigate('/orders')}>
                    {t('payment.viewOrder')}
                  </Button>
                  <Button onClick={() => setPageState('selecting')}>
                    {t('payment.repay')}
                  </Button>
                </Space>
              }
            />
          </Card>
        </motion.div>
      </div>
    );
  }

  // Informational only -- the group's combined total, shown so the customer understands
  // the scale of the booking. It is deliberately NOT the payable amount: one payment
  // settles exactly one order, and presenting the group total as the charge is what made
  // people believe they had paid for every passenger.
  const groupTotalPrice = groupOrders.length > 1
    ? groupOrders.reduce((sum, go) => sum + (go.price || 0), 0).toFixed(2)
    : null;

  // --- RENDER: Selecting payment method ---
  return (
    <div className={styles.container}>
      <motion.div
        variants={motionVariants.scaleIn}
        initial="initial"
        animate="animate"
        transition={{ duration: 0.4 }}
      >
        <Card
          className={styles.paymentCard}
          title={
            <div className={styles.cardHead}>
              <span className={styles.kicker}>CHECKOUT</span>
              <div className={styles.cardTitleRow}>
                {groupOrders.length > 1 ? (
                  <Tag color="blue" style={{ fontSize: 13, padding: '2px 10px' }}>{t('payment.groupOrder')}</Tag>
                ) : null}
                <Title level={4} className={styles.cardTitle}>
                  {t('payment.confirmPayment')}
                </Title>
              </div>
            </div>
          }
        >
          {/* No usable channel: every registered gateway is unconfigured or failed to
              initialise. Better to say so than to offer a method that cannot work. */}
          {payChannels.length === 0 && (
            <Alert
              type="error"
              showIcon
              style={{ marginBottom: 16 }}
              message={t('payment.noChannelTitle')}
              description={t('payment.noChannelDesc')}
            />
          )}

          {/* Group booking: state plainly that this page settles one ticket. */}
          {groupOrders.length > 1 && (
            <Alert
              type="warning"
              showIcon
              style={{ marginBottom: 16 }}
              message={t('payment.groupPayOneTitle')}
              description={t('payment.groupPayOneDesc', {
                name: order.passengerName,
                seat: order.seatNo,
                count: groupOrders.length,
                total: groupTotalPrice,
              })}
            />
          )}

          {/* Order summary */}
          <Descriptions column={1} size="small" bordered className={styles.orderSummary}>
            {groupOrders.length > 1 ? (
              <Descriptions.Item label={t('payment.groupNo')}>{order.groupOrderNo}</Descriptions.Item>
            ) : (
              <Descriptions.Item label={t('order.orderNo')}>{order.orderNo}</Descriptions.Item>
            )}
            <Descriptions.Item label={t('order.flightNo')}>{order.flightNo}</Descriptions.Item>
            <Descriptions.Item label={t('order.route')}>
              {lOrder?.departureCity} &rarr; {lOrder?.arrivalCity}
            </Descriptions.Item>
            <Descriptions.Item label={t('order.departureTime')}>
              {dayjs(order.departureTime).format('YYYY-MM-DD HH:mm')}
            </Descriptions.Item>

            {/* Single passenger or group passenger list */}
            {groupOrders.length > 1 ? (
              <Descriptions.Item label={t('payment.passengersAndSeats')}>
                <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
                  {groupOrders.map((go, idx) => (
                    <Text key={go.id} style={{ fontSize: 13 }}>
                      {idx + 1}. {go.passengerName} &mdash; {go.seatNo} ({cabinLabel(go.cabinClassName, t)}) &yen;{go.price}
                    </Text>
                  ))}
                </div>
              </Descriptions.Item>
            ) : (
              <>
                <Descriptions.Item label={t('order.passenger')}>{order.passengerName}</Descriptions.Item>
                <Descriptions.Item label={t('order.seatNo')}>{order.seatNo}</Descriptions.Item>
                <Descriptions.Item label={t('order.cabin')}>{cabinLabel(order.cabinClassName, t)}</Descriptions.Item>
              </>
            )}

            {/* Member discount info */}
            {memberInfo && (
              <Descriptions.Item label={t('payment.memberDiscount')}>
                <Space>
                  <Tag color={LEVEL_COLORS[memberInfo.memberLevel] || 'default'}>
                    {memberInfo.memberLevel}
                  </Tag>
                  <Text type="secondary" style={{ fontSize: 13 }}>
                    {(memberInfo.discountRate * 100).toFixed(0)}% {t('payment.discountRateLabel')}
                  </Text>
                </Space>
              </Descriptions.Item>
            )}

            {/* Coupon discount (applied at booking time, surfaced from order) */}
            {order.couponAmount != null && order.couponAmount > 0 && (
              <Descriptions.Item label={t('payment.couponDiscount', { defaultValue: '优惠券抵扣' })}>
                <Text strong style={{ color: '#B91C1C' }}>
                  -&yen;{order.couponAmount.toFixed(2)}
                </Text>
              </Descriptions.Item>
            )}

            {/* Payment amount — server figures only.
                order.price is already discounted (ticket type, then member level, then
                coupon), so nothing is subtracted here; and it is the price of the ONE
                order this page pays, never a group total. */}
            <Descriptions.Item label={t('payment.payAmount')}>
              <div className={styles.priceRow}>
                {order.discount != null && order.discount > 0 && order.originalPrice != null && (
                  <>
                    <Text className={styles.originalPrice}>
                      &yen;{order.originalPrice.toFixed(2)}
                    </Text>
                    <Text className={styles.discountBadge}>
                      {t('payment.memberDiscount')} -&yen;{order.discount.toFixed(2)}
                    </Text>
                  </>
                )}
                <Text className={styles.priceText}>
                  &yen;{order.price.toFixed(2)}
                </Text>
              </div>
            </Descriptions.Item>
          </Descriptions>

          {/* Contact info (read-only, only when booking captured a contact) */}
          {order.contactName && (
            <Card size="small" style={{ marginTop: 16 }}>
              <Descriptions column={{ xs: 1, sm: 2 }} size="small" title={t('payment.contactInfo', { defaultValue: '联系人信息' })}>
                <Descriptions.Item label={t('booking.contactName', { defaultValue: '联系人姓名' })}>
                  {order.contactName}
                </Descriptions.Item>
                <Descriptions.Item label={t('booking.contactPhone', { defaultValue: '联系人手机号' })}>
                  {order.contactPhone || '-'}
                </Descriptions.Item>
                {order.contactEmail && (
                  <Descriptions.Item label={t('booking.contactEmail', { defaultValue: '联系人邮箱' })}>
                    {order.contactEmail}
                  </Descriptions.Item>
                )}
              </Descriptions>
            </Card>
          )}

          {/* Installment payment */}
          <InstallmentPayment
            totalAmount={finalPayAmount}
            selectedPlan={installmentPlan}
            onPlanChange={setInstallmentPlan}
            onTotalChange={handleInstallmentTotalChange}
          />

          {/* Payment channel selection with card-based UI */}
          <Card
            size="small"
            title={t('payment.selectPaymentMethod')}
            className={styles.paymentMethodsSection}
          >
            <motion.div
              className={styles.methodCards}
              variants={motionVariants.stagger}
              initial="initial"
              animate="animate"
              role="radiogroup"
              aria-label={t('payment.selectPaymentMethod')}
            >
              {payChannels.map((ch) => {
                const cfg = CHANNEL_CONFIG[ch.code] || { icon: <CreditCardOutlined />, label: ch.code };
                const isSelected = channel === ch.code;
                return (
                  <motion.div key={ch.code} variants={motionVariants.slideUp}>
                    <div
                      className={`${styles.methodCard} ${isSelected ? styles.methodCardSelected : ''}`}
                      onClick={() => setChannel(ch.code)}
                      role="radio"
                      aria-checked={isSelected}
                      tabIndex={0}
                      onKeyDown={(e) => {
                        if (e.key === 'Enter' || e.key === ' ') {
                          e.preventDefault();
                          setChannel(ch.code);
                        }
                      }}
                    >
                      <span className={styles.methodCardIcon}>{cfg.icon}</span>
                      <span className={styles.methodCardLabel}>{t(cfg.label)}</span>
                    </div>
                  </motion.div>
                );
              })}
            </motion.div>
          </Card>

          {/* Confirm payment button */}
          <Button
            type="primary"
            onClick={handleConfirmPayment}
            disabled={!channel}
            block
            size="large"
            className={styles.confirmButton}
          >
            {t('payment.confirmPayment')} ¥{(installmentAdjustedTotal ?? finalPayAmount).toFixed(2)}
            {installmentPlan > 0 && (
              <span style={{ fontSize: 12, marginLeft: 6 }}>
                {t('payment.installmentPeriod', { period: installmentPlan })}
              </span>
            )}
          </Button>
        </Card>
      </motion.div>
    </div>
  );
};

export default PaymentPage;

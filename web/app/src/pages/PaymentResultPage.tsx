import React, { useState, useEffect, useMemo, useRef } from 'react';
import { useSearchParams, useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { Result, Button, Space, Descriptions, Typography } from 'antd';
import { HomeOutlined, UnorderedListOutlined } from '@ant-design/icons';
import { queryPaymentStatus, queryPaymentStatusByOutTradeNo } from '../api/payment';
import { formatPageTitle } from '../hooks/useDocumentTitle';
import { isApiError } from '../utils/error';
import styles from './PaymentResultPage.module.css';

const { Text } = Typography;

type ResultStatus = 'success' | 'failed' | 'unknown' | 'confirming' | 'timeout';

const POLL_INTERVAL_MS = 2000;
const POLL_MAX_ATTEMPTS = 10; // 20 seconds total

const PaymentResultPage: React.FC = () => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();

  const outTradeNo = searchParams.get('out_trade_no') || '';
  const orderNo = searchParams.get('orderNo') || '';
  // tradeNo is only ever displayed for reference. trade_status / status are deliberately
  // NOT read: they are attacker-controlled and must never decide the outcome (see below).
  const tradeNo = searchParams.get('trade_no') || '';
  const orderIdParam = searchParams.get('orderId');

  const [backendStatus, setBackendStatus] = useState<'loading' | 'success' | 'processing' | 'failed' | 'unknown' | 'timeout'>('loading');
  const pollTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const pollAttemptsRef = useRef(0);

  // Core query function — supports both orderId and out_trade_no
  const queryBackendStatus = React.useCallback(async (): Promise<'success' | 'processing' | 'failed' | 'unknown' | 'not-found'> => {
    try {
      let res;
      if (orderIdParam) {
        const orderId = parseInt(orderIdParam, 10);
        if (isNaN(orderId)) return 'unknown';
        res = await queryPaymentStatus(orderId);
      } else if (outTradeNo) {
        res = await queryPaymentStatusByOutTradeNo(outTradeNo);
      } else {
        return 'unknown';
      }

      if (res.code === 200 && res.data?.status) {
        const s = res.data.status.toUpperCase();
        if (s === 'SUCCESS') return 'success';
        if (s === 'PROCESSING') return 'processing';
        if (s === 'FAILED') return 'failed';
        return 'unknown';
      }
      if (res.code === 404) return 'not-found';
      return 'unknown';
    } catch (err) {
      // D-11 之后「支付记录不存在」返回真实 HTTP 404，axios 走 reject 分支，
      // 不能当成未知错误继续轮询 —— 否则会白等 20 秒再报超时。
      if (isApiError(err) && err.response?.status === 404) return 'not-found';
      return 'unknown';
    }
  }, [orderIdParam, outTradeNo]);

  // Stop polling helper
  const stopPolling = React.useCallback(() => {
    if (pollTimerRef.current) {
      clearTimeout(pollTimerRef.current);
      pollTimerRef.current = null;
    }
  }, []);

  // Main effect: initial query + polling for PROCESSING
  useEffect(() => {
    let mounted = true;
    pollAttemptsRef.current = 0;

    const poll = async () => {
      if (!mounted) return;
      pollAttemptsRef.current += 1;
      const result = await queryBackendStatus();

      if (!mounted) return;

      if (result === 'success') {
        setBackendStatus('success');
        stopPolling();
        return;
      }
      if (result === 'failed') {
        setBackendStatus('failed');
        stopPolling();
        return;
      }
      if (result === 'not-found') {
        // Backend has no record — fall back to URL params (handled by useMemo)
        setBackendStatus('unknown');
        stopPolling();
        return;
      }
      if (result === 'processing' || result === 'unknown') {
        setBackendStatus('processing');
        // Continue polling if under max attempts
        if (pollAttemptsRef.current < POLL_MAX_ATTEMPTS) {
          pollTimerRef.current = setTimeout(poll, POLL_INTERVAL_MS);
        } else {
          // Polling budget exhausted without an answer. Report it as a timeout rather than
          // guessing from the URL.
          setBackendStatus('timeout');
          stopPolling();
        }
      }
    };

    // Only start polling if we have a queryable identifier
    if (orderIdParam || outTradeNo) {
      poll();
    } else {
      setBackendStatus('unknown');
    }

    return () => {
      mounted = false;
      stopPolling();
    };
  }, [orderIdParam, outTradeNo]);

  const status: ResultStatus = useMemo(() => {
    // Priority 1: backend query result (success/failed)
    if (backendStatus === 'success') return 'success';
    if (backendStatus === 'failed') return 'failed';
    // Priority 2: still polling (loading or processing) → show confirming
    if (backendStatus === 'loading' || backendStatus === 'processing') return 'confirming';
    // Priority 3: polling gave up without a confirmed answer
    if (backendStatus === 'timeout') return 'timeout';
    // No URL-parameter fallback on purpose. The query string is attacker-controlled:
    // deciding "支付成功" from it meant anyone could open
    // /payment/result?status=SUCCESS and be shown a success page for a payment that never
    // happened, and the backend itself used to inject status=success while the order was
    // still PROCESSING. Only the backend-confirmed result above counts; when it cannot be
    // confirmed we say so and point the user at their orders.
    return 'unknown';
  }, [backendStatus]);

  useEffect(() => {
    document.title = formatPageTitle(t('paymentResult.pageTitle'));
  }, [t]);

  const resultConfig = {
    success: {
      status: 'success' as const,
      title: t('paymentResult.successTitle'),
      subTitle: t('paymentResult.successSubtitle'),
    },
    failed: {
      status: 'error' as const,
      title: t('paymentResult.failedTitle'),
      subTitle: t('paymentResult.failedSubtitle'),
    },
    unknown: {
      status: 'warning' as const,
      title: t('paymentResult.unknownTitle'),
      subTitle: t('paymentResult.unknownSubtitle'),
    },
    confirming: {
      status: 'info' as const,
      title: t('paymentResult.confirmingTitle'),
      subTitle: t('paymentResult.confirmingSubtitle'),
    },
    timeout: {
      status: 'warning' as const,
      title: t('paymentResult.timeoutTitle'),
      subTitle: t('paymentResult.timeoutSubtitle'),
    },
  };

  const config = resultConfig[status];

  const handleRefresh = () => {
    setBackendStatus('loading');
    pollAttemptsRef.current = 0;
    // Re-trigger polling by reloading the page (simplest reliable approach)
    window.location.reload();
  };

  const extraButtons = (
    <Space>
      {(status === 'confirming' || status === 'unknown' || status === 'timeout') && (
        <Button type="primary" onClick={handleRefresh}>
          {t('paymentResult.refreshStatus')}
        </Button>
      )}
      <Button type="primary" icon={<UnorderedListOutlined />} onClick={() => navigate('/orders')}>
        {t('paymentResult.backToOrders')}
      </Button>
      <Button icon={<HomeOutlined />} onClick={() => navigate('/')}>
        {t('paymentResult.backToHome')}
      </Button>
    </Space>
  );

  return (
    <div className={styles.container} role="status" aria-live="polite">
      <div className={styles.inner}>
        <div className={styles.pageHeader}>
          <div>
            <span className={styles.kicker}>{t('paymentResult.pageTitle', { defaultValue: '支付结果' })}</span>
            <h1 className={styles.pageTitle}>{t('paymentResult.pageTitle', { defaultValue: '支付结果' })}</h1>
          </div>
        </div>

        <div className={styles.resultCard}>
          <Result
            status={config.status}
            title={config.title}
            subTitle={config.subTitle}
            extra={extraButtons}
          />
          {(outTradeNo || orderNo || tradeNo) && (
            <Descriptions
              column={1}
              size="small"
              bordered
              style={{ marginTop: 24 }}
            >
              {(outTradeNo || orderNo) && (
                <Descriptions.Item label={t('paymentResult.orderNo')}>
                  <Text copyable>{outTradeNo || orderNo}</Text>
                </Descriptions.Item>
              )}
              {tradeNo && (
                <Descriptions.Item label={t('paymentResult.transactionNo')}>
                  <Text copyable>{tradeNo}</Text>
                </Descriptions.Item>
              )}
            </Descriptions>
          )}
        </div>
      </div>
    </div>
  );
};

export default PaymentResultPage;

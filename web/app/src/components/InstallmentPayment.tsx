import React, { useMemo } from 'react';
import { Card, Radio, Tag, Divider, Statistic, Tooltip } from 'antd';
import { CheckCircleFilled, InfoCircleOutlined, FireOutlined } from '@ant-design/icons';
import { motion } from 'framer-motion';
import { useTranslation } from 'react-i18next';
import styles from './InstallmentPayment.module.css';

interface InstallmentPlan {
  periods: number;
  label: string;
  /** Monthly payment amount */
  monthly: number;
  /** Total interest/fees */
  fees: number;
  /** Total amount (with fees) */
  total: number;
  /** Rate label like "0.5%/月" */
  rateLabel: string;
  recommended?: boolean;
}

interface InstallmentPaymentProps {
  totalAmount: number;
  selectedPlan: number;
  onPlanChange: (plan: number) => void;
  /** Optional callback fired with the resulting total when plan changes */
  onTotalChange?: (total: number) => void;
}

const PLANS: Array<{ periods: number; label: string; rateLabel: string; recommended?: boolean }> = [
  { periods: 3, label: '3期', rateLabel: '0.5%/月' },
  { periods: 6, label: '6期', rateLabel: '0.5%/月', recommended: true },
  { periods: 12, label: '12期', rateLabel: '0.5%/月' },
];

const MIN_AMOUNT = 100;
const RATE = 0.005;

const InstallmentPayment: React.FC<InstallmentPaymentProps> = ({
  totalAmount,
  selectedPlan,
  onPlanChange,
  onTotalChange,
}) => {
  const { t } = useTranslation();

  const plans = useMemo<InstallmentPlan[]>(() => {
    return PLANS.map(p => {
      const totalWithFees = totalAmount * (1 + RATE * p.periods);
      const monthly = totalWithFees / p.periods;
      const fees = totalWithFees - totalAmount;
      return {
        ...p,
        monthly,
        fees,
        total: totalWithFees,
      };
    });
  }, [totalAmount]);

  // Notify parent of the resulting total so the confirm button can show the
  // installment-aware amount.
  React.useEffect(() => {
    if (!onTotalChange) return;
    if (selectedPlan <= 0) {
      onTotalChange(totalAmount);
      return;
    }
    const plan = plans.find(p => p.periods === selectedPlan);
    onTotalChange(plan ? plan.total : totalAmount);
  }, [selectedPlan, plans, onTotalChange, totalAmount]);

  if (totalAmount < MIN_AMOUNT) {
    return (
      <Card size="small" title={t('payment.installment.title')} className={styles.card}>
        <div className={styles.notEligible}>
          <InfoCircleOutlined style={{ marginRight: 6 }} />
          {t('payment.installment.notEligible')}
        </div>
      </Card>
    );
  }

  const selectedPlanData = plans.find(p => p.periods === selectedPlan);

  return (
    <Card
      size="small"
      title={
        <span>
          {t('payment.installment.title')}
          <Tooltip title={t('payment.installment.hint')}>
            <InfoCircleOutlined style={{ marginLeft: 6, color: '#9CA3AF', fontSize: 12 }} />
          </Tooltip>
        </span>
      }
      className={styles.card}
    >
      <Radio.Group
        value={selectedPlan}
        onChange={e => onPlanChange(e.target.value)}
        className={styles.group}
      >
        {plans.map(plan => {
          const isSelected = selectedPlan === plan.periods;
          return (
            <motion.div
              key={plan.periods}
              whileHover={{ y: -1 }}
              whileTap={{ scale: 0.98 }}
            >
              <Radio.Button
                value={plan.periods}
                className={`${styles.planBtn} ${isSelected ? styles.selected : ''}`}
              >
                <div className={styles.planContent}>
                  <div className={styles.planHeader}>
                    <span className={styles.planLabel}>{t('payment.installmentPeriod', { period: plan.periods })}</span>
                    {plan.recommended && (
                      <Tag color="purple" className={styles.tag} icon={<FireOutlined />}>
                        {t('payment.installment.recommended')}
                      </Tag>
                    )}
                    {isSelected && <CheckCircleFilled className={styles.checkIcon} />}
                  </div>
                  <div className={styles.planRate}>{t('payment.installment.rateLabel')}</div>
                  <div className={styles.planMonthly}>
                    ¥{plan.monthly.toFixed(2)}<span className={styles.perMonth}>/{t('payment.installment.month')}</span>
                  </div>
                  <div className={styles.planFees}>
                    {plan.fees > 0 ? (
                      <>{t('payment.installment.totalFees')} ¥{plan.fees.toFixed(2)}</>
                    ) : (
                      <span style={{ color: '#10B981' }}>{t('payment.installment.noFees')}</span>
                    )}
                  </div>
                </div>
              </Radio.Button>
            </motion.div>
          );
        })}
      </Radio.Group>

      <Divider style={{ margin: '12px 0' }} />

      <div className={styles.summary}>
        <Statistic
          title={t('payment.installment.title')}
          value={selectedPlanData ? selectedPlanData.monthly : 0}
          prefix="¥"
          valueStyle={{ fontSize: 18, color: '#4F46E5' }}
          suffix={
            selectedPlanData ? (
              <span style={{ fontSize: 12, color: '#6B7280' }}> /{t('payment.installment.month')}</span>
            ) : null
          }
        />
        {selectedPlanData && selectedPlanData.fees > 0 && (
          <div className={styles.feeNote}>
            {t('payment.installment.totalFees')}: <strong>¥{selectedPlanData.fees.toFixed(2)}</strong>
          </div>
        )}
      </div>

      <div className={styles.hint}>
        <InfoCircleOutlined style={{ color: '#6B7280', marginRight: 6 }} />
        <span>{t('payment.installment.hint')}</span>
      </div>
    </Card>
  );
};

export default InstallmentPayment;

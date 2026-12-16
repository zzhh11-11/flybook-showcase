import React, { useState } from 'react';
import { Input, Button, Tag, Alert, Collapse, Card, Empty, Spin, Space, Typography, message } from 'antd';
import { CheckCircleOutlined, CloseCircleOutlined, GiftOutlined, ReloadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { getAvailableCoupons, validateCoupon, type CouponVO } from '../../api/coupons';

const { Text } = Typography;

interface CouponSelectorProps {
  flightId: number;
  amount: number;
  onChange?: (couponCode: string | null, discountAmount: number) => void;
}

interface AppliedState {
  code: string;
  discountAmount: number;
  description?: string;
}

const CouponSelector: React.FC<CouponSelectorProps> = ({ flightId, amount, onChange }) => {
  const { t } = useTranslation();
  const [code, setCode] = useState('');
  const [validating, setValidating] = useState(false);
  const [applied, setApplied] = useState<AppliedState | null>(null);
  const [errorMsg, setErrorMsg] = useState<string>('');

  const [collapsedOpen, setCollapsedOpen] = useState<string[]>([]);
  const [available, setAvailable] = useState<CouponVO[]>([]);
  const [loadingAvailable, setLoadingAvailable] = useState(false);

  const notifyChange = (next: AppliedState | null) => {
    onChange?.(next ? next.code : null, next ? next.discountAmount : 0);
  };

  const localizeReason = (reason?: string): string => {
    if (!reason) return t('booking.couponInvalid', { defaultValue: '优惠券无效或不可用' });
    const exact: Record<string, string> = {
      '优惠券码不能为空': t('booking.couponReasonEmpty', { defaultValue: '优惠券码不能为空' }),
      '优惠券不存在': t('booking.couponReasonNotFound', { defaultValue: '优惠券不存在' }),
      '优惠券已失效': t('booking.couponReasonInactive', { defaultValue: '优惠券已失效' }),
      '优惠券不在有效期': t('booking.couponReasonOutOfPeriod', { defaultValue: '优惠券不在有效期' }),
      '优惠券已领完': t('booking.couponReasonSoldOut', { defaultValue: '优惠券已领完' }),
      '优惠券不适用于该航线': t('booking.couponReasonRoute', { defaultValue: '优惠券不适用于该航线' }),
      '您没有该优惠券': t('booking.couponReasonNotOwned', { defaultValue: '您没有该优惠券' }),
    };
    if (exact[reason]) return exact[reason];
    const minAmountMatch = reason.match(/^未满最低消费([\d.]+)\s*元$/);
    if (minAmountMatch) {
      return t('booking.couponReasonMinAmount', { amount: minAmountMatch[1], defaultValue: `未满最低消费${minAmountMatch[1]}元` });
    }
    return t('booking.couponInvalid', { defaultValue: '优惠券无效或不可用' });
  };

  const handleValidate = async () => {
    const trimmed = code.trim();
    if (!trimmed) {
      message.warning(t('booking.couponEnterCode', { defaultValue: '请输入券码' }));
      return;
    }
    setValidating(true);
    setErrorMsg('');
    try {
      const res = await validateCoupon({ code: trimmed, flightId, amount });
      if (res.valid && res.discountAmount != null && res.discountAmount > 0) {
        const next: AppliedState = {
          code: trimmed,
          discountAmount: res.discountAmount,
          description: res.description,
        };
        setApplied(next);
        notifyChange(next);
      } else {
        setApplied(null);
        notifyChange(null);
        setErrorMsg(localizeReason(res.reason));
      }
    } catch {
      setApplied(null);
      notifyChange(null);
      setErrorMsg(t('booking.couponValidateFailed', { defaultValue: '优惠券校验失败，请稍后重试' }));
    } finally {
      setValidating(false);
    }
  };

  const handleClear = () => {
    setApplied(null);
    setCode('');
    setErrorMsg('');
    notifyChange(null);
  };

  const loadAvailable = async () => {
    setLoadingAvailable(true);
    try {
      const list = await getAvailableCoupons(flightId, amount);
      setAvailable(list);
    } catch {
      setAvailable([]);
    } finally {
      setLoadingAvailable(false);
    }
  };

  const handleCollapseChange = (keys: string[]) => {
    setCollapsedOpen(keys);
    if (keys.length > 0 && available.length === 0 && !loadingAvailable) {
      loadAvailable();
    }
  };

  const handlePickCoupon = async (c: CouponVO) => {
    setCode(c.code);
    setValidating(true);
    setErrorMsg('');
    try {
      const res = await validateCoupon({ code: c.code, flightId, amount });
      if (res.valid && res.discountAmount != null && res.discountAmount > 0) {
        const next: AppliedState = {
          code: c.code,
          discountAmount: res.discountAmount,
          description: res.description || c.description,
        };
        setApplied(next);
        notifyChange(next);
      } else {
        setApplied(null);
        notifyChange(null);
        setErrorMsg(localizeReason(res.reason));
      }
    } catch {
      setApplied(null);
      notifyChange(null);
      setErrorMsg(t('booking.couponValidateFailed', { defaultValue: '优惠券校验失败，请稍后重试' }));
    } finally {
      setValidating(false);
    }
  };

  const renderCouponValue = (c: CouponVO) => {
    if (c.type === 'PERCENT') {
      return `${c.value}%`;
    }
    return `¥${c.value}`;
  };

  return (
    <div>
      <Space.Compact style={{ width: '100%' }}>
        <Input
          value={code}
          onChange={(e) => setCode(e.target.value)}
          placeholder={t('booking.couponCodePlaceholder', { defaultValue: '请输入优惠券码' })}
          onPressEnter={handleValidate}
          prefix={<GiftOutlined />}
          allowClear
          maxLength={32}
        />
        <Button type="primary" loading={validating} onClick={handleValidate}>
          {t('booking.couponValidate', { defaultValue: '验证' })}
        </Button>
      </Space.Compact>

      {applied && (
        <Alert
          type="success"
          showIcon
          icon={<CheckCircleOutlined />}
          style={{ marginTop: 8 }}
          message={
            <Space>
              <Tag color="green">{applied.code}</Tag>
              <Text strong style={{ color: '#16A34A' }}>
                {t('booking.couponDiscount', { defaultValue: '抵扣' })} -¥{applied.discountAmount.toFixed(2)}
              </Text>
              {applied.description && <Text type="secondary" style={{ fontSize: 12 }}>{applied.description}</Text>}
            </Space>
          }
          closable
          onClose={handleClear}
        />
      )}

      {!applied && errorMsg && (
        <Alert
          type="error"
          showIcon
          icon={<CloseCircleOutlined />}
          style={{ marginTop: 8 }}
          message={errorMsg}
          closable
          onClose={() => setErrorMsg('')}
        />
      )}

      <Collapse
        ghost
        activeKey={collapsedOpen}
        onChange={handleCollapseChange}
        style={{ marginTop: 8 }}
        items={[{
          key: 'available',
          label: (
            <Space>
              <GiftOutlined />
              <span>{t('booking.couponViewAvailable', { defaultValue: '查看可用优惠券' })}</span>
              {available.length > 0 && <Tag color="blue">{available.length}</Tag>}
            </Space>
          ),
          children: (
            <div>
              <div style={{ marginBottom: 8, textAlign: 'right' }}>
                <Button size="small" icon={<ReloadOutlined />} onClick={loadAvailable} loading={loadingAvailable}>
                  {t('common.refresh', { defaultValue: '刷新' })}
                </Button>
              </div>
              {loadingAvailable ? (
                <div style={{ textAlign: 'center', padding: 16 }}><Spin /></div>
              ) : available.length === 0 ? (
                <Empty description={t('booking.couponNoAvailable', { defaultValue: '暂无可用优惠券' })} />
              ) : (
                <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
                  {available.map((c) => {
                    const isApplied = applied?.code === c.code;
                    return (
                      <Card
                        key={c.id}
                        size="small"
                        hoverable
                        onClick={() => handlePickCoupon(c)}
                        style={{
                          borderColor: isApplied ? '#16A34A' : undefined,
                          background: isApplied ? '#F0FDF4' : undefined,
                          cursor: 'pointer',
                        }}
                      >
                        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 }}>
                          <div>
                            <Space>
                              <Tag color="orange">{c.code}</Tag>
                              <Text strong>{c.name}</Text>
                              {isApplied && <Tag color="green" icon={<CheckCircleOutlined />}>{t('booking.couponApplied', { defaultValue: '已选用' })}</Tag>}
                            </Space>
                            {c.description && (
                              <div style={{ fontSize: 12, color: '#64748B', marginTop: 4 }}>{c.description}</div>
                            )}
                            <div style={{ fontSize: 12, color: '#94A3B8', marginTop: 2 }}>
                              {t('booking.couponMinAmount', { defaultValue: '满' })} ¥{c.minAmount}
                              {c.applicableRoutes ? ` · ${c.applicableRoutes}` : ''}
                            </div>
                          </div>
                          <div style={{ textAlign: 'right' }}>
                            <div style={{ fontSize: 18, fontWeight: 700, color: '#EF4444' }}>{renderCouponValue(c)}</div>
                            <div style={{ fontSize: 11, color: '#94A3B8' }}>
                              {c.type === 'PERCENT'
                                ? t('booking.couponTypePercent', { defaultValue: '百分比' })
                                : t('booking.couponTypeFixed', { defaultValue: '满减' })}
                            </div>
                          </div>
                        </div>
                      </Card>
                    );
                  })}
                </div>
              )}
            </div>
          ),
        }]}
      />
    </div>
  );
};

export default CouponSelector;

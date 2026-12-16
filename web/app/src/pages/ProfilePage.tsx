import React, { useState, useEffect, useMemo } from 'react';
import { Card, Typography, Form, Input, Button, message, Tag, Row, Col, Progress, Alert, Tabs, Space, Modal } from 'antd';
import {
  UserOutlined, MailOutlined, PhoneOutlined, IdcardOutlined, LockOutlined,
  CrownOutlined, RocketOutlined, EnvironmentOutlined, DollarOutlined,
  CompassOutlined, SafetyOutlined, EditOutlined, SafetyCertificateOutlined, KeyOutlined,
  LinkOutlined, DisconnectOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useAuth } from '../contexts/AuthContext';
import client from '../api/client';
import TravelStats from '../components/TravelStats';
import AvatarUpload from '../components/AvatarUpload';
import LoadingSpinner from '../components/LoadingSpinner';
import PasswordStrengthBar from '../components/PasswordStrengthBar';
import { getMyOrders } from '../api/orders';
import { getMemberInfo } from '../api/member';
import { forgotPassword, resetPassword, sendBindCode, bindEmail, bindPhone, unbindEmail, unbindPhone } from '../api/auth';
import { getApiErrorMessage } from '../utils/error';
import type { Result, User, OrderVO, MemberInfo } from '../types';
import styles from './ProfilePage.module.css';

const { Title, Text } = Typography;

const PHONE_REGEX = /^1[3-9]\d{9}$/;
const CODE_REGEX = /^\d{6}$/;

interface ProfileFormValues {
  realName?: string;
  email?: string;
  phone?: string;
}

interface PasswordFormValues {
  oldPassword: string;
  newPassword: string;
  confirmPassword: string;
}

interface ForgotPasswordFormValues {
  email?: string;
  phone?: string;
  code: string;
  newPassword: string;
  confirmPassword: string;
}

const MEMBER_COLORS: Record<string, string> = {
  // 与会员中心同一套色阶；PLATINUM 原为 #6366F1，白字对比度仅 4.46:1
  BRONZE: '#A16207',
  SILVER: '#475569',
  GOLD: '#B45309',
  PLATINUM: '#4F46E5',
};

const ProfilePage: React.FC = () => {
  const { t } = useTranslation();
  const { refreshUser } = useAuth();
  const [user, setUser] = useState<User | null>(null);
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [changingPwd, setChangingPwd] = useState(false);
  const [sendingCode, setSendingCode] = useState(false);
  const [countdown, setCountdown] = useState(0);
  const [pwdTab, setPwdTab] = useState<string>('change');
  const [forgotChannel, setForgotChannel] = useState<'email' | 'phone'>('email');
  const [forgotPasswordValue, setForgotPasswordValue] = useState('');
  const [profileForm] = Form.useForm<ProfileFormValues>();
  const [pwdForm] = Form.useForm<PasswordFormValues>();
  const [forgotPwdForm] = Form.useForm<ForgotPasswordFormValues>();

  // ── Bind email/phone modal state ──
  const [bindModalOpen, setBindModalOpen] = useState(false);
  const [bindTarget, setBindTarget] = useState<'email' | 'phone'>('email');
  const [bindValue, setBindValue] = useState('');
  const [bindCode, setBindCode] = useState('');
  const [bindSending, setBindSending] = useState(false);
  const [bindSubmitting, setBindSubmitting] = useState(false);
  const [bindCountdown, setBindCountdown] = useState(0);

  const [orders, setOrders] = useState<OrderVO[]>([]);
  const [member, setMember] = useState<MemberInfo | null>(null);
  const [memberError, setMemberError] = useState(false);
  const [ordersError, setOrdersError] = useState(false);
  const [profileError, setProfileError] = useState<string | null>(null);

  // DEFECT D-12: 这里原本用 t('profile.title')（值为「个人信息」），缺少站点统一的
  // 「 - FlyBook」后缀，与其它页面（我的订单 - FlyBook 等）不一致。改用 pageTitle。
  useEffect(() => { document.title = t('profile.pageTitle', { defaultValue: `${t('profile.title')} - FlyBook` }); loadProfile(); loadStats(); }, [t]);

  useEffect(() => {
    if (countdown > 0) {
      const timer = setTimeout(() => setCountdown(countdown - 1), 1000);
      return () => clearTimeout(timer);
    }
  }, [countdown]);

  useEffect(() => {
    if (bindCountdown > 0) {
      const timer = setTimeout(() => setBindCountdown(bindCountdown - 1), 1000);
      return () => clearTimeout(timer);
    }
  }, [bindCountdown]);

  const loadProfile = async () => {
    try {
      const res = await client.get<Result<User>>('/api/user/profile');
      if (res.data.code === 200 && res.data.data) {
        setUser(res.data.data);
        profileForm.setFieldsValue(res.data.data);
      }
    } catch {
      message.error(t('profile.loadError'));
      setProfileError(t('profile.loadError'));
    }
  };

  const loadStats = async () => {
    let ordersOk = false;
    let memberOk = false;
    try {
      const [ordersRes, memberRes] = await Promise.all([
        getMyOrders().catch(() => ({ code: 500, data: [] as OrderVO[] })),
        getMemberInfo().catch(() => ({ code: 500, data: null as MemberInfo | null })),
      ]);
      if (ordersRes.code === 200 && ordersRes.data) {
        setOrders(ordersRes.data);
        ordersOk = true;
      }
      if (memberRes.code === 200 && memberRes.data) {
        setMember(memberRes.data);
        memberOk = true;
      }
    } catch { /* ignore */ }
    finally {
      setOrdersError(!ordersOk);
      setMemberError(!memberOk);
      setLoading(false);
    }
  };

  const handleSaveProfile = async (values: ProfileFormValues) => {
    setSaving(true);
    try {
      // Only send editable fields (realName); email/phone are managed via bind modal with verification
      const payload: Record<string, unknown> = { realName: values.realName };
      const res = await client.put<Result<User>>('/api/user/profile', payload);
      if (res.data.code === 200) {
        message.success(t('profile.saveSuccess'));
        setUser(res.data.data);
        refreshUser();
      } else {
        message.error(res.data.message || t('profile.saveError'));
      }
    } catch { message.error(t('profile.saveError')); }
    finally { setSaving(false); }
  };

  const handleChangePassword = async (values: PasswordFormValues) => {
    if (values.newPassword !== values.confirmPassword) {
      message.error(t('profile.passwordMismatch'));
      return;
    }
    setChangingPwd(true);
    try {
      const res = await client.put<Result<string>>('/api/user/password', {
        oldPassword: values.oldPassword,
        newPassword: values.newPassword,
      });
      if (res.data.code === 200) {
        message.success(t('profile.passwordChanged'));
        pwdForm.resetFields();
      } else {
        message.error(res.data.message || t('profile.passwordError'));
      }
    } catch { message.error(t('profile.passwordError')); }
    finally { setChangingPwd(false); }
  };

  const handleForgotSendCode = async () => {
    // Validate the appropriate field before sending
    try {
      await forgotPwdForm.validateFields([forgotChannel === 'email' ? 'email' : 'phone']);
    } catch { return; }

    setSendingCode(true);
    try {
      const payload = forgotChannel === 'email'
        ? { email: forgotPwdForm.getFieldValue('email') as string }
        : { phone: forgotPwdForm.getFieldValue('phone') as string };

      const res = await forgotPassword(payload);
      if (res.code === 200) {
        message.success(t('auth.verifyCodeSent'));
        setCountdown(60);
      } else {
        message.error(res.message || t('auth.sendFailedRetry'));
      }
    } catch (err) {
      message.error(getApiErrorMessage(err, t('auth.sendFailedRetry')));
    } finally {
      setSendingCode(false);
    }
  };

  const handleForgotResetPassword = async (values: ForgotPasswordFormValues) => {
    if (values.newPassword !== values.confirmPassword) {
      message.error(t('profile.passwordMismatch'));
      return;
    }
    setChangingPwd(true);
    try {
      const payload = forgotChannel === 'email'
        ? { email: forgotPwdForm.getFieldValue('email') as string, code: values.code, newPassword: values.newPassword }
        : { phone: forgotPwdForm.getFieldValue('phone') as string, code: values.code, newPassword: values.newPassword };

      const res = await resetPassword(payload);
      if (res.code === 200) {
        message.success(t('profile.passwordChanged'));
        forgotPwdForm.resetFields();
        setForgotPasswordValue('');
        setCountdown(0);
      } else {
        message.error(res.message || t('profile.passwordError'));
      }
    } catch (err) {
      message.error(getApiErrorMessage(err, t('profile.passwordError')));
    } finally {
      setChangingPwd(false);
    }
  };

  // ── Bind email/phone handlers ──
  const openBindModal = (target: 'email' | 'phone') => {
    setBindTarget(target); setBindValue(''); setBindCode('');
    setBindCountdown(0); setBindModalOpen(true);
  };

  const handleBindSendCode = async () => {
    if (bindTarget === 'email') {
      if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(bindValue)) { message.error(t('profile.invalidEmail')); return; }
    } else {
      if (!PHONE_REGEX.test(bindValue)) { message.error(t('profile.invalidPhone')); return; }
    }
    setBindSending(true);
    try {
      const payload = bindTarget === 'email' ? { email: bindValue } : { phone: bindValue };
      const res = await sendBindCode(payload);
      if (res.code === 200) { message.success(t('auth.verifyCodeSent')); setBindCountdown(60); }
      else { message.error(res.message || t('auth.sendFailedRetry')); }
    } catch (err) { message.error(getApiErrorMessage(err, t('auth.sendFailedRetry'))); }
    finally { setBindSending(false); }
  };

  const handleBindSubmit = async () => {
    if (bindCode.length !== 6) { message.error(t('auth.verifyCodeDigits')); return; }
    setBindSubmitting(true);
    try {
      const res = bindTarget === 'email' ? await bindEmail(bindValue, bindCode) : await bindPhone(bindValue, bindCode);
      if (res.code === 200) { message.success(res.message || t('profile.bindSuccess')); setBindModalOpen(false); loadProfile(); }
      else { message.error(res.message || t('profile.bindError')); }
    } catch (err) { message.error(getApiErrorMessage(err, t('profile.bindError'))); }
    finally { setBindSubmitting(false); }
  };

  const handleUnbind = (target: 'email' | 'phone') => {
    Modal.confirm({
      title: target === 'email' ? t('profile.unbindEmailConfirm') : t('profile.unbindPhoneConfirm'),
      content: target === 'email' ? t('profile.unbindEmailWarn') : t('profile.unbindPhoneWarn'),
      okText: t('common.confirm'), cancelText: t('common.cancel'),
      okButtonProps: { danger: true },
      onOk: async () => {
        const res = target === 'email' ? await unbindEmail() : await unbindPhone();
        if (res.code === 200) { message.success(res.message || t('profile.unbindSuccess')); loadProfile(); }
        else { message.error(res.message || t('profile.bindError')); }
      },
    });
  };

  const travelStats = useMemo(() => {
    const paid = orders.filter(o => o.status === 'PAID');
    const totalSpent = paid.reduce((s, o) => s + (o.price || 0), 0);
    const cities = new Set<string>();
    paid.forEach(o => {
      if (o.departureCity) cities.add(o.departureCity);
      if (o.arrivalCity) cities.add(o.arrivalCity);
    });
    const now = new Date();
    return {
      flights: paid.length,
      spent: totalSpent,
      cities: cities.size,
      upcoming: orders.filter(o => o.status === 'PAID' && new Date(o.departureTime) > now).length,
    };
  }, [orders]);

  const levelColor = MEMBER_COLORS[member?.memberLevel || 'BRONZE'] || MEMBER_COLORS.BRONZE;
  const levelPercent = member ? (
    member.memberLevel === 'PLATINUM' ? 100 :
    member.nextLevelMiles > 0 ? Math.min(100, Math.max(0, ((member.totalMiles || member.miles) / member.nextLevelMiles) * 100))
    : 50
  ) : 0;

  if (loading) return <LoadingSpinner tip={t('profile.loading')} fullscreen />;

  return (
    <div className={styles.page}>
      {profileError && (
        <Alert type="error" message={profileError} showIcon style={{ marginBottom: 16 }}
          action={<Button size="small" onClick={() => { setProfileError(null); loadProfile(); }}>{t('common.retry')}</Button>}
        />
      )}
      {memberError && (
        <Alert type="warning" message={t('profile.memberLoadError')} showIcon style={{ marginBottom: 16 }}
          action={<Button size="small" onClick={() => { setMemberError(false); loadStats(); }}>{t('common.retry')}</Button>}
        />
      )}
      {ordersError && (
        <Alert type="warning" message={t('profile.ordersLoadError')} showIcon style={{ marginBottom: 16 }}
          action={<Button size="small" onClick={() => { setOrdersError(false); loadStats(); }}>{t('common.retry')}</Button>}
        />
      )}
      {/* Hero */}
      <Card className={styles.hero} styles={{ body: { padding: 0 } }}>
        <div className={styles.heroLeft}>
          <AvatarUpload
            avatarUrl={user?.avatarUrl}
            username={user?.username}
            size={72}
            onUploaded={(url) => {
              if (user) setUser({ ...user, avatarUrl: url });
              refreshUser();
            }}
          />
          <div className={styles.heroInfo}>
            <Title level={3} className={styles.heroName}>{user?.username}</Title>
            <div className={styles.heroMeta}>
              <Text type="secondary" className={styles.heroEmail}>
                <MailOutlined style={{ marginRight: 6 }} />{user?.email || '-'}
              </Text>
              {member?.memberLevel && (
                <Tag color={levelColor} icon={<CrownOutlined />}>
                  {t('member.' + member.memberLevel.toLowerCase())}
                </Tag>
              )}
            </div>
          </div>
        </div>
        <div className={styles.heroRight}>
          <div className={styles.completionRing}>
            <Progress type="circle" percent={Math.round(levelPercent)} width={72} strokeColor={levelColor} aria-label={t('profile.completionAria', { percent: Math.round(levelPercent) })} format={() => <span className={styles.completionPercent}>{Math.round(levelPercent)}%</span>} />
            <Text className={styles.completionLabel}>{t('member.miles')}</Text>
          </div>
        </div>
      </Card>

      {/* Quick Stats */}
      <Row gutter={[16, 16]} className={styles.quickStats}>
        <Col xs={12} sm={6}>
          <Card size="small" className={styles.quickStatCard}>
            <div className={styles.quickStatRow}>
              <div className={styles.quickStatIcon} style={{ background: '#EEF2FF', color: '#4F46E5' }}>
                <RocketOutlined />
              </div>
              <div className={styles.quickStatContent}>
                <Text type="secondary" className={styles.quickStatLabel}>{t('profile.stats.flights')}</Text>
                <div className={styles.quickStatValue}>{travelStats.flights}</div>
              </div>
            </div>
          </Card>
        </Col>
        <Col xs={12} sm={6}>
          <Card size="small" className={styles.quickStatCard}>
            <div className={styles.quickStatRow}>
              <div className={styles.quickStatIcon} style={{ background: '#FEF2F2', color: '#EF4444' }}>
                <DollarOutlined />
              </div>
              <div className={styles.quickStatContent}>
                <Text type="secondary" className={styles.quickStatLabel}>{t('profile.stats.spent')}</Text>
                <div className={styles.quickStatValue}>¥{travelStats.spent.toLocaleString()}</div>
              </div>
            </div>
          </Card>
        </Col>
        <Col xs={12} sm={6}>
          <Card size="small" className={styles.quickStatCard}>
            <div className={styles.quickStatRow}>
              <div className={styles.quickStatIcon} style={{ background: '#ECFDF5', color: '#10B981' }}>
                <EnvironmentOutlined />
              </div>
              <div className={styles.quickStatContent}>
                <Text type="secondary" className={styles.quickStatLabel}>{t('profile.stats.cities')}</Text>
                <div className={styles.quickStatValue}>{travelStats.cities}</div>
              </div>
            </div>
          </Card>
        </Col>
        <Col xs={12} sm={6}>
          <Card size="small" className={styles.quickStatCard}>
            <div className={styles.quickStatRow}>
              <div className={styles.quickStatIcon} style={{ background: '#FFFBEB', color: '#F59E0B' }}>
                <CompassOutlined />
              </div>
              <div className={styles.quickStatContent}>
                <Text type="secondary" className={styles.quickStatLabel}>{t('profile.stats.upcoming')}</Text>
                <div className={styles.quickStatValue}>{travelStats.upcoming}</div>
              </div>
            </div>
          </Card>
        </Col>
      </Row>

      <Row gutter={[24, 24]}>
        {/* Left column */}
        <Col xs={24} lg={16}>
          <Card title={<span className={styles.cardTitleRow}><CompassOutlined style={{ color: '#4F46E5', marginRight: 8 }} />{t('profile.travelStats')}</span>} className={styles.sectionCard}>
            <TravelStats orders={orders} loading={false} />
          </Card>

          <Card title={<span className={styles.cardTitleRow}><EditOutlined style={{ color: '#4F46E5', marginRight: 8 }} />{t('profile.editInfo')}</span>} className={styles.sectionCard} style={{ marginTop: 24 }}>
            <Form form={profileForm} layout="vertical" onFinish={handleSaveProfile} className={styles.editForm}>
              <Row gutter={16}>
                <Col xs={24} sm={12}>
                  <Form.Item name="realName" label={t('profile.realName')}>
                    <Input id="profile-real-name" name="realName" autoComplete="name" prefix={<UserOutlined />} placeholder={t('profile.realNamePlaceholder')} />
                  </Form.Item>
                </Col>
                <Col xs={24} sm={12}>
                  <Form.Item label={t('profile.email')}>
                    <div className={styles.bindField}>
                      <span className={styles.bindValue}>{user?.email || <Text type="secondary">{t('profile.notBound')}</Text>}</span>
                      <Space size={4}>
                        <Button size="small" type="link" icon={<LinkOutlined />} onClick={() => openBindModal('email')}>
                          {user?.email ? t('profile.change') : t('profile.bind')}
                        </Button>
                        {user?.email && (
                          <Button size="small" type="link" danger icon={<DisconnectOutlined />} onClick={() => handleUnbind('email')}>
                            {t('profile.unbind')}
                          </Button>
                        )}
                      </Space>
                    </div>
                  </Form.Item>
                </Col>
                <Col xs={24} sm={12}>
                  <Form.Item label={t('profile.phone')}>
                    <div className={styles.bindField}>
                      <span className={styles.bindValue}>{user?.phone || <Text type="secondary">{t('profile.notBound')}</Text>}</span>
                      <Space size={4}>
                        <Button size="small" type="link" icon={<LinkOutlined />} onClick={() => openBindModal('phone')}>
                          {user?.phone ? t('profile.change') : t('profile.bind')}
                        </Button>
                        {user?.phone && (
                          <Button size="small" type="link" danger icon={<DisconnectOutlined />} onClick={() => handleUnbind('phone')}>
                            {t('profile.unbind')}
                          </Button>
                        )}
                      </Space>
                    </div>
                  </Form.Item>
                </Col>
                {user?.idCard && (
                  <Col xs={24} sm={12}>
                    <Form.Item label={<><IdcardOutlined /> {t('profile.idCard')}</>}>
                      <Input id="profile-id-card" name="idCard" autoComplete="off" value={user.idCard} readOnly />
                    </Form.Item>
                  </Col>
                )}
              </Row>
              <div className={styles.editActions}>
                <Button type="primary" htmlType="submit" loading={saving}>{t('common.save')}</Button>
              </div>
            </Form>
          </Card>
        </Col>

        {/* Right sidebar */}
        <Col xs={24} lg={8}>
          <div className={styles.sidebar}>
            <Card className={styles.sideCard} title={<span className={styles.cardTitleRow}><CrownOutlined style={{ color: levelColor, marginRight: 8 }} />{t('member.memberBenefits')}</span>}>
              {member ? (
                <>
                  <div className={styles.completionBar}>
                    <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 8 }}>
                      <Text strong style={{ color: levelColor }}>{t('member.' + member.memberLevel.toLowerCase())}</Text>
                      <Text type="secondary">{member.miles.toLocaleString()} {t('member.miles')}</Text>
                    </div>
                    <Progress percent={levelPercent} strokeColor={levelColor} showInfo={false} aria-label={t('profile.completionAria', { percent: Math.round(levelPercent) })} />
                    <Text type="secondary" style={{ fontSize: 12 }}>
                      {member.memberLevel === 'PLATINUM' ? t('member.maxLevelReached') :
                        member.nextLevelName ? t('member.milesToNextLabel', { miles: member.milesToNextLevel.toLocaleString() }) + ' → ' + t('member.' + member.nextLevelName.toLowerCase())
                        : ''}
                    </Text>
                  </div>

                  <div className={styles.fieldList}>
                    <div className={styles.fieldRow}>
                      <div className={styles.fieldLeft}><CrownOutlined className={styles.fieldIcon} style={{ color: levelColor }} /><Text className={styles.fieldLabel}>{t('profile.memberLevel')}</Text></div>
                      <div className={styles.fieldRight}><Tag color={levelColor}>{t('member.' + member.memberLevel.toLowerCase())}</Tag></div>
                    </div>
                    <div className={styles.fieldRow}>
                      <div className={styles.fieldLeft}><DollarOutlined className={styles.fieldIcon} /><Text className={styles.fieldLabel}>{t('member.availableMiles')}</Text></div>
                      <div className={styles.fieldRight}><Text className={styles.fieldValue}>{member.miles.toLocaleString()}</Text></div>
                    </div>
                    <div className={styles.fieldRow}>
                      <div className={styles.fieldLeft}><RocketOutlined className={styles.fieldIcon} /><Text className={styles.fieldLabel}>{t('profile.discountRate')}</Text></div>
                      <div className={styles.fieldRight}><Tag color="blue">{t('profile.discountValue', { value: member.discountRate * 10, defaultValue: '{{value}}折' })}</Tag></div>
                    </div>
                    {member.freeChange && (
                      <div className={styles.fieldRow}>
                        <div className={styles.fieldLeft}><EditOutlined className={styles.fieldIcon} /><Text className={styles.fieldLabel}>{t('profile.freeChange')}</Text></div>
                        <div className={styles.fieldRight}><Tag color="green">{t('common.yes')}</Tag></div>
                      </div>
                    )}
                    {member.freeRefund && (
                      <div className={styles.fieldRow}>
                        <div className={styles.fieldLeft}><DollarOutlined className={styles.fieldIcon} /><Text className={styles.fieldLabel}>{t('profile.freeRefund')}</Text></div>
                        <div className={styles.fieldRight}><Tag color="green">{t('common.yes')}</Tag></div>
                      </div>
                    )}
                    {member.loungeAccess && (
                      <div className={styles.fieldRow}>
                        <div className={styles.fieldLeft}><SafetyOutlined className={styles.fieldIcon} /><Text className={styles.fieldLabel}>{t('profile.loungeAccess')}</Text></div>
                        <div className={styles.fieldRight}><Tag color="gold">{t('common.yes')}</Tag></div>
                      </div>
                    )}
                    {member.priorityBoarding && (
                      <div className={styles.fieldRow}>
                        <div className={styles.fieldLeft}><RocketOutlined className={styles.fieldIcon} /><Text className={styles.fieldLabel}>{t('profile.priorityBoarding')}</Text></div>
                        <div className={styles.fieldRight}><Tag color="blue">{t('common.yes')}</Tag></div>
                      </div>
                    )}
                    {member.extraBaggage > 0 && (
                      <div className={styles.fieldRow}>
                        <div className={styles.fieldLeft}><CompassOutlined className={styles.fieldIcon} /><Text className={styles.fieldLabel}>{t('profile.extraBaggage')}</Text></div>
                        <div className={styles.fieldRight}><Text className={styles.fieldValue}>+{member.extraBaggage}kg</Text></div>
                      </div>
                    )}
                  </div>
                </>
              ) : (
                <Text type="secondary">{t('profile.memberLoadError')}</Text>
              )}
            </Card>

            <Card className={styles.sideCard} title={<span className={styles.cardTitleRow}><LockOutlined style={{ color: '#4F46E5', marginRight: 8 }} />{t('profile.changePassword')}</span>}>
              <Tabs
                size="small"
                activeKey={pwdTab}
                onChange={setPwdTab}
                items={[
                  {
                    key: 'change',
                    label: <span><KeyOutlined />{t('profile.changePwdTab')}</span>,
                    children: (
                      <Form form={pwdForm} layout="vertical" onFinish={handleChangePassword}>
                        <Form.Item name="oldPassword" label={t('profile.oldPassword')} rules={[{ required: true, message: t('profile.oldPasswordRequired') }]}>
                          <Input.Password name="oldPassword" autoComplete="current-password" prefix={<LockOutlined />} />
                        </Form.Item>
                        <Form.Item name="newPassword" label={t('profile.newPassword')} rules={[{ required: true, min: 8, message: t('profile.passwordMinLen') }]}>
                          <Input.Password name="newPassword" autoComplete="new-password" prefix={<LockOutlined />} />
                        </Form.Item>
                        <Form.Item name="confirmPassword" label={t('profile.confirmPassword')} rules={[{ required: true }, ({ getFieldValue }) => ({
                          validator(_, value) {
                            if (!value || getFieldValue('newPassword') === value) {
                              return Promise.resolve();
                            }
                            return Promise.reject(new Error(t('profile.passwordMismatch')));
                          },
                        })]}>
                          <Input.Password name="confirmPassword" autoComplete="new-password" prefix={<LockOutlined />} />
                        </Form.Item>
                        <Button type="primary" htmlType="submit" loading={changingPwd} block>{t('common.save')}</Button>
                      </Form>
                    ),
                  },
                  {
                    key: 'forgot',
                    label: <span><SafetyCertificateOutlined />{t('profile.forgotPwdTab')}</span>,
                    children: (
                      <Form form={forgotPwdForm} layout="vertical" onFinish={handleForgotResetPassword} onValuesChange={(v) => { if ('newPassword' in v) setForgotPasswordValue(v.newPassword); }}>
                        <div className={styles.forgotChannelSwitch}>
                          <Button
                            size="small"
                            type={forgotChannel === 'email' ? 'primary' : 'default'}
                            onClick={() => { setForgotChannel('email'); forgotPwdForm.resetFields(); setForgotPasswordValue(''); }}
                          >
                            <MailOutlined /> {t('profile.emailVerify')}
                          </Button>
                          <Button
                            size="small"
                            type={forgotChannel === 'phone' ? 'primary' : 'default'}
                            onClick={() => { setForgotChannel('phone'); forgotPwdForm.resetFields(); setForgotPasswordValue(''); }}
                          >
                            <PhoneOutlined /> {t('profile.phoneVerify')}
                          </Button>
                        </div>

                        {forgotChannel === 'email' ? (
                          <Form.Item name="email" label={t('profile.email')} rules={[{ required: true, type: 'email', message: t('profile.invalidEmail') }]}>
                            <Input id="forgot-email" name="email" autoComplete="email" prefix={<MailOutlined />} placeholder={t('profile.pleaseEnterEmail')} />
                          </Form.Item>
                        ) : (
                          <Form.Item name="phone" label={t('profile.phone')} rules={[{ required: true, pattern: PHONE_REGEX, message: t('profile.invalidPhone') }]}>
                            <Input id="forgot-phone" name="phone" type="tel" autoComplete="tel" prefix={<PhoneOutlined />} placeholder={t('profile.pleaseEnterPhone')} />
                          </Form.Item>
                        )}

                        <Form.Item name="code" label={t('profile.verifyCode')} rules={[{ required: true, pattern: CODE_REGEX, message: t('auth.verifyCodeDigits') }]}>
                          <Space.Compact style={{ width: '100%' }}>
                            <Input id="forgot-code" name="code" type="text" inputMode="numeric" prefix={<SafetyCertificateOutlined />} placeholder={t('auth.verifyCodePlaceholder')} autoComplete="one-time-code" />
                            <Button onClick={handleForgotSendCode} loading={sendingCode} disabled={countdown > 0} style={{ minWidth: 100 }}>
                              {countdown > 0 ? t('auth.retryAfterSeconds', { seconds: countdown }) : t('auth.sendResetCode')}
                            </Button>
                          </Space.Compact>
                        </Form.Item>

                        <Form.Item name="newPassword" label={t('profile.newPassword')} rules={[{ required: true, min: 8, message: t('profile.passwordMinLen') }]}>
                          <Input.Password name="newPassword" autoComplete="new-password" prefix={<LockOutlined />} />
                        </Form.Item>
                        <PasswordStrengthBar password={forgotPasswordValue} />

                        <Form.Item name="confirmPassword" label={t('profile.confirmPassword')} rules={[{ required: true }, ({ getFieldValue }) => ({
                          validator(_, value) {
                            if (!value || getFieldValue('newPassword') === value) {
                              return Promise.resolve();
                            }
                            return Promise.reject(new Error(t('profile.passwordMismatch')));
                          },
                        })]}>
                          <Input.Password name="confirmPassword" autoComplete="new-password" prefix={<LockOutlined />} />
                        </Form.Item>
                        <Button type="primary" htmlType="submit" loading={changingPwd} block>{t('profile.resetPwdBtn')}</Button>
                      </Form>
                    ),
                  },
                ]}
              />
            </Card>
          </div>
        </Col>
      </Row>

      {/* ── Bind email/phone modal ── */}
      <Modal
        title={bindTarget === 'email' ? t('profile.bindEmailTitle') : t('profile.bindPhoneTitle')}
        open={bindModalOpen}
        onCancel={() => setBindModalOpen(false)}
        footer={null}
        destroyOnClose
      >
        <div style={{ marginBottom: 16 }}>
          <Form.Item label={bindTarget === 'email' ? t('profile.newEmail') : t('profile.newPhone')}>
            <Input
              value={bindValue}
              onChange={e => setBindValue(e.target.value)}
              placeholder={bindTarget === 'email' ? t('profile.pleaseEnterEmail') : t('profile.pleaseEnterPhone')}
              prefix={bindTarget === 'email' ? <MailOutlined /> : <PhoneOutlined />}
              type={bindTarget === 'email' ? 'email' : 'tel'}
            />
          </Form.Item>
          <Space.Compact style={{ width: '100%' }}>
            <Input
              value={bindCode}
              onChange={e => setBindCode(e.target.value)}
              placeholder={t('auth.verifyCodePlaceholder')}
              prefix={<SafetyCertificateOutlined />}
              maxLength={6}
            />
            <Button onClick={handleBindSendCode} loading={bindSending} disabled={bindCountdown > 0} style={{ minWidth: 100 }}>
              {bindCountdown > 0 ? t('auth.retryAfterSeconds', { seconds: bindCountdown }) : t('auth.getVerifyCode')}
            </Button>
          </Space.Compact>
        </div>
        <Button type="primary" block onClick={handleBindSubmit} loading={bindSubmitting}>
          {t('common.confirm')}
        </Button>
      </Modal>
    </div>
  );
};

export default ProfilePage;

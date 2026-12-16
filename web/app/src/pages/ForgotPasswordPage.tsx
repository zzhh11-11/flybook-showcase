import React, { useState, useEffect } from 'react';
import { Card, Form, Input, Button, Typography, message, Steps, Segmented, Space } from 'antd';
import { MailOutlined, LockOutlined, PhoneOutlined, SafetyCertificateOutlined, ArrowLeftOutlined } from '@ant-design/icons';
import { useNavigate, Link } from 'react-router-dom';
import { motion } from 'framer-motion';
import { useTranslation } from 'react-i18next';
import { motionVariants } from '../theme';
import { forgotPassword, resetPassword } from '../api/auth';
import AuthScene from '../components/AuthScene';
import PasswordStrengthBar from '../components/PasswordStrengthBar';
import { getApiErrorMessage } from '../utils/error';
import styles from './ForgotPasswordPage.module.css';
import { formatPageTitle } from '../hooks/useDocumentTitle';

const { Text } = Typography;

const PHONE_REGEX = /^1[3-9]\d{9}$/;
const CODE_REGEX = /^\d{6}$/;

type ResetChannel = 'email' | 'phone';

const ForgotPasswordPage: React.FC = () => {
  const [currentStep, setCurrentStep] = useState(0);
  const [loading, setLoading] = useState(false);
  const [sendingCode, setSendingCode] = useState(false);
  const [countdown, setCountdown] = useState(0);
  const [passwordValue, setPasswordValue] = useState('');
  const [channel, setChannel] = useState<ResetChannel>('email');
  const [form] = Form.useForm();
  const navigate = useNavigate();
  const { t } = useTranslation();

  useEffect(() => {
    document.title = formatPageTitle(t('auth.forgotPasswordPageTitle'));
  }, [t]);

  useEffect(() => {
    if (countdown > 0) {
      const timer = setTimeout(() => setCountdown(countdown - 1), 1000);
      return () => clearTimeout(timer);
    }
  }, [countdown]);

  const handleSendCode = async () => {
    try {
      await form.validateFields(channel === 'email' ? ['email'] : ['phone']);
    } catch {
      return;
    }

    setSendingCode(true);
    try {
      const payload = channel === 'email'
        ? { email: form.getFieldValue('email') as string }
        : { phone: form.getFieldValue('phone') as string };

      const res = await forgotPassword(payload);
      if (res.code === 200) {
        message.success(t('auth.verifyCodeSent'));
        setCountdown(60);
        setCurrentStep(1);
      } else {
        message.error(res.message || t('auth.sendFailedRetry'));
      }
    } catch (err) {
      message.error(getApiErrorMessage(err, t('auth.sendFailedRetry')));
    } finally {
      setSendingCode(false);
    }
  };

  const handleResetPassword = async (values: { code: string; newPassword: string; confirmPassword: string }) => {
    if (values.newPassword !== values.confirmPassword) {
      message.error(t('auth.passwordMismatch'));
      return;
    }

    setLoading(true);
    try {
      const payload = channel === 'email'
        ? { email: form.getFieldValue('email') as string, code: values.code, newPassword: values.newPassword }
        : { phone: form.getFieldValue('phone') as string, code: values.code, newPassword: values.newPassword };

      const res = await resetPassword(payload);
      if (res.code === 200) {
        message.success(t('auth.resetPasswordSuccess'));
        setTimeout(() => navigate('/login', { replace: true }), 1500);
      } else {
        message.error(res.message || t('auth.resetPasswordFailed'));
      }
    } catch (err) {
      message.error(getApiErrorMessage(err, t('auth.networkError')));
    } finally {
      setLoading(false);
    }
  };

  const channelOptions = [
    { value: 'email', label: t('auth.emailRegister') },
    { value: 'phone', label: t('auth.phoneRegister') },
  ];

  return (
    <main className={styles.container}>
      {/* 左侧：夜航·航空图品牌场景（<900px 隐藏） */}
      <AuthScene titleKey="auth.sceneTitleLogin" />

      {/* 右侧：表单面板 */}
      <div className={styles.panel}>
        <motion.div
          variants={motionVariants.scaleIn}
          initial="initial"
          animate="animate"
          transition={{ duration: 0.4 }}
        >
          <Card className={styles.card} styles={{ body: { padding: 0 } }}>
          <div className={styles.cardHeader}>
            <div className={styles.logoMark}>
              <span className={styles.logoText}>FB</span>
            </div>
            <h1 className={styles.title}>{t('auth.forgotPasswordTitle')}</h1>
            <Text className={styles.subtitle}>{t('auth.forgotPasswordSubtitle')}</Text>
          </div>

          <div className={styles.cardBody}>
            <Steps
              current={currentStep}
              size="small"
              className={styles.steps}
              items={[
                { title: t('auth.verifyIdentity') },
                { title: t('auth.resetPassword') },
              ]}
            />

            <Segmented
              options={channelOptions}
              value={channel}
              onChange={(value) => {
                setChannel(value as ResetChannel);
                form.resetFields();
                setCurrentStep(0);
                setPasswordValue('');
              }}
              block
              className={styles.modeSwitch}
            />

            <Form
              form={form}
              name="forgot-password-form"
              onFinish={currentStep === 0 ? handleSendCode : handleResetPassword}
              onValuesChange={(v) => { if ('newPassword' in v) setPasswordValue(v.newPassword); }}
              size="large"
              layout="vertical"
              className={styles.form}
            >
              {/* Step 0: enter email/phone */}
              {channel === 'email' ? (
                <Form.Item
                  name="email"
                  label={t('auth.email')}
                  rules={[
                    { required: true, message: t('auth.pleaseEnterEmail') },
                    { type: 'email', message: t('auth.invalidEmail') },
                  ]}
                >
                  <Input
                    id="forgot-email"
                    name="email"
                    prefix={<MailOutlined className={styles.inputIcon} aria-hidden="true" />}
                    placeholder={t('auth.pleaseEnterEmail')}
                    className={styles.inputField}
                    autoComplete="email"
                  />
                </Form.Item>
              ) : (
                <Form.Item
                  name="phone"
                  label={t('auth.phone')}
                  rules={[
                    { required: true, message: t('auth.pleaseEnterPhone') },
                    { pattern: PHONE_REGEX, message: t('auth.invalidPhone') },
                  ]}
                >
                  <Input
                    id="forgot-phone"
                    name="phone"
                    type="tel"
                    prefix={<PhoneOutlined className={styles.inputIcon} aria-hidden="true" />}
                    placeholder={t('auth.pleaseEnterPhone')}
                    className={styles.inputField}
                    autoComplete="tel"
                  />
                </Form.Item>
              )}

              {/* Step 1 fields: verification code + new password */}
              {currentStep === 1 && (
                <>
                  <Form.Item
                    name="code"
                    label={t('auth.verifyCode')}
                    rules={[
                      { required: true, message: t('auth.pleaseEnterVerifyCode') },
                      { pattern: CODE_REGEX, message: t('auth.verifyCodeDigits') },
                    ]}
                  >
                    <Space.Compact style={{ width: '100%' }}>
                      <Input
                        id="forgot-code"
                        name="code"
                        type="text"
                        inputMode="numeric"
                        prefix={<SafetyCertificateOutlined className={styles.inputIcon} aria-hidden="true" />}
                        placeholder={t('auth.verifyCodePlaceholder')}
                        className={styles.inputField}
                        autoComplete="one-time-code"
                        style={{ borderRadius: '12px 0 0 12px' }}
                      />
                      <Button
                        onClick={handleSendCode}
                        loading={sendingCode}
                        disabled={countdown > 0}
                        className={styles.codeBtn}
                      >
                        {countdown > 0 ? t('auth.retryAfterSeconds', { seconds: countdown }) : t('auth.getVerifyCode')}
                      </Button>
                    </Space.Compact>
                  </Form.Item>

                  <Form.Item
                    name="newPassword"
                    label={t('auth.newPassword')}
                    rules={[
                      { required: true, message: t('auth.pleaseEnterPassword') },
                      { min: 8, message: t('auth.passwordMinLength') },
                    ]}
                  >
                    <Input.Password
                      id="forgot-new-password"
                      name="newPassword"
                      prefix={<LockOutlined className={styles.inputIcon} aria-hidden="true" />}
                      placeholder={t('auth.inputPassword')}
                      className={styles.inputField}
                      autoComplete="new-password"
                    />
                  </Form.Item>
                  <PasswordStrengthBar password={passwordValue} />

                  <Form.Item
                    name="confirmPassword"
                    label={t('auth.confirmPassword')}
                    rules={[
                      { required: true, message: t('auth.pleaseConfirmPassword') },
                    ]}
                  >
                    <Input.Password
                      id="forgot-confirm-password"
                      name="confirmPassword"
                      prefix={<LockOutlined className={styles.inputIcon} aria-hidden="true" />}
                      placeholder={t('auth.pleaseConfirmPassword')}
                      className={styles.inputField}
                      autoComplete="new-password"
                    />
                  </Form.Item>
                </>
              )}

              <Form.Item style={{ marginBottom: 0 }}>
                <Button type="primary" htmlType="submit" loading={loading || sendingCode} block className={styles.submitBtn}>
                  {currentStep === 0 ? t('auth.sendResetCode') : t('auth.resetPassword')}
                </Button>
              </Form.Item>
            </Form>

            <div className={styles.footer}>
              <Link to="/login">
                <ArrowLeftOutlined style={{ marginRight: 4 }} />
                {t('auth.backToLogin')}
              </Link>
            </div>
          </div>
        </Card>
        </motion.div>
      </div>
    </main>
  );
};

export default ForgotPasswordPage;
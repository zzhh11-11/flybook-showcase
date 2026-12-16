import React, { useState, useEffect } from 'react';
import { Card, Form, Input, Button, Typography, message, Checkbox, Segmented } from 'antd';
import { MailOutlined, LockOutlined, PhoneOutlined } from '@ant-design/icons';
import { useNavigate, useLocation, useSearchParams, Link } from 'react-router-dom';
import { motion } from 'framer-motion';
import { useTranslation } from 'react-i18next';
import { motionVariants } from '../theme';
import { login, loginByPhone, sendSmsCode } from '../api/auth';
import { useAuth } from '../contexts/AuthContext';
import PasswordStrengthBar from '../components/PasswordStrengthBar';
import AuthScene from '../components/AuthScene';
import VerificationCodeInput from '../components/VerificationCodeInput';
import { getApiErrorMessage } from '../utils/error';
import type { AuthSuccessResponse } from '../types';
import styles from './LoginPage.module.css';
import { formatPageTitle } from '../hooks/useDocumentTitle';

const { Text } = Typography;

const PHONE_REGEX = /^1[3-9]\d{9}$/;
const CODE_REGEX = /^\d{6}$/;

type LoginMode = 'email' | 'phone';

const LoginPage: React.FC = () => {
  const [loading, setLoading] = useState(false);
  const [passwordValue, setPasswordValue] = useState('');
  const [rememberMe, setRememberMe] = useState(false);
  const [loginMode, setLoginMode] = useState<LoginMode>('email');
  const [sendingCode, setSendingCode] = useState(false);
  const [countdown, setCountdown] = useState(0);
  const [form] = Form.useForm();
  const navigate = useNavigate();
  const location = useLocation();
  const [searchParams] = useSearchParams();
  const { t } = useTranslation();
  const { login: authLogin } = useAuth();

  useEffect(() => {
    document.title = formatPageTitle(t('auth.loginPageTitle'));
  }, [t]);

  useEffect(() => {
    if (searchParams.get('error') !== null) {
      message.error(t('auth.oauthLoginFailed'));
    }
  }, [searchParams, t]);

  useEffect(() => {
    if (countdown > 0) {
      const timer = setTimeout(() => setCountdown(countdown - 1), 1000);
      return () => clearTimeout(timer);
    }
  }, [countdown]);

  const handleSendCode = async () => {
    try {
      await form.validateFields(['phone']);
    } catch {
      return;
    }
    const phone = form.getFieldValue('phone') as string;
    setSendingCode(true);
    try {
      const res = await sendSmsCode(phone, 'LOGIN');
      if (res.code === 200) {
        message.success(t('auth.verifyCodeSentTo', { phone }));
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

  const handleLoginSuccess = (data: AuthSuccessResponse) => {
    authLogin(data);
    message.success(t('auth.loginSuccess'));
    const from = (location.state as { from?: string })?.from || '/';
    navigate(from, { replace: true });
  };

  const onFinish = async (values: { email?: string; password?: string; phone?: string; code?: string }) => {
    setLoading(true);
    try {
      if (loginMode === 'email') {
        const result = await login({ email: values.email!, password: values.password! });
        if (result.code === 200 && result.data) {
          handleLoginSuccess(result.data);
        } else {
          message.error(result.message || t('auth.loginFailed'));
        }
      } else {
        const result = await loginByPhone(values.phone!, values.code!);
        if (result.code === 200 && result.data) {
          handleLoginSuccess(result.data);
        } else {
          message.error(result.message || t('auth.loginFailed'));
        }
      }
    } catch (err) {
      message.error(getApiErrorMessage(err, t('auth.networkError')));
    } finally {
      setLoading(false);
    }
  };

  const modeOptions = [
    { value: 'email', label: t('auth.emailLogin') },
    { value: 'phone', label: t('auth.phoneLogin') },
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
          {/* Card header */}
          <div className={styles.cardHeader}>
            <Link to="/" className={styles.logoMark}><img src="/wing.svg" alt="FlyBook" width="46" height="46" /></Link>
            <h1 className={styles.title}>{t('auth.loginTitle')}</h1>
            <Text className={styles.subtitle}>{t('auth.loginBrand')}</Text>
          </div>

          <div className={styles.cardBody}>
            <Segmented
              options={modeOptions}
              value={loginMode}
              onChange={(value) => {
                setLoginMode(value as LoginMode);
                form.resetFields();
                setPasswordValue('');
              }}
              block
              className={styles.modeSwitch}
            />

            <Form
              form={form}
              name="login-form"
              onFinish={onFinish}
              onValuesChange={(v) => { if ('password' in v) setPasswordValue(v.password); }}
              size="large"
              layout="vertical"
              className={styles.form}
            >
              {loginMode === 'email' ? (
                <>
                  <Form.Item
                    name="email"
                    label={t('auth.email')}
                    rules={[
                      { required: true, message: t('auth.pleaseEnterEmail') },
                      { type: 'email', message: t('auth.invalidEmail') },
                    ]}
                  >
                    <Input
                      id="login-email"
                      name="email"
                      prefix={<MailOutlined className={styles.inputIcon} aria-hidden="true" />}
                      placeholder={t('auth.pleaseEnterEmail')}
                      className={styles.inputField}
                      autoComplete="email"
                    />
                  </Form.Item>

                  <Form.Item
                    name="password"
                    label={t('auth.password')}
                    rules={[{ required: true, message: t('auth.pleaseEnterPassword') }]}
                  >
                    <Input.Password
                      id="login-password"
                      name="password"
                      prefix={<LockOutlined className={styles.inputIcon} aria-hidden="true" />}
                      placeholder={t('auth.pleaseEnterPassword')}
                      className={styles.inputField}
                      autoComplete="current-password"
                    />
                  </Form.Item>
                  <PasswordStrengthBar password={passwordValue} />

                  <Form.Item style={{ marginBottom: 8 }}>
                    <Checkbox checked={rememberMe} onChange={(e) => setRememberMe(e.target.checked)}>
                      {t('auth.rememberMe')}
                    </Checkbox>
                    <Link to="/forgot-password" style={{ float: 'right', fontSize: 14, color: 'var(--fb-tide)', lineHeight: '22px' }}>
                      {t('auth.forgotPassword')}
                    </Link>
                  </Form.Item>
                </>
              ) : (
                <>
                  <Form.Item
                    name="phone"
                    label={t('auth.phone')}
                    rules={[
                      { required: true, message: t('auth.pleaseEnterPhone') },
                      { pattern: PHONE_REGEX, message: t('auth.invalidPhone') },
                    ]}
                  >
                    <Input
                      id="login-phone"
                      name="phone"
                      type="tel"
                      prefix={<PhoneOutlined className={styles.inputIcon} aria-hidden="true" />}
                      placeholder={t('auth.pleaseEnterPhone')}
                      className={styles.inputField}
                      autoComplete="tel"
                    />
                  </Form.Item>

                  <Form.Item
                    name="code"
                    label={t('auth.phoneVerifyCode')}
                    rules={[
                      { required: true, message: t('auth.pleaseEnterPhoneVerifyCode') },
                      { pattern: CODE_REGEX, message: t('auth.verifyCodeDigits') },
                    ]}
                  >
                    <VerificationCodeInput
                      id="login-phone-code"
                      name="code"
                      placeholder={t('auth.verifyCodePlaceholder')}
                      onSend={handleSendCode}
                      sending={sendingCode}
                      countdown={countdown}
                      sendLabel={t('auth.getVerifyCode')}
                      retryLabel={t('auth.retryAfterSeconds', { seconds: countdown })}
                      inputMode="numeric"
                      inputClassName={styles.inputField}
                      buttonClassName={styles.codeBtn}
                    />
                  </Form.Item>
                </>
              )}

              <Form.Item style={{ marginBottom: 0 }}>
                <Button type="primary" htmlType="submit" loading={loading} block className={styles.submitBtn}>
                  {t('auth.login')}
                </Button>
              </Form.Item>
            </Form>

            <div className={styles.footer}>
              <Text>{t('auth.noAccount')} <Link to="/register">{t('auth.goRegister')}</Link></Text>
            </div>
          </div>
        </Card>
        </motion.div>
      </div>
    </main>
  );
};

export default LoginPage;

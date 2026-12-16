import React, { useState, useEffect } from 'react';
import { Card, Typography, Form, Input, Button, message, Divider, Segmented } from 'antd';
import { MailOutlined, LockOutlined, UserOutlined, PhoneOutlined, IdcardOutlined } from '@ant-design/icons';
import { Link, useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { motion } from 'framer-motion';
import { motionVariants } from '../theme';
import { register, sendVerifyCode, sendSmsCode } from '../api/auth';
import AuthScene from '../components/AuthScene';
import VerificationCodeInput from '../components/VerificationCodeInput';
import type { RegisterData } from '../api/auth';
import { useAuth } from '../contexts/AuthContext';
import type { AuthSuccessResponse } from '../types';
import { getApiErrorMessage } from '../utils/error';
import styles from './RegisterPage.module.css';
import { formatPageTitle } from '../hooks/useDocumentTitle';

const { Text } = Typography;

const PHONE_REGEX = /^1[3-9]\d{9}$/;
const CODE_REGEX = /^\d{6}$/;
// 与后端 RegisterRequest.username 的校验保持一致，避免提交后才报错
const USERNAME_REGEX = /^[a-zA-Z0-9_]{3,50}$/;

type RegisterMode = 'email' | 'phone';

const RegisterPage: React.FC = () => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { login: authLogin } = useAuth();
  const [loading, setLoading] = useState(false);
  const [sendingCode, setSendingCode] = useState(false);
  const [countdown, setCountdown] = useState(0);
  const [registerMode, setRegisterMode] = useState<RegisterMode>('email');
  const [form] = Form.useForm();

  useEffect(() => { document.title = formatPageTitle(t('auth.registerPageTitle')); }, []);

  useEffect(() => {
    if (countdown > 0) { const timer = setTimeout(() => setCountdown(countdown - 1), 1000); return () => clearTimeout(timer); }
  }, [countdown]);

  const startCountdown = () => setCountdown(60);

  const handleSendEmailCode = async () => {
    const email = form.getFieldValue('email');
    if (!email) { message.warning(t('auth.verifyCodeRequired')); return; }
    setSendingCode(true);
    try {
      const res = await sendVerifyCode(email);
      if (res.code === 200) {
        message.success(t('auth.verifyCodeSent'));
        startCountdown();
      } else { message.error(res.message || t('auth.sendFailed')); }
    } catch { message.error(t('auth.sendFailed')); }
    finally { setSendingCode(false); }
  };

  const handleSendPhoneCode = async () => {
    try {
      await form.validateFields(['phone']);
    } catch { return; }
    const phone = form.getFieldValue('phone') as string;
    setSendingCode(true);
    try {
      const res = await sendSmsCode(phone, 'REGISTER');
      if (res.code === 200) {
        message.success(t('auth.verifyCodeSentTo', { phone }));
        startCountdown();
      } else { message.error(res.message || t('auth.sendFailedRetry')); }
    } catch (err) { message.error(getApiErrorMessage(err, t('auth.sendFailedRetry'))); }
    finally { setSendingCode(false); }
  };

  interface RegisterFormValues extends RegisterData {
    confirmPassword: string;
  }

  const handleRegister = async (values: RegisterFormValues) => {
    if (values.password !== values.confirmPassword) {
      message.error(t('auth.passwordMismatch')); return;
    }

    const payload: RegisterData = {
      username: values.username,
      password: values.password,
      realName: values.realName,
      idCard: values.idCard,
    };

    if (registerMode === 'email') {
      payload.email = values.email;
      payload.verifyCode = values.verifyCode;
      if (values.phone) payload.phone = values.phone;
    } else {
      payload.phone = values.phone;
      payload.phoneVerifyCode = values.phoneVerifyCode;
    }

    setLoading(true);
    try {
      const res = await register(payload);
      if (res.code === 200 && res.data) {
        message.success(t('auth.registerSuccess'));
        authLogin(res.data as AuthSuccessResponse);
        navigate('/', { replace: true });
      } else { message.error(res.message || t('auth.registerFailed')); }
    } catch (err) {
      message.error(getApiErrorMessage(err, t('auth.registerNetworkError')));
    }
    finally { setLoading(false); }
  };

  const handleModeChange = (value: RegisterMode) => {
    setRegisterMode(value);
    if (value === 'email') {
      form.setFieldsValue({ phone: '', phoneVerifyCode: '' });
    } else {
      form.setFieldsValue({ email: '', verifyCode: '' });
    }
  };

  const modeOptions = [
    { value: 'email', label: t('auth.emailRegister') },
    { value: 'phone', label: t('auth.phoneRegister') },
  ];

  return (
    <main className={styles.container}>
      {/* 左侧：夜航·航空图品牌场景（<900px 隐藏） */}
      <AuthScene titleKey="auth.sceneTitleRegister" />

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
            <Link to="/" className={styles.logoMark}><img src="/wing.svg" alt="FlyBook" width="46" height="46" /></Link>
            <h1 className={styles.title}>{t('auth.registerTitle')}</h1>
            <Text className={styles.subtitle}>{t('auth.registerBrand')}</Text>
          </div>

          <div className={styles.cardBody}>
            <Segmented
              options={modeOptions}
              value={registerMode}
              onChange={(value) => handleModeChange(value as RegisterMode)}
              block
              className={styles.modeSwitch}
            />

            <Form form={form} layout="vertical" onFinish={handleRegister} size="large" className={styles.form}>
              <Form.Item name="username" label={t('auth.username')} rules={[{ required: true, message: t('auth.pleaseEnterUsername') }, { pattern: USERNAME_REGEX, message: t('auth.usernameInvalid') }]}>
                <Input id="register-username" name="username" prefix={<UserOutlined className={styles.inputIcon} aria-hidden="true" />} placeholder={t('auth.pleaseEnterUsername')} className={styles.inputField} autoComplete="username" />
              </Form.Item>

              {registerMode === 'email' ? (
                <>
                  <Form.Item name="email" label={t('auth.email')} rules={[{ required: true, type: 'email', message: t('auth.invalidEmail') }]}>
                    <Input id="register-email" name="email" prefix={<MailOutlined className={styles.inputIcon} aria-hidden="true" />} placeholder={t('auth.pleaseEnterEmail')} className={styles.inputField} autoComplete="email" />
                  </Form.Item>

                  <Form.Item name="verifyCode" label={t('auth.verifyCode')} rules={[{ required: true, message: t('auth.pleaseEnterVerifyCode') }]}>
                    <VerificationCodeInput
                      id="register-verify-code"
                      name="verifyCode"
                      placeholder={t('auth.verifyCodePlaceholder')}
                      onSend={handleSendEmailCode}
                      sending={sendingCode}
                      countdown={countdown}
                      sendLabel={t('auth.getVerifyCode')}
                      retryLabel={t('auth.retryAfterSeconds', { seconds: countdown })}
                      inputClassName={styles.inputField}
                      buttonClassName={styles.codeBtn}
                    />
                  </Form.Item>
                </>
              ) : (
                <>
                  <Form.Item name="phone" label={t('auth.phone')} rules={[{ required: true, message: t('auth.pleaseEnterPhone') }, { pattern: PHONE_REGEX, message: t('auth.invalidPhone') }]}>
                    <Input id="register-phone" name="phone" type="tel" prefix={<PhoneOutlined className={styles.inputIcon} aria-hidden="true" />} placeholder={t('auth.pleaseEnterPhone')} className={styles.inputField} autoComplete="tel" />
                  </Form.Item>

                  <Form.Item name="phoneVerifyCode" label={t('auth.phoneVerifyCode')} rules={[{ required: true, message: t('auth.pleaseEnterPhoneVerifyCode') }, { pattern: CODE_REGEX, message: t('auth.verifyCodeDigits') }]}>
                    <VerificationCodeInput
                      id="register-phone-verify-code"
                      name="phoneVerifyCode"
                      placeholder={t('auth.verifyCodePlaceholder')}
                      onSend={handleSendPhoneCode}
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

              <Form.Item name="password" label={t('auth.password')} rules={[{ required: true, min: 8, message: t('auth.passwordMinLength') }]}>
                <Input.Password id="register-password" name="password" prefix={<LockOutlined className={styles.inputIcon} aria-hidden="true" />} placeholder={t('auth.inputPassword')} className={styles.inputField} autoComplete="new-password" />
              </Form.Item>

              <Form.Item name="confirmPassword" label={t('auth.confirmPassword')} rules={[{ required: true, message: t('auth.pleaseConfirmPassword') }, ({ getFieldValue }) => ({
                validator(_, value) {
                  if (!value || getFieldValue('password') === value) {
                    return Promise.resolve();
                  }
                  return Promise.reject(new Error(t('auth.passwordMismatch')));
                },
              })]}>
                <Input.Password id="register-confirm-password" name="confirmPassword" prefix={<LockOutlined className={styles.inputIcon} aria-hidden="true" />} placeholder={t('auth.pleaseConfirmPassword')} className={styles.inputField} autoComplete="new-password" />
              </Form.Item>

              <Divider plain className={styles.divider}>{t('auth.moreInfo')}</Divider>

              <Form.Item name="realName" label={t('auth.realName')}>
                <Input id="register-real-name" name="realName" prefix={<UserOutlined className={styles.inputIcon} aria-hidden="true" />} placeholder={t('auth.pleaseEnterRealName', { defaultValue: '请输入真实姓名' })} className={styles.inputField} autoComplete="name" />
              </Form.Item>

              {registerMode === 'email' && (
                <Form.Item name="phone" label={t('auth.phone')}>
                  <Input id="register-phone-optional" name="phone" type="tel" prefix={<PhoneOutlined className={styles.inputIcon} aria-hidden="true" />} placeholder={t('profile.pleaseEnterPhone')} className={styles.inputField} autoComplete="tel" />
                </Form.Item>
              )}

              <Form.Item name="idCard" label={t('auth.idCard')}>
                <Input id="register-id-card" name="idCard" prefix={<IdcardOutlined className={styles.inputIcon} aria-hidden="true" />} placeholder={t('profile.pleaseEnterIdCard')} className={styles.inputField} autoComplete="off" />
              </Form.Item>

              <Form.Item style={{ marginTop: 24, marginBottom: 0 }}>
                <Button type="primary" htmlType="submit" loading={loading} block className={styles.submitBtn}>
                  {t('auth.register')}
                </Button>
              </Form.Item>
            </Form>

            <div className={styles.footer}>
              <Text>{t('auth.hasAccount')} <Link to="/login">{t('auth.goLogin')}</Link></Text>
            </div>
          </div>
        </Card>
        </motion.div>
      </div>
    </main>
  );
};

export default RegisterPage;

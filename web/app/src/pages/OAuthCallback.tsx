import React, { useEffect, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { message } from 'antd';
import { useTranslation } from 'react-i18next';
import { useAuth } from '../contexts/AuthContext';
import { wechatCallback, getCurrentUser } from '../api/auth';
import { logger } from '../utils/logger';
import LoadingSpinner from '../components/LoadingSpinner';
import { formatPageTitle } from '../hooks/useDocumentTitle';

/**
 * OAuth callback page.
 *
 * With the migration to HttpOnly cookies, the backend sets authentication
 * cookies directly for GitHub OAuth and returns public user info (or sets
 * cookies) for WeChat OAuth. This page verifies the resulting session and
 * updates the frontend auth state.
 */
const OAuthCallback: React.FC = () => {
  const [searchParams] = useSearchParams();
  const navigate = useNavigate();
  const { login } = useAuth();
  const { t } = useTranslation();
  const [status, setStatus] = useState(t('oauth.loggingIn'));

  useEffect(() => {
    document.title = formatPageTitle(t('oauth.loggingIn'));
  }, [t]);

  useEffect(() => {
    const code = searchParams.get('code');
    const provider = searchParams.get('provider');

    async function handleWechat(code: string) {
      setStatus(t('oauth.exchangingWechat'));
      try {
        const r = await wechatCallback(code);
        if (r.code === 200 && r.data) {
          login(r.data);
          navigate('/');
        } else {
          logger.warn('WeChat OAuth callback failed', { code: r.code, message: r.message });
          setStatus(t('oauth.wechatLoginFailedRedirect'));
          message.error(r.message || t('oauth.wechatLoginFailed'));
          setTimeout(() => navigate('/login'), 1500);
        }
      } catch (err) {
        logger.error('WeChat OAuth network error', err instanceof Error ? err : new Error(String(err)));
        setStatus(t('oauth.wechatLoginFailedRedirect'));
        message.error(t('oauth.wechatNetworkError'));
        setTimeout(() => navigate('/login'), 1500);
      }
    }

    async function restoreSession() {
      try {
        const r = await getCurrentUser();
        if (r.code === 200 && r.data) {
          login(r.data);
          setStatus(t('oauth.loginSuccessRedirect'));
          setTimeout(() => navigate('/'), 800);
          return;
        }
      } catch (err) {
        logger.warn('OAuth callback session restore failed', { error: err instanceof Error ? err.message : String(err) });
      }
      setStatus(t('oauth.noAuthDataRedirect'));
      setTimeout(() => navigate('/login'), 1500);
    }

    if (code && provider === 'wechat') {
      handleWechat(code);
    } else {
      // GitHub OAuth and any other backend-redirected flows arrive here with
      // HttpOnly cookies already set; verify the session and redirect.
      restoreSession();
    }
  }, [navigate, searchParams, login, t]);

  return <LoadingSpinner tip={status} fullscreen />;
};

export default OAuthCallback;
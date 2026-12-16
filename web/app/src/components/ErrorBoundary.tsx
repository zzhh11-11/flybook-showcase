import React from 'react';
import { Result, Button } from 'antd';
import { useTranslation } from 'react-i18next';
import { STORAGE_KEYS } from '../constants/storage';
import { logger } from '../utils/logger';

interface Props {
  children: React.ReactNode;
}

interface State {
  hasError: boolean;
  error: Error | null;
}

/**
 * Global React Error Boundary.
 *
 * Catches unhandled render-phase errors (e.g., `null.toString()`,
 * `dayjs(undefined).format(...)`, data shape mismatches) and displays
 * a friendly fallback page instead of a white screen.
 *
 * Does NOT catch:
 * - Event handler errors (use try/catch there)
 * - Async / Promise errors (use .catch() or error boundaries in Suspense)
 * - Errors thrown in the error boundary itself
 */
class ErrorBoundary extends React.Component<Props, State> {
  constructor(props: Props) {
    super(props);
    this.state = { hasError: false, error: null };
  }

  static getDerivedStateFromError(error: Error): State {
    return { hasError: true, error };
  }

  componentDidCatch(error: Error, info: React.ErrorInfo) {
    // Log to structured logger; in production, sends to error tracking service
    logger.error('Uncaught render error', error, {
      componentStack: info.componentStack,
    });
  }

  handleReload = () => {
    // Clear potentially corrupted state and reload.
    // Preserve auth credentials and preferences —a render error in one
    // component should not log the user out or reset their settings.
    const PRESERVE = new Set<string>([
      STORAGE_KEYS.USER_ID,
      STORAGE_KEYS.ROLE,
      STORAGE_KEYS.USERNAME,
      STORAGE_KEYS.MEMBER_LEVEL,
      STORAGE_KEYS.MILES,
      STORAGE_KEYS.AVATAR_URL,
      STORAGE_KEYS.LANGUAGE,
      STORAGE_KEYS.THEME,
    ]);
    try {
      Object.values(STORAGE_KEYS).forEach((key) => {
        if (!PRESERVE.has(key)) {
          localStorage.removeItem(key);
        }
      });
    } catch {
      // localStorage may be unavailable
    }
    window.location.reload();
  };

  handleGoHome = () => {
    this.setState({ hasError: false, error: null });
    window.location.href = '/';
  };

  render() {
    if (this.state.hasError) {
      return <ErrorFallback onReload={this.handleReload} onGoHome={this.handleGoHome} />;
    }

    return this.props.children;
  }
}

/** Fallback UI rendered when a render error is caught. */
const ErrorFallback: React.FC<{ onReload: () => void; onGoHome: () => void }> = ({
  onReload,
  onGoHome,
}) => {
  const { t } = useTranslation();

  return (
    <div
      style={{
        display: 'flex',
        justifyContent: 'center',
        alignItems: 'center',
        minHeight: '60vh',
        padding: 24,
      }}
    >
      <Result
        status="error"
        title={t('common.errorBoundaryTitle') || 'Something went wrong'}
        subTitle={
          t('common.errorBoundaryDesc') ||
          'An unexpected error occurred. Please try reloading the page.'
        }
        extra={[
          <Button type="primary" key="reload" onClick={onReload}>
            {t('common.reloadPage') || 'Reload Page'}
          </Button>,
          <Button key="home" onClick={onGoHome}>
            {t('common.backToHome') || 'Back to Home'}
          </Button>,
        ]}
      />
    </div>
  );
};

export default ErrorBoundary;

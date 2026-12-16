import React from 'react';
import { Button, Space } from 'antd';
import { FrownOutlined, ReloadOutlined, ArrowLeftOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import styles from './ErrorState.module.css';

interface ErrorStateProps {
  title?: string;
  description?: string;
  onRetry?: () => void;
  onBack?: () => void;
  retryText?: string;
  backText?: string;
}

const ErrorState: React.FC<ErrorStateProps> = ({
  title,
  description,
  onRetry,
  onBack,
  retryText,
  backText,
}) => {
  const { t } = useTranslation();
  return (
    <div className={styles.container} role="alert" aria-live="assertive">
      <div className={styles.icon} aria-hidden="true"><FrownOutlined /></div>
      {title && <h3 className={styles.title}>{title}</h3>}
      {description && <p className={styles.description}>{description}</p>}
      <Space className={styles.actions}>
        {onRetry && (
          <Button type="primary" icon={<ReloadOutlined />} onClick={onRetry}>
            {retryText || t('common.retry', { defaultValue: '重试' })}
          </Button>
        )}
        {onBack && (
          <Button icon={<ArrowLeftOutlined />} onClick={onBack}>
            {backText || t('common.back', { defaultValue: '返回' })}
          </Button>
        )}
      </Space>
    </div>
  );
};

export default ErrorState;

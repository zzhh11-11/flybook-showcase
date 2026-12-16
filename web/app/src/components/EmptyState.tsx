import React from 'react';
import { Button, Space } from 'antd';
import { InboxOutlined } from '@ant-design/icons';
import { motion } from 'framer-motion';
import styles from './EmptyState.module.css';

interface EmptyStateProps {
  icon?: React.ReactNode;
  title?: string;
  description?: string;
  actionText?: string;
  onAction?: () => void;
  secondaryActionText?: string;
  onSecondaryAction?: () => void;
}

const EmptyState: React.FC<EmptyStateProps> = ({
  icon = <InboxOutlined />,
  title,
  description,
  actionText,
  onAction,
  secondaryActionText,
  onSecondaryAction,
}) => (
  <motion.div
    className={styles.container}
    role="status"
    aria-live="polite"
    data-testid="empty-state"
    initial={{ opacity: 0, y: 12 }}
    animate={{ opacity: 1, y: 0 }}
    transition={{ duration: 0.4 }}
  >
    <div className={styles.icon} aria-hidden="true">{icon}</div>
    {title && <h3 className={styles.title}>{title}</h3>}
    {description && <p className={styles.description}>{description}</p>}
    {(actionText || secondaryActionText) && (
      <Space wrap>
        {actionText && onAction && (
          <Button type="primary" onClick={onAction}>{actionText}</Button>
        )}
        {secondaryActionText && onSecondaryAction && (
          <Button onClick={onSecondaryAction}>{secondaryActionText}</Button>
        )}
      </Space>
    )}
  </motion.div>
);

export default EmptyState;

import React from 'react';
import { Skeleton, Space, Card } from 'antd';
import { useTranslation } from 'react-i18next';
import styles from './ListSkeleton.module.css';

interface ListSkeletonProps {
  rows?: number;
  columns?: number;
  showHeader?: boolean;
}

const ListSkeleton: React.FC<ListSkeletonProps> = ({ rows = 5, columns = 1, showHeader = true }) => {
  const { t } = useTranslation();
  return (
    <div className={styles.container} role="status" aria-busy="true" aria-label={t('common.loading', { defaultValue: '加载中' })}>
      {showHeader && (
        <div className={styles.header}>
          <Skeleton.Input active size="small" style={{ width: 160 }} />
          <Skeleton.Input active size="small" style={{ width: 100 }} />
        </div>
      )}
      <Space direction="vertical" style={{ width: '100%' }} size="middle">
        {Array.from({ length: rows }).map((_, i) => (
          <Card key={i} className={styles.card} size="small">
            <Skeleton active avatar={false} paragraph={{ rows: columns > 1 ? 2 : 1 }} title={{ width: '40%' }} />
          </Card>
        ))}
      </Space>
    </div>
  );
};

export default ListSkeleton;

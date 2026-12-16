import React from 'react';
import { Switch, Button, Tag, Space } from 'antd';
import { SwapOutlined, BarChartOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';

interface CompareToolbarProps {
  compareMode: boolean;
  onToggleCompareMode: (val: boolean) => void;
  compareCount: number;
  onOpenCompare: () => void;
}

const CompareToolbar: React.FC<CompareToolbarProps> = ({ compareMode, onToggleCompareMode, compareCount, onOpenCompare }) => {
  const { t } = useTranslation();
  return (
    <Space wrap size={12} style={{ marginLeft: 'auto' }}>
      {compareMode && (
        <Tag color={compareCount >= 2 ? 'blue' : 'default'} icon={<SwapOutlined />}>
          {t('compare.selected', { count: compareCount, defaultValue: `已选 ${compareCount} 个` })}
        </Tag>
      )}
      <Space size={4}>
        <span style={{ fontSize: 13, color: '#64748B' }}>{t('compare.mode', { defaultValue: '对比模式' })}</span>
        <Switch size="small" checked={compareMode} onChange={onToggleCompareMode} aria-label={t('compare.mode', { defaultValue: '对比模式' })} />
      </Space>
      {compareMode && <Button
        type="primary"
        size="small"
        icon={<BarChartOutlined />}
        disabled={compareCount < 2}
        onClick={onOpenCompare}
      >
        {t('compare.start', { defaultValue: '开始对比' })}{compareCount >= 2 ? ` (${compareCount})` : ''}
      </Button>}
    </Space>
  );
};

export default CompareToolbar;

import React from 'react';
import { Card, Skeleton, Tooltip, Typography } from 'antd';
import { motion } from 'framer-motion';
import AnimatedNumber from './AnimatedNumber';
import styles from './RealtimeKpiCard.module.css';

const { Text } = Typography;

export interface RealtimeKpiCardProps {
  title: string;
  value: number;
  icon: React.ReactNode;
  /** Color theme for the card. */
  color?: 'blue' | 'green' | 'amber' | 'red' | 'purple' | 'cyan';
  /** Optional formatter. */
  format?: (n: number) => string;
  /** Direction considered positive (affects delta coloring). */
  betterDirection?: 'up' | 'down';
  /** Optional caption shown below the value. */
  caption?: string;
  /** Tooltip text for the title. */
  tooltip?: string;
  /** Whether the data is still loading. */
  loading?: boolean;
  /** Show a pulse animation when value changes (default true). */
  pulseOnChange?: boolean;
}

const COLOR_CLASS: Record<NonNullable<RealtimeKpiCardProps['color']>, string> = {
  blue: styles.colorBlue,
  green: styles.colorGreen,
  amber: styles.colorAmber,
  red: styles.colorRed,
  purple: styles.colorPurple,
  cyan: styles.colorCyan,
};

const ICON_BG: Record<NonNullable<RealtimeKpiCardProps['color']>, string> = {
  blue: styles.iconBlue,
  green: styles.iconGreen,
  amber: styles.iconAmber,
  red: styles.iconRed,
  purple: styles.iconPurple,
  cyan: styles.iconCyan,
};

const RealtimeKpiCard: React.FC<RealtimeKpiCardProps> = ({
  title,
  value,
  icon,
  color = 'blue',
  format,
  betterDirection = 'up',
  caption,
  tooltip,
  loading = false,
  pulseOnChange = true,
}) => {
  const titleNode = (
    <Text className={styles.title}>{title}</Text>
  );

  return (
    <Card className={`${styles.card} ${COLOR_CLASS[color]}`} variant="borderless">
      {loading ? (
        <Skeleton active paragraph={{ rows: 1 }} title={false} />
      ) : (
        <div className={styles.content}>
          <div className={styles.header}>
            {tooltip ? <Tooltip title={tooltip}>{titleNode}</Tooltip> : titleNode}
            <motion.div
              className={`${styles.iconCircle} ${ICON_BG[color]}`}
              whileHover={{ rotate: 6, scale: 1.05 }}
              transition={{ type: 'spring', stiffness: 300, damping: 20 }}
            >
              {icon}
            </motion.div>
          </div>
          <div className={styles.valueBlock}>
            <AnimatedNumber
              value={value}
              format={format}
              betterDirection={betterDirection}
              showChangeIndicator
            />
          </div>
          {caption && (
            <Text type="secondary" className={styles.caption}>
              {caption}
            </Text>
          )}
        </div>
      )}
      {pulseOnChange && <PulseRing key={value} />}
    </Card>
  );
};

const PulseRing: React.FC = () => (
  <motion.span
    className={styles.pulseRing}
    initial={{ scale: 0.95, opacity: 0.5 }}
    animate={{ scale: 1.4, opacity: 0 }}
    transition={{ duration: 0.7, ease: 'easeOut' }}
    key={Math.random()}
  />
);

export default RealtimeKpiCard;

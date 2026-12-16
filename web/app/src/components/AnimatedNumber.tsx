import React from 'react';
import { ArrowDownOutlined, ArrowUpOutlined, MinusOutlined } from '@ant-design/icons';
import { motion, AnimatePresence } from 'framer-motion';
import { useValueChange, ChangeDirection } from '../hooks/useValueChange';
import styles from './AnimatedNumber.module.css';

export interface AnimatedNumberProps {
  value: number;
  /** Optional formatter (e.g. currency). */
  format?: (n: number) => string;
  /** Direction considered "good" for highlighting. */
  betterDirection?: 'up' | 'down';
  /** Animation duration for value transitions in ms. */
  durationMs?: number;
  /** Show the up/down indicator on change. */
  showChangeIndicator?: boolean;
  /** Additional className for the wrapper. */
  className?: string;
  /** Style for the value text. */
  style?: React.CSSProperties;
}

const DIRECTION_ICON: Record<ChangeDirection, React.ReactNode> = {
  up: <ArrowUpOutlined />,
  down: <ArrowDownOutlined />,
  same: <MinusOutlined />,
};

const AnimatedNumber: React.FC<AnimatedNumberProps> = ({
  value,
  format,
  betterDirection = 'up',
  durationMs = 600,
  showChangeIndicator = true,
  className,
  style,
}) => {
  const { direction, isPositive, changeId, previous } = useValueChange(value, {
    betterDirection,
    durationMs,
  });

  const formatted = format ? format(value) : value.toLocaleString();
  const directionClass =
    direction === 'same'
      ? ''
      : isPositive
      ? styles.deltaPositive
      : styles.deltaNegative;

  return (
    <span className={`${styles.wrapper} ${className || ''}`} style={style}>
      <AnimatePresence mode="popLayout" initial={false}>
        <motion.span
          key={changeId}
          initial={{ opacity: 0, y: 8, scale: 0.96 }}
          animate={{ opacity: 1, y: 0, scale: 1 }}
          exit={{ opacity: 0, y: -8, scale: 0.98 }}
          transition={{ duration: 0.25, ease: 'easeOut' }}
          className={styles.valueText}
        >
          {formatted}
        </motion.span>
      </AnimatePresence>

      {showChangeIndicator && (
        <AnimatePresence>
          {direction !== 'same' && (
            <motion.span
              key={`${changeId}-indicator`}
              initial={{ opacity: 0, x: -6, scale: 0.8 }}
              animate={{ opacity: 1, x: 0, scale: 1 }}
              exit={{ opacity: 0, x: 4, scale: 0.8 }}
              transition={{ duration: 0.25, ease: 'easeOut' }}
              className={`${styles.indicator} ${directionClass}`}
            >
              {DIRECTION_ICON[direction]}
              <span className={styles.deltaText}>
                {previous !== null ? Math.abs(value - previous).toLocaleString() : ''}
              </span>
            </motion.span>
          )}
        </AnimatePresence>
      )}
    </span>
  );
};

export default AnimatedNumber;

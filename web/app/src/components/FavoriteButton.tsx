import React, { useCallback, useState } from 'react';
import { Button, Tooltip, message } from 'antd';
import { useTranslation } from 'react-i18next';
import { HeartFilled, HeartOutlined } from '@ant-design/icons';
import { motion, AnimatePresence } from 'framer-motion';
import { useFavorites } from '../hooks/useFavorites';
import type { FlightVO } from '../types';
import type { FavoriteItem } from '../utils/favorites';
import styles from './FavoriteButton.module.css';

export interface FavoriteButtonProps {
  /** The flight to favorite/unfavorite. */
  flight: Pick<FlightVO, 'id' | 'flightNo' | 'airlineName' | 'departureCity' | 'arrivalCity' | 'departureTime' | 'arrivalTime' | 'durationMinutes' | 'economyPrice' | 'businessPrice' | 'firstPrice' | 'isDirect' | 'aircraftType' | 'punctualityRate' | 'luggageAllowance' | 'economySeats' | 'businessSeats' | 'firstSeats' | 'departureAirportName' | 'arrivalAirportName'> & { airlineCode?: string; departureAirportCode?: string; arrivalAirportCode?: string };
  /** Size variant. */
  size?: 'small' | 'middle';
  /** Show a label text beside the icon. */
  showLabel?: boolean;
  /** Class name for the wrapper. */
  className?: string;
}

const SNAPSHOT_FIELDS: (keyof FavoriteItem['snapshot'])[] = [
  'flightNo', 'airlineName', 'airlineCode', 'departureCity', 'arrivalCity',
  'departureTime', 'arrivalTime', 'durationMinutes', 'economyPrice',
  'businessPrice', 'firstPrice', 'isDirect', 'aircraftType',
  'punctualityRate', 'luggageAllowance', 'economySeats',
  'businessSeats', 'firstSeats',
  'departureAirportCode', 'arrivalAirportCode',
  'departureAirportName', 'arrivalAirportName',
];

const FavoriteButton: React.FC<FavoriteButtonProps> = ({
  flight,
  size = 'middle',
  showLabel = false,
  className,
}) => {
  const { isFavorited, toggle } = useFavorites();
  const { t } = useTranslation();
  const [loading, setLoading] = useState(false);
  const favorited = isFavorited(flight.id);

  const handleToggle = useCallback(
    async (e: React.MouseEvent) => {
      e.stopPropagation();
      e.preventDefault();
      if (loading) return;
      setLoading(true);
      try {
        // Build snapshot from the same fields defined in favorites.ts
        const snapshot = SNAPSHOT_FIELDS.reduce(
          (acc, key) => {
            const val = flight[key];
            if (val !== undefined) {
              (acc as Record<string, unknown>)[key] = val;
            }
            return acc;
          },
          {} as FavoriteItem['snapshot'],
        );
        toggle(flight.id, snapshot);
        message.success(
          favorited
            ? t('favorites.removeSuccess', { defaultValue: '已取消收藏' })
            : t('favorites.addSuccess', { defaultValue: '已收藏该航班' }),
        );
      } finally {
        setLoading(false);
      }
    },
    [flight, favorited, toggle, loading],
  );

  const iconSize = size === 'small' ? 14 : 16;
  const btnType = favorited ? 'primary' : 'text';

  return (
    <Tooltip title={favorited ? t('favorites.unfavorite', { defaultValue: '取消收藏' }) : t('favorites.favoriteFlight', { defaultValue: '收藏航班' })}>
      <Button
        type={btnType}
        size={size}
        loading={loading}
        onClick={handleToggle}
        className={`${styles.btn} ${favorited ? styles.active : ''} ${className || ''}`}
        aria-label={favorited ? t('favorites.unfavoriteAria', { flightNo: flight.flightNo, defaultValue: `取消收藏 ${flight.flightNo}` }) : t('favorites.favoriteAria', { flightNo: flight.flightNo, defaultValue: `收藏 ${flight.flightNo}` })}
        aria-pressed={favorited}
      >
        <AnimatePresence mode="wait" initial={false}>
          <motion.span
            key={favorited ? 'filled' : 'outlined'}
            initial={{ scale: 0.6, opacity: 0 }}
            animate={{ scale: 1, opacity: 1 }}
            exit={{ scale: 0.6, opacity: 0 }}
            transition={{ duration: 0.18, ease: 'easeOut' }}
            style={{ display: 'inline-flex', fontSize: iconSize }}
            aria-hidden="true"
          >
            {favorited ? (
              <HeartFilled style={{ color: '#EF4444' }} />
            ) : (
              <HeartOutlined style={{ color: '#64748B' }} />
            )}
          </motion.span>
        </AnimatePresence>
        {showLabel && (
          <span className={styles.label}>
            {favorited ? t('favorites.favoritedLabel', { defaultValue: '已收藏' }) : t('favorites.favoriteLabel', { defaultValue: '收藏' })}
          </span>
        )}
      </Button>
    </Tooltip>
  );
};

export default FavoriteButton;

import React, { useState, useEffect, useCallback } from 'react';
import { Typography, Button, Space, Row, Col, Modal, message } from 'antd';
import { HeartFilled, DeleteOutlined, SearchOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import dayjs from 'dayjs';
import { motion, AnimatePresence } from 'framer-motion';
import { useTranslation } from 'react-i18next';
import { useFavorites } from '../hooks/useFavorites';
import type { FlightVO } from '../types';
import { motionVariants } from '../theme';
import FlightCard from '../components/FlightCard';
import EmptyState from '../components/EmptyState';
import styles from './FavoritesPage.module.css';
import { formatPageTitle } from '../hooks/useDocumentTitle';

const { Title, Text } = Typography;

const FavoritesPage: React.FC = () => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { favorites, count, remove, clear } = useFavorites();
  const [confirmClear, setConfirmClear] = useState(false);

  useEffect(() => {
    document.title = formatPageTitle(t('favorites.pageTitle'));
  }, [t]);

  const formatTimeAgo = useCallback((ts: number): string => {
    const diff = Date.now() - ts;
    if (diff < 0 || diff < 60_000) return t('common.timeAgo.justNow');
    if (diff < 3_600_000) return t('common.timeAgo.minutesAgo', { count: Math.floor(diff / 60_000) });
    if (diff < 86_400_000) return t('common.timeAgo.hoursAgo', { count: Math.floor(diff / 3_600_000) });
    return t('common.timeAgo.daysAgo', { count: Math.floor(diff / 86_400_000) });
  }, [t]);

  const handleClearAll = useCallback(() => {
    clear();
    setConfirmClear(false);
    message.success(t('favorites.clearedSuccess'));
  }, [clear, t]);

  const handleRemove = useCallback(
    (flightId: number) => {
      remove(flightId);
      message.success(t('favorites.removedSuccess'));
    },
    [remove, t],
  );

  return (
    <div className={styles.page}>
      <div className={styles.header}>
        <div className={styles.headerLeft}>
          <Title level={3} className={styles.title}>
            <HeartFilled style={{ color: '#EF4444', marginRight: 8 }} />
            {t('favorites.title')}
          </Title>
          <Text type="secondary">
            {t('favorites.count', { count })} · <span className={styles.hint}>{t('favorites.hint')}</span>
          </Text>
        </div>
        <Space>
          <Button icon={<SearchOutlined />} onClick={() => navigate('/')}>
            {t('favorites.searchNew')}
          </Button>
          {count > 0 && (
            <Button danger type="text" icon={<DeleteOutlined />} onClick={() => setConfirmClear(true)}>
              {t('favorites.clearAll')}
            </Button>
          )}
        </Space>
      </div>

      {favorites.length === 0 ? (
        <motion.div
          initial={{ opacity: 0, y: 16 }}
          animate={{ opacity: 1, y: 0 }}
          transition={{ duration: 0.35 }}
        >
          <EmptyState
            icon={<HeartFilled style={{ fontSize: 64, color: '#E5E7EB' }} />}
            title={t('favorites.emptyTitle')}
            description={t('favorites.emptyDescription')}
            actionText={t('favorites.goSearch')}
            onAction={() => navigate('/')}
          />
        </motion.div>
      ) : (
        <>
          {/* Stats strip */}
          <div className={styles.statsStrip}>
            <div className={styles.statItem}>
              <Text className={styles.statValue}>{count}</Text>
              <Text className={styles.statLabel}>{t('favorites.stat.total')}</Text>
            </div>
            <div className={styles.statDivider} />
            <div className={styles.statItem}>
              <Text className={styles.statValue}>
                {new Set(favorites.map((f) => f.snapshot.departureCity)).size}
              </Text>
              <Text className={styles.statLabel}>{t('favorites.stat.departureCities')}</Text>
            </div>
            <div className={styles.statDivider} />
            <div className={styles.statItem}>
              <Text className={styles.statValue}>
                {new Set(favorites.map((f) => f.snapshot.arrivalCity)).size}
              </Text>
              <Text className={styles.statLabel}>{t('favorites.stat.arrivalCities')}</Text>
            </div>
            <div className={styles.statDivider} />
            <div className={styles.statItem}>
              <Text className={styles.statValue}>
                {favorites.filter((f) => dayjs(f.snapshot.departureTime).isAfter(dayjs())).length}
              </Text>
              <Text className={styles.statLabel}>{t('favorites.stat.upcoming')}</Text>
            </div>
          </div>

          {/* Favorite items */}
          <Row gutter={[20, 20]}>
            <AnimatePresence>
              {favorites.map((item) => {
                const dep = dayjs(item.snapshot.departureTime);
                const isPast = dep.isBefore(dayjs());
                const savedDaysAgo = Math.floor((Date.now() - item.savedAt) / 86_400_000);
                return (
                  <Col xs={24} key={item.flightId}>
                    <motion.div
                      variants={motionVariants.slideUp}
                      initial="initial"
                      animate="animate"
                      exit={{ opacity: 0, x: 30, scale: 0.95 }}
                      transition={{ duration: 0.25 }}
                    >
                      <div className={`${styles.favoriteItem} ${isPast ? styles.pastItem : ''}`}>
                        {/* Saved info */}
                        <div className={styles.savedInfo}>
                          <Text type="secondary" className={styles.savedLabel}>
                            {t('favorites.savedAt', { time: formatTimeAgo(item.savedAt) })}
                            {savedDaysAgo > 0 && t('favorites.daysAgo', { count: savedDaysAgo })}
                          </Text>
                          <div className={styles.itemActions}>
                            <Button
                              size="small"
                              icon={<SearchOutlined />}
                              onClick={() =>
                                navigate('/', {
                                  state: {
                                    from: item.snapshot.departureCity,
                                    to: item.snapshot.arrivalCity,
                                  },
                                })
                              }
                            >
                              {t('favorites.searchAgain')}
                            </Button>
                            <Button
                              danger
                              type="text"
                              size="small"
                              icon={<DeleteOutlined />}
                              onClick={() => handleRemove(item.flightId)}
                              aria-label={t('favorites.removeAria', { flightNo: item.snapshot.flightNo })}
                            />
                          </div>
                        </div>

                        {/* Flight card */}
                        <FlightCard
                          flight={{
                            id: item.flightId,
                            ...item.snapshot,
                            // Default fields not in snapshot
                            status: 'NORMAL',
                            economyPrice: item.snapshot.economyPrice ?? 0,
                            businessPrice: item.snapshot.businessPrice ?? 0,
                            firstPrice: item.snapshot.firstPrice ?? 0,
                            economySeats: item.snapshot.economySeats ?? 0,
                            businessSeats: item.snapshot.businessSeats ?? 0,
                            firstSeats: item.snapshot.firstSeats ?? 0,
                            punctualityRate: item.snapshot.punctualityRate ?? 95,
                            luggageAllowance: item.snapshot.luggageAllowance ?? 0,
                            isDirect: item.snapshot.isDirect ?? true,
                            durationMinutes: item.snapshot.durationMinutes ?? 0,
                            aircraftType: item.snapshot.aircraftType,
                            departureAirportName: item.snapshot.departureAirportName ?? '',
                            arrivalAirportName: item.snapshot.arrivalAirportName ?? '',
                            // Codes stored in the snapshot let the card localize entity names.
                            airlineCode: item.snapshot.airlineCode ?? '',
                            departureAirportCode: item.snapshot.departureAirportCode ?? '',
                            arrivalAirportCode: item.snapshot.arrivalAirportCode ?? '',
                          } as FlightVO}
                        />
                      </div>
                    </motion.div>
                  </Col>
                );
              })}
            </AnimatePresence>
          </Row>
        </>
      )}

      {/* Clear all confirmation */}
      <Modal
        title={t('favorites.clearConfirmTitle')}
        open={confirmClear}
        onOk={handleClearAll}
        onCancel={() => setConfirmClear(false)}
        okText={t('favorites.confirmClear')}
        okButtonProps={{ danger: true }}
        cancelText={t('common.cancel')}
      >
        <p>{t('favorites.clearConfirmDescription', { count })}</p>
      </Modal>
    </div>
  );
};

export default FavoritesPage;

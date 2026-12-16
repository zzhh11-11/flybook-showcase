import React, { useState, useMemo, useCallback, useId } from 'react';
import { Row, Col, Card, Typography, Tag, Button, Empty, Tooltip } from 'antd';
import { HistoryOutlined, CompassOutlined, CloseOutlined, StarFilled } from '@ant-design/icons';
import { motion, AnimatePresence } from 'framer-motion';
import { useTranslation } from 'react-i18next';
import dayjs from 'dayjs';
import { motionVariants } from '../theme';
import { getRecentViews, clearRecentViews, type RecentView } from '../utils/recentViews';
import { useAuth } from '../contexts/AuthContext';
import { useEntityLocalization } from '../hooks/useEntityLocalization';
import styles from './PersonalizedRecommendations.module.css';

const { Title, Text } = Typography;

interface PersonalizedRecommendationsProps {
  popularRoutes: { from: string; to: string; fromCity?: string; toCity?: string; count: number }[];
  onRouteClick: (params: { from: string; to: string; date: string }) => void;
}

const PersonalizedRecommendations: React.FC<PersonalizedRecommendationsProps> = ({ popularRoutes, onRouteClick }) => {
  const { t } = useTranslation();
  const { cityName } = useEntityLocalization();
  const { username } = useAuth();
  // Read recent views synchronously on first render to avoid a null→content
  // layout shift on the home page.
  const [recent, setRecent] = useState<RecentView[]>(() => getRecentViews());
  const headingId = useId();

  const timeAgo = (ts: number): string => {
    const diff = Date.now() - ts;
    if (diff < 0) return t('common.timeAgo.justNow');
    if (diff < 60_000) return t('common.timeAgo.justNow');
    if (diff < 3600_000) return t('home.recent.minutesAgo', { count: Math.floor(diff / 60_000) });
    if (diff < 86400_000) return t('common.timeAgo.hoursAgo', { count: Math.floor(diff / 3600_000) });
    if (diff < 7 * 86400_000) return t('common.timeAgo.daysAgo', { count: Math.floor(diff / 86400_000) });
    return dayjs(ts).format('MM-DD');
  };

  const suggested = useMemo(() => {
    if (recent.length === 0 || popularRoutes.length === 0) return [];
    const recentDestSet = new Set(recent.map(r => r.to));
    const seen = new Set<string>();
    const picks: { from: string; to: string; fromCity?: string; toCity?: string; reason: string }[] = [];
    for (const p of popularRoutes) {
      if (recentDestSet.has(p.to) && !seen.has(`${p.from}-${p.to}`) && !recent.some(r => r.from === p.from && r.to === p.to)) {
        picks.push({ ...p, reason: t('home.recommend.route', { from: cityName(p.fromCity) || p.from, to: cityName(p.toCity) || p.to }) });
        seen.add(`${p.from}-${p.to}`);
        if (picks.length >= 4) break;
      }
    }
    return picks;
  }, [recent, popularRoutes, t]);

  const handleClear = useCallback(() => {
    try {
      clearRecentViews();
      setRecent([]);
    } catch {
      // Storage already guarded; nothing more to do.
    }
  }, []);

  const handleRoute = useCallback(
    (from: string, to: string) => {
      const date = dayjs().add(1, 'day').format('YYYY-MM-DD');
      onRouteClick({ from, to, date });
    },
    [onRouteClick],
  );

  if (recent.length === 0 && suggested.length === 0) return null;

  return (
    <div className={styles.section} role="region" aria-labelledby={headingId}>
      {/* Recent views */}
      {recent.length > 0 && (
        <div className={styles.block}>
          <div className={styles.headerRow}>
            <div className={styles.headerLeft}>
              <HistoryOutlined className={styles.headerIcon} aria-hidden="true" />
              <Title level={2} className={styles.headerTitle} id={headingId}>
                {/* DEFECT D-03: 此前用硬编码全角逗号拼接用户名，英文界面会残留「，」。
                    改为整句交给 i18n，由各语言决定连接符与语序。 */}
                {username
                  ? t('home.recent.titleForUser', { name: username, defaultValue: `${username}，${t('home.recent.title')}` })
                  : t('home.recent.title')}
              </Title>
            </div>
            <Button
              type="text"
              size="small"
              icon={<CloseOutlined aria-hidden="true" />}
              onClick={handleClear}
              aria-label={t('home.recent.clear')}
            >
              {t('home.recent.clear')}
            </Button>
          </div>
          <Row gutter={[12, 12]}>
            <AnimatePresence>
              {recent.slice(0, 4).map((v) => {
                return (
                  <Col xs={12} sm={8} md={6} key={`${v.from}-${v.to}-${v.viewedAt}`}>
                    <motion.div variants={motionVariants.slideUp} initial="initial" animate="animate" exit={{ opacity: 0, scale: 0.9 }}>
                      <Card
                        hoverable
                        className={styles.recentCard}
                        onClick={() => handleRoute(v.from, v.to)}
                        role="button"
                        tabIndex={0}
                        onKeyDown={(e) => {
                          if (e.key === 'Enter' || e.key === ' ') {
                            e.preventDefault();
                            handleRoute(v.from, v.to);
                          }
                        }}
                      >
                        <div className={styles.routeLine}>
                          <Text className={styles.city}>{cityName(v.fromCity) || v.from}</Text>
                          <span className={styles.arrow} aria-hidden="true">→</span>
                          <Text className={styles.city}>{cityName(v.toCity) || v.to}</Text>
                        </div>
                        <Text className={styles.meta}>
                          <HistoryOutlined aria-hidden="true" /> {timeAgo(v.viewedAt)}
                        </Text>
                      </Card>
                    </motion.div>
                  </Col>
                );
              })}
            </AnimatePresence>
          </Row>
        </div>
      )}

      {/* "For you" suggestions */}
      {suggested.length > 0 && (
        <div className={styles.block}>
          <div className={styles.headerRow}>
            <div className={styles.headerLeft}>
              <StarFilled className={styles.headerIcon} style={{ color: '#F59E0B' }} aria-hidden="true" />
              <Title level={2} className={styles.headerTitle}>{t('home.recommend.title')}</Title>
                  <Tag color="orange" className={styles.headerTag}>{t('home.recommend.basedOnViews')}</Tag>
            </div>
          </div>
          <Row gutter={[12, 12]}>
            {suggested.map((s, i) => {
              return (
                <Col xs={12} sm={8} md={6} key={`${s.from}-${s.to}-${i}`}>
                  <motion.div variants={motionVariants.slideUp} initial="initial" animate="animate">
                    <Tooltip title={s.reason}>
                      <Card
                        hoverable
                        className={`${styles.suggestCard} ${styles.suggestCardHighlight}`}
                        onClick={() => handleRoute(s.from, s.to)}
                        role="button"
                        tabIndex={0}
                        onKeyDown={(e) => {
                          if (e.key === 'Enter' || e.key === ' ') {
                            e.preventDefault();
                            handleRoute(s.from, s.to);
                          }
                        }}
                      >
                        <div className={styles.routeLine}>
                          <Text className={styles.city}>{cityName(s.fromCity) || s.from}</Text>
                          <span className={styles.arrow} aria-hidden="true">→</span>
                          <Text className={styles.city}>{cityName(s.toCity) || s.to}</Text>
                        </div>
                        <Text className={styles.meta}>
                          <CompassOutlined aria-hidden="true" /> {s.reason}
                        </Text>
                      </Card>
                    </Tooltip>
                  </motion.div>
                </Col>
              );
            })}
          </Row>
        </div>
      )}

      {recent.length === 0 && suggested.length > 0 && (
        <Empty description={t('home.recent.empty')} image={Empty.PRESENTED_IMAGE_SIMPLE} />
      )}
    </div>
  );
};

export default PersonalizedRecommendations;

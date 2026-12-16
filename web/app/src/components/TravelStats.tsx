import React, { useEffect, useState, useMemo } from 'react';
import { Card, Row, Col, Statistic, Tag, Skeleton, Empty } from 'antd';
import { RocketOutlined, CompassOutlined, EnvironmentOutlined, DollarOutlined, ThunderboltOutlined, StarFilled } from '@ant-design/icons';
import { motion } from 'framer-motion';
import { useTranslation } from 'react-i18next';
import dayjs from 'dayjs';
import { getMyOrders } from '../api/orders';
import type { OrderVO } from '../types';
import styles from './TravelStats.module.css';
import { useEntityLocalization } from '../hooks/useEntityLocalization';

interface TravelStats {
  totalFlights: number;
  totalSpent: number;
  citiesVisited: string[];
  upcomingFlights: OrderVO[];
  topRoutes: { route: string; count: number }[];
  monthlyCount: { month: string; count: number }[];
}

interface TravelStatsProps {
  orders?: OrderVO[];
  loading?: boolean;
}

const TravelStats: React.FC<TravelStatsProps> = ({ orders: ordersProp, loading: loadingProp }) => {
  const { t } = useTranslation();
  const { cityName } = useEntityLocalization();
  const [orders, setOrders] = useState<OrderVO[]>([]);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    if (ordersProp !== undefined) {
      // Data provided by parent — use it directly
      setOrders(ordersProp);
      setLoading(loadingProp ?? false);
      return;
    }
    // Fallback: fetch independently
    let mounted = true;
    getMyOrders()
      .then(res => { if (mounted && res.code === 200) setOrders(res.data); })
      .catch(() => {})
      .finally(() => { if (mounted) setLoading(false); });
    return () => { mounted = false; };
  }, [ordersProp, loadingProp]);

  const stats = useMemo<TravelStats | null>(() => {
    if (orders.length === 0) return null;
    const paid = orders.filter(o => o.status === 'PAID');
    const totalSpent = paid.reduce((s, o) => s + (o.price || 0), 0);
    const cities = new Set<string>();
    paid.forEach(o => {
      if (o.departureCity) cities.add(cityName(o.departureCity) || o.departureCity);
      if (o.arrivalCity) cities.add(cityName(o.arrivalCity) || o.arrivalCity);
    });
    // Top routes
    const routeMap = new Map<string, number>();
    paid.forEach(o => {
      const key = `${cityName(o.departureCity)} → ${cityName(o.arrivalCity)}`;
      routeMap.set(key, (routeMap.get(key) || 0) + 1);
    });
    const topRoutes = Array.from(routeMap.entries())
      .map(([route, count]) => ({ route, count }))
      .sort((a, b) => b.count - a.count)
      .slice(0, 5);
    // Monthly count (last 6 months)
    const monthMap = new Map<string, number>();
    paid.forEach(o => {
      const m = dayjs(o.departureTime).format('YYYY-MM');
      monthMap.set(m, (monthMap.get(m) || 0) + 1);
    });
    const monthlyCount = Array.from(monthMap.entries())
      .map(([month, count]) => ({ month, count }))
      .sort((a, b) => a.month.localeCompare(b.month))
      .slice(-6);
    // Upcoming flights (not yet departed)
    const now = dayjs();
    const upcomingFlights = paid
      .filter(o => dayjs(o.departureTime).isAfter(now))
      .sort((a, b) => dayjs(a.departureTime).valueOf() - dayjs(b.departureTime).valueOf())
      .slice(0, 3);
    return {
      totalFlights: paid.length,
      totalSpent,
      citiesVisited: Array.from(cities),
      upcomingFlights,
      topRoutes,
      monthlyCount,
    };
  }, [orders, cityName]);

  if (loading) {
    return <Card><Skeleton active paragraph={{ rows: 4 }} /></Card>;
  }

  if (!stats || stats.totalFlights === 0) {
    return (
      <Card title={<><StarFilled style={{ color: '#F59E0B' }} /> {t('travelStats.tripStats', { defaultValue: '行程统计' })}</>}>
        <Empty description={t('travelStats.emptyNoRecords', { defaultValue: '还没有任何出行记录' })} />
      </Card>
    );
  }

  const maxMonthCount = Math.max(...stats.monthlyCount.map(m => m.count), 1);

  return (
    <div className={styles.wrap}>
      <Row gutter={[12, 12]}>
        <Col xs={12} sm={6}>
          <motion.div whileHover={{ y: -2 }}>
            <Card size="small" className={`${styles.statCard} ${styles.statCardBlue}`}>
              <Statistic
                title={t('travelStats.totalFlights', { defaultValue: '累计出行' })}
                value={stats.totalFlights}
                suffix={t('travelStats.timesSuffix', { defaultValue: '次' })}
                prefix={<RocketOutlined style={{ color: '#4F46E5' }} />}
              />
            </Card>
          </motion.div>
        </Col>
        <Col xs={12} sm={6}>
          <motion.div whileHover={{ y: -2 }}>
            <Card size="small" className={`${styles.statCard} ${styles.statCardRed}`}>
              <Statistic
                title={t('travelStats.totalSpent', { defaultValue: '累计消费' })}
                value={stats.totalSpent}
                prefix="¥"
                valueStyle={{ color: '#EF4444' }}
              />
            </Card>
          </motion.div>
        </Col>
        <Col xs={12} sm={6}>
          <motion.div whileHover={{ y: -2 }}>
            <Card size="small" className={`${styles.statCard} ${styles.statCardGreen}`}>
              <Statistic
                title={t('travelStats.citiesVisited', { defaultValue: '足迹城市' })}
                value={stats.citiesVisited.length}
                suffix={t('travelStats.citiesSuffix', { defaultValue: '座' })}
                prefix={<EnvironmentOutlined style={{ color: '#10B981' }} />}
              />
            </Card>
          </motion.div>
        </Col>
        <Col xs={12} sm={6}>
          <motion.div whileHover={{ y: -2 }}>
            <Card size="small" className={`${styles.statCard} ${styles.statCardOrange}`}>
              <Statistic
                title={t('travelStats.upcoming', { defaultValue: '即将出行' })}
                value={stats.upcomingFlights.length}
                suffix={t('travelStats.timesSuffix', { defaultValue: '次' })}
                prefix={<CompassOutlined style={{ color: '#F59E0B' }} />}
              />
            </Card>
          </motion.div>
        </Col>
      </Row>

      <Row gutter={[12, 12]} style={{ marginTop: 12 }}>
        {/* Monthly chart */}
        <Col xs={24} md={12}>
          <Card size="small" title={<><ThunderboltOutlined /> {t('travelStats.monthlyTrips', { defaultValue: '月度出行' })}</>}>
            {stats.monthlyCount.length === 0 ? <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('travelStats.noData', { defaultValue: '无数据' })} /> : (
              <div className={styles.barChart}>
                {stats.monthlyCount.map((m) => (
                  <div key={m.month} className={styles.barCol}>
                    <div className={styles.barVal}>{m.count}</div>
                    <div
                      className={styles.bar}
                      style={{ height: `${(m.count / maxMonthCount) * 100}%` }}
                    />
                    <div className={styles.barLabel}>{t('travelStats.monthSuffix', { month: m.month.slice(5), defaultValue: '{{month}}月' })}</div>
                  </div>
                ))}
              </div>
            )}
          </Card>
        </Col>

        {/* Top routes */}
        <Col xs={24} md={12}>
          <Card size="small" title={<><EnvironmentOutlined /> {t('travelStats.topRoutes', { defaultValue: '常飞航线' })}</>}>
            {stats.topRoutes.length === 0 ? <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('travelStats.noData', { defaultValue: '无数据' })} /> : (
              <ul className={styles.routeList}>
                {stats.topRoutes.map((r, i) => (
                  <li key={r.route} className={styles.routeItem}>
                    <Tag color={i === 0 ? 'gold' : i === 1 ? 'silver' : 'default'}>#{i + 1}</Tag>
                    <span className={styles.routeText}>{r.route}</span>
                    <span className={styles.routeCount}>{r.count} {t('travelStats.timesSuffix', { defaultValue: '次' })}</span>
                  </li>
                ))}
              </ul>
            )}
          </Card>
        </Col>
      </Row>

      {/* Upcoming flights */}
      {stats.upcomingFlights.length > 0 && (
        <Card size="small" style={{ marginTop: 12 }} title={<><CompassOutlined /> {t('travelStats.upcoming', { defaultValue: '即将出行' })}</>}>
          <div className={styles.upcomingList}>
            {stats.upcomingFlights.map(o => (
              <div key={o.id} className={styles.upcomingItem}>
                <div className={styles.upcomingDate}>
                  <div className={styles.upcomingDay}>{dayjs(o.departureTime).format('DD')}</div>
                  <div className={styles.upcomingMonth}>{t('travelStats.monthLabel', { month: dayjs(o.departureTime).format('MM'), defaultValue: '{{month}}月' })}</div>
                </div>
                <div className={styles.upcomingInfo}>
                  <div className={styles.upcomingRoute}>
                    {cityName(o.departureCity)} → {cityName(o.arrivalCity)}
                  </div>
                  <div className={styles.upcomingMeta}>
                    <Tag color="blue">{o.flightNo}</Tag>
                    <span>{dayjs(o.departureTime).format('HH:mm')}</span>
                    <span>·</span>
                    <span>{o.passengerName}</span>
                  </div>
                </div>
                <div className={styles.upcomingPrice}>
                  <DollarOutlined style={{ color: '#EF4444' }} /> ¥{o.price}
                </div>
              </div>
            ))}
          </div>
        </Card>
      )}
    </div>
  );
};

export default TravelStats;

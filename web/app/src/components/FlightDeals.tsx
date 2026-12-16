import React, { useEffect, useState } from 'react';
import { Empty, Button } from 'antd';
import { ArrowRightOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import dayjs from 'dayjs';
import { getFlightDeals } from '../api/flights';
import type { FlightVO } from '../types';
import { useEntityLocalization } from '../hooks/useEntityLocalization';
import styles from './FlightDeals.module.css';

export interface DealRoute {
  from: string;
  to: string;
  fromCity: string;
  toCity: string;
}

interface FlightDeal {
  from: string;
  to: string;
  fromCity: string;
  toCity: string;
  flight: FlightVO;
  price: number;
}

interface FlightDealsProps {
  routes: DealRoute[];
  loadingRoutes?: boolean;
  maxRoutes?: number;
}

const FlightDeals: React.FC<FlightDealsProps> = ({ routes, loadingRoutes = false, maxRoutes = 4 }) => {
  const { t } = useTranslation();
  const { cityName } = useEntityLocalization();
  const [deals, setDeals] = useState<FlightDeal[]>([]);
  const [loading, setLoading] = useState(true);

  const [failed, setFailed] = useState(false);
  const [retry, setRetry] = useState(0);

  useEffect(() => {
    setFailed(false);
    const controller = new AbortController();
    const signal = controller.signal;

    const routesByKey = new Map(routes.slice(0, Math.min(4, maxRoutes))
      .map(route => [route.from + '-' + route.to, route] as const));
    if (routesByKey.size === 0) {
      setDeals([]);
      setLoading(false);
      return;
    }

    setLoading(true);
    getFlightDeals([...routesByKey.keys()], signal)
      .then(flights => {
        if (signal.aborted) return;
        setDeals(flights.flatMap(flight => {
          const route = routesByKey.get(flight.departureAirportCode + '-' + flight.arrivalAirportCode);
          return route && flight.economyPrice != null
            ? [{ ...route, flight, price: flight.economyPrice }] : [];
        }));
      })
      .catch(() => { if (!signal.aborted) setFailed(true); })
      .finally(() => { if (!signal.aborted) setLoading(false); });

    return () => controller.abort();
  }, [routes, maxRoutes, retry]);

  if (loadingRoutes || loading) {
    return <div className={styles.grid} aria-busy="true" aria-label={t('flightDeals.loading')}>
      {Array.from({ length: maxRoutes }, (_, i) => <span key={i} className={styles.placeholder} />)}
    </div>;
  }
  if (failed) return <div className={styles.retry} role="alert">
    {t('tripFinder.failed')}
    <Button onClick={() => setRetry(v => v + 1)}>{t('tripFinder.retryDeals')}</Button>
  </div>;
  if (!deals.length) return <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('flightDeals.empty')} />;

  return <div className={styles.grid}>
    {deals.map(deal => {
      const { flight, price } = deal;
      const from = cityName(deal.fromCity) || deal.from;
      const to = cityName(deal.toCity) || deal.to;
      const start = dayjs(flight.departureTime);
      const end = dayjs(flight.arrivalTime);
      const days = end.startOf('day').diff(start.startOf('day'), 'day');
      const times = start.format('HH:mm') + ' – ' + end.format('HH:mm') + (days > 0 ? ' +' + days : '');
      return <div key={deal.from + deal.to} className={styles.card}>
        <span className={styles.photo} aria-hidden="true">
          <span className={styles.scene} data-city={deal.to}>
            {['SHA', 'PEK', 'CTU', 'CAN'].includes(deal.to)
              ? <img alt="" width="1774" height="887" loading="lazy" decoding="async"
                  src="/travel/cities-720.webp"
                  srcSet="/travel/cities-360.webp 360w, /travel/cities-720.webp 720w, /travel/cities-1200.webp 1200w, /travel/cities.webp 1774w"
                  sizes="(max-width:540px) 330px, (max-width:940px) 94vw, (max-width:1350px) 45vw, 600px" />
              : <img alt="" width="768" height="256" loading="lazy" decoding="async" src="/travel/horizon-768.webp" />}
          </span>
        </span>
        <span className={styles.info}>
          <Link className={styles.route}
            to={`/search?from=${deal.from}&to=${deal.to}&date=${start.format('YYYY-MM-DD')}`}
            aria-label={[t('flightDeals.bookNow'), from, to, flight.flightNo, times, '¥' + price].join(' ')}>
            {from}<ArrowRightOutlined />{to}
          </Link>
          <span className={styles.price}>¥<strong>{price}</strong><small>{t('tripFinder.min')}</small></span>
          <span className={styles.time}>{times} · {flight.flightNo}</span>
        </span>
      </div>;
    })}
  </div>;
};

export default FlightDeals;

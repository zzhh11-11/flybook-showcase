import React, { useState, useEffect, useMemo, useRef } from 'react';
import { RightOutlined, ArrowRightOutlined, EnvironmentOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import dayjs from 'dayjs';
import { getPopularRoutes, getTopRoutes } from '../api/search';
import { getAirports, type AirportInfo } from '../api/airports';
import { getDestinations, type DestinationInfo } from '../api/flights';
import PersonalizedRecommendations from '../components/PersonalizedRecommendations';
import FlightDeals, { type DealRoute } from '../components/FlightDeals';
import BookingPanel from '../components/BookingPanel';
import { useEntityLocalization } from '../hooks/useEntityLocalization';
import { formatPageTitle } from '../hooks/useDocumentTitle';
import { bookingWindowEnd } from '../utils/bookingWindow';
import styles from './HomePage.module.css';

interface PopularRoute extends DealRoute { count: number }

export async function loadPopularRoutes(
  fetchPopular: () => Promise<{ code?: number; data?: PopularRoute[] } | undefined>,
  fetchTop: () => Promise<{ code?: number; data?: PopularRoute[] } | undefined>,
): Promise<PopularRoute[]> {
  try {
    const popular = await fetchPopular();
    if (popular?.code === 200 && popular.data?.length) return popular.data;
  } catch {
    // 429 / 5xx / 网络错误都落到下面的兜底
  }
  try {
    const top = await fetchTop();
    if (top?.code === 200 && top.data?.length) return top.data;
  } catch {
    // 两个都失败：返回空数组，由调用方渲染「暂无」而不是永久骨架屏
  }
  return [];
}

export function distinctDestinations(routes: DealRoute[]) {
  const seen = new Set<string>();
  const first: DealRoute[] = [];
  const others: DealRoute[] = [];
  for (const r of routes) {
    (seen.has(r.to) ? others : first).push(r);
    seen.add(r.to);
  }
  return [...first, ...others].slice(0, 4);
}

type CounterModule = {
  mountAll: (root: HTMLElement) => Promise<unknown>;
  unmountAll: (root: HTMLElement) => void;
};

function RouteTotals({ routes, cities }: { routes: number; cities: number }) {
  const { t } = useTranslation();
  const root = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const node = root.current;
    if (!node) return;
    let disposed = false;
    let counters: CounterModule | undefined;
    const url = new URL('/moments/moments.js', window.location.origin).href;
    import(/* @vite-ignore */ url).then(async (module: CounterModule) => {
      if (disposed) return;
      counters = module;
      await counters.mountAll(node);
      if (disposed) counters.unmountAll(node);
    }).catch(() => { /* The counts remain readable without animation. */ });
    return () => { disposed = true; counters?.unmountAll(node); };
  }, []);
  return <div ref={root}>
    <div className={styles.counts} data-moment="counter-rolls" data-moment-opts='{"duration":650,"stagger":40}'>
      <span><b data-count="">{routes}</b> {t('tripFinder.routeCount')}</span>
      <span><b data-count="">{cities}</b> {t('tripFinder.cityCount')}</span>
    </div>
  </div>;
}

const HomePage: React.FC = () => {
  const { t, i18n } = useTranslation();
  const { cityName } = useEntityLocalization();
  const navigate = useNavigate();
  const [airports, setAirports] = useState<AirportInfo[]>([]);
  const [popularRoutes, setPopularRoutes] = useState<PopularRoute[]>([]);
  const [destinations, setDestinations] = useState<DestinationInfo[]>([]);
  const [routesLoaded, setRoutesLoaded] = useState(false);
  const tomorrow = dayjs().add(1, 'day');
  const day = tomorrow.format('YYYY-MM-DD');
  const en = i18n.language.startsWith('en');
  const search = (params: Record<string, string>) => navigate('/search?' + new URLSearchParams(params));
  useEffect(() => { document.title = formatPageTitle(t('home.pageTitle')); }, [t]);
  useEffect(() => {
    let active = true;
    Promise.all([
      loadPopularRoutes(getPopularRoutes, getTopRoutes),
      getAirports().then(r => r.code === 200 ? r.data ?? [] : []).catch(() => []),
      getDestinations().then(r => r.code === 200 ? r.data ?? [] : []).catch(() => []),
    ]).then(([routes, list, cities]) => {
      if (!active) return;
      const byCode = new Map(list.map(a => [a.code, a.city]));
      setAirports(list);
      setPopularRoutes(routes.filter(r => byCode.has(r.from) && byCode.has(r.to)
        && byCode.get(r.from) !== byCode.get(r.to)));
      setDestinations(cities);
      setRoutesLoaded(true);
    });
    return () => { active = false; };
  }, []);
  const deals = useMemo(() => distinctDestinations(popularRoutes), [popularRoutes]);
  const options = useMemo(() => airports.map(a => {
    const city = cityName(a.city) || a.city;
    return { value: a.code, city, label: city + ' (' + a.code + ')' };
  }), [airports, cityName]);

  const [byCity, setByCity] = useState(false);
  const showCities = destinations.length > 0 && (byCity || !popularRoutes.length);
  return (
    <>
      <section className={styles.hero} data-enter="" aria-labelledby="trip-title">
        <img className={styles.sky} src="/travel/horizon.webp" alt="" width="2172" height="724"
          srcSet="/travel/horizon-768.webp 768w, /travel/horizon-1440.webp 1440w, /travel/horizon.webp 2172w"
          sizes="(max-width: 700px) max(588px, 160vw), 100vw" />
        <div className={`wrap ${styles.wrap}`}>
          <div className="hero-text">
            <div className={styles.copy}>
              <h1 id="trip-title">{t('tripFinder.intro')}</h1>
              <p>{t('tripFinder.lede', {
                from: dayjs().locale('en').format(en ? 'MMM D' : 'M月D日'),
                to: bookingWindowEnd().locale('en').format(en ? 'MMM D' : 'M月D日'),
              })}</p>
            </div>
            <BookingPanel options={options} routes={popularRoutes} />
          </div>
        </div>
      </section>
      <section id="offers" className={styles.offers} aria-labelledby="fare-title">
        <div className={`wrap ${styles.wrap}`}>
          <div className={styles.sectionHead}>
            <h2 id="fare-title">{t('tripFinder.deals')}</h2>
            <time dateTime={day}>{en ? tomorrow.locale('en').format('ddd, MMM D') : tomorrow.format('M月D日') + ' 周' + '日一二三四五六'[tomorrow.day()]}</time>
            <button type="button" onClick={() => navigate('/search')}>{t('tripFinder.seeAll')}<RightOutlined /></button>
          </div>
          <FlightDeals routes={deals} loadingRoutes={!routesLoaded} />
          {(destinations.length > 0 || popularRoutes.length > 0) && <div className={styles.explore}>
            <div className={styles.exploreHead}>
              <div className={styles.tabs}>
                {popularRoutes.length > 0 && <button type="button" aria-pressed={!showCities} onClick={() => setByCity(false)}>{t('tripFinder.routeList')}</button>}
                {destinations.length > 0 && <button type="button" aria-pressed={showCities} onClick={() => setByCity(true)}>{t('tripFinder.cityList')}</button>}
              </div>
              <RouteTotals key={i18n.language} routes={popularRoutes.length} cities={destinations.length} />
            </div>
            <div className={styles.routes}>
              {showCities ? destinations.map(d => <button key={d.code} onClick={() => {
                const route = popularRoutes.find(r => r.to === d.code);
                search({ from: route?.from ?? '', to: d.code, date: day });
              }}>
                <EnvironmentOutlined />{cityName(d.city) || d.city} <small>{d.code}</small>
              </button>) : popularRoutes.map(r => <button key={r.from + r.to} onClick={() => search({ from: r.from, to: r.to, date: day })}>
                {cityName(r.fromCity) || r.from} <small>{r.from}</small><ArrowRightOutlined /> {cityName(r.toCity) || r.to} <small>{r.to}</small>
              </button>)}
            </div>
          </div>}
          <PersonalizedRecommendations popularRoutes={popularRoutes} onRouteClick={search} />
          <footer className={styles.footer}>
            <span>{t('footer.copyright', { year: new Date().getFullYear() })}</span>
            <a href="#main">{t('tripFinder.route')} ↑</a>
          </footer>
        </div>
      </section>
    </>
  );
};

export default HomePage;

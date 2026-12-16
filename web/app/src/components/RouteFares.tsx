import { useEffect, useState } from 'react';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { PriceCalendarItem } from '../types';
import { getPriceCalendar } from '../api/flights';
import { PRICE_CALENDAR_DAYS } from '../utils/bookingWindow';
import styles from './BookingPanel.module.css';

type Props = {
  from: string;
  to: string;
  date: Dayjs;
  onSelect: (date: Dayjs) => void;
};

export default function RouteFares({ from, to, date, onSelect }: Props) {
  const { t, i18n } = useTranslation();
  const [fares, setFares] = useState<PriceCalendarItem[] | null>(null);
  const [retry, setRetry] = useState(0);
  const en = i18n.language.startsWith('en');

  useEffect(() => {
    let current = true;
    setFares(null);
    if (from === to || !from || !to) return;
    const timer = setTimeout(async () => {
      try {
        const res = await getPriceCalendar(from, to, PRICE_CALENDAR_DAYS);
        if (current) setFares(res.code === 200 ? res.data ?? [] : []);
      } catch {
        if (current) setFares([]);
      }
    }, 180);
    return () => { current = false; clearTimeout(timer); };
  }, [from, to, retry]);

  const prices = (fares ?? []).flatMap(d => d.availableFlights && d.minPrice != null ? [d.minPrice] : []);
  const min = Math.min(...prices);
  const max = Math.max(...prices);
  const today = dayjs().startOf('day');
  return (
    <div className={styles.fares} role="group" aria-label={t('tripFinder.fares')}>
      <div className={styles.fareHeading}>
        <strong>{t('tripFinder.compare')}</strong>
        <span>{from} – {to}</span>
        <small>{t('tripFinder.priceHint')}</small>
      </div>
      {!from || !to ? <p>{t('tripFinder.choose')}</p>
        : from === to ? <p>{t('tripFinder.different')}</p>
        : !fares ? <div className={styles.loading} aria-busy="true" />
        : !prices.length ? <p>{t('tripFinder.noPrice')} <button type="button" onClick={() => setRetry(n => n + 1)}>{t('tripFinder.retryDeals')}</button></p>
        : <div className={styles.week}>
          {fares.map(item => {
            const d = dayjs(item.date);
            const diff = d.diff(today,'day');
            const name = diff === 0 ? t('tripFinder.today') : diff === 1 ? t('tripFinder.tomorrow')
              : en ? d.locale('en').format('ddd') : '周' + '日一二三四五六'[d.day()];
            const price = item.availableFlights ? item.minPrice : null;
            return (
              <button type="button" key={item.date} aria-pressed={d.isSame(date,'day')}
                disabled={price == null} onClick={() => onSelect(d)}>
                <time dateTime={item.date}>{name} <span>{d.format('M/D')}</span></time>
                <b>{price == null ? '—' : '¥' + price}</b>
                <i aria-hidden="true" style={{ width: (price == null ? 0 : 35 + 65 * (price - min) / Math.max(1, max - min)) + '%' }} />
                {price === min && max !== min && <small>{t('tripFinder.lowest')}</small>}
              </button>
            );
          })}
        </div>}
    </div>
  );
}

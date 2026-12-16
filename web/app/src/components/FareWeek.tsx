import { useEffect, useRef, useState } from 'react';
import { DownOutlined, LineChartOutlined, UpOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import dayjs from 'dayjs';
import type { PriceCalendarItem } from '../types';
import PriceTrendChart from './PriceTrendChart';
import PriceCalendar from './PriceCalendar';
import styles from './FareWeek.module.css';

interface Props {
  data: PriceCalendarItem[];
  selectedDate?: string;
  loading: boolean;
  onDateSelect: (date: string) => void;
}

export default function FareWeek(props: Props) {
  const { data, selectedDate, loading, onDateSelect } = props;
  const { t, i18n } = useTranslation();
  const [expanded, setExpanded] = useState(false);
  const list = useRef<HTMLDivElement>(null);
  const today = dayjs().startOf('day');
  const en = i18n.language.startsWith('en');
  const relative = [t('tripFinder.today'), t('tripFinder.tomorrow'), t('tripFinder.next')];
  useEffect(() => {
    const row = list.current;
    const item = row?.querySelector<HTMLElement>('[aria-pressed="true"]');
    if (row && item && row.scrollWidth > row.clientWidth) {
      row.scrollLeft = item.offsetLeft - (row.clientWidth - item.offsetWidth) / 2;
    }
  }, [selectedDate, data.length]);

  if (!data.length) return null;
  return (
    <section className={styles.week} aria-label={t('tripFinder.fares')}>
      <div className={styles.strip}>
        <div ref={list} className={styles.days}>
          {data.map(({ date, minPrice, availableFlights }) => {
            const d = dayjs(date);
            const label = relative[d.diff(today, 'day')] ?? (en ? d.locale('en').format('ddd') : '周' + '日一二三四五六'[d.day()]);
            const unavailable = !availableFlights || minPrice == null;
            return <button key={date} type="button" aria-pressed={date === selectedDate}
              disabled={unavailable || loading} onClick={() => date !== selectedDate && onDateSelect(date)}>
              <span>{label} {d.format('M/D')}</span>
              {unavailable ? <span>{t('tripFinder.noFlight')}</span> : <strong>¥{minPrice}</strong>}
            </button>;
          })}
        </div>
        <button type="button" className={styles.expand} aria-expanded={expanded}
          aria-label={t(expanded ? 'tripFinder.hideTrend' : 'tripFinder.viewTrend')}
          onClick={() => setExpanded(open => !open)}>
          <LineChartOutlined />{t(expanded ? 'tripFinder.hideTrend' : 'tripFinder.viewTrend')}
          {expanded ? <UpOutlined /> : <DownOutlined />}
        </button>
      </div>
      {expanded && <><PriceTrendChart {...props} /><PriceCalendar {...props} /></>}
    </section>
  );
}

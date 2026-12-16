import React, { useEffect, useState } from 'react';
import { Button, Input } from 'antd';
import { SearchOutlined, SwapOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { naturalLanguageSearch } from '../api/search';
import { bookingWindowEnd, clampToBookingWindow, disabledOutsideBookingWindow } from '../utils/bookingWindow';
import type { DealRoute } from './FlightDeals';
import { useEntityLocalization } from '../hooks/useEntityLocalization';
import styles from './BookingPanel.module.css';

import AirportField, { type AirportOption } from './AirportField';
import RouteFares from './RouteFares';

type Mode = 'route' | 'smart' | 'track';
type Props = { options: AirportOption[]; routes: DealRoute[] };

export default function BookingPanel({ options, routes }: Props) {
  const { t, i18n } = useTranslation();
  const { cityName } = useEntityLocalization();
  const navigate = useNavigate();
  const en = i18n.language.startsWith('en');
  const [mode, setMode] = useState<Mode>('route');
  const [from, setFrom] = useState('PEK');
  const [to, setTo] = useState('SHA');
  const [date, setDate] = useState<Dayjs>(() => dayjs().add(1, 'day'));
  const [question, setQuestion] = useState('');
  const [flightNo, setFlightNo] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  useEffect(() => { setError(''); }, [from, to, date, mode, question, flightNo]);

  const openSearch = (params: Record<string, string>) => navigate('/search?' + new URLSearchParams(params));
  const submit = async (event: React.FormEvent) => {
    event.preventDefault();
    if (busy) return;
    if (mode === 'route') {
      if (!from || !to) return setError(t('tripFinder.choose'));
      if (from === to) return setError(t('tripFinder.different'));
      if (!date.isValid() || disabledOutsideBookingWindow(date)) return setError(t('tripFinder.dateError'));
      openSearch({ from, to, date: date.format('YYYY-MM-DD') });
    } else if (mode === 'track') {
      const code = flightNo.toUpperCase().replace(/\s/g, '');
      if (!/^[A-Z0-9]{2}\d{3,4}$/.test(code)) return setError(t('tripFinder.invalidFlight'));
      navigate('/flight-tracker?flightNo=' + encodeURIComponent(code));
    } else {
      if (!question.trim()) return setError(t('tripFinder.ask'));
      setBusy(true);
      try {
        const { parsed } = await naturalLanguageSearch(question.trim());
        if (!parsed?.from || !parsed.to) return setError(t('tripFinder.ask'));
        const params: Record<string, string> = { from: parsed.from, to: parsed.to, date: clampToBookingWindow(parsed.date) };
        if (parsed.preferDirect === false) params.autoTransit = 'true';
        if (parsed.maxPrice != null) params.maxPrice = String(parsed.maxPrice);
        openSearch(params);
      } catch {
        setError(t('tripFinder.retry'));
      } finally { setBusy(false); }
    }
  };

  return (
    <div className={styles.panel}>
    <form onSubmit={submit} aria-label={t('tripFinder.route')}>
      <div className={styles.modes} role="group" aria-label={t('tripFinder.mode')}>
        {(['route', 'smart', 'track'] as const).map(key => (
          <button type="button" key={key} aria-label={t('tripFinder.' + key)}
            onClick={() => setMode(key)} aria-pressed={mode === key} disabled={busy}>
            {t('tripFinder.' + key)}
          </button>
        ))}
        <a href="#offers">{t('tripFinder.browse')} <span aria-hidden="true">↓</span></a>
      </div>
      <div className={styles.inputs}>
        {mode === 'route' ? (
          <>
            <AirportField side="from" value={from} options={options} onChange={setFrom} />
            <button className={styles.swap} type="button" aria-label={t('tripFinder.swap')}
              onClick={() => { setFrom(to); setTo(from); }}><SwapOutlined /></button>
            <AirportField side="to" value={to} options={options} onChange={setTo} />
            <label className={styles.field} htmlFor="home-search-date">
              <span className={styles.caption}>{t('tripFinder.date')}</span>
              <span className={styles.entry}>
                <input type="date" id="home-search-date" aria-label={t('tripFinder.date')} required
                  value={date.isValid() ? date.format('YYYY-MM-DD') : ''}
                  min={dayjs().format('YYYY-MM-DD')} max={bookingWindowEnd().format('YYYY-MM-DD')}
                  onChange={e => setDate(dayjs(e.target.value))} />
                {date.isValid() && <small>{en ? date.locale('en').format('ddd') : '周' + '日一二三四五六'[date.day()]}</small>}
              </span>
            </label>
          </>
        ) : (
          <div className={styles.wideField}>
            <label htmlFor="home-search-query">{t(mode === 'smart' ? 'tripFinder.plan' : 'tripFinder.flight')}</label>
            <Input id="home-search-query" variant="borderless" size="large" allowClear disabled={busy}
              placeholder={t(mode === 'smart' ? 'tripFinder.example' : 'tripFinder.flightExample')} maxLength={mode === 'smart' ? 160 : 12}
              value={mode === 'smart' ? question : flightNo}
              onChange={e => mode === 'smart' ? setQuestion(e.target.value) : setFlightNo(e.target.value.toUpperCase())} />
          </div>
        )}
        <Button className={styles.submit} type="primary" htmlType="submit" loading={busy} icon={<SearchOutlined />}
          aria-label={t(mode === 'track' ? 'tripFinder.trackNow' : 'search.searchFlights')}>
          {mode === 'track' ? t('tripFinder.trackNow') : t('search.searchFlights')}
        </Button>
      </div>
      <div className={styles.quick} data-suggestions={mode === 'route' && !error}>
        <span role="status" className={styles.status}>{busy ? t('search.searchingFlights') : ''}</span>
        {error ? <span role="alert">{error}</span> : busy ? null : mode === 'route' ? (
          <>
            {routes.length > 0 && <span>{t('search.popularRoutes')}</span>}
            {routes.slice(0, 4).map(r => <button type="button" key={r.from + r.to}
              onClick={() => { setFrom(r.from); setTo(r.to); }}>
              {cityName(r.fromCity) || r.from}<span aria-hidden="true">–</span>{cityName(r.toCity) || r.to}
            </button>)}
          </>
        ) : mode === 'smart' ? (
          <button type="button" onClick={() => setQuestion(t('tripFinder.example'))}>{t('tripFinder.example')}</button>
        ) : <span>{t('tripFinder.trackHint')}</span>}
      </div>
    </form>
    <RouteFares from={from} to={to} date={date} onSelect={d => { setDate(d); setMode('route'); }} />
    </div>
  );
}

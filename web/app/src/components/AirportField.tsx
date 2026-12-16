import { useState } from 'react';
import { DownOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import styles from './BookingPanel.module.css';

export type AirportOption = { value: string; label: string; city: string };
type Props = {
  side: 'from' | 'to';
  value: string;
  options: AirportOption[];
  onChange: (value: string) => void;
};

export default function AirportField({ side, value, options, onChange }: Props) {
  const { t } = useTranslation();
  const [query, setQuery] = useState<string | null>(null);
  const [active, setActive] = useState(0);
  const id = 'home-search-' + side;
  const open = query !== null;
  const label = t('tripFinder.' + side);
  const city = options.find(o => o.value === value)?.city ??
    (value === 'PEK' ? t('tripFinder.beijing') : value === 'SHA' ? t('tripFinder.shanghai') : value);
  const matches = options.filter(o => o.label.toLowerCase().includes(query?.trim().toLowerCase() ?? ''));
  const show = () => {
    if (!open) {
      setQuery('');
      setActive(Math.max(0, options.findIndex(o => o.value === value)));
    }
  };
  const choose = (option: AirportOption) => {
    onChange(option.value);
    setQuery(null);
  };

  return (
    <label className={styles.field} htmlFor={id}>
      <span className={styles.caption}>{label}</span>
      <span className={styles.entry}>
        <input id={id} type="text" role="combobox" autoComplete="off"
          aria-autocomplete="list" aria-expanded={open} aria-label={label}
          aria-controls={open ? id + '-list' : undefined}
          aria-activedescendant={open && matches[active] ? id + '-' + active : undefined}
          value={query ?? city} placeholder={city || t('tripFinder.city')}
          onFocus={show} onClick={show}
          onBlur={() => {
            if (query?.trim()) onChange(matches.length === 1 ? matches[0].value : '');
            setQuery(null);
          }}
          onChange={e => { setQuery(e.target.value); setActive(0); }}
          onKeyDown={e => {
            if (e.key === 'Escape') { setQuery(null); return; }
            if (e.key === 'Enter' && open && !e.nativeEvent.isComposing) {
              e.preventDefault();
              if (matches[active]) choose(matches[active]);
            }
            if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
              e.preventDefault();
              if (!open) { show(); return; }
              if (!matches.length) return;
              const index = (active + (e.key === 'ArrowUp' ? -1 : 1) + matches.length) % matches.length;
              setActive(index);
              document.getElementById(id + '-' + index)?.scrollIntoView({ block: 'nearest' });
            }
          }} />
        {!open && <small>{value}</small>}
        <DownOutlined aria-hidden="true" />
      </span>
      {open && <span className={styles.list} id={id + '-list'} role="listbox" aria-label={label}>
        {matches.map((o, i) => <span role="option" key={o.value} id={id + '-' + i} aria-selected={value === o.value}
          className={i === active ? styles.highlight : undefined}
          onMouseDown={e => e.preventDefault()} onMouseEnter={() => setActive(i)}
          onKeyDown={e => {
            if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); choose(o); }
          }}
          onClick={e => { e.preventDefault(); choose(o); }}>{o.city}<span>{o.value}</span></span>)}
        {!matches.length && <span role="presentation">{t('tripFinder.noCity')}</span>}
      </span>}
    </label>
  );
}

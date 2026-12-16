import React, { useMemo } from 'react';
import { Card, Empty, Tooltip, Tag, Skeleton } from 'antd';
import { CrownOutlined, FireOutlined, CalendarOutlined, ThunderboltOutlined } from '@ant-design/icons';
import { motion } from 'framer-motion';
import { useTranslation } from 'react-i18next';
import type { PriceCalendarItem } from '../types';
import styles from './PriceCalendar.module.css';

interface PriceCalendarProps { data: PriceCalendarItem[]; loading?: boolean; onDateSelect?: (date: string) => void; selectedDate?: string; }
interface DayCell { date: string; day: number; weekday: number; isToday: boolean; isPast: boolean; hasFlight: boolean; price: number | null; isBestPrice: boolean; priceLevel: 'best' | 'low' | 'mid' | 'high' | 'empty'; }

const WEEKDAYS_EN = ['Mon','Tue','Wed','Thu','Fri','Sat','Sun'];

function classifyPrice(price: number | null, minP: number | null, maxP: number | null): DayCell['priceLevel'] {
  if (price === null) return 'empty';
  if (minP === null || maxP === null || minP === maxP) return 'best';
  const ratio = (price - minP) / (maxP - minP);
  if (ratio <= 0.15) return 'best'; if (ratio <= 0.45) return 'low'; if (ratio <= 0.75) return 'mid';
  return 'high';
}

const QuickChips: React.FC<{ onSelect: (date: string) => void; data: PriceCalendarItem[] }> = ({ onSelect, data }) => {
  const { t } = useTranslation();
  const today = new Date(); const tomorrow = new Date(today); tomorrow.setDate(today.getDate() + 1);
  const saturday = new Date(today); saturday.setDate(today.getDate() + (6 - today.getDay()));
  const chips = [
    { key: 'tomorrow', label: t('calendar.tomorrow'), date: tomorrow.toISOString().slice(0, 10), icon: <ThunderboltOutlined /> },
    { key: 'weekend', label: t('calendar.weekend'), date: saturday.toISOString().slice(0, 10), icon: <CalendarOutlined /> },
  ];
  if (data.length > 0) {
    const cheapest = data.reduce((best, cur) => { if (cur.minPrice === null) return best; if (best === null || cur.minPrice < best.minPrice!) return cur; return best; }, null as PriceCalendarItem | null);
    if (cheapest && cheapest.date !== chips[0].date) chips.splice(1, 0, { key: 'cheapest', label: t('calendar.bestDeal'), date: cheapest.date, icon: <CrownOutlined /> });
  }
  return <div className={styles.quickChips}>{chips.map(chip => <motion.button key={chip.key} type="button" className={styles.quickChip} onClick={() => onSelect(chip.date)} whileTap={{ scale: 0.94 }}>{chip.icon}<span>{chip.label}</span></motion.button>)}</div>;
};

const DaySquare: React.FC<{ cell: DayCell; onClick?: () => void; isSelected: boolean; bestPrice: number | null }> = ({ cell, onClick, isSelected, bestPrice }) => {
  const { t } = useTranslation();
  const { priceLevel, hasFlight, isToday, isPast, day, price } = cell;
  const cls = [styles.day, styles[`day_${priceLevel}`], isToday && styles.day_today, isPast && styles.day_past, isSelected && styles.day_selected, !hasFlight && styles.day_disabled].filter(Boolean).join(' ');
  const savings = bestPrice !== null && price !== null && price > bestPrice ? `+${price - bestPrice}` : null;
  return (
    <Tooltip title={hasFlight ? `${cell.date} · ${price}${price === bestPrice ? ` ${t('calendar.lowestPrice')}` : ''}` : `${cell.date} · ${t('calendar.noFlight')}`}>
      <motion.button type="button" className={cls} onClick={hasFlight ? onClick : undefined} disabled={!hasFlight}
        whileHover={hasFlight ? { scale: 1.06, y: -2 } : undefined} whileTap={hasFlight ? { scale: 0.95 } : undefined}
        aria-pressed={isSelected}>
        {/* 日期前缀视觉隐藏，只进入可访问名称：若用 aria-label 覆盖，
            axe 会判定可见文本（20 430+25 / 今 -）未包含于名称。 */}
        <span className={styles.srOnly}>{cell.date}{hasFlight ? '' : `, ${t('calendar.noFlight')}`}</span>
        <span className={styles.day_num}>{isToday ? t('calendar.todayAbbr') : day}</span>
        {hasFlight ? <span className={styles.day_price}>{price}{savings && <span className={styles.day_savings}>{savings}</span>}</span> : <span className={styles.day_empty}>-</span>}
        {priceLevel === 'best' && hasFlight && <span className={styles.day_badge}><CrownOutlined /></span>}
        {isToday && <span className={styles.day_ring} />}
      </motion.button>
    </Tooltip>
  );
};

const PriceCalendar: React.FC<PriceCalendarProps> = ({ data, loading, onDateSelect, selectedDate }) => {
  const { t } = useTranslation();
  const { cells, minPrice, bestPrice, title } = useMemo(() => {
    if (!data?.length) return { cells: [], minPrice: null, bestPrice: null, title: '' };
    const prices = data.filter(d => d.minPrice !== null).map(d => d.minPrice!);
    const minP = prices.length > 0 ? Math.min(...prices) : null;
    const maxP = prices.length > 0 ? Math.max(...prices) : null;
    const today = new Date(); today.setHours(0,0,0,0); const todayStr = today.toDateString();
    const firstDate = new Date(data[0].date); const startDow = firstDate.getDay(); const offset = startDow === 0 ? 6 : startDow - 1;
    const built: DayCell[] = [];
    for (let i = 0; i < offset; i++) built.push(null!);
    for (const item of data) {
      const d = new Date(item.date); const dateStr = item.date;
      const isToday = d.toDateString() === todayStr; const isPast = d < today;
      const hasFlight = item.minPrice !== null; const price = item.minPrice; const isBest = price !== null && minP !== null && price === minP;
      built.push({ date: dateStr, day: d.getDate(), weekday: d.getDay() === 0 ? 6 : d.getDay() - 1, isToday, isPast, hasFlight, price, isBestPrice: isBest, priceLevel: classifyPrice(price, minP, maxP) });
    }
    const months = ['Jan','Feb','Mar','Apr','May','Jun','Jul','Aug','Sep','Oct','Nov','Dec'];
    const first = new Date(data[0].date); const last = new Date(data[data.length-1].date);
    const titleStr = first.getMonth() === last.getMonth() ? `${first.getFullYear()} ${months[first.getMonth()]}` : `${first.getFullYear()} ${months[first.getMonth()]} - ${months[last.getMonth()]}`;
    return { cells: built, minPrice: minP, bestPrice: minP, title: titleStr };
  }, [data]);

  if (loading) return <Card className={styles.card}><div className={styles.loadingShell}><Skeleton active paragraph={{ rows: 6 }} /></div></Card>;
  if (!data?.length) return <Card className={styles.card}><Empty description={t('common.noPriceData')} image={Empty.PRESENTED_IMAGE_SIMPLE} /></Card>;

  const weekdays = WEEKDAYS_EN;
  const legend = [
    { cls: styles.legendBest, label: t('calendar.low'), icon: 'Y' }, { cls: styles.legendLow, label: t('calendar.mid'), icon: 'YY' },
    { cls: styles.legendMid, label: t('calendar.high'), icon: 'YYY' }, { cls: styles.legendHigh, label: t('calendar.top'), icon: 'YYYY' },
  ];

  return (
    <motion.div className={styles.root} initial={{ opacity: 0, y: 8 }} animate={{ opacity: 1, y: 0 }} transition={{ duration: 0.35 }}>
      <Card className={styles.card}
        title={<span className={styles.title}><CalendarOutlined /> {t('calendar.title')} <Tag color="blue" className={styles.titleTag}>{title}</Tag></span>}
        extra={minPrice !== null ? <span className={styles.bestPrice}><CrownOutlined /> {t('calendar.minPriceLabel')} {minPrice}</span> : null}>
        <QuickChips onSelect={(d) => onDateSelect?.(d)} data={data} />
        <div className={styles.weekRow}>{weekdays.map((d, i) => <span key={i} className={styles.weekDay}>{d}</span>)}</div>
        <div className={styles.grid}>
          {cells.map((cell, idx) => !cell ? <div key={`ph-${idx}`} className={styles.dayPlaceholder} /> :
            <DaySquare key={cell.date} cell={cell} isSelected={selectedDate === cell.date} bestPrice={bestPrice} onClick={() => onDateSelect?.(cell.date)} />)}
        </div>
        <div className={styles.legend}>
          <FireOutlined className={styles.legendIcon} />
          {legend.map(l => <span key={l.label} className={styles.legendItem}><span className={`${styles.legendDot} ${l.cls}`} />{l.label}</span>)}
        </div>
      </Card>
    </motion.div>
  );
};

export default React.memo(PriceCalendar);

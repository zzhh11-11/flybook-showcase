import React, { useState, useMemo, useEffect } from 'react';
import { useTranslation } from 'react-i18next';
import type { SeatVO } from '../types';
import { cabinLabel } from '../utils/cabin';
import styles from './SeatMap.module.css';

interface Props {
  seats: SeatVO[];
  selectedSeat: SeatVO | null;
  onSeatSelect: (seat: SeatVO) => void;
}

type Cabin = 'economy' | 'business' | 'first';

const CABIN_COLS: Record<Cabin, number> = {
  economy: 6,    // A-F
  business: 4,   // A-D
  first: 4,      // A-D
};

const LEGEND_KEYS = [
  { key: 'available', color: styles.seatAvailable },
  { key: 'sold', color: styles.seatSold },
  { key: 'locked', color: styles.seatLocked },
  { key: 'unavailable', color: styles.seatUnavailable },
  { key: 'selected', color: styles.seatSelected },
] as const;

function getSeatStatus(seat: SeatVO | null): string {
  if (!seat) return styles.emptyCell;
  switch (seat.status?.toUpperCase()) {
    case 'AVAILABLE': return styles.seatAvailable;
    case 'LOCKED': return styles.seatLocked;
    case 'UNAVAILABLE': return styles.seatUnavailable;
    default: return styles.seatSold;
  }
}

const SeatMap: React.FC<Props> = ({ seats, selectedSeat, onSeatSelect }) => {
  const { t } = useTranslation();
  const [cabin, setCabin] = useState<Cabin>('economy');

  const cabinNameMap: Record<Cabin, string[]> = {
    economy: ['经济', 'economy', 'Y', 'Economy'],
    business: ['商务', 'business', 'C', 'Business'],
    first: ['头等', 'first', 'F', 'First'],
  };

  const cabinLabelMap: Record<Cabin, string> = {
    economy: t('seatMap.economy'),
    business: t('seatMap.business'),
    first: t('seatMap.first'),
  };

  // 后备匹配：基于 price_multiplier 字段（1.0=经济舱, 2.8=商务舱, 5.5=头等舱）
  const cabinPriceMap: Record<Cabin, number> = {
    economy: 1.0,
    business: 2.8,
    first: 5.5,
  };

  // 舱位匹配：先按 cabinClassName 中文名匹配，失败则按 priceMultiplier 后备匹配
  const matchCabin = (seat: SeatVO): Cabin | null => {
    const name = seat.cabinClassName || '';
    for (const c of (['economy', 'business', 'first'] as Cabin[])) {
      if (cabinNameMap[c].some(t => name.includes(t))) {
        return c;
      }
    }
    const pm = (seat as { priceMultiplier?: number }).priceMultiplier;
    if (typeof pm === 'number') {
      for (const c of (['economy', 'business', 'first'] as Cabin[])) {
        if (Math.abs(pm - cabinPriceMap[c]) <= 0.01) {
          return c;
        }
      }
    }
    return null;
  };

  const cabinCount: Record<Cabin, number> = useMemo(() => ({
    economy: seats.filter(s => matchCabin(s) === 'economy').length,
    business: seats.filter(s => matchCabin(s) === 'business').length,
    first: seats.filter(s => matchCabin(s) === 'first').length,
  }), [seats]);

  const filteredSeats = useMemo(() =>
    seats.filter(s => matchCabin(s) === cabin),
    [seats, cabin]
  );

  // 默认选中第一个有座位的舱位
  useEffect(() => {
    if (cabinCount[cabin] === 0) {
      const firstAvailable = (['economy', 'business', 'first'] as Cabin[])
        .find(c => cabinCount[c] > 0);
      if (firstAvailable) setCabin(firstAvailable);
    }
  }, [cabinCount, cabin]);

  // Build seat grid rows based on rowNo and colNo
  const seatGrid = useMemo(() => {
    if (filteredSeats.length === 0) return [];
    const cols = CABIN_COLS[cabin];

    // 获取该舱位的行号范围
    const minRow = Math.min(...filteredSeats.map(s => s.rowNo));
    const maxRow = Math.max(...filteredSeats.map(s => s.rowNo));

    // 构建 rowNo -> seats 的映射
    const seatMap = new Map<number, Map<number, SeatVO>>();
    for (const seat of filteredSeats) {
      if (!seatMap.has(seat.rowNo)) {
        seatMap.set(seat.rowNo, new Map());
      }
      seatMap.get(seat.rowNo)!.set(seat.colNo, seat);
    }

    // 构建网格
    const grid: (SeatVO | null)[][] = [];
    for (let r = minRow; r <= maxRow; r++) {
      const rowSeats = seatMap.get(r);
      if (!rowSeats) continue; // 跳过空行
      const row: (SeatVO | null)[] = [];
      for (let c = 0; c < cols; c++) {
        row.push(rowSeats.get(c) || null);
      }
      grid.push(row);
    }
    return grid;
  }, [filteredSeats, cabin]);

  const isSelected = (seat: SeatVO | null) =>
    seat && selectedSeat && seat.seatNo === selectedSeat.seatNo;

  const handleSeatClick = (seat: SeatVO | null) => {
    if (!seat) return;
    const status = seat.status?.toUpperCase();
    if (status === 'AVAILABLE') {
      onSeatSelect(seat);
    }
  };

  const cols = CABIN_COLS[cabin];
  const aisleAfterIndex = cols === 6 ? 2 : 1; // 过道在该列之后插入（6列：C后；4列：B后）
  const lastColIndex = cols - 1;

  return (
    <div className={styles.container}>
      {/* Legend */}
      <div className={styles.legend}>
        {LEGEND_KEYS.map(item => (
          <div key={item.key} className={styles.legendItem}>
            <div className={`${styles.legendColor} ${item.color}`} style={{ width: 20, height: 20, borderRadius: 6 }} />
            <span className={styles.legendLabel}>{t(`seatMap.${item.key}`)}</span>
          </div>
        ))}
      </div>

      {/* Cabin tabs */}
      <div className={styles.cabinTabs}>
        {(['economy', 'business', 'first'] as Cabin[])
          .filter(c => cabinCount[c] > 0)
          .map(c => (
            <button
              key={c}
              className={`${styles.cabinTab} ${cabin === c ? styles.cabinTabActive : ''}`}
              onClick={() => setCabin(c)}
            >
              {cabinLabelMap[c]}
              <span className={styles.cabinTabCount}>{cabinCount[c]}</span>
            </button>
          ))}
      </div>

      {/* Cabin area */}
      <div className={styles.cabinArea}>
        {/* Cockpit */}
        <div className={styles.cockpit} />

        {/* Seat grid */}
        <div className={styles.seatGrid}>
          {seatGrid.map((row, ri) => {
            // 获取这一行的实际 rowNo（从座位数据中取）
            const rowNum = row.find(s => s !== null)?.rowNo || (ri + 1);
            return (
              <div key={rowNum} className={styles.seatRow}>
                <div className={styles.seatRowLabel}>{rowNum}</div>
                <div className={styles.cells}>
                  {row.map((seat, ci) => {
                    const status = getSeatStatus(seat);
                    const selected = isSelected(seat);

                    return (
                      <React.Fragment key={ci}>
                        {!seat ? (
                          <div className={styles.emptyCell} />
                        ) : (
                          <div
                            role="button"
                            tabIndex={0}
                            aria-label={t('seatMap.selectSeatAria', { seatNo: seat.seatNo })}
                            aria-pressed={!!selected}
                            className={`${styles.seatCell} ${status} ${selected ? styles.seatSelected : ''}`}
                            onClick={() => handleSeatClick(seat)}
                            onKeyDown={(e) => {
                              if (e.key === 'Enter' || e.key === ' ') {
                                e.preventDefault();
                                handleSeatClick(seat);
                              }
                            }}
                            title={`${seat.seatNo} - ${seat.cabinClassName ? cabinLabel(seat.cabinClassName, t) : ''} - ¥${seat.price || 0}`}
                          >
                            <span className={styles.seatNumber}>{seat.seatNo}</span>
                            {/* Window seat indicator */}
                            {(ci === 0 || ci === lastColIndex) && (
                              <span className={styles.windowLabel}>{t('seatMap.window')}</span>
                            )}
                            {/* Emergency exit indicator */}
                            {seat.isEmergencyExit && (
                              <span className={styles.emergencyBadge}>{t('seatMap.exit')}</span>
                            )}
                          </div>
                        )}
                        {/* Aisle gap after this column */}
                        {ci === aisleAfterIndex && <div className={styles.aisle} />}
                      </React.Fragment>
                    );
                  })}
                </div>
              </div>
            );
          })}
        </div>
      </div>
    </div>
  );
};

export default SeatMap;

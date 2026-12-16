import React, { useMemo } from 'react';
import { Card, Tag, Typography, Button, Checkbox } from 'antd';
import { CheckCircleOutlined, CloseCircleOutlined, ClockCircleOutlined, RightOutlined, BulbOutlined, SendOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import dayjs from 'dayjs';
import { motion } from 'framer-motion';
import { useTranslation } from 'react-i18next';
import type { FlightVO } from '../types';
import { motionVariants, colors } from '../theme';
import { useEntityLocalization } from '../hooks/useEntityLocalization';
import FavoriteButton from './FavoriteButton';
import styles from './FlightCard.module.css';

const { Text } = Typography;

export interface RecommendOverlay { reason: string; priceTrendLabel?: string; priceTrendType?: 'buy' | 'wait'; }
interface FlightCardProps {
  flight: FlightVO;
  recommend?: RecommendOverlay;
  /** When provided, show a checkbox for compare selection. */
  compareMode?: boolean;
  compareSelected?: boolean;
  compareDisabled?: boolean;
  onCompareToggle?: (flight: FlightVO, checked: boolean) => void;
}

function shortAirport(name: string): string {
  if (!name) return '';
  return name.replace(/国际机场|International Airport|机场|Airport/gi, '').trim();
}

function aircraftLabel(code: string): string {
  const map: Record<string, string> = {
    'B773': 'Boeing 777-300ER', 'B77W': 'Boeing 777-300ER', 'B772': 'Boeing 777-200',
    'B788': 'Boeing 787-8', 'B789': 'Boeing 787-9', 'B738': 'Boeing 737-800',
    'A320': 'Airbus A320', 'A320N': 'Airbus A320neo', 'A321': 'Airbus A321', 'A21N': 'Airbus A321neo',
    'A332': 'Airbus A330-200', 'A333': 'Airbus A330-300', 'A359': 'Airbus A350-900',
    'E190': 'Embraer E190', 'CR9': 'Canadair CRJ-900', 'ARJ': 'Comac ARJ21',
  };
  return map[code] || code;
}

const FlightCard: React.FC<FlightCardProps> = ({ flight: rawFlight, recommend, compareMode, compareSelected, compareDisabled, onCompareToggle }) => {
  const navigate = useNavigate(); const { t } = useTranslation();
  const { localize } = useEntityLocalization();
  const flight = useMemo(() => localize(rawFlight), [localize, rawFlight]);

  const depTime = dayjs(flight.departureTime);
  const arrTime = dayjs(flight.arrivalTime);
  const h = Math.floor(flight.durationMinutes / 60);
  const m = flight.durationMinutes % 60;
  const dur = h > 0 ? `${h}h${m}m` : `${m}m`;

  const statusCfg = useMemo(() => {
    const m: Record<string, { color: string; icon: React.ReactNode; bg: string }> = {
      NORMAL: { color: colors.success, icon: <CheckCircleOutlined />, bg: colors.successBg },
      DELAYED: { color: colors.warning, icon: <ClockCircleOutlined />, bg: colors.warningBg },
      CANCELLED: { color: colors.error, icon: <CloseCircleOutlined />, bg: colors.errorBg },
    };
    const c = m[flight.status] || m.NORMAL;
    const label = t(`flight.${flight.status === 'NORMAL' ? 'onTime' : flight.status === 'DELAYED' ? 'delayed' : 'cancelled'}`);
    return { ...c, label };
  }, [flight.status, t]);

  const cabinTypes = useMemo(() => [
    { key: 'economy', name: t('flight.economy'), price: flight.economyPrice, seats: flight.economySeats, accent: colors.primary },
    { key: 'business', name: t('flight.business'), price: flight.businessPrice, seats: flight.businessSeats, accent: colors.purple },
    { key: 'first', name: t('flight.firstClass'), price: flight.firstPrice, seats: flight.firstSeats, accent: colors.orange },
  ].filter(c => c.price != null && c.price > 0), [t, flight.economyPrice, flight.businessPrice, flight.firstPrice, flight.economySeats, flight.businessSeats, flight.firstSeats]);

  const bestCabin = useMemo(() => {
    const avail = cabinTypes.filter(c => c.seats > 0);
    return avail.length ? avail.reduce((a, b) => a.price < b.price ? a : b) : null;
  }, [cabinTypes]);

  const isCancelled = flight.status === 'CANCELLED';

  return (
    <motion.div variants={motionVariants.slideUp} initial="initial" animate="animate" whileHover={isCancelled ? undefined : { y: -2 }} className={styles.wrapper} data-testid="flight-card">
      <Card
        hoverable={!isCancelled}
        className={`${styles.card} ${isCancelled ? styles.cardCancelled : ''} ${compareSelected ? styles.cardSelected : ''}`}
        styles={{ body: { padding: 0 } }}
        onClick={() => !isCancelled && !compareMode && navigate(`/flight/${flight.id}`)}
      >
        {compareMode && (
          <div className={styles.compareBar} onClick={(e) => e.stopPropagation()} role="presentation">
            <Checkbox
              checked={compareSelected}
              disabled={isCancelled || compareDisabled}
              onChange={(e) => onCompareToggle?.(rawFlight, e.target.checked)}
              aria-label={t('flight.addToCompare')}
            >
              <span className={styles.compareLabel}>{t('flight.addToCompare')}</span>
            </Checkbox>
          </div>
        )}
        {/* 状态色条只在异常状态下出现：正常航班全绿条会让整页失去焦点 */}
        {flight.status !== 'NORMAL' && (
          <div className={styles.accentBar} style={{ background: statusCfg.color }} />
        )}
        {recommend && (
          <div className={styles.recommendBanner}>
            <BulbOutlined style={{ color: '#8B5CF6' }} /><span className={styles.recommendText}>{recommend.reason}</span>
          </div>
        )}

        <div className={styles.inner}>
          {/* TOP-RIGHT: Favorite */}
          <div className={styles.favoriteRow}>
            <FavoriteButton flight={rawFlight} size="small" />
          </div>

          {/* LEFT: Airline */}
          <div className={styles.airlineCol}>
            <div className={styles.airlineAvatar}><span className={styles.airlineInitial}>{flight.airlineName?.charAt(0) || 'F'}</span></div>
            <Text className={styles.airlineName} title={flight.airlineName}>{flight.airlineName}</Text>
            <Text className={styles.flightNo}>{flight.flightNo}</Text>
          </div>

          {/* CENTER: Time + Route */}
          <div className={styles.routeCol}>
            <div className={styles.timeRow}>
              <div className={styles.timeBlock}><span className={styles.timeMain}>{depTime.isValid() ? depTime.format('HH:mm') : '--:--'}</span><span className={styles.timeSub}>{flight.departureCity}</span></div>
              <div className={styles.flightPath}>
                <span className={styles.pathDuration}>{dur}</span>
                <div className={styles.pathLine}><span className={styles.pathDot} /><span className={styles.pathBar} /><SendOutlined className={styles.pathPlane} /></div>
                <span className={styles.pathLabel}>{flight.isDirect ? t('flight.direct') : t('flight.transit')}</span>
              </div>
              <div className={styles.timeBlock}><span className={styles.timeMain}>{arrTime.isValid() ? arrTime.format('HH:mm') : '--:--'}</span><span className={styles.timeSub}>{flight.arrivalCity}</span></div>
            </div>
            <div className={styles.airportRow}>
              <span className={styles.airportMeta}>
                <span className={styles.airportCode}>{flight.departureAirportCode}</span>
                <span className={styles.airportName}>{shortAirport(flight.departureAirportName)}</span>
              </span>
              <span className={styles.airportMeta}>
                <span className={styles.airportName}>{shortAirport(flight.arrivalAirportName)}</span>
                <span className={styles.airportCode}>{flight.arrivalAirportCode}</span>
              </span>
            </div>
            <div className={styles.tagRow}>
              <Tag color={statusCfg.color === colors.success ? 'green' : statusCfg.color === colors.warning ? 'orange' : 'red'}>{statusCfg.label}</Tag>
              {!isCancelled && <Tag>{t('flight.punctualityRate')} {Math.round(flight.punctualityRate)}%</Tag>}
              {flight.luggageAllowance > 0 && <Tag>{t('flight.luggage')} {flight.luggageAllowance} kg</Tag>}
              {flight.aircraftType && <Tag color="blue">{aircraftLabel(flight.aircraftType)}</Tag>}
            </div>
          </div>

          {/* RIGHT: Price + CTA */}
          <div className={styles.actionCol}>
            <div className={styles.priceBox}>
              {bestCabin && <Text className={styles.bestPrice}>¥{bestCabin.price}<span className={styles.fromLabel}> {t('flight.from')}</span></Text>}
              <div className={styles.cabinList}>
                {cabinTypes.map(c => (
                  <div key={c.key} className={`${styles.cabinRow} ${c.key === bestCabin?.key ? styles.cabinRowBest : ''}`}>
                    <span className={styles.cabinDot} style={{ background: c.accent }} />
                    <span className={styles.cabinName}>{c.name}</span>
                    <span className={styles.cabinPrice}>¥{c.price}</span>
                    <span className={styles.cabinStock}>{c.seats > 0 ? t('flight.seatsLeft', { seats: c.seats }) : t('flight.soldOut')}</span>
                  </div>
                ))}
              </div>
            </div>
            <Button type="primary" icon={isCancelled ? undefined : <RightOutlined />} disabled={isCancelled} className={styles.bookBtn}
              onClick={e => { e.stopPropagation(); navigate(`/flight/${flight.id}`); }}>
              {isCancelled ? t('flight.cancelledBookButton') : t('flight.book')}
            </Button>
          </div>
        </div>
      </Card>
    </motion.div>
  );
};

export default React.memo(FlightCard);

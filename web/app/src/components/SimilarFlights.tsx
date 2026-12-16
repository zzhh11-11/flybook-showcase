import React, { useEffect, useState, useCallback } from 'react';
import { Card, Tag, Skeleton, Row, Col, Button } from 'antd';
import { SwapOutlined, RightOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import { motion } from 'framer-motion';
import client from '../api/client';
import type { FlightVO } from '../types';
import { useEntityLocalization } from '../hooks/useEntityLocalization';
import styles from './SimilarFlights.module.css';

interface SimilarFlightsProps {
  /** The current flight being viewed — excluded from the similar list. */
  currentFlightId: number;
  /** City code for departure. */
  from: string;
  /** City code for arrival. */
  to: string;
  /** Scheduled departure time of the current flight (used to find nearby departures). */
  departureTime: string;
}

const MAX_SIMILAR = 4;

/** Fetches up to MAX_SIMILAR flights on the same route that depart close to the
 * current flight, excluding the current flight itself. Falls back to empty if
 * the API call fails. */
async function fetchSimilarFlights(
  currentId: number,
  from: string,
  to: string,
  departureTime: string,
): Promise<FlightVO[]> {
  try {
    // Search the same route on the current flight's departure date.
    const dep = dayjs(departureTime);
    const date = (dep.isValid() ? dep : dayjs()).format('YYYY-MM-DD');
    const response = await client.get('/api/flights/search', {
      params: { from, to, date },
    });
    if (response.data.code !== 200) throw new Error('search failed');
    // Paginated result shape: { code, message, data: { content, total, ... } }.
    const flights: FlightVO[] = response.data?.data?.content || [];
    return flights.filter((f) => f.id !== currentId).slice(0, MAX_SIMILAR);
  } catch {
    // Fallback: return empty — the component will show a graceful message.
    return [];
  }
}

const SimilarFlights: React.FC<SimilarFlightsProps> = ({
  currentFlightId,
  from,
  to,
  departureTime,
}) => {
  const { t } = useTranslation();
  const { localize } = useEntityLocalization();
  const navigate = useNavigate();
  const [flights, setFlights] = useState<FlightVO[]>([]);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    let cancelled = false;
    const load = async () => {
      setLoading(true);
      const result = await fetchSimilarFlights(currentFlightId, from, to, departureTime);
      if (!cancelled) {
        setFlights(result);
        setLoading(false);
      }
    };
    load();
    return () => { cancelled = true; };
  }, [currentFlightId, from, to, departureTime]);

  const handleNavigate = useCallback(
    (id: number) => navigate(`/flight/${id}`),
    [navigate],
  );

  if (loading) {
    return (
      <Card className={styles.card} title={t('flight.similarFlights', { defaultValue: '同航线其他航班' })}>
        <Skeleton active paragraph={{ rows: 1 }} />
      </Card>
    );
  }

  if (flights.length === 0) {
    // Graceful empty state — don't render the section at all.
    return null;
  }

  return (
    <Card
      className={styles.card}
      title={
        <span className={styles.title}>
          {t('flight.similarFlights', { defaultValue: '同航线其他航班' })}
          <Tag color="purple" className={styles.tag}>{t('flight.forYouTag', { defaultValue: '为你推荐' })}</Tag>
        </span>
      }
    >
      <Row gutter={[12, 12]}>
        {flights.map((raw) => {
          const f = localize(raw);
          const dep = dayjs(f.departureTime);
          const arr = dayjs(f.arrivalTime);
          const dur = f.durationMinutes;
          const h = Math.floor(dur / 60);
          const m = dur % 60;
          return (
            <Col xs={24} sm={12} key={f.id}>
              <motion.div
                whileHover={{ y: -2 }}
                transition={{ duration: 0.2 }}
              >
                {/* 整卡可点仅作鼠标便利；键盘操作由右侧 CTA 按钮承担，
                    避免 aria-label 覆盖卡内可见文本（label-content-name-mismatch） */}
                {/* eslint-disable-next-line jsx-a11y/click-events-have-key-events, jsx-a11y/no-static-element-interactions */}
                <div
                  className={styles.flightItem}
                  onClick={() => handleNavigate(f.id)}
                >
                  <div className={styles.left}>
                    <div className={styles.flightNo}>{f.flightNo}</div>
                    <div className={styles.airline}>{f.airlineName}</div>
                  </div>
                  <div className={styles.middle}>
                    <div className={styles.time}>{dep.isValid() ? dep.format('HH:mm') : '--'}</div>
                    <div className={styles.routeLine}>
                      <SwapOutlined style={{ fontSize: 10, color: '#64748B' }} />
                    </div>
                    <div className={styles.time}>{arr.isValid() ? arr.format('HH:mm') : '--'}</div>
                  </div>
                  <div className={styles.right}>
                    <div className={styles.price}>
                      {f.economyPrice > 0 ? `¥${f.economyPrice}` : t('flight.viewPrice', { defaultValue: '查看价' })}
                    </div>
                    <div className={styles.duration}>{h}h{m > 0 ? `${m}m` : ''}</div>
                  </div>
                  <Button
                    type="primary"
                    size="small"
                    icon={<RightOutlined />}
                    className={styles.cta}
                    onClick={(e) => { e.stopPropagation(); handleNavigate(f.id); }}
                    aria-label={t('flight.viewFlightDetailAria', { flightNo: f.flightNo, defaultValue: `查看 ${f.flightNo} 详情` })}
                  />
                </div>
              </motion.div>
            </Col>
          );
        })}
      </Row>
    </Card>
  );
};

export default SimilarFlights;

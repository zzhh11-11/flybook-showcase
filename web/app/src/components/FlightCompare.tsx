import React, { useMemo } from 'react';
import { Drawer, Table, Tag, Button, Empty, Tooltip, Space, Typography } from 'antd';
import { CloseOutlined, CheckCircleFilled, MinusCircleFilled, SwapOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import dayjs from 'dayjs';
import type { FlightVO } from '../types';
import { useEntityLocalization } from '../hooks/useEntityLocalization';
import styles from './FlightCompare.module.css';

const { Text } = Typography;

interface FlightCompareProps {
  visible: boolean;
  flights: FlightVO[];
  onClose: () => void;
  onRemove: (id: number) => void;
}

interface CompareRow {
  key: string;
  label: string;
  values: (React.ReactNode | string)[];
  bestIndex?: number; // index into values array that is "best"
  worstIndex?: number;
  isPositiveBetter?: boolean; // true = higher is better, false = lower is better
}

const FlightCompare: React.FC<FlightCompareProps> = ({ visible, flights: rawFlights, onClose, onRemove }) => {
  const navigate = useNavigate();
  const { t } = useTranslation();
  const { localize } = useEntityLocalization();
  const flights = useMemo(() => rawFlights.map((f) => localize(f)), [rawFlights, localize]);

  const rows = useMemo<CompareRow[]>(() => {
    if (flights.length === 0) return [];
    // Compute best indices for some numeric rows. Guard against all-missing /
    // all-equal values which would otherwise incorrectly mark the first
    // flight as "best".
    const priceValues = flights.map(f => f.economyPrice);
    const minPriceIdx = priceValues.every(v => v == null)
      ? undefined
      : priceValues.indexOf(Math.min(...priceValues.filter((v): v is number => v != null)));
    const durValues = flights.map(f => f.durationMinutes);
    const minDurIdx = durValues.every(v => v == null)
      ? undefined
      : durValues.indexOf(Math.min(...durValues.filter((v): v is number => v != null)));
    const punctValues = flights.map(f => f.punctualityRate ?? 0);
    const maxPunctIdx = punctValues.every(v => v === 0)
      ? undefined
      : punctValues.indexOf(Math.max(...punctValues));
    const luggageValues = flights.map(f => f.luggageAllowance ?? 0);
    const maxLuggageIdx = luggageValues.every(v => v === 0)
      ? undefined
      : luggageValues.indexOf(Math.max(...luggageValues));
    const ecoSeats = flights.map(f => f.economySeats ?? 0);
    const maxEcoSeatsIdx = ecoSeats.every(v => v === 0)
      ? undefined
      : ecoSeats.indexOf(Math.max(...ecoSeats));

    return [
      {
        key: 'flightNo',
        label: t('flightCompare.flightNo'),
        values: flights.map(f => (
          <div>
            <Text strong>{f.flightNo}</Text>
            <br />
            <Text type="secondary" style={{ fontSize: 12 }}>{f.airlineName}</Text>
          </div>
        )),
      },
      {
        key: 'route',
        label: t('flightCompare.route'),
        values: flights.map(f => `${f.departureCity} → ${f.arrivalCity}`),
      },
      {
        key: 'time',
        label: t('flightCompare.time'),
        values: flights.map(f => (
          <div>
            <Text>{dayjs(f.departureTime).format('HH:mm')}</Text>
            <SwapOutlined style={{ margin: '0 4px', fontSize: 10, color: '#64748B' }} />
            <Text>{dayjs(f.arrivalTime).format('HH:mm')}</Text>
          </div>
        )),
      },
      {
        key: 'duration',
        label: t('flightCompare.duration'),
        values: flights.map(f => {
          const h = Math.floor((f.durationMinutes || 0) / 60);
          const m = (f.durationMinutes || 0) % 60;
          return t('flightCompare.durationFormat', { h, m });
        }),
        bestIndex: minDurIdx,
      },
      {
        key: 'price',
        label: t('flightCompare.economyPrice'),
        values: flights.map(f => (
          <Text strong style={{ color: '#EF4444' }}>¥{f.economyPrice ?? '-'}</Text>
        )),
        bestIndex: minPriceIdx,
      },
      {
        key: 'allPrices',
        label: t('flightCompare.cabinPrices'),
        values: flights.map(f => (
          <Space direction="vertical" size={0}>
            <span>{t('flightCompare.economyAbbr')} ¥{f.economyPrice ?? '-'}</span>
            <span>{t('flightCompare.businessAbbr')} ¥{f.businessPrice ?? '-'}</span>
            <span>{t('flightCompare.firstAbbr')} ¥{f.firstPrice ?? '-'}</span>
          </Space>
        )),
      },
      {
        key: 'punctuality',
        label: t('flightCompare.punctuality'),
        values: flights.map(f => `${Math.round(f.punctualityRate ?? 0)}%`),
        bestIndex: maxPunctIdx,
      },
      {
        key: 'luggage',
        label: t('flightCompare.luggage'),
        values: flights.map(f => `${f.luggageAllowance ?? 0}kg`),
        bestIndex: maxLuggageIdx,
      },
      {
        key: 'seats',
        label: t('flightCompare.seatsLeft'),
        values: flights.map(f => t('flightCompare.seatsSummary', { eco: f.economySeats ?? 0, biz: f.businessSeats ?? 0 })),
        bestIndex: maxEcoSeatsIdx,
      },
      {
        key: 'direct',
        label: t('flightCompare.directTransit'),
        values: flights.map(f => (
          <Tag color={f.isDirect ? 'green' : 'gold'}>{f.isDirect ? t('flightCompare.directLabel') : t('flightCompare.transitLabel')}</Tag>
        )),
      },
      {
        key: 'aircraft',
        label: t('flightCompare.aircraft'),
        values: flights.map(f => f.aircraftType || '-'),
      },
    ];
  }, [flights, t]);

  const handleBook = (id: number) => {
    onClose();
    navigate(`/flight/${id}`);
  };

  const tableData = rows.map(r => {
    const row: { key: string; label: string; [k: string]: unknown } = { key: r.key, label: r.label };
    r.values.forEach((v, i) => { row[`col${i}`] = v; });
    row.__bestIndex = r.bestIndex;
    return row;
  });

  const columns = [
    {
      title: t('flightCompare.compareItem'),
      dataIndex: 'label',
      key: 'label',
      width: 120,
      fixed: 'left' as const,
      render: (v: string) => <Text type="secondary" style={{ fontSize: 13 }}>{v}</Text>,
    },
    ...flights.map((f, i) => ({
      title: (
        <div className={styles.colHeader}>
          <Text strong style={{ display: 'block' }}>{f.flightNo}</Text>
          <Text type="secondary" style={{ fontSize: 12 }}>{f.airlineName}</Text>
        </div>
      ),
      dataIndex: `col${i}`,
      key: `col${i}`,
      align: 'center' as const,
      render: (v: React.ReactNode, row: { __bestIndex?: number }) => {
        const best = row.__bestIndex;
        const isBest = typeof best === 'number' && best === i;
        const showBestIcon = isBest && flights.length > 1;
        return (
          <div
            className={isBest ? styles.bestCell : ''}
            aria-label={isBest ? t('flightCompare.bestAria', { flightNo: f.flightNo }) : undefined}
          >
            {v}
            {showBestIcon && (
              <Tooltip title={t('flightCompare.bestValue')}>
                <CheckCircleFilled className={styles.bestIcon} />
              </Tooltip>
            )}
            {!isBest && typeof best === 'number' && flights.length > 1 && (
              <MinusCircleFilled className={styles.normalIcon} />
            )}
          </div>
        );
      },
    })),
  ];

  const drawerWidth = Math.min(900, typeof window !== 'undefined' ? window.innerWidth - 40 : 900);

  return (
    <Drawer
      title={t('flightCompare.title', { count: flights.length })}
      placement="right"
      width={drawerWidth}
      onClose={onClose}
      open={visible}
      destroyOnClose
      extra={
        <Button
          type="text"
          icon={<CloseOutlined />}
          onClick={onClose}
          aria-label={t('flightCompare.closePanel')}
        />
      }
    >
      {flights.length === 0 ? (
        <Empty description={t('flightCompare.empty')} />
      ) : (
        <>
          <div className={styles.flightHeaderRow}>
            {flights.map((f) => (
              <div key={f.id} className={styles.flightHeaderCard}>
                <Button
                  type="text"
                  size="small"
                  icon={<CloseOutlined />}
                  onClick={() => onRemove(f.id)}
                  className={styles.removeBtn}
                  aria-label={t('flightCompare.removeAria', { flightNo: f.flightNo })}
                />
                <div>
                  <Text strong style={{ fontSize: 16 }}>{f.flightNo}</Text>
                  <Tag color="blue" style={{ marginLeft: 8 }}>{f.airlineName}</Tag>
                </div>
                <div style={{ marginTop: 4 }}>
                  <Text style={{ fontSize: 18, fontWeight: 700, color: '#EF4444' }}>¥{f.economyPrice ?? '-'}</Text>
                </div>
                <Button
                  type="primary"
                  size="small"
                  block
                  style={{ marginTop: 8 }}
                  onClick={() => handleBook(f.id)}
                  aria-label={t('flightCompare.bookAria', { flightNo: f.flightNo })}
                >
                  {t('flightCompare.selectThis')}
                </Button>
              </div>
            ))}
          </div>
          <Table
            dataSource={tableData}
            columns={columns as never}
            pagination={false}
            size="small"
            bordered
            scroll={{ x: 'max-content' }}
            aria-label={t('flightCompare.detailAria')}
          />
        </>
      )}
    </Drawer>
  );
};

export default FlightCompare;

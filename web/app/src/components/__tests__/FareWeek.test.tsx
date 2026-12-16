import React from 'react';
import { render, fireEvent, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import FareWeek from '../FareWeek';

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (s: string) => s, i18n: { language: 'zh-CN' } }),
}));
vi.mock('../PriceTrendChart', () => ({ default: () => <div>trend</div> }));
vi.mock('../PriceCalendar', () => ({ default: () => <div>calendar</div> }));

const data = [
  { date: '2026-12-16', minPrice: 420, cabinClass: 'ECONOMY', availableFlights: 1 },
  { date: '2026-12-17', minPrice: null, cabinClass: null, availableFlights: 0 },
  { date: '2026-12-18', minPrice: 380, cabinClass: 'ECONOMY', availableFlights: 3 },
];

describe('FareWeek', () => {
  it('only requests a new date with available flights', () => {
    const select = vi.fn();
    render(<FareWeek data={data} selectedDate={data[0].date} loading={false} onDateSelect={select} />);
    fireEvent.click(screen.getByText('¥420'));
    fireEvent.click(screen.getByText('tripFinder.noFlight'));
    fireEvent.click(screen.getByText('¥380'));
    expect(select).toHaveBeenCalledTimes(1);
    expect(select).toHaveBeenCalledWith('2026-12-18');
  });

  it('keeps the price chart and calendar available on demand', () => {
    render(<FareWeek data={data} loading={false} onDateSelect={vi.fn()} />);
    expect(screen.queryByText('trend')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'tripFinder.viewTrend' }));
    expect(screen.getByText('trend')).toBeTruthy();
    expect(screen.getByText('calendar')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'tripFinder.hideTrend' }));
    expect(screen.queryByText('calendar')).toBeNull();
  });
});

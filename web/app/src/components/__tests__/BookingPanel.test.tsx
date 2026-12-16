import React from 'react';
import { describe, expect, it, vi, beforeEach } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import dayjs from 'dayjs';
import BookingPanel from '../BookingPanel';

const { navigate, parse } = vi.hoisted(() => ({ navigate: vi.fn(), parse: vi.fn() }));
vi.mock('react-router-dom', () => ({ useNavigate: () => navigate }));
vi.mock('../../api/search', () => ({ naturalLanguageSearch: parse }));
vi.mock('../../api/flights', () => ({
  getPriceCalendar: vi.fn(async () => ({
    code: 200,
    data: Array.from({ length: 7 }, (_, offset) => ({
      date: dayjs().add(offset, 'day').format('YYYY-MM-DD'),
      availableFlights: offset === 4 ? 0 : 1, minPrice: 500 + offset,
    })),
  })),
}));
vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key, i18n: { language: 'zh-CN' } }),
}));

const button = (name: string) => screen.getByRole('button', { name });
const tomorrow = () => dayjs().add(1, 'day').format('YYYY-MM-DD');

describe('BookingPanel', () => {
  beforeEach(() => {
    navigate.mockReset();
    parse.mockReset();
    render(<BookingPanel routes={[]} options={[
      { value: 'PEK', city: '北京', label: '北京 (PEK)' },
      { value: 'SHA', city: '上海', label: '上海 (SHA)' },
    ]} />);
  });

  it('swaps the departure and arrival airports before searching', () => {
    fireEvent.click(button('tripFinder.swap'));
    fireEvent.click(button('search.searchFlights'));
    expect(navigate).toHaveBeenCalledWith('/search?from=SHA&to=PEK&date=' + tomorrow());
  });

  it('uses the date chosen on the fare calendar and disables sold out days', async () => {
    const selection = await screen.findByRole('button', { name: /¥503/ });
    expect(screen.getByRole('button', { name: /—/ })).toBeDisabled();
    fireEvent.click(selection);
    const expected = dayjs().add(3, 'day').format('YYYY-MM-DD');
    expect(screen.getByLabelText('tripFinder.date')).toHaveValue(expected);
    expect(selection).toHaveAttribute('aria-pressed', 'true');
    fireEvent.click(button('search.searchFlights'));
    expect(navigate).toHaveBeenCalledWith('/search?from=PEK&to=SHA&date=' + expected);
  });

  it('accepts airport codes by keyboard and rejects identical airports', () => {
    const from = screen.getByRole('combobox', { name: 'tripFinder.from' });
    fireEvent.focus(from);
    fireEvent.change(from, { target: { value: 'sha' } });
    fireEvent.keyDown(from, { key: 'Enter' });
    expect(from).toHaveValue('上海');
    fireEvent.click(button('search.searchFlights'));
    expect(screen.getByRole('alert')).toHaveTextContent('tripFinder.different');
    expect(navigate).not.toHaveBeenCalled();
  });

  it('never searches with a stale airport after an unrecognized city', () => {
    const to = screen.getByRole('combobox', { name: 'tripFinder.to' });
    fireEvent.focus(to);
    fireEvent.change(to, { target: { value: 'unknown' } });
    fireEvent.blur(to);
    fireEvent.click(button('search.searchFlights'));
    expect(screen.getByRole('alert')).toHaveTextContent('tripFinder.choose');
    expect(navigate).not.toHaveBeenCalled();
  });

  it('validates the flight number and normalizes it for the tracker', () => {
    fireEvent.click(button('tripFinder.track'));
    const input = screen.getByLabelText('tripFinder.flight');
    fireEvent.change(input, { target: { value: 'XX' } });
    fireEvent.click(button('tripFinder.trackNow'));
    expect(screen.getByRole('alert')).toHaveTextContent('tripFinder.invalidFlight');
    expect(navigate).not.toHaveBeenCalled();
    fireEvent.change(input, { target: { value: 'ho 2576' } });
    fireEvent.click(button('tripFinder.trackNow'));
    expect(navigate).toHaveBeenCalledWith('/flight-tracker?flightNo=HO2576');
  });

  it('preserves the budget in a smart search', async () => {
    const date = tomorrow();
    parse.mockResolvedValueOnce({ parsed: { from: 'PEK', to: 'SHA', date, maxPrice: 800, preferDirect: true } });
    fireEvent.click(button('tripFinder.smart'));
    fireEvent.change(screen.getByLabelText('tripFinder.plan'), { target: { value: '明天北京到上海 800 以内' } });
    fireEvent.click(button('search.searchFlights'));
    await waitFor(() => expect(navigate).toHaveBeenCalledWith('/search?from=PEK&to=SHA&date=' + date + '&maxPrice=800'));
  });
});

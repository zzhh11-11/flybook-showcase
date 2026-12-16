import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import type { FlightVO } from '../../types';
import FlightCard from '../FlightCard';

vi.mock('../FavoriteButton', () => ({ default: () => null }));

const flight: FlightVO = {
  id: 1, flightNo: 'MU1234', airlineCode: 'MU', airlineName: '东方航空',
  departureAirportCode: 'PEK', departureAirportName: '首都机场', departureCity: '北京',
  arrivalAirportCode: 'SHA', arrivalAirportName: '虹桥机场', arrivalCity: '上海',
  departureTime: '2026-12-17T10:00:00', arrivalTime: '2026-12-17T12:00:00',
  durationMinutes: 120, status: 'NORMAL', punctualityRate: 95, isDirect: true,
  luggageAllowance: 20, economyPrice: 600, businessPrice: 1200, firstPrice: 0,
  economySeats: 30, businessSeats: 4, firstSeats: 0,
};

describe('FlightCard comparison', () => {
  it.each([
    { status: 'CANCELLED', atLimit: false, disabled: true },
    { status: 'NORMAL', atLimit: false, disabled: false },
    { status: 'DELAYED', atLimit: false, disabled: false },
    { status: 'NORMAL', atLimit: true, disabled: true },
  ])('$status with comparison limit reached = $atLimit', ({ status, atLimit, disabled }) => {
    render(
      <MemoryRouter future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
        <FlightCard flight={{ ...flight, status }} compareMode compareDisabled={atLimit} />
      </MemoryRouter>
    );
    const checkbox = screen.getByRole('checkbox') as HTMLInputElement;
    expect(checkbox.disabled).toBe(disabled);
  });
});

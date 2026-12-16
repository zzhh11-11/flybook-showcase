import { describe, it, expect, vi, beforeEach } from 'vitest';
import {
  searchFlights,
  getFlightDeals,
  getFlightById,
  getSeatsByFlightId,
} from '../flights';
import { getAirports } from '../airports';
import client from '../client';

vi.mock('../client', () => ({
  default: {
    get: vi.fn(),
    post: vi.fn(),
  },
}));

describe('flights API', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('loads home deals in one cancellable request without recording a flight search', async () => {
    const signal = new AbortController().signal;
    const flights = [{ id: 1, economyPrice: 500 }];
    vi.mocked(client.get).mockResolvedValueOnce({ data: { code: 200, data: flights } });
    expect(await getFlightDeals(['PEK-SHA', 'SHA-PEK'], signal)).toEqual(flights);
    expect(client.get).toHaveBeenCalledTimes(1);
    expect(client.get).toHaveBeenCalledWith('/api/flights/deals', {
      params: { routes: 'PEK-SHA,SHA-PEK' }, signal,
    });
  });

  it('honors Retry-After once when deals are rate limited', async () => {
    vi.useFakeTimers();
    try {
      const busy = { response: { status: 429, headers: { 'retry-after': '3' } } };
      vi.mocked(client.get).mockRejectedValueOnce(busy).mockRejectedValueOnce(busy);
      const result = expect(getFlightDeals(['PEK-SHA'])).rejects.toBe(busy);
      await vi.advanceTimersByTimeAsync(2999);
      expect(client.get).toHaveBeenCalledTimes(1);
      await vi.advanceTimersByTimeAsync(1);
      await result;
      expect(client.get).toHaveBeenCalledTimes(2);
    } finally {
      vi.useRealTimers();
    }
  });

  it('cancels a pending retry when leaving the page', async () => {
    vi.useFakeTimers();
    try {
      const controller = new AbortController();
      const busy = { response: { status: 429 } };
      vi.mocked(client.get).mockRejectedValueOnce(busy);
      const result = expect(getFlightDeals(['PEK-SHA'], controller.signal)).rejects.toBe(busy);
      await vi.advanceTimersByTimeAsync(200);
      controller.abort();
      await result;
      await vi.runAllTimersAsync();
      expect(client.get).toHaveBeenCalledTimes(1);
    } finally {
      vi.useRealTimers();
    }
  });

  it('searchFlights calls /api/flights/search with cleaned params', async () => {
    const responseData = {
      code: 200,
      message: 'success',
      data: [],
    };
    vi.mocked(client.get).mockResolvedValueOnce({ data: responseData });

    const params = {
      date: '2024-01-01',
      from: 'PEK',
      to: 'SHA',
      via: undefined,
      flightNo: '',
      autoTransit: true,
      flexible: false,
      ignoredArray: [] as string[],
    };

    const result = await searchFlights(params);

    expect(result).toEqual(responseData);
    expect(client.get).toHaveBeenCalledWith(
      '/api/flights/search',
      expect.objectContaining({
        params: {
          date: '2024-01-01',
          from: 'PEK',
          to: 'SHA',
          autoTransit: 'true',
          flexible: 'false',
        },
        paramsSerializer: expect.any(Function),
      }),
    );
  });

  it('getFlightById calls /api/flights/detail/:id', async () => {
    const responseData = {
      code: 200,
      message: 'success',
      data: { id: 123, flightNo: 'CA1234' },
    };
    vi.mocked(client.get).mockResolvedValueOnce({ data: responseData });

    const result = await getFlightById(123);

    expect(result).toEqual(responseData);
    expect(client.get).toHaveBeenCalledWith('/api/flights/detail/123');
  });

  it('getSeatsByFlightId calls /api/flights/detail/:id/seats', async () => {
    const responseData = {
      code: 200,
      message: 'success',
      data: [],
    };
    vi.mocked(client.get).mockResolvedValueOnce({ data: responseData });

    const result = await getSeatsByFlightId(123);

    expect(result).toEqual(responseData);
    expect(client.get).toHaveBeenCalledWith('/api/flights/detail/123/seats');
  });

  it('getAirports calls /api/flights/airports', async () => {
    const responseData = {
      code: 200,
      message: 'success',
      data: [{ id: 1, code: 'PEK', name: '首都机场', city: '北京' }],
    };
    vi.mocked(client.get).mockResolvedValueOnce({ data: responseData });

    const result = await getAirports();

    expect(result).toEqual(responseData);
    expect(client.get).toHaveBeenCalledWith('/api/flights/airports');
  });
});

/**
 * Error handling utilities.
 */

export interface ApiError {
  response?: {
    status?: number;
    data?: {
      message?: string;
    };
  };
}

export function getApiErrorMessage(err: unknown, fallback: string): string {
  if (err && typeof err === 'object' && 'response' in err) {
    const apiErr = err as ApiError;
    if (apiErr.response?.data?.message) return apiErr.response.data.message;
  }
  if (err instanceof Error) return err.message;
  return fallback;
}

export function isApiError(err: unknown): err is ApiError {
  return !!err && typeof err === 'object' && 'response' in err;
}

/**
 * Structured logging utility.
 *
 * Provides consistent, production-friendly logging with severity levels
 * and structured metadata for easier log aggregation and analysis.
 */

export type LogLevel = 'debug' | 'info' | 'warn' | 'error';

interface LogEntry {
  timestamp: string;
  level: LogLevel;
  message: string;
  context?: Record<string, unknown>;
  error?: {
    name?: string;
    message?: string;
    stack?: string;
  };
}

const LOG_LEVELS: Record<LogLevel, number> = {
  debug: 0,
  info: 1,
  warn: 2,
  error: 3,
};

const currentLevel = (): LogLevel => {
  const env = import.meta.env.VITE_LOG_LEVEL;
  if (env && env in LOG_LEVELS) {
    return env as LogLevel;
  }
  return import.meta.env.DEV ? 'debug' : 'error';
};

const shouldLog = (level: LogLevel): boolean => {
  return LOG_LEVELS[level] >= LOG_LEVELS[currentLevel()];
};

const formatMessage = (entry: LogEntry): string => {
  const base = `[${entry.timestamp}] [${entry.level.toUpperCase()}] ${entry.message}`;
  if (entry.context && Object.keys(entry.context).length > 0) {
    return `${base} ${JSON.stringify(entry.context)}`;
  }
  return base;
};

const sendToTelemetry = (entry: LogEntry): void => {
  /* eslint-disable no-console */
  // In production, this would send to an error tracking service
  // like Sentry, LogRocket, or a custom endpoint
  if (import.meta.env.PROD && entry.level === 'error') {
    try {
      // Example: navigator.sendBeacon('/api/logs', JSON.stringify(entry));
      // For now, we just log to console with structured format
      console.group(`[Error Telemetry] ${entry.message}`);
      console.log('Entry:', entry);
      console.groupEnd();
    } catch {
      // Ignore telemetry errors
    }
  }
  /* eslint-enable no-console */
};

const log = (level: LogLevel, message: string, context?: Record<string, unknown>, error?: Error): void => {
  if (!shouldLog(level)) return;

  const entry: LogEntry = {
    timestamp: new Date().toISOString(),
    level,
    message,
    context,
    error: error
      ? {
          name: error.name,
          message: error.message,
          stack: error.stack,
        }
      : undefined,
  };

  const formatted = formatMessage(entry);

  /* eslint-disable no-console */
  switch (level) {
    case 'debug':
      console.debug(formatted);
      break;
    case 'info':
      console.info(formatted);
      break;
    case 'warn':
      console.warn(formatted);
      break;
    case 'error':
      console.error(formatted);
      sendToTelemetry(entry);
      break;
  }
  /* eslint-enable no-console */
};

export const logger = {
  debug: (message: string, context?: Record<string, unknown>) => log('debug', message, context),
  info: (message: string, context?: Record<string, unknown>) => log('info', message, context),
  warn: (message: string, context?: Record<string, unknown>) => log('warn', message, context),
  error: (message: string, error?: Error, context?: Record<string, unknown>) =>
    log('error', message, context, error),
};

export default logger;

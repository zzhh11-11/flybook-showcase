/**
 * Browser-side OpenTelemetry tracing initialization.
 *
 * Sets up a WebTracerProvider that exports spans to the OTel Collector
 * (or Jaeger) via OTLP/HTTP.  Auto-instruments `fetch` and `XMLHttpRequest`
 * so that all outbound HTTP calls are traced automatically.
 *
 * The module is a side-effect-only import: placing `import './otel'` at the
 * application entry point is sufficient.
 *
 * Failures are handled silently so that a missing collector or network
 * issue never blocks the application from starting.
 */

import { trace } from '@opentelemetry/api';
import { WebTracerProvider, BatchSpanProcessor } from '@opentelemetry/sdk-trace-web';
import { OTLPTraceExporter } from '@opentelemetry/exporter-trace-otlp-http';
import { resourceFromAttributes } from '@opentelemetry/resources';
import { ATTR_SERVICE_NAME } from '@opentelemetry/semantic-conventions';
import { FetchInstrumentation } from '@opentelemetry/instrumentation-fetch';
import { XMLHttpRequestInstrumentation } from '@opentelemetry/instrumentation-xml-http-request';
import { registerInstrumentations } from '@opentelemetry/instrumentation';

// Only run in browser environments
if (typeof window === 'undefined') {
  throw new Error('otel.ts must only be imported in a browser context');
}

function initOtel(): void {
  const serviceName = 'flight-booking-frontend';

  const resource = resourceFromAttributes({
    [ATTR_SERVICE_NAME]: serviceName,
  });

  // Export spans to the OTel Collector (or Jaeger with OTLP receiver).
  // Configure via VITE_OTEL_EXPORTER_URL env var; default to local collector.
  // When the frontend is served behind a reverse-proxy the path /api/otel can
  // be used instead of the absolute collector URL.
  const otelUrl = import.meta.env.VITE_OTEL_EXPORTER_URL || 'http://localhost:4318/v1/traces';
  const exporter = new OTLPTraceExporter({ url: otelUrl });

  const provider = new WebTracerProvider({
    resource,
    spanProcessors: [new BatchSpanProcessor(exporter)],
  });
  provider.register();

  registerInstrumentations({
    instrumentations: [
      new FetchInstrumentation(),
      new XMLHttpRequestInstrumentation(),
    ],
  });

  // eslint-disable-next-line no-console
  console.debug(
    `[otel] Browser tracing initialized (service=${serviceName}, exporter=${otelUrl})`,
  );
}

// Graceful degradation: only initialise when the exporter URL is explicitly
// configured (via VITE_OTEL_EXPORTER_URL). In dev without a collector running,
// skip initialisation to avoid CORS errors in the console.
const otelExporterUrl = import.meta.env.VITE_OTEL_EXPORTER_URL;
if (otelExporterUrl) {
  try {
    initOtel();
  } catch (err) {
    // eslint-disable-next-line no-console
    console.warn('[otel] Failed to initialise OpenTelemetry —continuing without tracing:', err);
  }
}

// Named export so callers can obtain the tracer if needed.
export const appTracer = trace.getTracer('flight-booking-frontend');

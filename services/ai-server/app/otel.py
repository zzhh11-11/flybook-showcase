"""
OpenTelemetry initialization for the AI server.

Sets up a TracerProvider with OTLP HTTP export to the local collector.
If initialization fails, the service continues without tracing.

Local development mode:
  - Set OTEL_ENABLED=false to fully disable tracing.
  - When the default Jaeger endpoint is used outside Docker, initialization
    is skipped with a warning so local devs are not forced to run a collector.
"""

import os
import logging

# 容错导入：opentelemetry 全家桶在 chromadb 1.5.9 等传递依赖下可能
# 出现 proto-http 与 proto-common 版本不一致（_create_exp_backoff_generator
# 缺失）。这里用 try/except 兜底，tracing 失败不影响服务启动。
try:
    from opentelemetry import trace
    from opentelemetry.sdk.trace import TracerProvider
    from opentelemetry.sdk.resources import SERVICE_NAME, Resource
    from opentelemetry.exporter.otlp.proto.http.trace_exporter import OTLPSpanExporter
    from opentelemetry.sdk.trace.export import BatchSpanProcessor
    _OTEL_IMPORT_OK = True
    _OTEL_IMPORT_ERROR = None
except Exception as _import_err:  # pragma: no cover - defensive
    _OTEL_IMPORT_OK = False
    _OTEL_IMPORT_ERROR = str(_import_err)
    trace = None
    TracerProvider = None
    SERVICE_NAME = "service.name"
    Resource = None
    OTLPSpanExporter = None
    BatchSpanProcessor = None

logger = logging.getLogger(__name__)

# Whether tracing is enabled (env-controlled). Default: enabled.
OTEL_ENABLED = os.environ.get("OTEL_ENABLED", "true").lower() == "true"
# Default to jaeger:4318 for Docker network, localhost:4318 for local dev
OTEL_ENDPOINT = os.environ.get("OTEL_EXPORTER_OTLP_ENDPOINT", "http://jaeger:4318/v1/traces")

# Whether the endpoint was explicitly provided by the user.
_OTEL_ENDPOINT_CONFIGURED = os.environ.get("OTEL_EXPORTER_OTLP_ENDPOINT") is not None
# Heuristic: are we running inside Docker? The container env is set in Dockerfile.
_RUNNING_IN_DOCKER = os.environ.get("RUNNING_IN_DOCKER", "false").lower() == "true"

_otel_initialized = False


def init_otel() -> None:
    """Bootstrap OpenTelemetry tracing for the AI service.

    Configures a BatchSpanProcessor that sends spans to the OTLP HTTP
    endpoint (default Jaeger collector at jaeger:4318 in Docker).
    Call this once at startup, *before* the FastAPI application is created.
    """
    global _otel_initialized

    if not OTEL_ENABLED:
        logger.info("OpenTelemetry tracing disabled by OTEL_ENABLED=false")
        return

    if not _OTEL_IMPORT_OK:
        logger.warning(
            "OpenTelemetry tracing not initialized: import failed (%s). "
            "Continuing without tracing.",
            _OTEL_IMPORT_ERROR,
        )
        return

    # Local-dev guard: if the caller is relying on the default Docker-only
    # endpoint (jaeger:4318) but we are NOT running in Docker, skip init
    # to avoid noisy connection errors during development.
    if not _OTEL_ENDPOINT_CONFIGURED and not _RUNNING_IN_DOCKER:
        logger.warning(
            "OpenTelemetry tracing not initialized: default endpoint %s is only "
            "reachable inside Docker. Set OTEL_EXPORTER_OTLP_ENDPOINT or run with "
            "RUNNING_IN_DOCKER=true to enable tracing.",
            OTEL_ENDPOINT,
        )
        return

    try:
        resource = Resource(attributes={SERVICE_NAME: "ai-server"})
        provider = TracerProvider(resource=resource)
        exporter = OTLPSpanExporter(endpoint=OTEL_ENDPOINT)
        provider.add_span_processor(BatchSpanProcessor(exporter))
        trace.set_tracer_provider(provider)
        _otel_initialized = True
        logger.info("OpenTelemetry tracing initialized (service=ai-server, endpoint=%s)", OTEL_ENDPOINT)
    except Exception:
        logger.warning(
            "Failed to initialize OpenTelemetry – continuing without tracing",
            exc_info=True,
        )


def get_tracer(name: str):
    """获取 tracer 实例。如果 OTel 未初始化，返回 NoOp tracer。

    使用懒导入避免顶层循环依赖。当 tracing 未启用时，OpenTelemetry SDK
    会返回一个无副作用的 NoOp tracer，span 代码无需条件判断。
    """
    if not _OTEL_IMPORT_OK:
        # 返回一个最简 NoOp tracer，避免上层代码崩溃
        class _NoOpTracer:
            def start_span(self, *args, **kwargs):
                class _NoOpSpan:
                    def set_attribute(self, *args, **kwargs): pass
                    def set_attributes(self, *args, **kwargs): pass
                    def add_event(self, *args, **kwargs): pass
                    def record_exception(self, *args, **kwargs): pass
                    def set_status(self, *args, **kwargs): pass
                    def end(self, *args, **kwargs): pass
                    def __enter__(self): return self
                    def __exit__(self, *args): pass
                return _NoOpSpan()
            def start_as_current_span(self, *args, **kwargs):
                return self.start_span(*args, **kwargs)
        return _NoOpTracer()
    from opentelemetry.trace import get_tracer as _get_tracer
    return _get_tracer(name)


def is_tracing_enabled() -> bool:
    """返回 tracing 是否已启用并初始化。"""
    return _otel_initialized and OTEL_ENABLED and _OTEL_IMPORT_OK


def get_tracing_config() -> dict:
    """返回 tracing 配置状态（用于健康端点）。"""
    return {
        "enabled": OTEL_ENABLED,
        "initialized": _otel_initialized,
        "import_ok": _OTEL_IMPORT_OK,
        "import_error": _OTEL_IMPORT_ERROR,
        "endpoint": OTEL_ENDPOINT if OTEL_ENABLED else None,
        "service_name": "ai-server",
        "endpoint_configured": _OTEL_ENDPOINT_CONFIGURED,
        "running_in_docker": _RUNNING_IN_DOCKER,
    }

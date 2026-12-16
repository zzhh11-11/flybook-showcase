"""Agent-layer Prometheus metrics for AI service.

These metrics are exported via the /metrics endpoint alongside RAG metrics.
Metric names use agent_/orchestrator_/tool_ prefixes to avoid collisions.
"""
from prometheus_client import Counter, Histogram

# ── Tool call metrics ──────────────────────────────────────────────────
TOOL_CALLS_TOTAL = Counter(
    "tool_calls_total",
    "Tool calls executed by agents",
    ["agent_name", "tool_name", "status"],
)

# ── HTTP 请求指标 ──────────────────────────────────────────────
http_requests_total = Counter(
    'http_requests_total',
    'Total HTTP requests',
    ['method', 'path', 'status']
)

http_request_duration_seconds = Histogram(
    'http_request_duration_seconds',
    'HTTP request duration in seconds',
    ['method', 'path'],
    buckets=(0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0)
)

# ── LLM Token 使用量指标 ──────────────────────────────────────
llm_token_usage_total = Counter(
    'llm_token_usage_total',
    'Total LLM token usage',
    ['type', 'model']  # type: prompt | completion
)

llm_call_duration_seconds = Histogram(
    'llm_call_duration_seconds',
    'LLM call duration in seconds',
    ['model'],
    buckets=(0.1, 0.5, 1.0, 2.0, 5.0, 10.0, 30.0, 60.0)
)

# ── 流式可靠性指标 ──────────────────────────────────────────────
# SSE token 队列满时被丢弃的 token 数：非零说明客户端消费停滞/僵死。
STREAM_TOKENS_DROPPED_TOTAL = Counter(
    'stream_tokens_dropped_total',
    'Stream tokens dropped because the SSE token queue was full',
)

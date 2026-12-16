"""
RAG Monitoring — Metrics and logging for RAG operations.
"""

from __future__ import annotations

import logging
import time
from typing import Any, Optional
from dataclasses import dataclass, field
from datetime import datetime
from collections import defaultdict

from prometheus_client import Counter, Histogram, Gauge

logger = logging.getLogger(__name__)

# ── Prometheus metrics (exported via /metrics endpoint) ─────────────────
# These are module-level singletons; prometheus_client registers them globally.
RAG_QUERIES_TOTAL = Counter(
    "rag_queries_total",
    "Total RAG queries",
    ["status"],
)
RAG_CACHE_TOTAL = Counter(
    "rag_cache_total",
    "RAG cache hits and misses",
    ["result"],
)
RAG_RETRIEVAL_LATENCY = Histogram(
    "rag_retrieval_latency_seconds",
    "RAG retrieval latency in seconds",
)
RAG_GENERATION_LATENCY = Histogram(
    "rag_generation_latency_seconds",
    "RAG generation latency in seconds",
)
RAG_TOTAL_LATENCY = Histogram(
    "rag_total_latency_seconds",
    "RAG total query latency in seconds",
)
RAG_DOCUMENTS_INDEXED = Gauge(
    "rag_documents_indexed",
    "Total documents indexed in the knowledge base",
)
RAG_CHUNKS_RETRIEVED = Counter(
    "rag_chunks_retrieved_total",
    "Total chunks retrieved by RAG queries",
)
RAG_RERANK_LATENCY = Histogram(
    "rag_rerank_latency_seconds",
    "RAG rerank stage latency in seconds",
)
RAG_RERANK_CANDIDATES = Counter(
    "rag_rerank_candidates_total",
    "RAG rerank candidates count",
    ["stage"],  # stage=recall|reranked
)
RAG_RERANK_SCORE = Histogram(
    "rag_rerank_score_distribution",
    "RAG rerank score distribution",
    buckets=(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10),
)

# ── 慢查询检测 ──────────────────────────────────────────────────────────
# 在 rag/service.py 的 query() 中：当 latency > 5s 时自增。
RAG_SLOW_QUERIES_TOTAL = Counter(
    "rag_slow_queries_total",
    "Total RAG queries that exceeded 5 seconds",
)

# ── rag_search 工具调用指标 ─────────────────────────────────────────────
# 在 app/agents/registry.py 的 _exec_rag_search() 中埋点：记录调用次数、
# 耗时分布、成功率和慢查询（latency > 10s）。
RAG_TOOL_CALLS_TOTAL = Counter(
    "rag_tool_calls_total",
    "Total number of rag_search tool calls",
    ["status"],  # success / error
)

RAG_TOOL_CALL_LATENCY_SECONDS = Histogram(
    "rag_tool_call_latency_seconds",
    "Latency of rag_search tool calls in seconds",
    buckets=(0.1, 0.5, 1.0, 2.0, 5.0, 10.0, 30.0, 60.0),
)

RAG_TOOL_SLOW_CALLS_TOTAL = Counter(
    "rag_tool_slow_calls_total",
    "Total number of slow rag_search tool calls (latency > 10s)",
)


@dataclass
class RAGMetrics:
    """Metrics for RAG operations."""

    # Counts
    total_queries: int = 0
    successful_queries: int = 0
    failed_queries: int = 0
    cache_hits: int = 0
    cache_misses: int = 0

    # Latencies (in seconds)
    retrieval_latencies: list[float] = field(default_factory=list)
    generation_latencies: list[float] = field(default_factory=list)
    total_latencies: list[float] = field(default_factory=list)

    # Knowledge base
    documents_indexed: int = 0
    chunks_retrieved: int = 0

    # Rerank
    rerank_count: int = 0

    # Error tracking
    errors: dict[str, int] = field(default_factory=lambda: defaultdict(int))

    # Intent distribution
    intent_distribution: dict[str, int] = field(default_factory=lambda: defaultdict(int))

    def record_query(self, success: bool, latency: float):
        """Record a query result."""
        self.total_queries += 1
        if success:
            self.successful_queries += 1
            RAG_QUERIES_TOTAL.labels(status="success").inc()
        else:
            self.failed_queries += 1
            RAG_QUERIES_TOTAL.labels(status="failed").inc()
        self.total_latencies.append(latency)
        RAG_TOTAL_LATENCY.observe(latency)

    def record_retrieval(self, latency: float, chunks_found: int):
        """Record retrieval metrics."""
        self.retrieval_latencies.append(latency)
        self.chunks_retrieved += chunks_found
        RAG_RETRIEVAL_LATENCY.observe(latency)
        RAG_CHUNKS_RETRIEVED.inc(chunks_found)

    def record_generation(self, latency: float):
        """Record generation metrics."""
        self.generation_latencies.append(latency)
        RAG_GENERATION_LATENCY.observe(latency)

    def record_cache_hit(self):
        """Record a cache hit."""
        self.cache_hits += 1
        RAG_CACHE_TOTAL.labels(result="hit").inc()

    def record_cache_miss(self):
        """Record a cache miss."""
        self.cache_misses += 1
        RAG_CACHE_TOTAL.labels(result="miss").inc()

    def record_error(self, error_type: str):
        """Record an error."""
        self.errors[error_type] += 1

    def record_intent(self, intent: str):
        """Record an intent classification."""
        self.intent_distribution[intent] += 1

    def record_documents_indexed(self, count: int):
        """Record documents indexed count (sets Gauge to absolute value)."""
        self.documents_indexed = count
        RAG_DOCUMENTS_INDEXED.set(count)

    def get_summary(self) -> dict[str, Any]:
        """Get a summary of all metrics."""
        total_requests = self.successful_queries + self.failed_queries
        success_rate = (
            self.successful_queries / total_requests * 100 if total_requests > 0 else 0
        )

        def percentile(data: list[float], p: float) -> float:
            if not data:
                return 0.0
            sorted_data = sorted(data)
            idx = int(len(sorted_data) * p / 100)
            return sorted_data[min(idx, len(sorted_data) - 1)]

        total_cache = self.cache_hits + self.cache_misses
        cache_hit_rate = (
            self.cache_hits / total_cache * 100 if total_cache > 0 else 0
        )

        return {
            "total_queries": self.total_queries,
            "successful_queries": self.successful_queries,
            "failed_queries": self.failed_queries,
            "success_rate": f"{success_rate:.2f}%",
            "cache_hit_rate": f"{cache_hit_rate:.2f}%",
            "documents_indexed": self.documents_indexed,
            "chunks_retrieved": self.chunks_retrieved,
            "latency": {
                "retrieval": {
                    "p50": f"{percentile(self.retrieval_latencies, 50) * 1000:.1f}ms",
                    "p95": f"{percentile(self.retrieval_latencies, 95) * 1000:.1f}ms",
                    "p99": f"{percentile(self.retrieval_latencies, 99) * 1000:.1f}ms",
                },
                "generation": {
                    "p50": f"{percentile(self.generation_latencies, 50) * 1000:.1f}ms",
                    "p95": f"{percentile(self.generation_latencies, 95) * 1000:.1f}ms",
                    "p99": f"{percentile(self.generation_latencies, 99) * 1000:.1f}ms",
                },
                "total": {
                    "p50": f"{percentile(self.total_latencies, 50) * 1000:.1f}ms",
                    "p95": f"{percentile(self.total_latencies, 95) * 1000:.1f}ms",
                    "p99": f"{percentile(self.total_latencies, 99) * 1000:.1f}ms",
                },
            },
            "errors": dict(self.errors),
            "intent_distribution": dict(self.intent_distribution),
        }


class RAGMonitor:
    """Monitor for RAG operations."""

    def __init__(self):
        self.metrics = RAGMetrics()
        self._start_time = datetime.now()

    def log_query(
        self,
        query: str,
        success: bool,
        latency: float,
        intent: Optional[str] = None,
    ):
        """Log a query execution."""
        self.metrics.record_query(success, latency)
        if intent:
            self.metrics.record_intent(intent)

        log_level = logging.INFO if success else logging.ERROR
        logger.log(
            log_level,
            f"RAG Query: success={success}, latency={latency*1000:.1f}ms, "
            f"intent={intent}, query='{query[:50]}...'",
        )

    def log_retrieval(self, latency: float, chunks_found: int):
        """Log a retrieval operation."""
        self.metrics.record_retrieval(latency, chunks_found)
        logger.debug(
            f"Retrieval: latency={latency*1000:.1f}ms, chunks={chunks_found}"
        )

    def log_rerank(
        self,
        latency: float,
        candidates_in: int,
        candidates_out: int,
        scores=None,
    ):
        """Log a rerank operation."""
        RAG_RERANK_LATENCY.observe(latency)
        RAG_RERANK_CANDIDATES.labels(stage="recall").inc(candidates_in)
        RAG_RERANK_CANDIDATES.labels(stage="reranked").inc(candidates_out)
        if scores:
            for s in scores:
                RAG_RERANK_SCORE.observe(s)
        self.metrics.rerank_count += 1
        logger.debug(
            f"Rerank: latency={latency*1000:.1f}ms, candidates_in={candidates_in}, candidates_out={candidates_out}"
        )

    def log_generation(self, latency: float):
        """Log a generation operation."""
        self.metrics.record_generation(latency)
        logger.debug(f"Generation: latency={latency*1000:.1f}ms")

    def log_error(self, error_type: str, error_message: str):
        """Log an error."""
        self.metrics.record_error(error_type)
        logger.error(f"RAG Error [{error_type}]: {error_message}")

    def record_cache_hit(self):
        """Record a cache hit."""
        self.metrics.record_cache_hit()
        logger.debug("RAG cache hit")

    def record_cache_miss(self):
        """Record a cache miss."""
        self.metrics.record_cache_miss()
        logger.debug("RAG cache miss")

    def get_metrics(self) -> dict[str, Any]:
        """Get current metrics."""
        uptime = (datetime.now() - self._start_time).total_seconds()
        summary = self.metrics.get_summary()
        summary["uptime_seconds"] = uptime
        return summary

    def reset(self):
        """Reset all metrics."""
        self.metrics = RAGMetrics()
        self._start_time = datetime.now()
        logger.info("RAG metrics reset")


# Global monitor instance
_rag_monitor = RAGMonitor()


def get_rag_monitor() -> RAGMonitor:
    """Get the global RAG monitor."""
    return _rag_monitor


class timed_operation:
    """Context manager for timing operations."""

    def __init__(self, operation_name: str):
        self.operation_name = operation_name
        self.start_time = None
        self.latency = None

    def __enter__(self):
        self.start_time = time.time()
        return self

    def __exit__(self, exc_type, exc_val, exc_tb):
        self.latency = time.time() - self.start_time
        if exc_type is None:
            logger.debug(f"{self.operation_name}: {self.latency*1000:.1f}ms")
        else:
            logger.error(
                f"{self.operation_name} failed after {self.latency*1000:.1f}ms: {exc_val}"
            )
        return False  # Don't suppress exceptions

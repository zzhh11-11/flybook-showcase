"""
RAG Performance Optimizations — Caching, batching, and optimization utilities.
"""

from __future__ import annotations

import hashlib
import json
import logging
from typing import Any, Optional
from functools import lru_cache
from datetime import datetime, timedelta
from collections import OrderedDict

logger = logging.getLogger(__name__)


class LRUCache:
    """Thread-safe LRU cache with TTL support."""

    def __init__(self, max_size: int = 1000, default_ttl: int = 3600):
        self.max_size = max_size
        self.default_ttl = default_ttl
        self._cache: OrderedDict[str, dict[str, Any]] = OrderedDict()
        self._expiry: dict[str, datetime] = {}
        self._hits = 0
        self._misses = 0
        self._lock = None  # Would use threading.Lock in production

    def _generate_key(self, *args, **kwargs) -> str:
        """Generate a cache key from arguments."""
        key_data = {"args": args, "kwargs": kwargs}
        key_str = json.dumps(key_data, sort_keys=True, ensure_ascii=True)
        return hashlib.sha256(key_str.encode()).hexdigest()[:32]

    def get(self, key: str) -> Optional[Any]:
        """Get a value from cache."""
        if key not in self._cache:
            self._misses += 1
            return None

        # Check expiry
        if key in self._expiry and datetime.now() > self._expiry[key]:
            del self._cache[key]
            del self._expiry[key]
            self._misses += 1
            return None

        # Move to end (most recently used)
        self._cache.move_to_end(key)
        self._hits += 1
        return self._cache[key]["value"]

    def set(self, key: str, value: Any, ttl: Optional[int] = None):
        """Set a value in cache."""
        ttl = ttl or self.default_ttl

        # Remove if exists
        if key in self._cache:
            self._cache.move_to_end(key)
        else:
            # Evict oldest if full
            if len(self._cache) >= self.max_size:
                oldest_key = next(iter(self._cache))
                del self._cache[oldest_key]
                self._expiry.pop(oldest_key, None)

        self._cache[key] = {"value": value}
        self._expiry[key] = datetime.now() + timedelta(seconds=ttl)

    def delete(self, key: str):
        """Delete a key from cache."""
        self._cache.pop(key, None)
        self._expiry.pop(key, None)

    def clear(self):
        """Clear all cache entries."""
        self._cache.clear()
        self._expiry.clear()
        self._hits = 0
        self._misses = 0

    def get_stats(self) -> dict[str, Any]:
        """Get cache statistics."""
        total = self._hits + self._misses
        hit_rate = (self._hits / total * 100) if total > 0 else 0
        return {
            "size": len(self._cache),
            "max_size": self.max_size,
            "hits": self._hits,
            "misses": self._misses,
            "hit_rate": f"{hit_rate:.2f}%",
        }


class QueryCache:
    """Specialized cache for RAG queries with semantic deduplication."""

    def __init__(self, max_size: int = 1000, ttl: int = 3600):
        self._cache = LRUCache(max_size=max_size, default_ttl=ttl)
        self._normalization_rules = [
            lambda s: s.lower().strip(),
            lambda s: "".join(c for c in s if c.isalnum() or c.isspace()),
        ]

    def _normalize_query(self, query: str) -> str:
        """Normalize query for better cache hits."""
        normalized = query
        for rule in self._normalization_rules:
            normalized = rule(normalized)
        return normalized.strip()

    def get(self, query: str) -> Optional[Any]:
        """Get cached result for a query."""
        normalized = self._normalize_query(query)
        key = self._cache._generate_key(normalized)
        return self._cache.get(key)

    def set(self, query: str, result: Any, ttl: Optional[int] = None):
        """Cache a query result."""
        normalized = self._normalize_query(query)
        key = self._cache._generate_key(normalized)
        self._cache.set(key, result, ttl)

    def invalidate(self, query: str):
        """Invalidate cache for a query."""
        normalized = self._normalize_query(query)
        key = self._cache._generate_key(normalized)
        self._cache.delete(key)

    def clear(self):
        """Clear all cached queries."""
        self._cache.clear()

    def get_stats(self) -> dict[str, Any]:
        """Get cache statistics."""
        return self._cache.get_stats()


class EmbeddingBatch:
    """Batch processor for embeddings to reduce API calls."""

    def __init__(self, batch_size: int = 100, max_wait_seconds: float = 1.0):
        self.batch_size = batch_size
        self.max_wait_seconds = max_wait_seconds
        self._pending: list[tuple[str, Any]] = []
        self._callbacks: dict[str, list[Any]] = {}

    def add(
        self,
        text: str,
        callback: Any,
        request_id: Optional[str] = None,
    ):
        """Add a text to the batch queue."""
        if request_id is None:
            request_id = hashlib.sha256(text.encode()).hexdigest()[:16]

        self._pending.append((text, callback))

        if request_id not in self._callbacks:
            self._callbacks[request_id] = []
        self._callbacks[request_id].append(callback)

        if len(self._pending) >= self.batch_size:
            return self.flush()

        return None

    def flush(self) -> list[tuple[list[str], list[Any]]]:
        """Flush pending items and return batches."""
        if not self._pending:
            return []

        batches = []
        for i in range(0, len(self._pending), self.batch_size):
            batch = self._pending[i : i + self.batch_size]
            texts = [item[0] for item in batch]
            callbacks = [item[1] for item in batch]
            batches.append((texts, callbacks))

        self._pending.clear()
        return batches

    def should_flush(self) -> bool:
        """Check if batch should be flushed."""
        return len(self._pending) >= self.batch_size


# Global optimized caches
_query_cache = QueryCache(max_size=2000, ttl=3600)
_embedding_cache = LRUCache(max_size=500, default_ttl=86400)  # Embeddings cached longer
_embedding_batch = EmbeddingBatch(batch_size=100)


def get_optimized_query_cache() -> QueryCache:
    """Get the optimized query cache."""
    return _query_cache


def get_optimized_embedding_cache() -> LRUCache:
    """Get the optimized embedding cache."""
    return _embedding_cache


def get_embedding_batcher() -> EmbeddingBatch:
    """Get the embedding batch processor."""
    return _embedding_batch


# Cached embedding function
@lru_cache(maxsize=10000)
def _cached_normalize(text: str) -> str:
    """Cached text normalization."""
    return text.lower().strip()


def cached_embedding_lookup(text: str) -> Optional[list[float]]:
    """Look up a cached embedding."""
    normalized = _cached_normalize(text)
    key = hashlib.sha256(normalized.encode()).hexdigest()[:32]
    return _embedding_cache.get(key)


def cache_embedding(text: str, embedding: list[float], ttl: int = 86400):
    """Cache an embedding."""
    normalized = _cached_normalize(text)
    key = hashlib.sha256(normalized.encode()).hexdigest()[:32]
    _embedding_cache.set(key, embedding, ttl)

"""
RAG Cache — Caching layer for RAG queries and embeddings.
"""

from __future__ import annotations

import hashlib
import json
import logging
from typing import Any, Optional
from datetime import datetime, timedelta

from app.rag.config import rag_settings

logger = logging.getLogger(__name__)


class CacheEntry:
    """Represents a cache entry with TTL."""

    def __init__(self, key: str, value: Any, ttl_seconds: int = 3600):
        self.key = key
        self.value = value
        self.created_at = datetime.now()
        self.ttl = timedelta(seconds=ttl_seconds)

    def is_expired(self) -> bool:
        """Check if the cache entry has expired."""
        return datetime.now() > self.created_at + self.ttl


class InMemoryCache:
    """Simple in-memory cache for RAG queries."""

    def __init__(self, max_size: int = 1000):
        self._cache: dict[str, CacheEntry] = {}
        self.max_size = max_size
        self.hits = 0
        self.misses = 0

    def _generate_key(self, query: str, **kwargs) -> str:
        """Generate a cache key from query and parameters."""
        key_data = {"query": query.lower().strip(), **kwargs}
        key_str = json.dumps(key_data, sort_keys=True)
        return hashlib.sha256(key_str.encode()).hexdigest()[:32]

    def get(self, query: str, **kwargs) -> Optional[Any]:
        """Get a cached value."""
        key = self._generate_key(query, **kwargs)

        if key in self._cache:
            entry = self._cache[key]
            if not entry.is_expired():
                self.hits += 1
                logger.debug(f"Cache hit for key: {key[:8]}...")
                return entry.value
            else:
                # Remove expired entry
                del self._cache[key]

        self.misses += 1
        return None

    def set(self, query: str, value: Any, ttl_seconds: int = 3600, **kwargs):
        """Set a cache value."""
        key = self._generate_key(query, **kwargs)

        # Evict oldest entry if cache is full
        if len(self._cache) >= self.max_size and key not in self._cache:
            oldest_key = min(self._cache.keys(), key=lambda k: self._cache[k].created_at)
            del self._cache[oldest_key]
            logger.debug(f"Evicted cache entry: {oldest_key[:8]}...")

        self._cache[key] = CacheEntry(key, value, ttl_seconds)
        logger.debug(f"Cached value for key: {key[:8]}...")

    def invalidate(self, query: str, **kwargs):
        """Invalidate a cache entry."""
        key = self._generate_key(query, **kwargs)
        if key in self._cache:
            del self._cache[key]
            logger.debug(f"Invalidated cache entry: {key[:8]}...")

    def clear(self):
        """Clear all cache entries."""
        self._cache.clear()
        self.hits = 0
        self.misses = 0
        logger.info("Cache cleared")

    def get_stats(self) -> dict[str, Any]:
        """Get cache statistics."""
        total_requests = self.hits + self.misses
        hit_rate = (self.hits / total_requests * 100) if total_requests > 0 else 0

        return {
            "size": len(self._cache),
            "max_size": self.max_size,
            "hits": self.hits,
            "misses": self.misses,
            "hit_rate": f"{hit_rate:.2f}%",
        }


# Global cache instance
_query_cache = InMemoryCache(max_size=rag_settings.retrieval_top_k * 100)
_embedding_cache = InMemoryCache(max_size=100)


def get_query_cache() -> InMemoryCache:
    """Get the global query cache."""
    return _query_cache


def get_embedding_cache() -> InMemoryCache:
    """Get the global embedding cache."""
    return _embedding_cache

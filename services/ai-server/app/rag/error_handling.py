"""
RAG Error Handling — Retry and fallback mechanisms.
"""

from __future__ import annotations

import logging
from typing import Any, Callable, TypeVar
from functools import wraps
import time

logger = logging.getLogger(__name__)

T = TypeVar("T")


class RAGError(Exception):
    """Base exception for RAG errors."""

    pass


class RetrievalError(RAGError):
    """Error during document retrieval."""

    pass


class EmbeddingError(RAGError):
    """Error during embedding generation."""

    pass


class GenerationError(RAGError):
    """Error during response generation."""

    pass


def retry_with_backoff(
    max_retries: int = 3,
    base_delay: float = 1.0,
    max_delay: float = 30.0,
    exponential_base: float = 2.0,
):
    """Decorator for retrying functions with exponential backoff.

    Args:
        max_retries: Maximum number of retry attempts
        base_delay: Initial delay in seconds
        max_delay: Maximum delay between retries
        exponential_base: Base for exponential backoff
    """

    def decorator(func: Callable[..., T]) -> Callable[..., T]:
        @wraps(func)
        def wrapper(*args, **kwargs) -> T:
            last_exception = None

            for attempt in range(max_retries + 1):
                try:
                    return func(*args, **kwargs)
                except Exception as e:
                    last_exception = e
                    if attempt < max_retries:
                        delay = min(base_delay * (exponential_base**attempt), max_delay)
                        logger.warning(
                            f"Attempt {attempt + 1}/{max_retries + 1} failed for {func.__name__}: {e}. "
                            f"Retrying in {delay:.1f}s..."
                        )
                        time.sleep(delay)
                    else:
                        logger.error(
                            f"All {max_retries + 1} attempts failed for {func.__name__}"
                        )

            raise last_exception

        return wrapper

    return decorator


class FallbackGenerator:
    """Generate fallback responses when RAG fails."""

    def __init__(self):
        self.fallback_responses = {
            "retrieval_failed": "抱歉，知识库暂时无法检索相关信息，建议您联系人工客服获取帮助。",
            "generation_failed": "抱歉，AI 服务暂时不可用，请稍后重试。",
            "no_results": "抱歉，知识库中暂无相关信息，建议您联系人工客服。",
            "timeout": "抱歉，查询超时，请稍后重试。",
        }

    def get_fallback(self, reason: str) -> str:
        """Get fallback response for a given reason."""
        return self.fallback_responses.get(
            reason, "抱歉，服务暂时不可用，请稍后重试。"
        )

    def add_fallback(self, reason: str, response: str):
        """Add a custom fallback response."""
        self.fallback_responses[reason] = response


# Global fallback generator
_fallback_generator = FallbackGenerator()


def get_fallback_generator() -> FallbackGenerator:
    """Get the global fallback generator."""
    return _fallback_generator

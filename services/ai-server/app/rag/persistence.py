"""
LangGraph Persistence — Checkpoint persistence for LangGraph agents.

Supports:
- Memory (default, for development)
- Redis (recommended for production)
- SQLite (file-based, for simple deployments)
"""

from __future__ import annotations

import logging
from typing import Any, Optional

from app.config import settings

logger = logging.getLogger(__name__)


class CheckpointConfig:
    """Configuration for LangGraph checkpoint persistence."""

    def __init__(
        self,
        backend: str = "memory",
        redis_url: Optional[str] = None,
        sqlite_path: Optional[str] = None,
    ):
        self.backend = backend
        self.redis_url = redis_url or "redis://localhost:6379"
        self.sqlite_path = sqlite_path or "./data/checkpoints/checkpoints.db"
        # AsyncRedisSaver 单例缓存：确保 graph 编译与 lifespan asetup 用同一实例，
        # 且 redis async 客户端绑定到正确的（uvicorn）事件循环。
        self._async_redis_saver: Any = None

    def get_checkpointer(self):
        """Get the configured checkpointer."""
        if self.backend == "redis":
            return self._get_redis_checkpointer()
        elif self.backend == "sqlite":
            return self._get_sqlite_checkpointer()
        else:
            return self._get_memory_checkpointer()

    def _get_memory_checkpointer(self):
        """Get memory-based checkpointer (development only)."""
        from langgraph.checkpoint.memory import MemorySaver

        logger.info("Using in-memory checkpointer (not for production)")
        return MemorySaver()

    def _get_redis_checkpointer(self):
        """Get Redis-based checkpointer (production recommended).

        AsyncRedisSaver 的 redis async 客户端必须在「实际使用它的事件循环」
        （uvicorn 请求 loop）里创建/绑定。旧实现在独立线程的临时 loop 里调
        ``asetup``，该 loop 关闭后客户端连接失效，uvicorn loop 复用时报
        ``Event loop is closed`` → ``aget_tuple`` 加载历史失败、记忆无法持久化。

        现改为：**仅创建 saver 单例（不在此调 asetup）**，``asetup`` 由应用
        ``lifespan`` 在 uvicorn loop 内调用（见 ``app.main``），从而把 redis
        客户端正确绑定到长期运行的请求 loop。
        """
        try:
            from langgraph.checkpoint.redis import AsyncRedisSaver

            if self._async_redis_saver is None:
                self._async_redis_saver = AsyncRedisSaver(redis_url=self.redis_url)
                from app.config import redact_url_credentials
                logger.info(f"Using AsyncRedisSaver checkpointer: {redact_url_credentials(self.redis_url)}")
            return self._async_redis_saver
        except ImportError:
            logger.warning(
                "AsyncRedisSaver not available, falling back to memory"
            )
            return self._get_memory_checkpointer()
        except Exception as e:
            logger.error(f"Failed to initialize AsyncRedisSaver: {e}")
            return self._get_memory_checkpointer()

    def _get_sqlite_checkpointer(self):
        """Get SQLite-based checkpointer (simple deployments).

        LangGraph's ``astream_events`` invokes async checkpoint methods
        (``aget_tuple``, ``aput``, etc.). The synchronous ``SqliteSaver``
        leaves these as ``NotImplementedError``, so we must use
        ``AsyncSqliteSaver`` to support both sync and async graph execution.
        ``AsyncSqliteSaver`` requires async initialization via ``asetup``.
        """
        try:
            import asyncio
            from pathlib import Path

            # Ensure directory exists
            db_path = Path(self.sqlite_path)
            db_path.parent.mkdir(parents=True, exist_ok=True)

            from langgraph.checkpoint.sqlite.aio import AsyncSqliteSaver

            saver = AsyncSqliteSaver.from_conn_string(
                f"sqlite:///{self.sqlite_path}"
            )

            # If from_conn_string returns a context manager, enter it.
            # For async context managers, drive with a fresh event loop.
            if hasattr(saver, "__aenter__") and not isinstance(saver, type):
                loop = asyncio.new_event_loop()
                try:
                    saver = loop.run_until_complete(saver.__aenter__())
                finally:
                    loop.close()

            logger.info(f"Using AsyncSqliteSaver checkpointer: {self.sqlite_path}")
            return saver
        except ImportError:
            logger.warning(
                "AsyncSqliteSaver not available, falling back to memory"
            )
            return self._get_memory_checkpointer()
        except Exception as e:
            logger.error(f"Failed to initialize AsyncSqliteSaver: {e}")
            return self._get_memory_checkpointer()


# Global checkpoint config
_checkpoint_config: Optional[CheckpointConfig] = None


def get_checkpoint_config() -> CheckpointConfig:
    """Get the global checkpoint configuration."""
    global _checkpoint_config
    if _checkpoint_config is None:
        backend = settings.langgraph_checkpoint_backend
        redis_url = settings.langgraph_redis_url or settings.redis_url
        sqlite_path = settings.langgraph_sqlite_path

        _checkpoint_config = CheckpointConfig(
            backend=backend,
            redis_url=redis_url,
            sqlite_path=sqlite_path,
        )
    return _checkpoint_config


def get_checkpointer():
    """Get the configured checkpointer instance."""
    config = get_checkpoint_config()
    return config.get_checkpointer()


class ThreadManager:
    """Manage conversation threads for LangGraph agents."""

    def __init__(self, max_threads: int = 10000):
        self.max_threads = max_threads
        self._threads: dict[str, dict[str, Any]] = {}

    def create_thread(
        self,
        thread_id: str,
        metadata: Optional[dict[str, Any]] = None,
    ) -> dict[str, Any]:
        """Create a new conversation thread."""
        if len(self._threads) >= self.max_threads:
            # Evict oldest thread
            oldest = min(self._threads.keys(), key=lambda k: self._threads[k].get("last_access", 0))
            del self._threads[oldest]

        thread_info = {
            "thread_id": thread_id,
            "created_at": None,  # Would use datetime
            "last_access": None,  # Would use datetime
            "metadata": metadata or {},
            "message_count": 0,
        }
        self._threads[thread_id] = thread_info
        return thread_info

    def get_thread(self, thread_id: str) -> Optional[dict[str, Any]]:
        """Get thread info."""
        thread = self._threads.get(thread_id)
        if thread:
            thread["last_access"] = None  # Would update timestamp
        return thread

    def delete_thread(self, thread_id: str) -> bool:
        """Delete a thread."""
        if thread_id in self._threads:
            del self._threads[thread_id]
            return True
        return False

    def list_threads(self, limit: int = 100) -> list[dict[str, Any]]:
        """List active threads."""
        threads = sorted(
            self._threads.values(),
            key=lambda t: t.get("last_access", 0),
            reverse=True,
        )
        return threads[:limit]

    def get_stats(self) -> dict[str, Any]:
        """Get thread manager statistics."""
        return {
            "active_threads": len(self._threads),
            "max_threads": self.max_threads,
        }


# Global thread manager
_thread_manager = ThreadManager()


def get_thread_manager() -> ThreadManager:
    """Get the global thread manager."""
    return _thread_manager

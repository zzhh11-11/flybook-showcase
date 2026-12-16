"""
RAG Service — High-level RAG operations and management.
"""

from __future__ import annotations

import logging
import time
from pathlib import Path
from typing import Any

from app.rag.config import rag_settings
from app.rag.document_loader import KnowledgeLoader, Document
from app.rag.embedding_service import EmbeddingService
from app.rag.vector_store import VectorStore
from app.rag.retriever import Retriever
from app.rag.generator import RAGGenerator, RAGResponse

logger = logging.getLogger(__name__)


class RAGService:
    """High-level RAG service for knowledge management and retrieval."""

    def __init__(self):
        self.knowledge_loader = KnowledgeLoader()
        self.embedding_service = EmbeddingService()
        self.vector_store = VectorStore()
        self.retriever = Retriever(vector_store=self.vector_store)
        self.generator = RAGGenerator(retriever=self.retriever)
        self._initialized = False

    def initialize(self, force_reload: bool = False) -> dict[str, Any]:
        """Initialize RAG service by loading and indexing knowledge."""
        if self._initialized and not force_reload:
            return {"status": "already_initialized", "document_count": self.vector_store.count()}

        try:
            # Validate embedding service availability
            # 允许 local fallback 模式：当 OpenAI 不可用（如 DeepSeek 不提供 embedding）
            # 或 provider 显式配置为 local 时，跳过 client 检查，使用 chromadb 默认嵌入
            client = self.embedding_service._get_client()
            using_local = (
                self.embedding_service._provider == "local"
                or self.embedding_service._openai_unavailable
            )
            if not client and not using_local:
                return {"status": "error", "message": "Embedding service unavailable: no API key configured"}

            # 如果非强制重载且 vector_store 已有持久化数据，直接标记为已初始化
            # 避免容器重启后查询触发重复追加文档
            if not force_reload:
                existing_count = self.vector_store.count()
                if existing_count > 0:
                    self._initialized = True
                    stats = self.vector_store.get_stats()
                    logger.info(f"RAG service reusing persisted {existing_count} documents (no reload)")
                    return {
                        "status": "already_initialized",
                        "document_count": existing_count,
                        "vector_store_stats": stats,
                    }

            # Load documents
            documents = self.knowledge_loader.load()

            if not documents:
                logger.warning("No documents found in knowledge base")
                self._initialized = True
                return {"status": "no_documents", "document_count": 0}

            # Clear existing data if force reload
            if force_reload:
                self.vector_store.clear()
                logger.info("Cleared existing vector store for reload")

            # Add documents to vector store
            success = self.vector_store.add_documents(documents)

            if success:
                self._initialized = True
                stats = self.vector_store.get_stats()
                logger.info(f"RAG service initialized with {stats.get('document_count', 0)} documents")
                return {
                    "status": "success",
                    "document_count": len(documents),
                    "vector_store_stats": stats,
                }
            else:
                return {"status": "error", "message": "Failed to add documents to vector store"}

        except Exception as e:
            logger.error(f"RAG initialization failed: {e}")
            try:
                from app.rag.monitoring import get_rag_monitor
                from app.rag.error_handling import EmbeddingError
                error_type = "embedding_failed" if isinstance(e, EmbeddingError) else "init_failed"
                get_rag_monitor().log_error(error_type, str(e))
            except Exception:
                pass
            return {"status": "error", "message": str(e)}

    def query(self, question: str, include_sources: bool = True) -> dict[str, Any]:
        """Query the RAG system with a question.

        Wraps `_query_internal` with an OpenTelemetry span (`rag.query`) and
        slow-query detection (latency > 5s increments `RAG_SLOW_QUERIES_TOTAL`).
        """
        from app.otel import get_tracer
        tracer = get_tracer("rag.query")

        with tracer.start_as_current_span("rag.query") as span:
            span.set_attribute("question_length", len(question))
            # 脱敏：只存前 100 字符
            span.set_attribute("question_preview", question[:100])

            start_time = time.time()
            try:
                result = self._query_internal(question, include_sources=include_sources)
                latency = time.time() - start_time
                span.set_attribute("latency_seconds", latency)
                span.set_attribute("chunk_count", result.get("chunk_count", 0))
                span.set_attribute("used_knowledge", result.get("used_knowledge", False))

                # 慢查询检测
                if latency > 5.0:
                    logger.warning(
                        "Slow RAG query: latency=%.2fs, question=%s, chunks=%d",
                        latency, question[:50], result.get("chunk_count", 0),
                    )
                    try:
                        from app.rag.monitoring import RAG_SLOW_QUERIES_TOTAL
                        RAG_SLOW_QUERIES_TOTAL.inc()
                    except ImportError:
                        pass

                return result
            except Exception as e:
                span.set_attribute("error", str(e))
                span.set_attribute("latency_seconds", time.time() - start_time)
                raise

    def _query_internal(self, question: str, include_sources: bool = True) -> dict[str, Any]:
        """Original RAG query logic. Wrapped by `query()` for tracing."""
        if not self._initialized:
            self.initialize()

        t_start = time.time()

        # Check cache first
        from app.rag.cache import get_query_cache
        cache = get_query_cache()
        cached = cache.get(question)
        if cached:
            try:
                from app.rag.monitoring import get_rag_monitor
                get_rag_monitor().record_cache_hit()
            except Exception:
                pass
            return cached

        # Cache miss
        try:
            from app.rag.monitoring import get_rag_monitor
            get_rag_monitor().record_cache_miss()
        except Exception:
            pass

        try:
            response = self.generator.generate(question)

            result = {
                "answer": response.answer,
                "used_knowledge": response.used_knowledge,
                "sources": response.sources if include_sources else None,
                "chunk_count": len(response.chunks) if response else 0,
                "chunks": [chunk.to_dict() for chunk in response.chunks],
            }

            # Write to cache
            try:
                cache.set(question, result, ttl_seconds=3600)
            except Exception:
                pass

            total_latency = time.time() - t_start
            try:
                from app.rag.monitoring import get_rag_monitor
                get_rag_monitor().log_query(question, success=True, latency=total_latency)
            except Exception:
                pass

            return result
        except Exception as e:
            total_latency = time.time() - t_start
            try:
                from app.rag.monitoring import get_rag_monitor
                get_rag_monitor().log_query(question, success=False, latency=total_latency)
                get_rag_monitor().log_error("query_failed", str(e))
            except Exception:
                pass
            raise

    def query_by_category(self, question: str, category: str) -> dict[str, Any]:
        """Query the RAG system with a question in a specific category."""
        if not self._initialized:
            self.initialize()

        t_start = time.time()
        cache_key = f"{category}:{question}"

        # Check cache first
        from app.rag.cache import get_query_cache
        cache = get_query_cache()
        cached = cache.get(cache_key)
        if cached:
            try:
                from app.rag.monitoring import get_rag_monitor
                get_rag_monitor().record_cache_hit()
            except Exception:
                pass
            return cached

        # Cache miss
        try:
            from app.rag.monitoring import get_rag_monitor
            get_rag_monitor().record_cache_miss()
        except Exception:
            pass

        try:
            response = self.generator.generate_with_category(question, category)

            result = {
                "answer": response.answer,
                "used_knowledge": response.used_knowledge,
                "sources": response.sources,
                "chunk_count": len(response.chunks) if response else 0,
            }

            # Write to cache
            try:
                cache.set(cache_key, result, ttl_seconds=3600)
            except Exception:
                pass

            total_latency = time.time() - t_start
            try:
                from app.rag.monitoring import get_rag_monitor
                get_rag_monitor().log_query(question, success=True, latency=total_latency)
            except Exception:
                pass

            return result
        except Exception as e:
            total_latency = time.time() - t_start
            try:
                from app.rag.monitoring import get_rag_monitor
                get_rag_monitor().log_query(question, success=False, latency=total_latency)
                get_rag_monitor().log_error("query_failed", str(e))
            except Exception:
                pass
            raise

    def add_knowledge(
        self,
        content: str,
        metadata: dict[str, Any] | None = None,
        source: str | None = None,
    ) -> bool:
        """Add a single piece of knowledge to the vector store."""
        document = Document(content=content, metadata=metadata or {}, source=source)
        return self.vector_store.add_documents([document])

    def add_knowledge_batch(self, documents: list[Document]) -> bool:
        """Add multiple documents to the vector store."""
        return self.vector_store.add_documents(documents)

    def get_stats(self) -> dict[str, Any]:
        """Get statistics about the RAG service."""
        vector_stats = self.vector_store.get_stats()
        return {
            "initialized": self._initialized,
            "vector_store": vector_stats,
        }

    def reset(self) -> bool:
        """Reset the RAG service by clearing all knowledge."""
        try:
            self.vector_store.clear()
            self._initialized = False
            logger.info("RAG service reset")
            return True
        except Exception as e:
            logger.error(f"Reset failed: {e}")
            return False


# Global RAG service instance
_rag_service: RAGService | None = None


def get_rag_service() -> RAGService:
    """Get the global RAG service instance."""
    global _rag_service
    if _rag_service is None:
        _rag_service = RAGService()
    return _rag_service

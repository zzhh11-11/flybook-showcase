"""
Retriever — Retrieve relevant knowledge chunks for a query.
"""

from __future__ import annotations

import logging
import time
from typing import Any

from app.rag.config import rag_settings
from app.rag.vector_store import VectorStore
from app.rag.document_loader import Document

logger = logging.getLogger(__name__)


class RetrievedChunk:
    """Represents a retrieved knowledge chunk."""

    def __init__(
        self,
        content: str,
        metadata: dict[str, Any] | None = None,
        similarity: float = 0.0,
        source: str | None = None,
        rerank_score: float = 0.0,
    ):
        self.content = content
        self.metadata = metadata or {}
        self.similarity = similarity
        self.source = source or metadata.get("source", "unknown")
        self.rerank_score = rerank_score

    def to_dict(self) -> dict[str, Any]:
        return {
            "content": self.content,
            "metadata": self.metadata,
            "similarity": self.similarity,
            "source": self.source,
            "rerank_score": self.rerank_score,
        }

    def __repr__(self) -> str:
        return f"RetrievedChunk(similarity={self.similarity:.3f}, rerank_score={self.rerank_score:.3f}, source={self.source})"


class Retriever:
    """Retrieve relevant knowledge chunks based on query."""

    def __init__(
        self,
        vector_store: VectorStore | None = None,
        top_k: int | None = None,
        similarity_threshold: float | None = None,
    ):
        self.vector_store = vector_store or VectorStore()
        self.top_k = top_k or rag_settings.retrieval_top_k
        self.similarity_threshold = (
            similarity_threshold or rag_settings.retrieval_similarity_threshold
        )
        # Lazy import to avoid potential circular imports
        self.reranker = None
        try:
            from app.rag.reranker import RerankerService
            self.reranker = RerankerService()
        except Exception as e:
            logger.warning("Failed to initialize RerankerService: %s", e)

    def retrieve(self, query: str, top_k: int | None = None) -> list[RetrievedChunk]:
        """Retrieve relevant chunks for a query.

        Wraps `_retrieve_internal` with an OpenTelemetry span (`rag.retrieve`).
        """
        from app.otel import get_tracer
        tracer = get_tracer("rag.retrieve")

        with tracer.start_as_current_span("rag.retrieve") as span:
            span.set_attribute("query_length", len(query))
            span.set_attribute("top_k", top_k if top_k is not None else self.top_k)

            results = self._retrieve_internal(query, top_k=top_k)
            span.set_attribute("retrieved_count", len(results))
            return results

    def _retrieve_internal(self, query: str, top_k: int | None = None) -> list[RetrievedChunk]:
        """Original retrieval logic. Wrapped by `retrieve()` for tracing."""
        k = top_k or self.top_k

        # ── Recall stage: fetch more candidates with a lower threshold ──
        recall_k = rag_settings.rerank_recall_k
        results = self.vector_store.search(query, top_k=recall_k)

        candidates = []
        for result in results:
            if result["similarity"] >= rag_settings.rerank_recall_threshold:
                chunk = RetrievedChunk(
                    content=result["content"],
                    metadata=result["metadata"],
                    similarity=result["similarity"],
                    source=result["metadata"].get("source"),
                )
                candidates.append(chunk)

        # ── Rerank stage ──
        if (
            rag_settings.rerank_enabled
            and self.reranker is not None
            and len(candidates) > rag_settings.rerank_top_k
        ):
            try:
                rerank_start = time.time()
                reranked = self.reranker.rerank(
                    query, candidates, top_k=rag_settings.rerank_top_k
                )
                rerank_latency = time.time() - rerank_start

                # Record rerank metrics
                try:
                    from app.rag.monitoring import get_rag_monitor
                    monitor = get_rag_monitor()
                    scores = [c.rerank_score for c in reranked]
                    monitor.log_rerank(
                        rerank_latency, len(candidates), len(reranked), scores
                    )
                except Exception as e:
                    logger.warning("Failed to record rerank metrics: %s", e)

                logger.debug(
                    f"Reranked {len(candidates)} -> {len(reranked)} chunks for query: {query[:50]}..."
                )
                return reranked
            except Exception as e:
                logger.warning(f"Rerank failed ({e}), falling back to vector similarity")

        # ── Fallback: rerank disabled / failed / not enough candidates ──
        if len(candidates) <= k:
            logger.debug(
                f"Skip rerank, candidates ({len(candidates)}) <= top_k ({k})"
            )
            return candidates

        # Original behavior: filter by similarity threshold and return top_k
        chunks = [
            c for c in candidates if c.similarity >= self.similarity_threshold
        ]
        chunks = chunks[:k]

        logger.debug(f"Retrieved {len(chunks)} chunks for query: {query[:50]}...")
        return chunks

    def retrieve_by_category(
        self, query: str, category: str, top_k: int | None = None
    ) -> list[RetrievedChunk]:
        """Retrieve chunks from a specific category."""
        k = top_k or self.top_k

        # ── Recall stage: fetch more candidates with a lower threshold ──
        recall_k = rag_settings.rerank_recall_k
        filter_metadata = {"category": category}
        results = self.vector_store.search(
            query, top_k=recall_k, filter_metadata=filter_metadata
        )

        candidates = []
        for result in results:
            if result["similarity"] >= rag_settings.rerank_recall_threshold:
                chunk = RetrievedChunk(
                    content=result["content"],
                    metadata=result["metadata"],
                    similarity=result["similarity"],
                    source=result["metadata"].get("source"),
                )
                candidates.append(chunk)

        # ── Rerank stage ──
        if (
            rag_settings.rerank_enabled
            and self.reranker is not None
            and len(candidates) > rag_settings.rerank_top_k
        ):
            try:
                rerank_start = time.time()
                reranked = self.reranker.rerank(
                    query, candidates, top_k=rag_settings.rerank_top_k
                )
                rerank_latency = time.time() - rerank_start

                # Record rerank metrics
                try:
                    from app.rag.monitoring import get_rag_monitor
                    monitor = get_rag_monitor()
                    scores = [c.rerank_score for c in reranked]
                    monitor.log_rerank(
                        rerank_latency, len(candidates), len(reranked), scores
                    )
                except Exception as e:
                    logger.warning("Failed to record rerank metrics: %s", e)

                logger.debug(
                    f"Reranked (category={category}) {len(candidates)} -> {len(reranked)} chunks for query: {query[:50]}..."
                )
                return reranked
            except Exception as e:
                logger.warning(f"Rerank failed ({e}), falling back to vector similarity")

        # ── Fallback: rerank disabled / failed / not enough candidates ──
        if len(candidates) <= k:
            logger.debug(
                f"Skip rerank, candidates ({len(candidates)}) <= top_k ({k})"
            )
            return candidates

        # Original behavior: filter by similarity threshold and return top_k
        chunks = [
            c for c in candidates if c.similarity >= self.similarity_threshold
        ]
        chunks = chunks[:k]

        return chunks

    def build_context(
        self, chunks: list[RetrievedChunk], max_tokens: int | None = None
    ) -> str:
        """Build context string from retrieved chunks."""
        if not chunks:
            return ""

        if max_tokens is None:
            max_tokens = rag_settings.rag_context_max_tokens

        context_parts = []
        current_tokens = 0

        # Sort by rerank_score if any chunk has it (>0), otherwise by similarity
        has_rerank = any(c.rerank_score > 0 for c in chunks)
        if has_rerank:
            sorted_chunks = sorted(
                chunks, key=lambda x: x.rerank_score, reverse=True
            )
        else:
            sorted_chunks = sorted(chunks, key=lambda x: x.similarity, reverse=True)

        for chunk in sorted_chunks:
            # Estimate tokens (roughly 4 chars per token)
            chunk_tokens = len(chunk.content) // 4

            if current_tokens + chunk_tokens > max_tokens:
                break

            source = chunk.source
            context_parts.append(f"[来源: {source}]\n{chunk.content}")
            current_tokens += chunk_tokens

        return "\n\n---\n\n".join(context_parts)

    def format_sources(self, chunks: list[RetrievedChunk]) -> str:
        """Format sources for citation."""
        if not chunks:
            return ""

        sources = set()
        for chunk in chunks:
            if chunk.source:
                sources.add(chunk.source)

        if not sources:
            return ""

        return "参考文档: " + ", ".join(sorted(sources))

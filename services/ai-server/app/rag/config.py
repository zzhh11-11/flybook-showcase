"""
RAG Configuration — Vector Store and Embedding settings.
"""

from __future__ import annotations

import os
from typing import Optional
from pydantic_settings import BaseSettings


class RAGSettings(BaseSettings):
    """RAG (Retrieval-Augmented Generation) configuration."""

    # Vector Store
    vector_store_type: str = "chroma"  # chroma, qdrant, pinecone
    chroma_persist_directory: str = "./data/chroma"
    chroma_collection_name: str = "flight_knowledge"

    # Embedding
    embedding_provider: str = "openai"  # openai, local
    embedding_model: str = "text-embedding-3-small"
    embedding_dimension: int = 1536
    embedding_batch_size: int = 100

    # Retrieval
    retrieval_top_k: int = 5
    retrieval_similarity_threshold: float = 0.7
    retrieval_enable_hybrid: bool = True
    retrieval_hybrid_alpha: float = 0.5  # 0.5 = equal weight

    # Rerank configuration
    rerank_enabled: bool = True
    rerank_provider: str = "llm"  # llm / api / disabled
    rerank_recall_k: int = 50  # recall stage candidate count
    rerank_top_k: int = 5  # final count after rerank
    rerank_api_url: str = ""  # API backend endpoint
    rerank_api_key: str = ""  # API backend key
    rerank_llm_max_candidates: int = 50  # max candidates for LLM rerank
    rerank_recall_threshold: float = 0.3  # recall stage coarse filter threshold

    # Knowledge base
    knowledge_base_directory: str = "./knowledge"
    knowledge_file_extensions: list[str] = [".md", ".txt", ".json"]

    # RAG Generation
    rag_context_max_tokens: int = 4000
    rag_include_sources: bool = True

    # ── Performance Optimization ──
    # Caching
    cache_enabled: bool = True
    cache_ttl_seconds: int = 3600
    cache_max_size: int = 2000

    # Embedding cache
    embedding_cache_enabled: bool = True
    embedding_cache_ttl_seconds: int = 86400
    embedding_cache_max_size: int = 500

    # Batch processing
    embedding_batch_size_optimized: int = 100
    embedding_batch_timeout_ms: int = 1000

    # ── LangGraph Checkpoint ──
    langgraph_checkpoint_backend: str = "memory"  # memory, redis, sqlite
    langgraph_redis_url: Optional[str] = None
    langgraph_sqlite_path: str = "./data/checkpoints/checkpoints.db"
    langgraph_max_threads: int = 10000

    class Config:
        env_prefix = "RAG_"


rag_settings = RAGSettings()

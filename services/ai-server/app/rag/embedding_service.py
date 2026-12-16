"""
Embedding Service — Generate embeddings for text using OpenAI or local fallback.
"""

from __future__ import annotations

import logging
from typing import Any

from app.rag.config import rag_settings
from app.rag.error_handling import EmbeddingError
from app.rag.performance import cached_embedding_lookup, cache_embedding

logger = logging.getLogger(__name__)


class EmbeddingService:
    """Generate embeddings for text.

    Provider 优先级：
    1. RAG_EMBEDDING_PROVIDER 显式配置（openai / local / auto）
    2. auto（默认）：先尝试 OpenAI 兼容 API，若 base_url 指向不提供 embedding 的服务
       （如 DeepSeek）或调用失败，自动回退到 local（chromadb 默认 onnx 模型）。
    """

    # 已知不提供 embedding API 的 OpenAI 兼容服务商
    _EMBEDDING_UNSUPPORTED_HOSTS = ("deepseek.com", "api.moonshot.cn")

    def __init__(
        self,
        model: str | None = None,
        dimension: int | None = None,
        batch_size: int | None = None,
    ):
        self.model = model or rag_settings.embedding_model
        self.dimension = dimension or rag_settings.embedding_dimension
        self.batch_size = batch_size or rag_settings.embedding_batch_size
        self._client = None
        self._local_ef = None
        self._provider: str = rag_settings.embedding_provider or "auto"
        self._openai_unavailable: bool = False

    def _get_client(self):
        """Lazy initialization of OpenAI client."""
        if self._client is None:
            try:
                from openai import OpenAI

                # Try to get API key from settings
                from app.config import settings

                api_key = (
                    settings.openai_api_key
                    or settings.kimi_api_key
                    or None
                )
                if api_key:
                    base_url = settings.openai_base_url
                    # 检测已知不提供 embedding 的服务商
                    if base_url and any(
                        host in base_url for host in self._EMBEDDING_UNSUPPORTED_HOSTS
                    ):
                        logger.warning(
                            "OpenAI base_url %s is known to not provide embeddings API; "
                            "will use local embedding fallback (chromadb onnx).",
                            base_url,
                        )
                        self._openai_unavailable = True
                        return None
                    self._client = OpenAI(
                        api_key=api_key,
                        base_url=base_url if base_url else None,
                    )
                    logger.info(f"Embedding client initialized with model: {self.model}")
                else:
                    logger.warning("No OpenAI API key available for embeddings")
                    self._openai_unavailable = True
            except ImportError:
                logger.error("OpenAI library not installed")
                raise

        return self._client

    def _get_local_ef(self):
        """Lazy initialization of local embedding function (chromadb default)."""
        if self._local_ef is None:
            try:
                from chromadb.utils import embedding_functions

                self._local_ef = embedding_functions.DefaultEmbeddingFunction()
                # chromadb DefaultEmbeddingFunction 使用 all-MiniLM-L6-v2，维度 384
                self.dimension = 384
                self.model = "all-MiniLM-L6-v2 (local)"
                logger.info(
                    "Local embedding function initialized (all-MiniLM-L6-v2, dim=384)"
                )
            except Exception as e:
                logger.error(f"Failed to init local embedding function: {e}")
                raise
        return self._local_ef

    def _embed_local(self, texts: list[str]) -> list[list[float]]:
        """使用 chromadb 默认嵌入函数（onnxruntime + all-MiniLM-L6-v2）。"""
        ef = self._get_local_ef()
        result = ef(input=texts) if False else ef(texts)
        # chromadb add 不接受 numpy.float32，必须转换为 Python float
        return [[float(x) for x in emb] for emb in result]

    def embed_text(self, text: str) -> list[float]:
        """Generate embedding for a single text."""
        # 检查缓存
        if rag_settings.embedding_cache_enabled:
            cached = cached_embedding_lookup(text)
            if cached is not None:
                return cached

        # local provider 或 openai 不可用时走本地嵌入
        if self._provider == "local" or self._openai_unavailable:
            embeddings = self._embed_local([text])
            embedding = embeddings[0]
            if rag_settings.embedding_cache_enabled:
                cache_embedding(text, embedding)
            return embedding

        client = self._get_client()
        if client is None:
            # 回退到 local
            embeddings = self._embed_local([text])
            embedding = embeddings[0]
            if rag_settings.embedding_cache_enabled:
                cache_embedding(text, embedding)
            return embedding

        try:
            response = client.embeddings.create(
                model=self.model,
                input=text,
            )
            embedding = response.data[0].embedding
        except Exception as e:
            logger.warning(
                "OpenAI embedding failed (%s); falling back to local embedding.", e
            )
            self._openai_unavailable = True
            embeddings = self._embed_local([text])
            embedding = embeddings[0]

        # 写入缓存
        if rag_settings.embedding_cache_enabled:
            cache_embedding(text, embedding)

        return embedding

    def embed_texts(self, texts: list[str]) -> list[list[float]]:
        """Generate embeddings for multiple texts in batch."""
        if not texts:
            return []

        # 结果容器（保持顺序），未命中的位置先占位
        embeddings: list[list[float] | None] = [None] * len(texts)
        to_fetch_indices: list[int] = []
        to_fetch_texts: list[str] = []

        # 批量缓存查询
        if rag_settings.embedding_cache_enabled:
            for i, text in enumerate(texts):
                cached = cached_embedding_lookup(text)
                if cached is not None:
                    embeddings[i] = cached
                else:
                    to_fetch_indices.append(i)
                    to_fetch_texts.append(text)
        else:
            to_fetch_indices = list(range(len(texts)))
            to_fetch_texts = list(texts)

        # 全部命中缓存，直接返回
        if not to_fetch_texts:
            return embeddings  # type: ignore[return-value]

        # local provider 或 openai 不可用时走本地嵌入
        if self._provider == "local" or self._openai_unavailable:
            try:
                batch_results = self._embed_local(to_fetch_texts)
                for idx, emb in zip(to_fetch_indices, batch_results):
                    embeddings[idx] = emb
                    if rag_settings.embedding_cache_enabled:
                        cache_embedding(texts[idx], emb)
                return embeddings  # type: ignore[return-value]
            except Exception as e:
                logger.error(f"Local batch embedding failed: {e}")
                raise EmbeddingError(f"Local batch embedding failed: {e}") from e

        client = self._get_client()
        if client is None:
            # 回退到 local
            try:
                batch_results = self._embed_local(to_fetch_texts)
                for idx, emb in zip(to_fetch_indices, batch_results):
                    embeddings[idx] = emb
                    if rag_settings.embedding_cache_enabled:
                        cache_embedding(texts[idx], emb)
                return embeddings  # type: ignore[return-value]
            except Exception as e:
                logger.error(f"Local batch embedding failed: {e}")
                raise EmbeddingError(f"Local batch embedding failed: {e}") from e

        # 分批调用 API
        for i in range(0, len(to_fetch_texts), self.batch_size):
            batch = to_fetch_texts[i : i + self.batch_size]
            batch_indices = to_fetch_indices[i : i + self.batch_size]
            try:
                response = client.embeddings.create(model=self.model, input=batch)
                batch_embeddings = [item.embedding for item in response.data]
            except Exception as e:
                logger.warning(
                    "OpenAI batch embedding failed (%s); falling back to local.", e
                )
                self._openai_unavailable = True
                batch_embeddings = self._embed_local(batch)

            for idx, emb in zip(batch_indices, batch_embeddings):
                embeddings[idx] = emb
                if rag_settings.embedding_cache_enabled:
                    cache_embedding(texts[idx], emb)

        return embeddings  # type: ignore[return-value]

    def embed_query(self, query: str) -> list[float]:
        """Embed a user query for similarity search."""
        return self.embed_text(query)

    def get_embedding_dimension(self) -> int:
        """Return the dimension of embeddings."""
        return self.dimension

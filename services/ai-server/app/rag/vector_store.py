"""
Vector Store — ChromaDB implementation for vector storage and retrieval.
"""

from __future__ import annotations

import logging
from pathlib import Path
from typing import Any

from app.rag.config import rag_settings
from app.rag.document_loader import Document
from app.rag.embedding_service import EmbeddingService
from app.rag.error_handling import EmbeddingError

logger = logging.getLogger(__name__)


class VectorStore:
    """ChromaDB-based vector store for knowledge retrieval."""

    def __init__(
        self,
        persist_directory: str | None = None,
        collection_name: str | None = None,
    ):
        self.persist_directory = persist_directory or rag_settings.chroma_persist_directory
        self.collection_name = collection_name or rag_settings.chroma_collection_name
        self._client = None
        self._collection = None
        self._embedding_service = EmbeddingService()

    def _get_client_and_collection(self):
        """Lazy initialization of ChromaDB client and collection."""
        if self._client is None:
            try:
                import chromadb
                from chromadb.config import Settings

                # Ensure persist directory exists
                Path(self.persist_directory).mkdir(parents=True, exist_ok=True)

                self._client = chromadb.PersistentClient(
                    path=self.persist_directory,
                    settings=Settings(anonymized_telemetry=False),
                )
                logger.info(f"ChromaDB client initialized at {self.persist_directory}")

            except ImportError:
                logger.error("ChromaDB not installed. Run: pip install chromadb")
                raise

        if self._collection is None:
            self._collection = self._client.get_or_create_collection(
                name=self.collection_name,
                metadata={
                    "description": "Flight Booking Knowledge Base",
                    "hnsw:space": "cosine",  # 使用 cosine 距离，使 1 - distance 落在 [-1, 1]
                },
            )
            logger.info(f"Collection '{self.collection_name}' ready")

        return self._client, self._collection

    def add_documents(self, documents: list[Document]) -> bool:
        """Add documents to the vector store."""
        if not documents:
            return True

        try:
            _, collection = self._get_client_and_collection()

            # Prepare data
            ids = []
            texts = []
            metadatas = []

            for i, doc in enumerate(documents):
                doc_id = f"doc_{i}_{hash(doc.content) % 1000000}"
                ids.append(doc_id)
                texts.append(doc.content)
                metadatas.append(doc.metadata or {})

            # 批量生成 embedding（替代逐条 embed_text 调用，减少 API 请求）
            try:
                embeddings = self._embedding_service.embed_texts(texts)
            except EmbeddingError as e:
                logger.error(f"Batch embedding failed, skipping this batch: {e}")
                return False

            # Add to collection
            collection.add(
                ids=ids,
                documents=texts,
                metadatas=metadatas,
                embeddings=embeddings,
            )

            logger.info(f"Added {len(documents)} documents to collection")
            return True

        except Exception as e:
            logger.error(f"Failed to add documents: {e}")
            return False

    def search(
        self,
        query: str,
        top_k: int | None = None,
        filter_metadata: dict[str, Any] | None = None,
    ) -> list[dict[str, Any]]:
        """Search for similar documents."""
        if top_k is None:
            top_k = rag_settings.retrieval_top_k

        try:
            _, collection = self._get_client_and_collection()

            # Generate query embedding
            query_embedding = self._embedding_service.embed_query(query)

            # Search
            results = collection.query(
                query_embeddings=[query_embedding],
                n_results=top_k,
                where=filter_metadata,
                include=["documents", "metadatas", "distances"],
            )

            # Format results
            formatted_results = []
            if results and results["documents"]:
                for i, doc in enumerate(results["documents"][0]):
                    distance = results["distances"][0][i] if results.get("distances") else 0
                    metadata = results["metadatas"][0][i] if results.get("metadatas") else {}

                    formatted_results.append({
                        "content": doc,
                        "metadata": metadata,
                        "distance": distance,
                        # cosine 空间下 distance = 1 - cosine_similarity，
                        # 因此 1 - distance = cosine_similarity ∈ [-1, 1]，与阈值逻辑一致
                        "similarity": 1 - distance,
                    })

            return formatted_results

        except Exception as e:
            logger.error(f"Search failed: {e}")
            return []

    def delete(self, filter_metadata: dict[str, Any] | None = None) -> bool:
        """Delete documents from the collection."""
        try:
            _, collection = self._get_client_and_collection()

            if filter_metadata:
                collection.delete(where=filter_metadata)
            else:
                # chromadb 1.5.9 要求 delete() 至少提供 ids/where/where_document
                # 获取所有文档的 ids 后删除
                existing = collection.get()
                all_ids = existing.get("ids", []) if existing else []
                if all_ids:
                    collection.delete(ids=all_ids)

            logger.info("Documents deleted from collection")
            return True

        except Exception as e:
            logger.error(f"Delete failed: {e}")
            return False

    def count(self) -> int:
        """Get the number of documents in the collection."""
        try:
            _, collection = self._get_client_and_collection()
            return collection.count()
        except Exception as e:
            logger.error(f"Count failed: {e}")
            return 0

    def clear(self) -> bool:
        """Clear all documents from the collection."""
        return self.delete()

    def get_stats(self) -> dict[str, Any]:
        """Get statistics about the vector store."""
        try:
            _, collection = self._get_client_and_collection()
            return {
                "collection_name": self.collection_name,
                "document_count": collection.count(),
                "persist_directory": self.persist_directory,
                "embedding_model": self._embedding_service.model,
                "embedding_dimension": self._embedding_service.dimension,
            }
        except Exception as e:
            logger.error(f"Get stats failed: {e}")
            return {}

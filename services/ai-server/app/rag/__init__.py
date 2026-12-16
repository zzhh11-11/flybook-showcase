"""
RAG Module — Retrieval-Augmented Generation for Flight Booking System.

Architecture:
    1. Knowledge Ingestion: Load documents -> Split -> Embed -> Store
    2. Retrieval: Query -> Embed -> Search -> Return chunks
    3. Generation: Query + Context -> LLM -> Response
    4. LangGraph Integration: State management + Tool calling + RAG
    5. Performance: Caching + Batching + Persistence
"""

from app.rag.document_loader import KnowledgeLoader, Document
from app.rag.embedding_service import EmbeddingService
from app.rag.vector_store import VectorStore
from app.rag.retriever import Retriever, RetrievedChunk
from app.rag.generator import RAGGenerator, RAGResponse
from app.rag.service import RAGService, get_rag_service
from app.rag.langgraph_nodes import (
    rag_retrieve_node,
    rag_generate_node,
    should_use_rag,
    should_use_rag_after_tool,
)
from app.rag.langgraph_integration import (
    get_rag_enhanced_graph,
    get_rag_first_graph,
)
from app.rag.error_handling import (
    RAGError,
    RetrievalError,
    EmbeddingError,
    GenerationError,
    FallbackGenerator,
    get_fallback_generator,
)
from app.rag.cache import (
    CacheEntry,
    InMemoryCache,
    get_query_cache,
    get_embedding_cache,
)
from app.rag.monitoring import (
    RAGMetrics,
    RAGMonitor,
    get_rag_monitor,
    timed_operation,
)
from app.rag.knowledge_manager import (
    KnowledgeCategory,
    KnowledgeEntry,
    KnowledgeManager,
    get_knowledge_manager,
)
from app.rag.performance import (
    LRUCache,
    QueryCache,
    EmbeddingBatch,
    get_optimized_query_cache,
    get_optimized_embedding_cache,
    get_embedding_batcher,
    cached_embedding_lookup,
    cache_embedding,
)
from app.rag.persistence import (
    CheckpointConfig,
    get_checkpoint_config,
    get_checkpointer,
    ThreadManager,
    get_thread_manager,
)

__all__ = [
    # Core RAG
    "KnowledgeLoader",
    "Document",
    "EmbeddingService",
    "VectorStore",
    "Retriever",
    "RetrievedChunk",
    "RAGGenerator",
    "RAGResponse",
    "RAGService",
    "get_rag_service",
    # LangGraph Integration
    "rag_retrieve_node",
    "rag_generate_node",
    "should_use_rag",
    "should_use_rag_after_tool",
    "get_rag_enhanced_graph",
    "get_rag_first_graph",
    # Error Handling
    "RAGError",
    "RetrievalError",
    "EmbeddingError",
    "GenerationError",
    "FallbackGenerator",
    "get_fallback_generator",
    # Cache
    "CacheEntry",
    "InMemoryCache",
    "get_query_cache",
    "get_embedding_cache",
    # Monitoring
    "RAGMetrics",
    "RAGMonitor",
    "get_rag_monitor",
    "timed_operation",
    # Knowledge Manager
    "KnowledgeCategory",
    "KnowledgeEntry",
    "KnowledgeManager",
    "get_knowledge_manager",
    # Performance
    "LRUCache",
    "QueryCache",
    "EmbeddingBatch",
    "get_optimized_query_cache",
    "get_optimized_embedding_cache",
    "get_embedding_batcher",
    "cached_embedding_lookup",
    "cache_embedding",
    # Persistence
    "CheckpointConfig",
    "get_checkpoint_config",
    "get_checkpointer",
    "ThreadManager",
    "get_thread_manager",
]

"""
Initialize RAG Knowledge Base.

Usage:
    python -m app.rag.init_knowledge
"""

import sys
from pathlib import Path

# Add parent directory to path
sys.path.insert(0, str(Path(__file__).parent.parent.parent))


def main():
    """Initialize RAG knowledge base."""
    try:
        from app.rag.service import get_rag_service

        print("Initializing RAG Knowledge Base...")

        rag_service = get_rag_service()
        result = rag_service.initialize(force_reload=True)

        print(f"\nStatus: {result['status']}")
        print(f"Documents loaded: {result.get('document_count', 0)}")

        if result.get("vector_store_stats"):
            stats = result["vector_store_stats"]
            print(f"\nVector Store Stats:")
            print(f"  Collection: {stats.get('collection_name')}")
            print(f"  Document count: {stats.get('document_count')}")
            print(f"  Embedding model: {stats.get('embedding_model')}")
            print(f"  Persist directory: {stats.get('persist_directory')}")

        print("\nRAG Knowledge Base initialized successfully!")

    except ImportError as e:
        print(f"Error: Required packages not installed.")
        print(f"Please run: pip install chromadb openai")
        print(f"Details: {e}")
        sys.exit(1)
    except Exception as e:
        print(f"Error initializing RAG: {e}")
        sys.exit(1)


if __name__ == "__main__":
    main()

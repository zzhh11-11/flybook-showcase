"""
Knowledge Manager — Manage knowledge base documents.
"""

from __future__ import annotations

import logging
from typing import Any, Optional
from pathlib import Path
from datetime import datetime

from app.rag.document_loader import Document, KnowledgeLoader
from app.rag.vector_store import VectorStore
from app.rag.service import get_rag_service

logger = logging.getLogger(__name__)


class KnowledgeCategory:
    """Knowledge category definition."""

    FAQ = "faq"
    BAGGAGE = "baggage"
    REFUND = "refund"
    AIRLINES = "airlines"
    GENERAL = "general"


class KnowledgeEntry:
    """Represents a knowledge entry with metadata."""

    def __init__(
        self,
        id: str,
        content: str,
        category: str,
        title: Optional[str] = None,
        tags: Optional[list[str]] = None,
        created_at: Optional[str] = None,
        updated_at: Optional[str] = None,
    ):
        self.id = id
        self.content = content
        self.category = category
        self.title = title
        self.tags = tags or []
        self.created_at = created_at or datetime.now().isoformat()
        self.updated_at = updated_at or datetime.now().isoformat()

    def to_dict(self) -> dict[str, Any]:
        return {
            "id": self.id,
            "content": self.content,
            "category": self.category,
            "title": self.title,
            "tags": self.tags,
            "created_at": self.created_at,
            "updated_at": self.updated_at,
        }


class KnowledgeManager:
    """Manage knowledge base entries."""

    def __init__(self):
        self.loader = KnowledgeLoader()
        self.entries: dict[str, KnowledgeEntry] = {}

    def load_from_files(self) -> int:
        """Load knowledge entries from files."""
        documents = self.loader.load()
        count = 0

        for doc in documents:
            source = doc.metadata.get("source", "unknown")
            category = self._infer_category(source)
            entry = KnowledgeEntry(
                id=source,
                content=doc.content,
                category=category,
                title=self._extract_title(doc.content),
            )
            self.entries[entry.id] = entry
            count += 1

        logger.info(f"Loaded {count} knowledge entries from files")
        return count

    def _infer_category(self, source: str) -> str:
        """Infer category from source path."""
        source_lower = source.lower()
        if "faq" in source_lower:
            return KnowledgeCategory.FAQ
        elif "baggage" in source_lower:
            return KnowledgeCategory.BAGGAGE
        elif "refund" in source_lower:
            return KnowledgeCategory.REFUND
        elif "airlines" in source_lower:
            return KnowledgeCategory.AIRLINES
        return KnowledgeCategory.GENERAL

    def _extract_title(self, content: str) -> Optional[str]:
        """Extract title from markdown content."""
        lines = content.split("\n")
        for line in lines:
            line = line.strip()
            if line.startswith("# "):
                return line[2:].strip()
            if line.startswith("## "):
                return line[3:].strip()
        return None

    def get_entry(self, entry_id: str) -> Optional[KnowledgeEntry]:
        """Get a knowledge entry by ID."""
        return self.entries.get(entry_id)

    def get_entries_by_category(self, category: str) -> list[KnowledgeEntry]:
        """Get all entries in a category."""
        return [e for e in self.entries.values() if e.category == category]

    def search_entries(self, keyword: str) -> list[KnowledgeEntry]:
        """Search entries by keyword in content or title."""
        keyword_lower = keyword.lower()
        results = []
        for entry in self.entries.values():
            if (
                keyword_lower in entry.content.lower()
                or (entry.title and keyword_lower in entry.title.lower())
                or any(keyword_lower in tag.lower() for tag in entry.tags)
            ):
                results.append(entry)
        return results

    def add_entry(self, entry: KnowledgeEntry) -> bool:
        """Add a new knowledge entry."""
        try:
            self.entries[entry.id] = entry
            # Also add to vector store
            rag_service = get_rag_service()
            rag_service.add_knowledge(
                content=entry.content,
                metadata={
                    "category": entry.category,
                    "title": entry.title,
                    "tags": entry.tags,
                },
                source=entry.id,
            )
            logger.info(f"Added knowledge entry: {entry.id}")
            return True
        except Exception as e:
            logger.error(f"Failed to add entry {entry.id}: {e}")
            return False

    def update_entry(self, entry_id: str, content: str, **kwargs) -> bool:
        """Update an existing entry."""
        if entry_id not in self.entries:
            logger.warning(f"Entry not found: {entry_id}")
            return False

        entry = self.entries[entry_id]
        entry.content = content
        entry.updated_at = datetime.now().isoformat()

        if "title" in kwargs:
            entry.title = kwargs["title"]
        if "tags" in kwargs:
            entry.tags = kwargs["tags"]
        if "category" in kwargs:
            entry.category = kwargs["category"]

        # Update in vector store
        rag_service = get_rag_service()
        rag_service.add_knowledge(
            content=entry.content,
            metadata={
                "category": entry.category,
                "title": entry.title,
                "tags": entry.tags,
            },
            source=entry.id,
        )

        logger.info(f"Updated knowledge entry: {entry_id}")
        return True

    def delete_entry(self, entry_id: str) -> bool:
        """Delete a knowledge entry."""
        if entry_id not in self.entries:
            logger.warning(f"Entry not found: {entry_id}")
            return False

        del self.entries[entry_id]

        # Delete from vector store
        rag_service = get_rag_service()
        rag_service.vector_store.delete({"source": entry_id})

        logger.info(f"Deleted knowledge entry: {entry_id}")
        return True

    def get_stats(self) -> dict[str, Any]:
        """Get statistics about the knowledge base."""
        categories = {}
        for entry in self.entries.values():
            categories[entry.category] = categories.get(entry.category, 0) + 1

        return {
            "total_entries": len(self.entries),
            "categories": categories,
            "entries": [
                {
                    "id": e.id,
                    "title": e.title,
                    "category": e.category,
                    "updated_at": e.updated_at,
                }
                for e in list(self.entries.values())[:10]  # Limit to first 10
            ],
        }


# Global knowledge manager
_knowledge_manager: Optional[KnowledgeManager] = None


def get_knowledge_manager() -> KnowledgeManager:
    """Get the global knowledge manager."""
    global _knowledge_manager
    if _knowledge_manager is None:
        _knowledge_manager = KnowledgeManager()
    return _knowledge_manager

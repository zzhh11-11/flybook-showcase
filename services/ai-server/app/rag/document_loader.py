"""
Document Loader — Load and parse knowledge base documents.
"""

from __future__ import annotations

import json
import logging
from pathlib import Path
from typing import Any, Generator

from app.rag.config import rag_settings

logger = logging.getLogger(__name__)


class Document:
    """Represents a loaded document with metadata."""

    def __init__(
        self,
        content: str,
        metadata: dict[str, Any] | None = None,
        source: str | None = None,
    ):
        self.content = content
        self.metadata = metadata or {}
        self.source = source

    def __repr__(self) -> str:
        return f"Document(content_length={len(self.content)}, source={self.source})"


class KnowledgeLoader:
    """Load knowledge base documents from filesystem."""

    def __init__(self, directory: str | None = None):
        self.directory = Path(directory or rag_settings.knowledge_base_directory)
        self.extensions = rag_settings.knowledge_file_extensions

    def load(self) -> list[Document]:
        """Load all documents from the knowledge base directory."""
        documents = []

        if not self.directory.exists():
            logger.warning(f"Knowledge directory not found: {self.directory}")
            return documents

        for ext in self.extensions:
            for file_path in self.directory.rglob(f"*{ext}"):
                docs = self._load_file(file_path)
                documents.extend(docs)

        logger.info(f"Loaded {len(documents)} documents from {self.directory}")
        return documents

    def _load_file(self, file_path: Path) -> list[Document]:
        """Load a single file and return documents."""
        try:
            if file_path.suffix == ".json":
                return self._load_json(file_path)
            else:
                return self._load_text(file_path)
        except Exception as e:
            logger.error(f"Failed to load {file_path}: {e}")
            return []

    def _load_text(self, file_path: Path) -> list[Document]:
        """Load a text file (markdown, txt)."""
        content = file_path.read_text(encoding="utf-8")
        relative_path = file_path.relative_to(self.directory)
        base_metadata = {
            "source": str(relative_path),
            "filename": file_path.name,
            "file_type": file_path.suffix,
        }
        source_attr = str(file_path)

        # Markdown 按 H2 (##) 标题分块
        if file_path.suffix == ".md":
            return self._split_markdown(content, base_metadata, relative_path, source_attr)

        # 其他文本文件保持整体
        return [Document(content=content, metadata=base_metadata, source=source_attr)]

    def _split_markdown(
        self,
        content: str,
        base_metadata: dict[str, Any],
        relative_path: Path,
        source_attr: str,
    ) -> list[Document]:
        """按 ## (H2) 标题拆分 Markdown 文档。

        - 以 ``## `` 开头的行作为分节边界，每节（标题 + 正文）独立成块。
        - 单块超过 1000 字符时，再按 ``\\n\\n``（段落）二次切分。
        - 文件无 H2 标题或总长度 < 500 字符时，整体作为单个 Document 回退。
        """
        # category 取相对路径的顶层目录（如 baggage/policy.md -> baggage）
        parts = relative_path.parts
        category = parts[0] if len(parts) > 1 else ""

        def _make_doc(text: str, section: str) -> Document:
            meta = dict(base_metadata)
            meta["section"] = section
            meta["category"] = category
            return Document(content=text, metadata=meta, source=source_attr)

        # 回退：无 H2 标题或文件过短
        has_h2 = any(line.startswith("## ") for line in content.splitlines())
        if not has_h2 or len(content) < 500:
            return [_make_doc(content, "")]

        # 按 ## 标题切分，保留标题行 + 正文
        sections: list[tuple[str, str]] = []  # (heading_without_prefix, heading+body)
        current_heading = ""
        current_lines: list[str] = []

        for line in content.splitlines(keepends=True):
            if line.startswith("## "):
                if current_lines:
                    section_content = "".join(current_lines).strip()
                    if section_content:
                        sections.append((current_heading, section_content))
                current_heading = line[len("## "):].strip()
                current_lines = [line]
            else:
                current_lines.append(line)

        # 收尾
        if current_lines:
            section_content = "".join(current_lines).strip()
            if section_content:
                sections.append((current_heading, section_content))

        documents: list[Document] = []
        for heading, section_content in sections:
            if len(section_content) <= 1000:
                documents.append(_make_doc(section_content, heading))
            else:
                # 超长块按段落（\n\n）二次切分
                paragraphs = [p.strip() for p in section_content.split("\n\n") if p.strip()]
                if not paragraphs:
                    documents.append(_make_doc(section_content, heading))
                else:
                    for paragraph in paragraphs:
                        documents.append(_make_doc(paragraph, heading))

        return documents

    def _load_json(self, file_path: Path) -> list[Document]:
        """Load a JSON file with structured knowledge."""
        with open(file_path, encoding="utf-8") as f:
            data = json.load(f)

        documents = []
        if isinstance(data, list):
            for item in data:
                content = self._json_to_text(item)
                metadata = {
                    "source": str(file_path.relative_to(self.directory)),
                    "filename": file_path.name,
                    "file_type": ".json",
                    "id": item.get("id", ""),
                }
                documents.append(
                    Document(content=content, metadata=metadata, source=str(file_path))
                )
        elif isinstance(data, dict):
            content = self._json_to_text(data)
            metadata = {
                "source": str(file_path.relative_to(self.directory)),
                "filename": file_path.name,
                "file_type": ".json",
            }
            documents.append(
                Document(content=content, metadata=metadata, source=str(file_path))
            )

        return documents

    def _json_to_text(self, data: dict) -> str:
        """Convert JSON dict to readable text."""
        lines = []
        for key, value in data.items():
            if key not in ("id", "metadata"):
                lines.append(f"{key}: {value}")
        return "\n".join(lines)

    def load_by_category(self, category: str) -> list[Document]:
        """Load documents from a specific category subdirectory."""
        category_dir = self.directory / category
        if not category_dir.exists():
            logger.warning(f"Category directory not found: {category_dir}")
            return []

        documents = []
        for ext in self.extensions:
            for file_path in category_dir.rglob(f"*{ext}"):
                docs = self._load_file(file_path)
                documents.extend(docs)

        return documents

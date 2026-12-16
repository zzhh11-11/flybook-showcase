"""
RAG Generator — Generate responses using retrieved knowledge.
"""

from __future__ import annotations

import logging
import time
from typing import Any

from app.rag.config import rag_settings
from app.rag.retriever import Retriever, RetrievedChunk
from app.utils.llm_client import call_llm

logger = logging.getLogger(__name__)


# Default RAG prompt template
RAG_SYSTEM_PROMPT = """你是一个航班预订系统的智能客服助手，名字叫"小飞"。
你的职责是帮助用户查询航班信息、退改签政策、行李规定、会员服务等。

回答要求：
- 基于提供的知识库内容回答，不要编造信息
- 如果知识库中有相关信息，给出准确答案
- 如果知识库中没有相关信息，诚实告知用户
- 引用具体条款时，在回答末尾标注来源文档
- 使用与用户提问相同的语言回答，保持友好、专业、简洁
- 回答控制在 3-5 句话以内"""

RAG_USER_TEMPLATE = """## 知识库内容
{context}

## 用户问题
{question}

请根据知识库内容回答用户问题。如果知识库中没有相关信息，请如实告知。"""


class RAGResponse:
    """Represents a RAG-generated response."""

    def __init__(
        self,
        answer: str,
        sources: str | None = None,
        chunks: list[RetrievedChunk] | None = None,
        used_knowledge: bool = True,
    ):
        self.answer = answer
        self.sources = sources
        self.chunks = chunks or []
        self.used_knowledge = used_knowledge

    def to_dict(self) -> dict[str, Any]:
        return {
            "answer": self.answer,
            "sources": self.sources,
            "used_knowledge": self.used_knowledge,
            "chunk_count": len(self.chunks),
        }


class RAGGenerator:
    """Generate responses using RAG (Retrieval-Augmented Generation)."""

    def __init__(
        self,
        retriever: Retriever | None = None,
        system_prompt: str | None = None,
        user_template: str | None = None,
    ):
        self.retriever = retriever or Retriever()
        self.system_prompt = system_prompt or RAG_SYSTEM_PROMPT
        self.user_template = user_template or RAG_USER_TEMPLATE

    def generate(self, query: str, top_k: int | None = None) -> RAGResponse:
        """Generate a response for the query using RAG.

        Wraps `_generate_internal` with an OpenTelemetry span (`rag.generate`).
        """
        from app.otel import get_tracer
        tracer = get_tracer("rag.generate")

        with tracer.start_as_current_span("rag.generate") as span:
            span.set_attribute("query_length", len(query))
            span.set_attribute("top_k", top_k if top_k is not None else 0)

            response = self._generate_internal(query, top_k=top_k)

            # context is built internally; expose derived attributes
            span.set_attribute("used_knowledge", response.used_knowledge)
            span.set_attribute("chunk_count", len(response.chunks))
            span.set_attribute("context_length", sum(len(c.content) for c in response.chunks))
            return response

    def _generate_internal(self, query: str, top_k: int | None = None) -> RAGResponse:
        """Original generation logic. Wrapped by `generate()` for tracing."""
        # Step 1: Retrieve relevant chunks
        t0 = time.time()
        chunks = self.retriever.retrieve(query, top_k=top_k)
        retrieve_latency = time.time() - t0

        # Step 2: Build context
        context = self.retriever.build_context(chunks)

        # Step 3: Generate response
        t1 = time.time()
        if context:
            answer = self._generate_with_context(query, context)
            sources = self.retriever.format_sources(chunks)
            response = RAGResponse(
                answer=answer,
                sources=sources,
                chunks=chunks,
                used_knowledge=True,
            )
        else:
            # No relevant knowledge found
            answer = self._generate_without_knowledge(query)
            response = RAGResponse(
                answer=answer,
                sources=None,
                chunks=[],
                used_knowledge=False,
            )
        generate_latency = time.time() - t1

        # Log metrics via monitor
        try:
            from app.rag.monitoring import get_rag_monitor
            monitor = get_rag_monitor()
            monitor.log_retrieval(retrieve_latency, len(chunks))
            monitor.log_generation(generate_latency)
        except Exception:
            pass

        return response

    def _generate_with_context(self, query: str, context: str) -> str:
        """Generate response with retrieved context."""
        user_prompt = self.user_template.format(context=context, question=query)

        try:
            answer = call_llm(self.system_prompt, user_prompt)
            if answer:
                return answer.strip()
        except Exception as e:
            logger.error(f"LLM generation failed: {e}")

        # Fallback response
        return "抱歉，AI 服务暂时不可用，请稍后重试或联系人工客服。"

    def _generate_without_knowledge(self, query: str) -> str:
        """Generate response when no relevant knowledge is found."""
        fallback_prompt = f"""用户问题：{query}

请判断这个问题是否属于航班预订系统的范畴。
如果是，请给出简单的引导回答。
如果不是，请礼貌告知用户这个不在服务范围内。"""

        try:
            answer = call_llm(self.system_prompt, fallback_prompt)
            if answer:
                return answer.strip()
        except Exception as e:
            logger.error(f"Fallback generation failed: {e}")

        return "抱歉，知识库中暂无相关信息，建议您联系人工客服获取帮助。"

    def generate_with_category(
        self, query: str, category: str, top_k: int | None = None
    ) -> RAGResponse:
        """Generate response using knowledge from a specific category."""
        chunks = self.retriever.retrieve_by_category(query, category, top_k=top_k)
        context = self.retriever.build_context(chunks)

        if context:
            answer = self._generate_with_context(query, context)
            sources = self.retriever.format_sources(chunks)
            return RAGResponse(
                answer=answer,
                sources=sources,
                chunks=chunks,
                used_knowledge=True,
            )
        else:
            answer = self._generate_without_knowledge(query)
            return RAGResponse(
                answer=answer,
                sources=None,
                chunks=[],
                used_knowledge=False,
            )

import json
import logging
from typing import Optional

import httpx

from app.rag.config import rag_settings
from app.rag.retriever import RetrievedChunk
from app.utils.llm_client import call_llm

logger = logging.getLogger(__name__)


class RerankerService:
    """重排序服务，支持 llm / api / disabled 三种后端。"""

    def __init__(self, provider: str = None, api_url: str = None, api_key: str = None, max_candidates: int = None):
        self.provider = provider or rag_settings.rerank_provider
        self.api_url = api_url or rag_settings.rerank_api_url
        self.api_key = api_key or rag_settings.rerank_api_key
        self.max_candidates = max_candidates or rag_settings.rerank_llm_max_candidates

    def rerank(self, query: str, candidates: list[RetrievedChunk], top_k: int = 5) -> list[RetrievedChunk]:
        """对候选 chunks 重排序，返回 top_k 个。

        Wraps `_rerank_internal` with an OpenTelemetry span (`rag.rerank`).
        """
        from app.otel import get_tracer
        tracer = get_tracer("rag.rerank")

        with tracer.start_as_current_span("rag.rerank") as span:
            span.set_attribute("candidate_count", len(candidates))
            span.set_attribute("top_k", top_k)

            reranked = self._rerank_internal(query, candidates, top_k)
            span.set_attribute("returned_count", len(reranked))
            return reranked

    def _rerank_internal(self, query: str, candidates: list[RetrievedChunk], top_k: int = 5) -> list[RetrievedChunk]:
        """Original rerank logic. Wrapped by `rerank()` for tracing."""
        if not candidates:
            return []

        # 截断超出上限的候选
        if len(candidates) > self.max_candidates:
            logger.debug("Truncated candidates from %d to %d for LLM rerank", len(candidates), self.max_candidates)
            candidates = candidates[:self.max_candidates]

        if self.provider == "disabled":
            return candidates[:top_k]

        if self.provider == "llm":
            return self._rerank_with_llm(query, candidates, top_k)
        elif self.provider == "api":
            return self._rerank_with_api(query, candidates, top_k)
        else:
            logger.warning("Unknown rerank provider '%s', fallback to vector similarity", self.provider)
            return candidates[:top_k]

    def _rerank_with_llm(self, query, candidates, top_k):
        # 构造 prompt: 编号文档列表
        doc_list = []
        for i, chunk in enumerate(candidates):
            # 截断每个文档到 500 字符避免 prompt 过长
            content = chunk.content[:500]
            doc_list.append(f"[{i}] {content}")
        docs_text = "\n\n".join(doc_list)

        system_prompt = "你是相关性评分专家。对每个文档按与用户问题的相关性打 0-10 分（10 最相关）。只返回 JSON 数组，格式 [{\"index\": 0, \"score\": 9.5}]，不要其他内容。"
        user_prompt = f"用户问题：{query}\n\n候选文档：\n{docs_text}\n\n请对每个文档打分，返回 JSON 数组。"

        try:
            result = call_llm(system_prompt, user_prompt)
            if not result:
                logger.warning("Rerank LLM returned None, fallback to vector similarity order")
                return candidates[:top_k]

            # 解析 JSON（容错：去除可能的 markdown 代码块标记）
            result = result.strip()
            if result.startswith("```"):
                result = result.split("\n", 1)[-1].rsplit("```", 1)[0].strip()

            scores = json.loads(result)
            # 构建 index -> score 映射
            score_map = {}
            for item in scores:
                idx = item.get("index")
                score = item.get("score", 0)
                if idx is not None and 0 <= idx < len(candidates):
                    score_map[idx] = float(score)

            # 按分数排序
            scored = []
            for i, chunk in enumerate(candidates):
                score = score_map.get(i, 0.0)
                chunk.rerank_score = score
                scored.append((score, chunk))

            scored.sort(key=lambda x: x[0], reverse=True)
            return [chunk for _, chunk in scored[:top_k]]

        except (json.JSONDecodeError, KeyError, TypeError) as e:
            logger.warning("Rerank failed (JSON parse error: %s), fallback to vector similarity order", e)
            return candidates[:top_k]
        except Exception as e:
            logger.warning("Rerank failed (%s), fallback to vector similarity order", e)
            return candidates[:top_k]

    def _rerank_with_api(self, query, candidates, top_k):
        if not self.api_url:
            logger.warning("Rerank API URL not configured, fallback to vector similarity order")
            return candidates[:top_k]

        try:
            headers = {"Content-Type": "application/json"}
            if self.api_key:
                headers["Authorization"] = f"Bearer {self.api_key}"

            payload = {
                "query": query,
                "documents": [chunk.content[:500] for chunk in candidates],
                "top_k": top_k,
            }

            with httpx.Client(timeout=10.0) as client:
                resp = client.post(self.api_url, json=payload, headers=headers)
                resp.raise_for_status()
                data = resp.json()

            # 期望返回 {"results": [{"index": 0, "score": 9.5}, ...]}
            results = data.get("results", [])
            scored = []
            for item in results:
                idx = item.get("index")
                score = item.get("score", 0)
                if idx is not None and 0 <= idx < len(candidates):
                    candidates[idx].rerank_score = float(score)
                    scored.append((float(score), candidates[idx]))

            scored.sort(key=lambda x: x[0], reverse=True)
            return [chunk for _, chunk in scored[:top_k]]

        except Exception as e:
            logger.warning("Rerank API failed (%s), fallback to vector similarity order", e)
            return candidates[:top_k]

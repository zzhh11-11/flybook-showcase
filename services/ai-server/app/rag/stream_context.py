"""Streaming token-queue context for LangGraph nodes.

Why a ContextVar (not LangGraph ``config["configurable"]``):
    LangGraph's ``astream_events`` (both v1 and v2) does **not** reliably
    propagate ``config["configurable"]["token_queue"]`` to node functions —
    the node receives a ``config`` whose ``configurable`` lacks the
    caller-injected queue, so the streaming branch in the agent / rag_generate
    nodes is never taken and replies are generated non-streamingly (buffered
    until the full response is ready, then emitted as a single token event).

    A ``ContextVar`` set inside the stream driver task is inherited by every
    node coroutine that runs as part of that same ``astream_events`` call,
    so the queue reliably reaches the node regardless of LangGraph's config
    propagation. This restores true token-by-token streaming on the
    ``/api/rag/langgraph/stream`` endpoint.
"""

from __future__ import annotations

import asyncio
import contextvars
import json
import logging
from typing import Optional

logger = logging.getLogger(__name__)

# The asyncio.Queue used to push live SSE token events from the agent /
# rag_generate nodes up to the SSE event generator. ``None`` when running
# non-streaming (e.g. /api/rag/langgraph/chat).
stream_token_queue: "contextvars.ContextVar[Optional[object]]" = contextvars.ContextVar(
    "stream_token_queue", default=None
)

# ── 流式可靠性常量 ─────────────────────────────────────────────────────
# 心跳间隔：SSE 空闲超过该秒数即下发注释帧 ": ping"。必须显著小于
# 前端 stall timer（chat.ts 30s）与 Nginx proxy_read_timeout（默认 60s），
# 以保证 LLM 重试静默期（最坏 90s+）内连接不被任何一端切断。
HEARTBEAT_SECONDS = 5.0

# token 队列容量上限：正常消费时远达不到；积压至此说明客户端已僵死
# （30s stall timer 会终止连接），丢弃增量 token 可防内存随积压增长。
STREAM_QUEUE_MAXSIZE = 1000

# 心跳标记：wait_next_event 超时时返回该哨兵对象（而非字符串），
# 由 SSE 生成器识别并下发 ": ping\n\n" 注释帧。
STREAM_HEARTBEAT = object()


async def wait_next_event(token_queue: asyncio.Queue):
    """带心跳超时的队列读取。

    返回值三态：
      - 队列事件（原样返回，可能是节点推的原始 JSON 字符串、
        ``_run_graph`` 推的 "data: ..." 完整 SSE 帧、或哨兵对象）
      - :data:`STREAM_HEARTBEAT`（空闲超过 HEARTBEAT_SECONDS）
      - 不会抛 TimeoutError
    """
    try:
        return await asyncio.wait_for(token_queue.get(), timeout=HEARTBEAT_SECONDS)
    except asyncio.TimeoutError:
        return STREAM_HEARTBEAT


def _count_dropped_token() -> None:
    """记录一次因队列满被丢弃的 token（日志 + Prometheus，尽力而为）。"""
    logger.warning(
        "Stream token queue full (maxsize=%d) — dropping token; "
        "client consumer stalled or disconnected?",
        STREAM_QUEUE_MAXSIZE,
    )
    try:
        from app.agents.metrics import STREAM_TOKENS_DROPPED_TOTAL

        STREAM_TOKENS_DROPPED_TOTAL.inc()
    except Exception:
        pass


def push_token_event(token_queue: "asyncio.Queue", content: str) -> None:
    """token 增量入队（同步回调上下文使用，不可 await）。

    队列满时丢弃新 token 并告警 + 计数：能积压到上限说明消费端已僵死，
    连接会被前端 stall timer 终止，丢弃增量远好于内存无限增长。
    """
    try:
        token_queue.put_nowait(
            json.dumps({"type": "token", "content": content}, ensure_ascii=False)
        )
    except asyncio.QueueFull:
        _count_dropped_token()


async def push_token_event_await(token_queue: "asyncio.Queue", content: str) -> None:
    """关键 token 入队（async 上下文使用）：阻塞直至入队成功，绝不丢弃。

    用于兜底/中断提示等 UI 关键文本——丢失会造成空气泡或流挂起。
    """
    await token_queue.put(
        json.dumps({"type": "token", "content": content}, ensure_ascii=False)
    )

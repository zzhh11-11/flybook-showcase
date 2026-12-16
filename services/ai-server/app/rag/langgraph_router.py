"""
RAG-LangGraph Integration — API endpoints.
"""

from __future__ import annotations

import json
import logging
from typing import Any, Optional

from fastapi import APIRouter, HTTPException, Request
from pydantic import BaseModel, Field
from langchain_core.messages import HumanMessage, AIMessage

from app.rag.langgraph_integration import get_rag_enhanced_graph, get_rag_first_graph

logger = logging.getLogger(__name__)


def _extract_caller_credentials(request: Optional[Request]) -> tuple[Optional[str], Optional[str]]:
    """Extract the caller's JWT and user id from an incoming FastAPI request.

    The web client stores the backend JWT in an ``access_token`` httpOnly
    cookie and also sends ``Authorization: Bearer <jwt>`` on API calls. Either
    source works; the header wins when both are present (explicit intent).

    Returns ``(token, user_id)``. ``user_id`` is decoded from the JWT's ``sub``
    claim when possible, but is best-effort: the backend treats the token as
    authoritative and we only use the id for logging / ownership pre-checks.

    SECURITY: the signature is NOT checked here. Use ``_verified_owner`` before
    trusting this value for any access decision — an attacker can edit the
    payload of an unsigned token and claim to be somebody else.
    """
    if request is None:
        return None, None

    token: Optional[str] = None
    auth_header = request.headers.get("authorization") or ""
    if auth_header.lower().startswith("bearer "):
        token = auth_header[7:].strip() or None
    if not token:
        token = request.cookies.get("access_token") or None

    if not token:
        return None, None

    user_id: Optional[str] = None
    try:
        import base64
        import json as _json

        payload_b64 = token.split(".")[1]
        payload_b64 += "=" * (-len(payload_b64) % 4)
        claims = _json.loads(base64.urlsafe_b64decode(payload_b64))
        sub = claims.get("sub")
        if sub is not None:
            user_id = str(sub)
    except Exception:
        # Malformed / non-JWT token: leave user_id unknown, still forward the
        # token so the backend can decide (it will 401 on an invalid token).
        user_id = None

    return token, user_id


def _verified_owner(request: Optional[Request]) -> Optional[str]:
    """Return the caller's publicId only if the presented JWT really is theirs.

    Unlike ``_extract_caller_credentials``, this checks the HS256 signature, so
    the result is safe to use for access control. Returns None for anonymous
    callers, forged tokens, expired tokens and when no secret is configured.
    """
    from app.rag.session_ownership import verify_access_token

    token, _unverified = _extract_caller_credentials(request)
    return verify_access_token(token)


async def _guard_session_write(session_id: str, caller_owner: Optional[str]) -> Optional[str]:
    """Return a refusal message when the caller may not write to this session.

    A conversation's owner is recorded on its first turn. Without this guard a
    later turn by a *different* (or anonymous) caller would simply overwrite it,
    which both steals the thread and makes its history readable by whoever
    overwrote it. Returns ``None`` when the write may proceed — including for
    sessions that do not exist yet.
    """
    from app.rag.persistence import get_checkpointer
    from app.rag.session_ownership import check_write_access

    try:
        channel_values = await _load_session_channel_values(
            get_checkpointer(), session_id
        )
    except Exception:
        # A checkpointer failure must not be turned into a silent "allow": the
        # graph run would fail anyway, and treating it as a new session could
        # overwrite an existing owner.
        logger.exception("Could not verify ownership of session %s", session_id)
        return "Could not verify this conversation. Please try again."

    if channel_values is None:
        return None

    allowed, reason = check_write_access(channel_values, caller_owner)
    if allowed:
        return None
    logger.info("Denied chat write for session %s: %s", session_id, reason)
    return reason


async def _load_session_channel_values(checkpointer: Any, session_id: str) -> Any:
    """Return a session's checkpoint ``channel_values``, or None when absent.

    Shared by GET and DELETE so both agree on what "this session" means.
    Prefers the async checkpointer API and falls back to the sync one when the
    async variant is missing or unusable (some checkpointers, and test doubles,
    expose only the synchronous method).
    """
    import inspect

    config = {"configurable": {"thread_id": session_id}}

    checkpoint_tuple = None
    for method_name in ("aget", "get"):
        method = getattr(checkpointer, method_name, None)
        if not callable(method):
            continue
        try:
            result = method(config)
        except Exception:
            continue
        if inspect.isawaitable(result):
            checkpoint_tuple = await result
            break
        # Not awaitable: this checkpointer does not really implement the async
        # API, so fall through to the synchronous one.
        if result is not None:
            checkpoint_tuple = result
            break

    if checkpoint_tuple is None:
        return None

    checkpoint = checkpoint_tuple
    if hasattr(checkpoint, "checkpoint"):
        checkpoint = checkpoint.checkpoint

    if not isinstance(checkpoint, dict):
        return None
    return checkpoint.get("channel_values", {})


def _split_for_streaming(text: str, max_chunk: int = 12) -> list[str]:
    """Split a reply into small natural chunks for incremental SSE streaming.

    The agent's LLM is invoked non-streaming (raw OpenAI/Anthropic SDK, not a
    LangChain model), so the full reply only becomes available at the node's
    ``on_chain_end``. To still give the frontend a progressive "typing" effect
    (instead of dumping the whole paragraph in a single SSE event — which reads
    as "wait, then a big block of text appears at once"), we split by sentence
    boundaries (Chinese/English terminal punctuation + newlines) and further
    break over-long sentences into fixed-size pieces. Concatenating the chunks
    always reproduces the original text exactly.
    """
    if not text:
        return []

    import re

    # Split on newlines and sentence punctuation, keeping the delimiter so it is
    # preserved in the output (e.g. "你好。" stays together).
    raw = re.split(r"(\n+|[。！？!?；;])", text)
    pieces: list[str] = []
    buf = ""
    for part in raw:
        if part is None:
            continue
        if re.fullmatch(r"\n+", part):
            if buf:
                pieces.append(buf)
                buf = ""
            pieces.append(part)  # keep ALL newlines so blank lines survive
        elif part in "。！？!?；;":
            buf += part
            pieces.append(buf)
            buf = ""
        else:
            buf += part
    if buf:
        pieces.append(buf)

    chunks: list[str] = []
    for p in pieces:
        if p == "":
            continue
        if re.fullmatch(r"\n+", p):
            chunks.append(p)  # keep ALL newlines so blank lines survive
            continue
        p = p.replace("\n", "")
        if not p:
            continue
        if len(p) <= max_chunk:
            chunks.append(p)
        else:
            for i in range(0, len(p), max_chunk):
                chunks.append(p[i : i + max_chunk])
    return chunks


def _iter_reply_tokens(reply_text: str):
    """Yield SSE `token` event strings for a reply, split into streamed chunks.

    Replaces the old behaviour of emitting the entire reply as a single SSE
    token (which the frontend rendered as "wait, then a big block of text").
    The caller is responsible for the small inter-chunk delay that produces
    the visible typing effect.
    """
    for chunk in _split_for_streaming(reply_text):
        yield f"data: {json.dumps({'type': 'token', 'content': chunk}, ensure_ascii=False)}\n\n"


router = APIRouter(prefix="/api/rag/langgraph", tags=["RAG-LangGraph"])


# Request/Response Models
class LangGraphRAGRequest(BaseModel):
    """Request for RAG-enhanced LangGraph chat."""

    message: str = Field(..., min_length=1, max_length=1000, description="用户消息")
    session_id: str = Field("default", description="会话ID")
    context: Optional[dict[str, Any]] = Field(None, description="上下文")
    use_rag_first: bool = Field(False, description="是否优先使用RAG")


class LangGraphRAGResponse(BaseModel):
    """Response from RAG-enhanced LangGraph."""

    reply: str
    intent: str
    agent: str
    confidence: float
    used_rag: bool
    sources: Optional[str] = None
    tool_calls: Optional[list[dict]] = None


# Endpoints
@router.post("/chat", response_model=LangGraphRAGResponse)
async def rag_langgraph_chat(
    req: LangGraphRAGRequest, request: Request
) -> LangGraphRAGResponse:
    """Chat using RAG-enhanced LangGraph agent.

    This endpoint uses LangGraph with RAG integration to provide
    accurate, knowledge-grounded responses.

    The caller's JWT is propagated into a ContextVar so the agent's tool
    executors can call the Java backend as that user (the backend requires an
    authenticated principal and ignores ``?userId=`` parameters).
    """
    from app.agents.user_context import set_current_user_id, set_user_access_token

    token, user_id = _extract_caller_credentials(request)
    set_user_access_token(token)
    set_current_user_id(user_id)

    # Refuse to append to a conversation that belongs to somebody else (see
    # _guard_session_write for why this is required and not merely polite).
    refusal = await _guard_session_write(req.session_id, _verified_owner(request))
    if refusal is not None:
        return LangGraphRAGResponse(
            reply=refusal,
            intent="support",
            agent="support",
            confidence=1.0,
            used_rag=False,
            sources=None,
            tool_calls=None,
        )

    try:
        # Get the appropriate graph
        if req.use_rag_first:
            graph = get_rag_first_graph()
        else:
            graph = get_rag_enhanced_graph()

        # Prepare initial state
        initial_state = {
            "messages": [HumanMessage(content=req.message)],
            "intent": "unknown",
            "agent_name": "rag",
            "confidence": 0.0,
            "tool_calls": [],
            "context": req.context or {},
            "next_step": "start",
            "loop_count": 0,
            # Recorded so GET /history can prove who this thread belongs to.
            # Empty string when the caller is anonymous (the tools then ran
            # anonymously too, so the thread never held private data).
            "owner_user_id": _verified_owner(request) or "",
        }

        # Execute the graph
        result = await graph.ainvoke(
            initial_state,
            config={"configurable": {"thread_id": req.session_id}, "recursion_limit": 25},
        )

        # Extract response
        messages = result.get("messages", [])
        reply = ""
        if messages:
            last_message = messages[-1]
            if isinstance(last_message, AIMessage):
                reply = last_message.content
            else:
                reply = str(last_message)

        return LangGraphRAGResponse(
            reply=reply,
            intent=result.get("intent", "unknown"),
            agent=result.get("agent_name", "rag"),
            confidence=result.get("confidence", 0.0),
            used_rag=result.get("used_rag", True),
            sources=result.get("rag_sources"),
            tool_calls=result.get("tool_calls"),
        )

    except Exception as e:
        logger.error(f"RAG-LangGraph chat failed: {e}")
        raise HTTPException(status_code=500, detail=f"Chat failed: {str(e)}")
    finally:
        # Never let a caller's JWT leak into a later request handled by the same
        # worker task (ContextVars are task-local, but explicit cleanup keeps
        # background tasks spawned during the call from inheriting it).
        from app.agents.user_context import clear_user_context

        clear_user_context()


def _serialize_tool_output(output: Any, tool_name: str) -> Any:
    """序列化工具输出为可 JSON 序列化的 dict，并截断大型结果。"""
    if output is None:
        return None

    # 如果是 Pydantic model，转为 dict
    if hasattr(output, "model_dump"):
        output = output.model_dump()
    elif hasattr(output, "dict"):
        try:
            output = output.dict()
        except Exception:
            pass

    # 如果是字符串，尝试 JSON 解析
    if isinstance(output, str):
        try:
            output = json.loads(output)
        except Exception:
            return {"text": output[:500]}  # 截断长字符串

    # 如果是 list，截断为最多 10 条
    if isinstance(output, list):
        truncated = output[:10]
        return {
            "items": truncated,
            "total": len(output),
            "truncated": len(output) > 10,
        }

    # 如果是 dict，检查是否含 list 字段需要截断
    if isinstance(output, dict):
        result = {}
        for key, value in output.items():
            if isinstance(value, list) and len(value) > 10:
                result[key] = {
                    "items": value[:10],
                    "total": len(value),
                    "truncated": True,
                }
            else:
                result[key] = value
        return result

    return output


@router.post("/stream")
async def rag_langgraph_stream(req: LangGraphRAGRequest, request: Request):
    """Stream chat using RAG-enhanced LangGraph agent.

    Returns Server-Sent Events (SSE) for real-time streaming response.

    True token-level streaming: the agent nodes call ``BaseAgent.run_stream``
    (and ``rag_generate_node`` calls ``call_llm_stream``), pushing each text
    delta into a per-request ``asyncio.Queue`` the instant it is generated.
    This endpoint runs the graph in a background task and concurrently drains
    that queue, so the client receives tokens as they are produced by the LLM
    instead of one block of text after the full reply is ready.

    The caller's JWT is captured here and stored in a ContextVar. Because
    ``asyncio.create_task`` copies the current context, the value is inherited
    by the graph-driving task and by every node coroutine (and the synchronous
    tool executors they invoke) — giving the tools the user's identity when
    they call the Java backend.
    """
    import asyncio
    import time
    from fastapi.responses import StreamingResponse

    from app.agents.user_context import (
        clear_user_context,
        set_current_user_id,
        set_user_access_token,
    )

    _token, _user_id = _extract_caller_credentials(request)
    set_user_access_token(_token)
    set_current_user_id(_user_id)

    # Verified publicId (signature-checked) — recorded into the checkpoint so the
    # history endpoints can enforce ownership. None for anonymous callers.
    _owner = _verified_owner(request)

    # Refuse to append to a conversation owned by somebody else. Done before any
    # streaming starts so the client gets a plain SSE error rather than a
    # half-written reply. A checkpointer failure here would otherwise let the
    # run overwrite the recorded owner.
    try:
        _refusal = await _guard_session_write(req.session_id, _owner)
    except Exception:
        logger.exception("Could not verify ownership of session %s", req.session_id)
        _refusal = "Could not verify this conversation. Please try again."

    if _refusal is not None:
        async def _refusal_stream():
            payload = json.dumps({"type": "error", "message": _refusal}, ensure_ascii=False)
            yield f"data: {payload}\n\n"
            done = json.dumps({"type": "done", "message": _refusal}, ensure_ascii=False)
            yield f"data: {done}\n\n"

        return StreamingResponse(
            _refusal_stream(),
            media_type="text/event-stream",
            headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
        )

    try:
        from app.otel import get_tracer

        tracer = get_tracer("langgraph.stream")
    except ImportError:
        tracer = None

    # Sentinel marking the end of the stream.
    _SENTINEL = object()

    async def _run_graph(token_queue: asyncio.Queue, run_config: dict) -> None:
        """Drive the graph and push every SSE event string into ``token_queue``.

        Reply tokens are emitted live by the agent / rag_generate nodes (via
        ``run_stream`` / ``call_llm_stream``) into the queue, so this loop
        forwards only the metadata events (intent / agent / tool / done /
        error). The per-node reply text is NOT re-emitted here to avoid
        duplicating streamed tokens.
        """
        import traceback
        from contextlib import nullcontext

        # 让 agent / rag_generate 节点能取到 token 队列以逐 token 推流。
        # astream_events(v1/v2) 不会把 config["configurable"]["token_queue"]
        # 传到节点，故用 ContextVar：本任务内运行的节点协程自动继承。
        from app.rag.stream_context import stream_token_queue
        stream_token_queue.set(token_queue)

        event_count = 0
        intent_value = "unknown"
        agent_value = "rag"
        confidence_value = 0.0
        tool_calls_summary: list = []
        tool_start_times: dict = {}

        # agent 节点（含 rag_generate）名称集合：用于识别 agent 事件与合成 tool 事件。
        agent_nodes = {
            "flight_search", "booking", "support", "travel_planner",
            "member_concierge", "general", "operations_monitor",
            "rag_generate",
        }

        async def _push(obj: dict) -> None:
            # 可靠投递（阻塞直至入队）：done/error 等关键事件丢失会挂起流。
            await token_queue.put(
                "data: " + json.dumps(obj, ensure_ascii=False) + "\n\n"
            )

        span = None
        _cm = tracer.start_as_current_span("langgraph.stream") if tracer is not None else nullcontext()
        with _cm as span:  # type: ignore[assignment]
            if span is not None:
                span.set_attribute("session_id", req.session_id)
                span.set_attribute("message_length", len(req.message))

            try:
                graph = get_rag_enhanced_graph()
                initial_state = {
                    "messages": [HumanMessage(content=req.message)],
                    "intent": "unknown",
                    "agent_name": "rag",
                    "confidence": 0.0,
                    "tool_calls": [],
                    "context": req.context or {},
                    "next_step": "start",
                    "loop_count": 0,
                    # See the non-streaming endpoint: empty string means the
                    # caller was anonymous, a publicId means this thread holds
                    # data fetched with that user's credentials.
                    "owner_user_id": _owner or "",
                }

                # Stream events
                async for event in graph.astream_events(
                    initial_state,
                    version="v1",
                    config=run_config,
                ):
                    event_count += 1
                    event_type = event.get("event")
                    event_name = event.get("name", "")

                    # intent 事件：route_intent 节点结束
                    if event_type == "on_chain_end" and event_name == "route_intent":
                        output = event.get("data", {}).get("output", {})
                        if isinstance(output, dict):
                            intent_value = output.get("intent", intent_value)
                            confidence_value = output.get("confidence", confidence_value)
                        await _push({"type": "intent", "intent": intent_value, "confidence": confidence_value})

                    # agent 事件：agent 节点启动（tools 列表供前端展示）
                    elif event_type == "on_chain_start" and event_name in agent_nodes:
                        agent_value = event_name
                        try:
                            from app.agents.orchestrator import _get_sub_agent

                            _agent_inst = _get_sub_agent(event_name)
                            _tools_dict = getattr(_agent_inst, "tools", {}) or {}
                            _tool_names = [t.name for t in _tools_dict.values()]
                        except Exception:
                            _tool_names = []
                        await _push({"type": "agent", "agent": agent_value, "tools": _tool_names})

                    # tool_start 事件：LangGraph ToolNode 工具开始执行（兼容路径）
                    elif event_type == "on_tool_start":
                        tool_name = event_name
                        tool_args = event.get("data", {}).get("input")
                        tool_start_times[tool_name] = time.time()
                        await _push({"type": "tool_start", "tool": tool_name, "args": tool_args})

                    # tool_end 事件：LangGraph ToolNode 工具执行结束（兼容路径）
                    elif event_type == "on_tool_end":
                        tool_name = event_name
                        output = event.get("data", {}).get("output", {})
                        status = "error" if isinstance(output, dict) and output.get("error") else "success"
                        start_ts = tool_start_times.pop(tool_name, None)
                        duration_ms = int((time.time() - start_ts) * 1000) if start_ts else 0
                        tool_calls_summary.append({"tool": tool_name, "status": status})

                        # 序列化 output 并截断大型结果
                        serialized_output = _serialize_tool_output(output, tool_name)

                        await _push({"type": "tool_end", "tool": tool_name, "status": status, "duration_ms": duration_ms, "output": serialized_output})

                    # agent 节点结束：仅从 state.tool_calls 合成 tool_start/tool_end 事件。
                    # 回复 token 已由节点在 run_stream / call_llm_stream 中实时推流，此处不再下发。
                    elif event_type == "on_chain_end" and event_name in agent_nodes:
                        output = event.get("data", {}).get("output", {})
                        if isinstance(output, dict):
                            tc_list = output.get("tool_calls") or []
                            for tc in tc_list:
                                if not isinstance(tc, dict):
                                    continue
                                t_name = tc.get("tool") or tc.get("name") or "unknown"
                                t_status = tc.get("status", "success")
                                t_error = tc.get("error")
                                tool_calls_summary.append({"tool": t_name, "status": t_status})
                                await _push({"type": "tool_start", "tool": t_name, "args": None})
                                _end_payload = {"tool": t_name, "status": t_status}
                                if t_error:
                                    _end_payload["error"] = t_error
                                await _push({"type": "tool_end", **_end_payload})

                    # rag_sources 事件：rag_retrieve 节点结束
                    elif event_type == "on_chain_end" and event_name == "rag_retrieve":
                        output = event.get("data", {}).get("output", {})
                        rag_sources = output.get("rag_sources") if isinstance(output, dict) else None
                        rag_chunks = output.get("rag_chunks", []) if isinstance(output, dict) else []
                        chunk_count = len(rag_chunks) if isinstance(rag_chunks, list) else 0
                        # 仅当有真实 RAG 来源时才下发事件，避免前端显示空"📚 参考来源：（0 个片段）"
                        if rag_sources and chunk_count > 0:
                            await _push({"type": "rag_sources", "sources": rag_sources, "chunk_count": chunk_count})

                    # token 事件：LangChain 原生模型 token（向前兼容；本服务 agent 走 SDK 一般不触发）
                    elif event_type == "on_chat_model_stream":
                        chunk = event["data"]["chunk"]
                        if hasattr(chunk, "content") and chunk.content:
                            await _push({"type": "token", "content": chunk.content})

                # Send completion
                await _push({"type": "done", "metadata": {"intent": intent_value, "agent": agent_value, "tool_calls": tool_calls_summary}})

                if span is not None:
                    span.set_attribute("event_count", event_count)

            except Exception as e:
                if span is not None:
                    span.set_attribute("error", str(e))
                    span.set_attribute("event_count", event_count)
                tb_str = traceback.format_exc()
                logger.error("Streaming failed: %r\n%s", e, tb_str)
                await _push({"type": "error", "error": str(e), "error_type": type(e).__name__, "traceback": tb_str})
            finally:
                # 无论成功或失败，始终推送哨兵，通知 SSE 生成器结束。
                # 阻塞投递保证哨兵不被有界队列丢弃（丢弃会挂起整条流）；
                # 消费端断连时本协程会被取消，await 不会永久阻塞。
                await token_queue.put(_SENTINEL)

    async def event_generator():
        from app.rag.stream_context import (
            STREAM_QUEUE_MAXSIZE,
            STREAM_HEARTBEAT,
            wait_next_event,
        )

        # 显式重设调用方凭证：SSE 生成器可能由 Starlette 在另一个任务中迭代，
        # 不能假定它继承了端点函数体内的 ContextVar 值。在 create_task 之前
        # 设置，_run_graph 及其中所有节点协程即可继承。
        set_user_access_token(_token)
        set_current_user_id(_user_id)

        # 有界队列：客户端消费停滞时防止 token 无限积压（满时增量 token
        # 由节点侧丢弃策略处理，关键事件由生产侧阻塞投递保证不丢）。
        token_queue: asyncio.Queue = asyncio.Queue(maxsize=STREAM_QUEUE_MAXSIZE)
        run_config = {
            "configurable": {"thread_id": req.session_id, "token_queue": token_queue},
            "recursion_limit": 25,
        }
        drive_task = asyncio.create_task(_run_graph(token_queue, run_config))
        try:
            while True:
                # 空闲超过 HEARTBEAT_SECONDS 时下发 SSE 注释心跳帧：
                # - 防前端 30s stall timer 在 LLM 重试静默期误杀连接；
                # - 防 Nginx proxy_read_timeout（默认 60s）切断长静默连接。
                # ": ping" 是 SSE 规范注释行，浏览器与本项目前端解析器均忽略。
                item = await wait_next_event(token_queue)
                if item is _SENTINEL:
                    break
                if item is STREAM_HEARTBEAT:
                    yield ": ping\n\n"
                    continue
                # 节点（run_stream / call_llm_stream）推入队列的是原始 JSON token 事件，
                # 而 _run_graph 推送的是已带 "data: " 前缀的完整 SSE 字符串。
                # 这里统一补帧，保证客户端收到的每个事件都是合法 SSE。
                if isinstance(item, str) and item.startswith("data: "):
                    yield item
                else:
                    payload = item if isinstance(item, str) else json.dumps(item, ensure_ascii=False)
                    yield "data: " + payload + "\n\n"
        except asyncio.CancelledError:
            drive_task.cancel()
            raise
        finally:
            if not drive_task.done():
                drive_task.cancel()
                try:
                    await drive_task
                except (asyncio.CancelledError, Exception):
                    pass
            # 清除凭证，避免同一 worker 任务上的后续请求继承上一个用户的 JWT。
            clear_user_context()

    return StreamingResponse(
        event_generator(),
        media_type="text/event-stream",
        headers={
            "Cache-Control": "no-cache",
            "Connection": "keep-alive",
            "X-Accel-Buffering": "no",
        },
    )


@router.get("/modes")
async def get_rag_modes():
    """Get available RAG-LangGraph modes."""
    return {
        "modes": [
            {
                "name": "rag_enhanced",
                "description": "Full agent with RAG for knowledge questions",
                "use_cases": ["Policy questions", "Rule inquiries", "General FAQ"],
            },
            {
                "name": "rag_first",
                "description": "RAG-only mode for knowledge queries",
                "use_cases": ["FAQ", "Policy lookup", "Quick answers"],
            },
        ]
    }


@router.get("/history/{session_id}")
async def get_chat_history(session_id: str, request: Request):
    """获取指定会话的历史消息。

    安全模型：会话 ID 不再被当作「持有即授权」的能力令牌。聊天智能体会用
    调用者转发的 JWT 拉取真实订单与会员信息，因此 checkpoint 里可能含有
    订单号、会员等级与里程余额——实测（修复前）另一个已登录用户和匿名
    调用者只要知道 session_id 就能完整读走这些内容。

    现在会话在首次写入时把调用者的 publicId（JWT 的 ``sub``，且必须验签
    通过）记进 checkpoint 的 ``owner_user_id``，读取时比对：

    * 有 owner 且与调用者一致  -> 允许
    * 有 owner 但与调用者不同  -> 拒绝（403 语义，用 code=403 表达）
    * owner 为空字符串        -> 允许（该会话是在匿名状态下产生的，工具
      当时没有凭证，后端拒绝了所有私有查询，因此不含私有数据）
    * checkpoint 里没有该字段  -> 拒绝（本修复之前创建的会话无法判定归属；
      宁可让用户新开一个会话，也不能把可能含私有数据的旧会话放出去）
    """
    from app.rag.session_ownership import check_read_access

    try:
        from app.rag.persistence import get_checkpointer

        checkpointer = get_checkpointer()
        channel_values = await _load_session_channel_values(checkpointer, session_id)

        if channel_values is None:
            return {"code": 404, "message": "Session not found", "data": None}

        allowed, reason = check_read_access(channel_values, _verified_owner(request))
        if not allowed:
            logger.info(
                "Denied chat-history read for session %s: %s", session_id, reason
            )
            return {"code": 403, "message": reason, "data": None}

        messages = channel_values.get("messages", [])

        # 转换为标准格式
        history_messages = []
        for msg in messages:
            if isinstance(msg, HumanMessage):
                role = "user"
                content = msg.content
            elif isinstance(msg, AIMessage):
                role = "assistant"
                content = msg.content
            else:
                continue

            history_messages.append({
                "role": role,
                "content": content if isinstance(content, str) else str(content),
                "timestamp": None,  # LangGraph checkpoint 不存储时间戳
            })

        return {
            "code": 200,
            "data": {
                "session_id": session_id,
                "messages": history_messages,
                "message_count": len(history_messages),
            },
        }

    except Exception as e:
        logger.exception("Failed to get chat history")
        return {"code": 500, "message": "Internal server error", "data": None}


@router.delete("/history/{session_id}")
async def delete_chat_history(session_id: str, request: Request):
    """清除指定会话的检查点。

    安全模型：删除同样校验归属（见 GET /history 的说明），但比读取更宽松
    ——删除不会泄露会话内容，且调用者本来就必须持有 session_id 才能指名它。
    因此「无 owner」和「owner 为空」的会话都允许删除，让用户能把归属未记录
    的旧会话从 Redis 里清掉，而不是永远残留。

    历史缺陷（已修复）：此处曾按 ``"{user_id}:{uuid}"`` 前缀校验归属，
    但前端会话 ID 均为纯 UUID、从不带该前缀，导致经网关认证（携带
    X-User-Id）的删除请求恒 403。该校验对真实会话永远不成立，故移除；
    现在改为按 checkpoint 里记录的 owner 校验。
    """
    from app.rag.session_ownership import check_delete_access

    try:
        from app.rag.persistence import get_checkpointer

        checkpointer = get_checkpointer()
        channel_values = await _load_session_channel_values(checkpointer, session_id)

        # Absent session: nothing to protect and nothing to delete — keep the
        # endpoint idempotent (it previously always returned 200).
        if channel_values is not None:
            allowed, reason = check_delete_access(
                channel_values, _verified_owner(request)
            )
            if not allowed:
                logger.info(
                    "Denied chat-history delete for session %s: %s", session_id, reason
                )
                return {"code": 403, "message": reason, "data": None}

        config = {"configurable": {"thread_id": session_id}}

        # 尝试删除 checkpoint
        # 注意：不同 checkpointer 实现有不同的删除方式
        # MemorySaver 没有 delete 方法，Redis/Sqlite 可能有
        if hasattr(checkpointer, "adelete"):
            await checkpointer.adelete(config)
        elif hasattr(checkpointer, "delete"):
            checkpointer.delete(config)
        else:
            # 对于不支持的 checkpointer，记录 warning
            logger.warning(f"Checkpointer {type(checkpointer).__name__} does not support delete")

        return {"code": 200, "message": "Session history deleted"}

    except Exception as e:
        logger.exception("Failed to delete chat history")
        return {"code": 500, "message": "Internal server error"}

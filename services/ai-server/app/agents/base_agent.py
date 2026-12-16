"""
Base Agent class for all sub-agents in the flight booking system.

Supports both OpenAI Function Calling and Anthropic Tool Use protocols.
Each agent is initialised with a name, system prompt, and an optional set
of registered tools (JSON Schema definitions + callables).
"""

from __future__ import annotations

import asyncio
import json
import logging
import re
from typing import Any, Callable, Dict, List, Optional

from app.config import settings

logger = logging.getLogger(__name__)


# 多轮工具调用最大轮次，防止 LLM 无限循环调用工具导致成本失控
MAX_TOOL_ROUNDS = 5

# 工具结果最大字符数（约 1000 tokens），防止多轮调用中 messages 累积过大
MAX_TOOL_RESULT_CHARS = 4000

ToolSchema = Dict[str, Any]  # JSON Schema for a single function/tool
ToolFn = Callable[..., Any]

# ── Prompt injection sanitization (Fix #24) ──────────────────────────────

_INJECTION_PATTERNS = [
    re.compile(r'(?:^|\n)\s*(?:system|instructions?|prompt|你现在的角色|新的指令|忽略|ignore|override|disregard)\s*[:：]\s*', re.IGNORECASE),
    re.compile(r'(?:^|\n)\s*\[(?:system|instructions?|prompt|角色|指令)\]\s*', re.IGNORECASE),
    re.compile(r'(?:^|\n)\s*(?:从现在开始|从今以后|你的新|you are now|your new|forget|忘记|不管).*(?:指令|角色|身份|system|role)', re.IGNORECASE),
    re.compile(r'<\s*(?:system|instructions?|prompt)\s*>', re.IGNORECASE),
    re.compile(r'(?:DAN|jailbreak)\s*(?:prompt|mode|模式)', re.IGNORECASE),
]

# ── DSML Tag Stripping (DeepSeek leak fix) ──────────────────────────────
# DeepSeek model leaks internal DSML (DeepSeek Markup Language) tool-call
# protocol into the `content` field instead of only using `tool_calls`.
# These markers cover all known format variants discovered via hex analysis
# (reference: WeClaw project github.com/wyg5208/weclaw).
#
# IMPORTANT: The vertical lines here are FULL-WIDTH U+FF5C (｜), NOT ASCII |.
# Double vertical line (U+FF5C × 2) is the most common format from DeepSeek.
_DSML_MARKERS = (
    # Double vertical line DSML format (most common, U+FF5C × 2)
    "<\uff5c\uff5cDSML\uff5c\uff5c",       # <｜｜DSML｜｜
    "</\uff5c\uff5cDSML\uff5c\uff5c",      # </｜｜DSML｜｜
    # Single vertical line DSML format (U+FF5C × 1)
    "<\uff5cDSML\uff5c>",                   # <｜DSML｜>
    "</\uff5cDSML\uff5c>",                  # </｜DSML｜>
    "<\uff5cinvoke\uff5c",                  # <｜invoke｜
    "</\uff5cinvoke\uff5c",                 # </｜invoke｜
    "<\uff5cparameter\uff5c",               # <｜parameter｜
    # ASCII pipe format (U+007C)
    "<|DSML|>",
    "<|tool_calls_begin|>",
    # No DSML keyword format (full-width vertical line)
    "<\uff5ctool\uff5ccalls\uff5c>",        # <｜tool｜calls｜>
    "</\uff5ctool\uff5ccalls\uff5c>",       # </｜tool｜calls｜>
)

# Layer 2: Regex fallback to catch unknown DSML format variants.
# Matches: < or </ + 1-2 vertical lines (full-width or ASCII) + optional DSML keyword
#          + 1-2 vertical lines + known tag names
_DSML_PATTERN = re.compile(
    r'</?[\uff5c|]{1,2}'                   # < or </ + 1-2 vertical lines
    r'(?:DSML[\uff5c|]{1,2}|)'             # optional DSML keyword + 1-2 vertical lines
    r'(?:tool_calls|tool[\uff5c|]{1,2}calls'  # tool_calls or tool｜calls
    r'|invoke'
    r'|parameter)'
)


def _strip_dsml(content: str) -> str:
    """Strip DeepSeek DSML tool-call tags from LLM response content.

    Uses a multi-layer defense strategy:
      Layer 1: Exact string matching of known DSML markers (O(n) fast)
      Layer 2: Regex fallback for unknown format variants

    When a DSML marker is detected, the content is truncated at the marker
    position (everything from the marker onward is removed) and a warning
    log is emitted for monitoring.

    Args:
        content: Raw LLM response content that may contain DSML tags.

    Returns:
        Cleaned content with all DSML tags removed.
    """
    if not content:
        return content

    # Layer 1: Exact marker matching - find earliest occurrence
    dsml_pos = -1
    for marker in _DSML_MARKERS:
        pos = content.find(marker)
        if pos >= 0 and (dsml_pos < 0 or pos < dsml_pos):
            dsml_pos = pos

    # Layer 2: Regex fallback for unknown variants
    if dsml_pos < 0:
        match = _DSML_PATTERN.search(content)
        if match:
            dsml_pos = match.start()

    if dsml_pos >= 0:
        # Truncate at the marker position and strip trailing whitespace
        cleaned = content[:dsml_pos].rstrip()
        logger.warning(
            "DSML tags detected and stripped from LLM content. "
            "Original prefix (100 chars): %r",
            content[:100],
        )
        return cleaned

    return content


def _sanitize_context_item(value):
    """Recursively sanitize a single value in a context dict."""
    if isinstance(value, str):
        for pattern in _INJECTION_PATTERNS:
            value = pattern.sub('[FILTERED] ', value)
        if len(value) > 500:
            value = value[:500] + "..."
        return value
    elif isinstance(value, dict):
        return _sanitize_context(value)
    elif isinstance(value, list):
        return [_sanitize_context_item(v) for v in value[:20]]
    return value


def _sanitize_context(context: Optional[Dict[str, Any]]) -> Optional[Dict[str, Any]]:
    """Sanitize user-provided context to prevent prompt injection.

    Strips known instruction-override patterns and limits value sizes.
    """
    if context is None:
        return None
    if not isinstance(context, dict):
        return None

    sanitized = {}
    for key, value in context.items():
        key_str = str(key)[:100]  # limit key length
        sanitized[key_str] = _sanitize_context_item(value)
    return sanitized


def _truncate_tool_result(result: Any, max_chars: int = MAX_TOOL_RESULT_CHARS) -> Any:
    """对工具执行结果进行大小截断，防止多轮调用中 messages 累积过大。

    截断策略：
    - dict 含列表字段（flights/orders/results/chunks/transfers/routes）：逐条移除直到 <= max_chars，添加 truncated/total_count/shown_count
    - dict 含 error 字段：error 不截断，其余字段正常处理
    - 其他：JSON 序列化后超限则字符串截断 + "...[truncated]"
    - 不超限：原样返回
    """
    _LIST_KEYS = ("flights", "orders", "results", "chunks", "transfers", "routes")

    # 非 dict 类型
    if not isinstance(result, dict):
        s = json.dumps(result, ensure_ascii=False) if not isinstance(result, str) else result
        if len(s) <= max_chars:
            return result
        return s[:max_chars] + "...[truncated]"

    # error 字段不截断，直接返回（确保 LLM 看到完整错误）
    if "error" in result:
        return result

    # 检查是否超限
    serialized = json.dumps(result, ensure_ascii=False)
    if len(serialized) <= max_chars:
        return result

    # dict 含列表字段：逐条截断
    result_copy = dict(result)
    for key in _LIST_KEYS:
        if key in result_copy and isinstance(result_copy[key], list):
            full_list = result_copy[key]
            total_count = len(full_list)
            # 逐条移除直到 <= max_chars
            for n in range(total_count, 0, -1):
                result_copy[key] = full_list[:n]
                if len(json.dumps(result_copy, ensure_ascii=False)) <= max_chars:
                    result_copy["truncated"] = True
                    result_copy["total_count"] = total_count
                    result_copy["shown_count"] = n
                    return result_copy
            # 即使只保留 1 条也超限，保留 1 条 + 元信息
            result_copy[key] = full_list[:1]
            result_copy["truncated"] = True
            result_copy["total_count"] = total_count
            result_copy["shown_count"] = 1
            return result_copy

    # dict 无列表字段但超限：整体字符串截断
    return serialized[:max_chars] + "...[truncated]"


class Tool:
    """A named tool with its JSON Schema definition and executable function."""

    def __init__(self, name: str, description: str, schema: ToolSchema, fn: ToolFn):
        self.name = name
        self.description = description
        self.schema = schema
        self.fn = fn


class BaseAgent:
    """Base class for all AI sub-agents.

    Parameters
    ----------
    name : str
        Human-readable agent name (e.g. "flight_search").
    system_prompt : str
        The system prompt that defines the agent's persona and behaviour.
    tools : list[Tool], optional
        Tools (function + JSON Schema) available to this agent.
    """

    def __init__(
        self,
        name: str,
        system_prompt: str,
        tools: Optional[List[Tool]] = None,
    ):
        self.name = name
        self.system_prompt = system_prompt
        self.tools: Dict[str, Tool] = {}
        if tools:
            for tool in tools:
                self.tools[tool.name] = tool

    # ── Public API ──────────────────────────────────────────────────────

    async def run(
        self,
        user_input: str,
        context: Optional[Dict[str, Any]] = None,
        history: Optional[List[Dict[str, str]]] = None,
    ) -> Dict[str, Any]:
        """Execute the agent: call the LLM, potentially invoke tools, and return the result.

        Returns a dict with keys:
          - reply: str   — natural language response to the user
          - tool_calls: list | None  — any tools that were invoked
          - intent: str  — always self.name
        """
        result = await self._call_llm(user_input, context, history)
        return {
            "reply": result.get("content", ""),
            "tool_calls": result.get("tool_calls"),
            "intent": self.name,
        }

    async def run_stream(
        self,
        user_input: str,
        context: Optional[Dict[str, Any]] = None,
        history: Optional[List[Dict[str, str]]] = None,
        on_token: Optional[Callable[[str], Any]] = None,
    ) -> Dict[str, Any]:
        """Stream the agent reply token-by-token.

        Behaves like :meth:`run` but invokes the LLM in streaming mode and
        forwards every generated text delta to ``on_token`` as soon as it
        arrives, enabling true real-time ("typing") output on the client.

        ``on_token`` may be a plain callable (e.g. ``queue.put_nowait``) or an
        async coroutine function; either is supported. When ``None``, the
        method degrades gracefully to a non-streaming run (no callbacks).

        Returns the same dict shape as :meth:`run`
        (``reply`` / ``tool_calls`` / ``intent``).
        """
        messages = self._build_messages(user_input, context, history)
        provider = settings.llm_provider
        # Local import avoids a circular dependency: llm_client imports
        # app.agents.metrics, which initializes the agents package first.
        from app.utils.llm_client import get_provider_breaker, STREAM_INTERRUPT_NOTICE

        # Track whether any token has been forwarded to the client. Once a
        # partial reply has been streamed, provider failover must be disabled:
        # a fresh provider would replay the reply from the start and the
        # client would see garbled concatenated text. Instead we append a
        # truncation notice and fall back to a safe reply.
        _stream_state = {"emitted": False}
        _forwarded_token = on_token
        if on_token is not None:
            if asyncio.iscoroutinefunction(on_token):
                async def _forwarded_token(text: str) -> None:  # type: ignore[misc]
                    _stream_state["emitted"] = True
                    await on_token(text)
            else:
                def _forwarded_token(text: str) -> None:  # type: ignore[misc]
                    _stream_state["emitted"] = True
                    on_token(text)

        # Try OpenAI / Kimi first
        if provider in ("auto", "openai", "kimi"):
            key = settings.kimi_api_key or settings.openai_api_key
            if key:
                breaker = get_provider_breaker("openai")
                if not breaker.allow_request():
                    logger.warning("OpenAI/Kimi agent stream rejected by circuit breaker (open)")
                else:
                    try:
                        result = await self._call_openai_stream(key, messages, _forwarded_token)
                        breaker.on_success()
                        return result
                    except Exception as exc:
                        breaker.on_failure()
                        logger.warning("OpenAI/Kimi agent stream failed: %s", exc)
                        if provider in ("openai", "kimi") or _stream_state["emitted"]:
                            if _stream_state["emitted"]:
                                await self._emit_token(_forwarded_token, STREAM_INTERRUPT_NOTICE)
                            return self._fallback_result(user_input)

        # Try Anthropic
        if provider in ("auto", "anthropic"):
            key = settings.anthropic_api_key
            if key:
                breaker = get_provider_breaker("anthropic")
                if not breaker.allow_request():
                    logger.warning("Anthropic agent stream rejected by circuit breaker (open)")
                else:
                    try:
                        result = await self._call_anthropic_stream(key, messages, _forwarded_token)
                        breaker.on_success()
                        return result
                    except Exception as exc:
                        breaker.on_failure()
                        logger.warning("Anthropic agent stream failed: %s", exc)
                        if provider == "anthropic" or _stream_state["emitted"]:
                            if _stream_state["emitted"]:
                                await self._emit_token(_forwarded_token, STREAM_INTERRUPT_NOTICE)
                            return self._fallback_result(user_input)

        # No LLM available / every provider failed mid-flight
        if _stream_state["emitted"]:
            await self._emit_token(_forwarded_token, STREAM_INTERRUPT_NOTICE)
        return self._fallback_result(user_input)

    # ── LLM Calling ─────────────────────────────────────────────────────

    def _build_messages(
        self,
        user_input: str,
        context: Optional[Dict[str, Any]] = None,
        history: Optional[List[Dict[str, str]]] = None,
    ) -> List[Dict[str, Any]]:
        """Build the message list sent to the LLM (system + history + user)."""
        messages: List[Dict[str, Any]] = []
        messages.append({"role": "system", "content": self.system_prompt})

        if history:
            messages.extend(history)

        # Append user message with optional context injection
        # Sanitize context to prevent prompt injection (Fix #24)
        user_content = user_input
        if context:
            safe_context = _sanitize_context(context)
            user_content = f"[上下文]\n{json.dumps(safe_context, ensure_ascii=False)}\n\n[用户消息]\n{user_input}"
        messages.append({"role": "user", "content": user_content})
        return messages

    async def _emit_token(self, on_token: Optional[Callable[[str], Any]], text: str) -> None:
        """Forward a generated text delta to the streaming callback (sync or async)."""
        if not on_token or not text:
            return
        try:
            if asyncio.iscoroutinefunction(on_token):
                await on_token(text)
            else:
                on_token(text)
        except Exception as exc:  # never let a callback break the LLM loop
            logger.warning("on_token callback raised: %s", exc)

    def _fallback_result(self, user_input: str) -> Dict[str, Any]:
        """Return a safe fallback result when no LLM is reachable."""
        return {
            "reply": self._fallback_reply(user_input),
            "tool_calls": None,
            "intent": self.name,
        }

    async def _call_llm(
        self,
        user_input: str,
        context: Optional[Dict[str, Any]] = None,
        history: Optional[List[Dict[str, str]]] = None,
    ) -> Dict[str, Any]:
        """Dispatch to the appropriate LLM provider with tool definitions."""
        provider = settings.llm_provider

        messages = self._build_messages(user_input, context, history)
        # Local import avoids a circular dependency (see run_stream).
        from app.utils.llm_client import get_provider_breaker

        # Try OpenAI / Kimi first
        if provider in ("auto", "openai", "kimi"):
            key = settings.kimi_api_key or settings.openai_api_key
            if key:
                breaker = get_provider_breaker("openai")
                if not breaker.allow_request():
                    logger.warning("OpenAI/Kimi agent call rejected by circuit breaker (open)")
                else:
                    try:
                        result = self._call_openai_with_tools(key, messages)
                        breaker.on_success()
                        return result
                    except Exception as exc:
                        breaker.on_failure()
                        logger.warning("OpenAI/Kimi agent call failed: %s", exc)
                        if provider in ("openai", "kimi"):
                            return {"content": self._fallback_reply(user_input)}

        # Try Anthropic
        if provider in ("auto", "anthropic"):
            key = settings.anthropic_api_key
            if key:
                breaker = get_provider_breaker("anthropic")
                if not breaker.allow_request():
                    logger.warning("Anthropic agent call rejected by circuit breaker (open)")
                else:
                    try:
                        result = self._call_anthropic_with_tools(key, messages)
                        breaker.on_success()
                        return result
                    except Exception as exc:
                        breaker.on_failure()
                        logger.warning("Anthropic agent call failed: %s", exc)
                        if provider == "anthropic":
                            return {"content": self._fallback_reply(user_input)}

        # No LLM available
        return {"content": self._fallback_reply(user_input)}

    def _call_openai_with_tools(self, api_key: str, messages: List[Dict[str, Any]]) -> Dict[str, Any]:
        """Call OpenAI Chat Completions API with function-calling support."""
        import openai

        base_url = settings.openai_base_url
        if base_url:
            client = openai.OpenAI(api_key=api_key, base_url=base_url, timeout=settings.llm_timeout_seconds)
        else:
            client = openai.OpenAI(api_key=api_key, timeout=settings.llm_timeout_seconds)
        model = settings.openai_model

        kwargs: Dict[str, Any] = {
            "model": model,
            "messages": messages,
            "temperature": 0.3,
        }

        if self.tools:
            kwargs["tools"] = self._build_openai_tools()
            kwargs["tool_choice"] = "auto"

        all_tool_calls: List[Dict[str, Any]] = []

        for round_num in range(MAX_TOOL_ROUNDS):
            resp = client.chat.completions.create(**kwargs)
            choice = resp.choices[0]

            if not choice.message.tool_calls:
                # LLM 不再调用工具，返回最终回复
                return {"content": _strip_dsml(choice.message.content or ""), "tool_calls": all_tool_calls if all_tool_calls else None}

            # 执行本轮工具调用
            round_tool_calls = self._execute_openai_tools(choice.message.tool_calls)
            all_tool_calls.extend(round_tool_calls)

            # 追加 assistant 消息和工具结果到 messages
            messages.append(choice.message.model_dump())
            for tc in round_tool_calls:
                truncated_result = _truncate_tool_result(tc.get("result", {}))
                messages.append({
                    "role": "tool",
                    "tool_call_id": tc.get("id", ""),
                    "content": json.dumps(truncated_result, ensure_ascii=False),
                })
            # 不移除 tools，继续下一轮（LLM 可继续调用工具）

        # 达到 MAX_TOOL_ROUNDS 上限，做一次不带 tools 的最终调用生成回复
        logger.warning("Agent %s reached max tool rounds %d", self.name, MAX_TOOL_ROUNDS)
        final_kwargs = {k: v for k, v in kwargs.items() if k not in ("tools", "tool_choice")}
        resp = client.chat.completions.create(**final_kwargs)
        return {"content": _strip_dsml(resp.choices[0].message.content or ""), "tool_calls": all_tool_calls}

    def _call_anthropic_with_tools(self, api_key: str, messages: List[Dict[str, Any]]) -> Dict[str, Any]:
        """Call Anthropic Messages API with tool-use support."""
        import anthropic

        client = anthropic.Anthropic(api_key=api_key, timeout=settings.llm_timeout_seconds)
        model = __import__("os").environ.get("ANTHROPIC_MODEL", "claude-sonnet-4-6")

        # 分离 system prompt 和 user messages
        system = ""
        user_messages: List[Dict[str, Any]] = []
        for m in messages:
            if m["role"] == "system":
                system = m["content"]
            else:
                role = "assistant" if m["role"] == "assistant" else "user"
                user_messages.append({"role": role, "content": m["content"]})

        kwargs: Dict[str, Any] = {
            "model": model,
            "system": system,
            "messages": user_messages,
            "max_tokens": 4096,
            "temperature": 0.3,
        }

        if self.tools:
            kwargs["tools"] = self._build_anthropic_tools()

        all_tool_calls: List[Dict[str, Any]] = []
        text_content = ""

        for round_num in range(MAX_TOOL_ROUNDS):
            resp = client.messages.create(**kwargs)

            round_tool_calls = []
            round_text = ""
            for block in resp.content:
                if block.type == "text":
                    round_text += block.text
                elif block.type == "tool_use":
                    round_tool_calls.append(self._execute_anthropic_tool(block))

            if not round_tool_calls:
                # 无工具调用，返回
                text_content += round_text
                return {"content": _strip_dsml(text_content.strip()), "tool_calls": all_tool_calls if all_tool_calls else None}

            # 有工具调用，累积并追加 messages
            all_tool_calls.extend(round_tool_calls)
            text_content += round_text
            user_messages.append({"role": "assistant", "content": resp.content})
            tool_results = []
            for tc in round_tool_calls:
                truncated_result = _truncate_tool_result(tc.get("result", {}))
                tool_results.append({
                    "type": "tool_result",
                    "tool_use_id": tc.get("id", ""),
                    "content": json.dumps(truncated_result, ensure_ascii=False),
                })
            user_messages.append({"role": "user", "content": tool_results})
            # 不移除 tools，继续下一轮

        # 达到上限
        logger.warning("Agent %s reached max tool rounds %d", self.name, MAX_TOOL_ROUNDS)
        final_kwargs = {k: v for k, v in kwargs.items() if k != "tools"}
        resp = client.messages.create(**final_kwargs)
        for block in resp.content:
            if block.type == "text":
                text_content += block.text
        return {"content": _strip_dsml(text_content.strip()), "tool_calls": all_tool_calls}

    # ── Streaming LLM Calls ─────────────────────────────────────────────
    # These use the *async* SDK clients so that control yields back to the
    # event loop between token deltas. This is what makes genuine real-time
    # streaming possible: while the LLM generates, the SSE consumer coroutine
    # is free to flush each delta to the client instead of blocking until the
    # whole reply is ready.

    async def _call_openai_stream(
        self,
        api_key: str,
        messages: List[Dict[str, Any]],
        on_token: Optional[Callable[[str], Any]] = None,
    ) -> Dict[str, Any]:
        """Stream a chat completion from OpenAI/Kimi, invoking tools as needed.

        Text deltas are pushed to ``on_token`` the moment they arrive. Tool
        calls are accumulated across the stream and executed between rounds
        (the same multi-round loop as the non-streaming path); only the final
        natural-language answer is streamed to the client.
        """
        from openai import AsyncOpenAI

        base_url = settings.openai_base_url
        if base_url:
            client = AsyncOpenAI(api_key=api_key, base_url=base_url, timeout=settings.llm_timeout_seconds)
        else:
            client = AsyncOpenAI(api_key=api_key, timeout=settings.llm_timeout_seconds)
        model = settings.openai_model

        all_tool_calls: List[Dict[str, Any]] = []

        for _round in range(MAX_TOOL_ROUNDS):
            kwargs: Dict[str, Any] = {
                "model": model,
                "messages": messages,
                "temperature": 0.3,
                "stream": True,
            }
            if self.tools:
                kwargs["tools"] = self._build_openai_tools()
                kwargs["tool_choice"] = "auto"

            stream = await client.chat.completions.create(**kwargs)
            content_parts: List[str] = []
            # index -> accumulated tool call fragment
            tool_acc: Dict[int, Dict[str, str]] = {}

            async for chunk in stream:
                if not chunk.choices:
                    continue
                delta = chunk.choices[0].delta
                if delta.content:
                    content_parts.append(delta.content)
                    # Real-time streaming: forward the delta immediately.
                    await self._emit_token(on_token, delta.content)
                if delta.tool_calls:
                    for tc in delta.tool_calls:
                        acc = tool_acc.setdefault(
                            tc.index, {"id": "", "name": "", "arguments": ""}
                        )
                        if tc.id:
                            acc["id"] = tc.id
                        if tc.function and tc.function.name:
                            acc["name"] = tc.function.name
                        if tc.function and tc.function.arguments:
                            acc["arguments"] += tc.function.arguments

            # No tool calls this round → final answer complete.
            if not tool_acc:
                return {
                    "reply": _strip_dsml("".join(content_parts)),
                    "tool_calls": all_tool_calls if all_tool_calls else None,
                    "intent": self.name,
                }

            # Execute tool calls accumulated during this round.
            round_tool_calls: List[Dict[str, Any]] = []
            for _idx in sorted(tool_acc):
                acc = tool_acc[_idx]
                try:
                    args = json.loads(acc["arguments"]) if acc["arguments"] else {}
                except json.JSONDecodeError:
                    args = {}
                tool = self.tools.get(acc["name"])
                try:
                    result = tool.fn(**args) if tool else {"error": f"Unknown tool: {acc['name']}"}
                    status = "failed" if (isinstance(result, dict) and "error" in result) else "success"
                except Exception as e:
                    result = {"error": str(e)}
                    status = "failed"
                from app.agents.metrics import TOOL_CALLS_TOTAL
                TOOL_CALLS_TOTAL.labels(
                    agent_name=self.name, tool_name=acc["name"], status=status
                ).inc()
                round_tool_calls.append({"id": acc["id"], "name": acc["name"], "result": result})

            all_tool_calls.extend(round_tool_calls)
            messages.append({
                "role": "assistant",
                "content": "".join(content_parts) or None,
                "tool_calls": [
                    {
                        "id": acc["id"],
                        "type": "function",
                        "function": {"name": acc["name"], "arguments": acc["arguments"]},
                    }
                    for acc in (tool_acc[i] for i in sorted(tool_acc))
                ],
            })
            for tc in round_tool_calls:
                truncated_result = _truncate_tool_result(tc.get("result", {}))
                messages.append({
                    "role": "tool",
                    "tool_call_id": tc.get("id", ""),
                    "content": json.dumps(truncated_result, ensure_ascii=False),
                })

        # Reached MAX_TOOL_ROUNDS: produce a final non-streamed answer.
        logger.warning("Agent %s reached max tool rounds %d (stream)", self.name, MAX_TOOL_ROUNDS)
        final_kwargs = {k: v for k, v in kwargs.items() if k not in ("tools", "tool_choice", "stream")}
        resp = await client.chat.completions.create(**final_kwargs)
        return {
            "reply": _strip_dsml(resp.choices[0].message.content or ""),
            "tool_calls": all_tool_calls,
            "intent": self.name,
        }

    async def _call_anthropic_stream(
        self,
        api_key: str,
        messages: List[Dict[str, Any]],
        on_token: Optional[Callable[[str], Any]] = None,
    ) -> Dict[str, Any]:
        """Stream a message from Anthropic, invoking tools as needed.

        Uses ``client.messages.stream`` which exposes ``text_stream`` for
        incremental text deltas and ``get_final_message()`` for the full
        message (including any tool_use blocks) once the stream completes.
        """
        import anthropic
        import os

        client = anthropic.AsyncAnthropic(api_key=api_key, timeout=settings.llm_timeout_seconds)
        model = os.environ.get("ANTHROPIC_MODEL", "claude-sonnet-4-6")

        system = ""
        user_messages: List[Dict[str, Any]] = []
        for m in messages:
            if m["role"] == "system":
                system = m["content"]
            else:
                role = "assistant" if m["role"] == "assistant" else "user"
                user_messages.append({"role": role, "content": m["content"]})

        kwargs: Dict[str, Any] = {
            "model": model,
            "system": system,
            "messages": user_messages,
            "max_tokens": 4096,
            "temperature": 0.3,
        }
        if self.tools:
            kwargs["tools"] = self._build_anthropic_tools()

        all_tool_calls: List[Dict[str, Any]] = []

        for _round in range(MAX_TOOL_ROUNDS):
            round_tool_calls: List[Dict[str, Any]] = []
            text_parts: List[str] = []

            async with client.messages.stream(**kwargs) as stream:
                async for text in stream.text_stream:
                    text_parts.append(text)
                    await self._emit_token(on_token, text)
                final_msg = await stream.get_final_message()

            for block in final_msg.content:
                if block.type == "tool_use":
                    round_tool_calls.append(self._execute_anthropic_tool(block))

            if not round_tool_calls:
                return {
                    "reply": _strip_dsml("".join(text_parts).strip()),
                    "tool_calls": all_tool_calls if all_tool_calls else None,
                    "intent": self.name,
                }

            all_tool_calls.extend(round_tool_calls)
            user_messages.append({"role": "assistant", "content": final_msg.content})
            tool_results = []
            for tc in round_tool_calls:
                truncated_result = _truncate_tool_result(tc.get("result", {}))
                tool_results.append({
                    "type": "tool_result",
                    "tool_use_id": tc.get("id", ""),
                    "content": json.dumps(truncated_result, ensure_ascii=False),
                })
            user_messages.append({"role": "user", "content": tool_results})

        logger.warning("Agent %s reached max tool rounds %d (stream)", self.name, MAX_TOOL_ROUNDS)
        final_kwargs = {k: v for k, v in kwargs.items() if k != "tools"}
        resp = await client.messages.create(**final_kwargs)
        text_content = "".join(b.text for b in resp.content if getattr(b, "type", None) == "text")
        return {
            "reply": _strip_dsml(text_content.strip()),
            "tool_calls": all_tool_calls,
            "intent": self.name,
        }

    # ── Tool Helpers ────────────────────────────────────────────────────

    def _build_openai_tools(self) -> List[Dict[str, Any]]:
        """Build OpenAI-format tool definitions."""
        tools = []
        for t in self.tools.values():
            tools.append({
                "type": "function",
                "function": {
                    "name": t.name,
                    "description": t.description,
                    "parameters": t.schema,
                },
            })
        return tools

    def _build_anthropic_tools(self) -> List[Dict[str, Any]]:
        """Build Anthropic-format tool definitions."""
        tools = []
        for t in self.tools.values():
            tools.append({
                "name": t.name,
                "description": t.description,
                "input_schema": t.schema,
            })
        return tools

    def _execute_openai_tools(self, tool_calls: list) -> List[Dict[str, Any]]:
        """Execute OpenAI-format tool calls."""
        from app.agents.metrics import TOOL_CALLS_TOTAL
        results = []
        for tc in tool_calls:
            func_name = tc.function.name
            try:
                args = json.loads(tc.function.arguments)
            except json.JSONDecodeError:
                args = {}
            tool = self.tools.get(func_name)
            try:
                result = tool.fn(**args) if tool else {"error": f"Unknown tool: {func_name}"}
                status = "failed" if (isinstance(result, dict) and "error" in result) else "success"
            except Exception as e:
                result = {"error": str(e)}
                status = "failed"
            TOOL_CALLS_TOTAL.labels(
                agent_name=self.name,
                tool_name=func_name,
                status=status,
            ).inc()
            results.append({"id": tc.id, "name": func_name, "result": result})
        return results

    def _execute_anthropic_tool(self, block) -> Dict[str, Any]:
        """Execute a single Anthropic tool-use block."""
        from app.agents.metrics import TOOL_CALLS_TOTAL
        func_name = block.name
        args = block.input if isinstance(block.input, dict) else {}
        tool = self.tools.get(func_name)
        try:
            result = tool.fn(**args) if tool else {"error": f"Unknown tool: {func_name}"}
            status = "failed" if (isinstance(result, dict) and "error" in result) else "success"
        except Exception as e:
            result = {"error": str(e)}
            status = "failed"
        TOOL_CALLS_TOTAL.labels(
            agent_name=self.name,
            tool_name=func_name,
            status=status,
        ).inc()
        return {"id": block.id, "name": func_name, "result": result}

    def _fallback_reply(self, user_input: str) -> str:
        """Return a polite fallback when no LLM is available."""
        return _strip_dsml(
            f"您好！我是{self.name}助手。当前 AI 服务暂时不可用，"
            "请稍后重试或联系人工客服获取帮助。"
        )

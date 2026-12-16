"""
LangGraph Nodes — Agent nodes for flight booking.
"""

from __future__ import annotations

import json
import logging
from typing import Any, Optional

from langchain_core.messages import HumanMessage, AIMessage, SystemMessage

logger = logging.getLogger(__name__)


async def route_intent(state: dict[str, Any]) -> dict[str, Any]:
    """Route the user query to the appropriate agent.

    This node classifies the user intent and decides which agent to use.

    Args:
        state: Current graph state containing messages

    Returns:
        Updated state with intent and agent_name
    """
    try:
        messages = state.get("messages", [])
        if not messages:
            return {
                "intent": "unknown",
                "agent_name": "general",
                "confidence": 0.0,
                "next_step": "general",
            }

        # Get the last user message
        last_message = messages[-1]
        if isinstance(last_message, HumanMessage):
            query = last_message.content.lower()
        else:
            query = str(last_message).lower()

        # Simple intent classification
        intent = "unknown"
        agent = "general"
        confidence = 0.5

        # Flight search keywords
        # 注：仅加入歧义极低的航班可用性词（特价/余票/有票/班次/航线/飞往），
        # 避免误伤"机票退改签"等复合句（其应归 support/booking）。
        search_keywords = [
            "查", "搜索", "航班", "时刻", "哪里",
            "特价", "余票", "有票", "班次", "航线", "飞往",
        ]
        if any(kw in query for kw in search_keywords):
            intent = "flight_search"
            agent = "flight_search"
            confidence = 0.8

        # Booking keywords
        # 注：刻意不含单独的「订」——它会把「我的订单」误判为预订意图，
        # 使订单查询被路由到 booking agent（该 agent 没有 get_my_orders 工具）。
        booking_keywords = ["预订", "订票", "购买", "买票", "下单"]
        if any(kw in query for kw in booking_keywords):
            intent = "booking"
            agent = "booking"
            confidence = 0.8

        # Support keywords
        support_keywords = ["退", "改", "取消", "投诉", "问题"]
        if any(kw in query for kw in support_keywords):
            intent = "support"
            agent = "support"
            confidence = 0.8

        # Travel planner keywords
        planner_keywords = ["规划", "行程", "建议", "推荐"]
        if any(kw in query for kw in planner_keywords):
            intent = "travel_planner"
            agent = "travel_planner"
            confidence = 0.7

        # Member keywords
        member_keywords = ["会员", "积分", "里程", "等级", "权益"]
        if any(kw in query for kw in member_keywords):
            intent = "member_concierge"
            agent = "member_concierge"
            confidence = 0.8

        # Operations monitor keywords
        ops_keywords = ["航班状态", "延误", "晚点", "准点", "监控", "运营", "状态"]
        # 航司两字码 + 数字航班号（如 CA1501, MU5102）；query 已 lower()，故用小写匹配
        import re as _re
        if any(kw in query for kw in ops_keywords) or _re.search(r'\b(ca|mu|cz|hu|3u|zh|9c|ho|gs|kn)\d{3,4}\b', query):
            intent = "operations_monitor"
            agent = "operations_monitor"
            confidence = 0.8

        # 订单 / 候补查询：必须由 support agent 处理——只有它挂了
        # get_my_orders / get_queue_status / get_orders_by_status 等订单类工具。
        # 放在最后覆盖，否则「帮我查一下我的订单」会被上面的「查」误判为
        # flight_search（该 agent 没有订单工具，只能反过来向用户索要订单号）。
        order_query_keywords = ["我的订单", "订单列表", "订单详情", "查订单", "候补"]
        if any(kw in query for kw in order_query_keywords):
            intent = "support"
            agent = "support"
            confidence = 0.85

        # 非业务关键词匹配（仅当业务关键词未命中、intent 仍为 "unknown" 时生效）
        # 问候意图
        if intent == "unknown":
            greeting_keywords = ["你好", "您好", "嗨", "hi", "hello", "hey", "早上好", "下午好", "晚上好", "在吗", "在么"]
            if any(kw in query for kw in greeting_keywords):
                intent = "greeting"
                agent = "general"
                confidence = 0.9

        # 致谢意图
        if intent == "unknown":
            thanks_keywords = ["谢谢", "多谢", "感谢", "thanks", "thank you", "thx"]
            if any(kw in query for kw in thanks_keywords):
                intent = "thanks"
                agent = "general"
                confidence = 0.9

        # 告别意图
        if intent == "unknown":
            farewell_keywords = ["再见", "拜拜", "88", "goodbye", "bye"]
            if any(kw in query for kw in farewell_keywords):
                intent = "farewell"
                agent = "general"
                confidence = 0.9

        # 闲聊意图
        if intent == "unknown":
            chitchat_keywords = ["你是谁", "你是", "能做什么", "可以做什么", "功能", "帮助", "天气"]
            if any(kw in query for kw in chitchat_keywords):
                intent = "chitchat"
                agent = "general"
                confidence = 0.8

        # 未识别意图：兜底到 general，调低 confidence 触发兜底
        if intent == "unknown":
            confidence = 0.3

        return {
            "intent": intent,
            "agent_name": agent,
            "confidence": confidence,
            "next_step": agent,
        }

    except Exception as e:
        logger.error(f"Intent routing failed: {e}")
        return {
            "intent": "unknown",
            "agent_name": "general",
            "confidence": 0.0,
            "next_step": "general",
        }


def _current_user_text(messages: list) -> str:
    """Extract the text of the latest user turn from graph messages."""
    if not messages:
        return ""
    last = messages[-1]
    content = getattr(last, "content", last)
    if isinstance(content, list):
        # multimodal blocks -> join text parts
        parts = [
            p.get("text", "")
            for p in content
            if isinstance(p, dict) and p.get("type") == "text"
        ]
        return " ".join(parts)
    if isinstance(content, str):
        return content
    return str(content)


def _messages_to_history(messages: list) -> list[dict]:
    """Build the multi-turn history (all turns except the current user turn).

    Fixes the "no multi-turn dialogue" bug: previously each agent node only
    forwarded ``messages[-1]`` with ``history=None``, so the LLM never saw any
    prior context.  We now replay everything before the current turn in the
    ``[{role, content}]`` format that BaseAgent.run()/call_llm() expect.
    """
    # NOTE: replayed history is intentionally NOT redacted here. This matches
    # the existing orchestrator path (history passed to BaseAgent.run is not
    # redacted) and avoids a circular import with app.utils.llm_client
    # (llm_client -> agents.metrics -> agents.__init__ -> orchestrator ->
    # llm_client). The live user turn is still redacted inside call_llm /
    # BaseAgent._call_llm, so no new PII exposure is introduced beyond what
    # the orchestrator path already permits.
    history: list[dict] = []
    prior = messages[:-1] if messages else []
    for m in prior:
        if isinstance(m, HumanMessage):
            role = "user"
        elif isinstance(m, AIMessage):
            role = "assistant"
        else:
            # Skip system/unknown message types to avoid confusing the model.
            continue
        content = getattr(m, "content", m)
        if isinstance(content, list):
            parts = [
                p.get("text", "")
                for p in content
                if isinstance(p, dict) and p.get("type") == "text"
            ]
            content = " ".join(parts)
        elif not isinstance(content, str):
            content = str(content)
        history.append({"role": role, "content": content})
    return history


def _is_conversation_reference(text: str) -> bool:
    """判断用户问题是否引用了「之前对话中说过的」信息（多轮记忆场景）。

    用于多轮记忆加固：命中时要求 agent 优先依据对话历史回答，
    而不是调用检索工具去知识库找（知识库里没有用户刚说的私人信息）。
    """
    _REF = (
        "我刚才", "刚才说", "刚才提到", "之前说", "之前提到", "之前告诉",
        "刚告诉", "我刚说", "你刚才", "我告诉你的", "我说的", "刚才说的",
        "之前说的", "刚说的", "上一条", "上文", "前面", "上次",
    )
    return any(p in text for p in _REF)


async def _execute_agent_with_tools(
    agent_type: str,
    state: dict[str, Any],
    config: Optional[dict] = None,
) -> dict[str, Any]:
    """通用 Agent 节点执行逻辑：通过 BaseAgent 调用 LLM 并真正执行工具。

    复用 orchestrator._get_sub_agent 工厂获取已实例化的 BaseAgent
    （含 prompt + tools），调用 agent.run() 完成工具调用循环。

    Returns:
        Updated state with messages and tool_calls
    """
    # 在 try 块外预先取 messages 与 registry 辅助函数，确保异常分支中变量一定有定义
    messages = state.get("messages", [])
    from app.agents.registry import reset_rag_tool_call_counter, get_rag_tool_call_count
    # 重置 rag_search 调用计数器（每次 agent 节点执行开始时清零，
    # 确保迭代限制 MAX_RAG_TOOL_CALLS 针对"单次会话"生效）
    reset_rag_tool_call_counter()
    try:
        # 提取当前用户消息（最后一条消息）
        user_input = _current_user_text(messages)

        # 复用 orchestrator 的 sub-agent 工厂（带 prompt + tools 缓存）
        # 在函数内部 import 以避免循环导入
        from app.agents.orchestrator import _get_sub_agent
        agent = _get_sub_agent(agent_type)

        # 构造多轮对话历史（除当前轮外的所有已发生轮次），修复"不能多轮对话"问题：
        # 此前每个 agent 节点只用 messages[-1] 且 history=None，导致 LLM 永远看不到前文。
        history = _messages_to_history(messages)

        # 多轮记忆加固：带历史且用户引用了「之前对话中的信息」时，
        # 在用户消息前追加指令，要求优先依据对话历史回答（禁止谎称无记忆 / 调检索工具）。
        effective_input = user_input
        if history and _is_conversation_reference(user_input):
            effective_input = (
                "【对话上下文提示】用户的问题引用了此前对话中说过的私人信息"
                "（如卡号、偏好、之前的问题等）。请直接依据下方【对话历史】中的内容回答，"
                "不要调用检索/知识库工具，也不要声称自己没有记忆或要求用户重新提供。\n\n"
                + user_input
            )

        # 调用 BaseAgent — 若本次请求注入了 token 队列（流式 SSE 场景），
        # 则走 run_stream 边生成边把 token 推入队列，实现真正的逐字流式输出；
        # 否则回退到非流式 run()，保证非流式调用方（如 /api/rag/langgraph/chat）行为不变。
        token_queue = None
        # 优先从 ContextVar 取（astream_events 不把 config.configurable.token_queue
        # 传到节点，见 app.rag.stream_context 说明）；config 作为向后兼容兜底。
        from app.rag.stream_context import stream_token_queue, push_token_event, push_token_event_await
        token_queue = stream_token_queue.get()
        if token_queue is None and config:
            token_queue = (config.get("configurable") or {}).get("token_queue")
        if token_queue is not None:
            # 包装 on_token：把每个文本增量以标准 SSE token 事件推入队列，
            # 并记录是否真的产生了流式 token（用于无 LLM key 时的兜底）。
            _streamed = {"emitted": False}

            def _on_token(text: str) -> None:
                _streamed["emitted"] = True
                # token 增量：丢弃策略（队列满时丢新 token 并告警，防积压）
                push_token_event(token_queue, text)

            result = await agent.run_stream(
                effective_input, context=None, history=history, on_token=_on_token
            )
            # 兜底：若 LLM 未产生任何流式 token（例如未配置 API key、直接走 fallback），
            # 把整段回复作为单个 token 下发，确保客户端仍能收到完整回答。
            # 阻塞投递：兜底文案丢失会造成空气泡。
            if not _streamed["emitted"]:
                _reply = result.get("reply", "")
                if _reply:
                    await push_token_event_await(token_queue, _reply)
        else:
            result = await agent.run(effective_input, context=None, history=history)

        # 读取本次 agent 执行中 rag_search 的实际调用次数，写入 state 用于可观测性
        rag_tool_call_count = get_rag_tool_call_count()

        reply = result.get("reply", "")
        tool_calls = result.get("tool_calls") or []

        # 转换 tool_calls 格式为 LangGraph state 标准格式
        normalized_tool_calls = []
        for tc in tool_calls:
            if isinstance(tc, dict):
                tool_name = tc.get("name") or tc.get("tool") or "unknown"
                tool_args = tc.get("args") or tc.get("arguments") or {}
                tool_result = tc.get("result")
                if isinstance(tool_result, dict) and "error" in tool_result:
                    status = "failed"
                    error = str(tool_result["error"])
                else:
                    status = "success"
                    error = None
            else:
                tool_name = getattr(tc, "name", "unknown")
                tool_args = getattr(tc, "args", {}) or {}
                status = "success"
                error = None

            # ── OpenTelemetry: tool.execute span ──
            from app.otel import get_tracer
            _tool_tracer = get_tracer("tool.execute")
            with _tool_tracer.start_as_current_span("tool.execute") as _tool_span:
                _tool_span.set_attribute("tool_name", tool_name)
                _tool_span.set_attribute("agent_name", agent_type)
                try:
                    _tool_span.set_attribute(
                        "args_keys", str(list(tool_args.keys()) if isinstance(tool_args, dict) else [])
                    )
                except Exception:
                    _tool_span.set_attribute("args_keys", "[]")
                _tool_span.set_attribute("status", status)
                if error:
                    _tool_span.set_attribute("error", error)

            entry = {"tool": tool_name, "status": status}
            if error:
                entry["error"] = error
            normalized_tool_calls.append(entry)
            # ── Prometheus: tool call metric ──
            from app.agents.metrics import TOOL_CALLS_TOTAL
            TOOL_CALLS_TOTAL.labels(
                agent_name=agent_type,
                tool_name=tool_name,
                status=status,
            ).inc()

        return {
            "messages": messages + [AIMessage(content=reply or f"{agent_type} 服务暂时不可用")],
            "tool_calls": normalized_tool_calls,
            "rag_tool_call_count": rag_tool_call_count,
        }
    except Exception as e:
        logger.error(f"Agent {agent_type} execution failed: {e}")
        # 流式场景兜底：异常分支的文案也必须推入队列，否则客户端气泡为空。
        # 异常可能发生在队列查找之前，故此处从 ContextVar 重新取队列。
        try:
            from app.rag.stream_context import stream_token_queue, push_token_event_await
            _exc_queue = stream_token_queue.get()
            if _exc_queue is not None:
                # 阻塞投递：兜底文案丢失会造成空气泡
                await push_token_event_await(_exc_queue, "抱歉，服务暂时不可用")
        except Exception:
            pass
        return {
            "messages": messages + [AIMessage(content="抱歉，服务暂时不可用")],
            "tool_calls": [{"tool": agent_type, "status": "failed", "error": str(e)}],
            "rag_tool_call_count": get_rag_tool_call_count(),
        }


async def flight_search_node(state: dict[str, Any], config: Optional[dict] = None) -> dict[str, Any]:
    """Flight search agent node.

    Args:
        state: Current graph state

    Returns:
        Updated state with search result
    """
    return await _execute_agent_with_tools("flight_search", state, config)


async def booking_node(state: dict[str, Any], config: Optional[dict] = None) -> dict[str, Any]:
    """Booking agent node.

    Args:
        state: Current graph state

    Returns:
        Updated state with booking result
    """
    return await _execute_agent_with_tools("booking", state, config)


async def support_node(state: dict[str, Any], config: Optional[dict] = None) -> dict[str, Any]:
    """Customer support agent node.

    Args:
        state: Current graph state

    Returns:
        Updated state with support response
    """
    return await _execute_agent_with_tools("support", state, config)


async def travel_planner_node(state: dict[str, Any], config: Optional[dict] = None) -> dict[str, Any]:
    """Travel planner agent node.

    Args:
        state: Current graph state

    Returns:
        Updated state with travel plan
    """
    return await _execute_agent_with_tools("travel_planner", state, config)


async def member_concierge_node(state: dict[str, Any], config: Optional[dict] = None) -> dict[str, Any]:
    """Member concierge agent node.

    Args:
        state: Current graph state

    Returns:
        Updated state with member service response
    """
    return await _execute_agent_with_tools("member_concierge", state, config)


async def general_node(state: dict[str, Any], config: Optional[dict] = None) -> dict[str, Any]:
    """General question answering node.

    Args:
        state: Current graph state

    Returns:
        Updated state with response
    """
    return await _execute_agent_with_tools("general", state, config)


async def operations_monitor_node(state: dict[str, Any], config: Optional[dict] = None) -> dict[str, Any]:
    """Operations monitor agent node — 航班状态/延误/运营监控.

    Args:
        state: Current graph state

    Returns:
        Updated state with operations monitor response
    """
    return await _execute_agent_with_tools("operations_monitor", state, config)


async def aggregate_response_node(state: dict[str, Any]) -> dict[str, Any]:
    """Aggregate response from all nodes.

    汇总各节点的 tool_calls 与最后一条 messages，记录汇总日志。

    Args:
        state: Current graph state

    Returns:
        Updated state (no changes needed)
    """
    tool_calls = state.get("tool_calls", [])
    messages = state.get("messages", [])
    if tool_calls:
        logger.info(f"Aggregate: {len(tool_calls)} tool calls executed")
        for tc in tool_calls:
            logger.debug(f"  Tool: {tc.get('tool')} status={tc.get('status')}")
    return state

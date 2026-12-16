"""
RAG Nodes — LangGraph nodes for RAG integration.
"""

from __future__ import annotations

import json
import logging
from typing import Any, Optional

from langgraph.prebuilt import ToolNode
from langchain_core.messages import HumanMessage, AIMessage, SystemMessage

from app.rag.service import get_rag_service
from app.rag.baggage import flight_allowance, has_flight_number, policy_note
from app.rag.retriever import RetrievedChunk

logger = logging.getLogger(__name__)

# 迭代限制：agent 单次会话中调用 rag_search 的最大次数，防止 LLM 递归调用导致成本失控
MAX_RAG_TOOL_CALLS = 3


async def rag_retrieve_node(state: dict[str, Any]) -> dict[str, Any]:
    """Retrieve relevant knowledge from RAG knowledge base.

    This node is called when the user asks a question that could be
    answered using the knowledge base.

    Args:
        state: Current graph state containing 'messages' and 'intent'

    Returns:
        Updated state with 'rag_chunks' and 'rag_context' added
    """
    try:
        messages = state.get("messages", [])
        if not messages:
            return {"rag_chunks": [], "rag_context": "", "rag_retrieved": False}

        # Get the last user message
        last_message = messages[-1]
        if isinstance(last_message, HumanMessage):
            query = last_message.content
        else:
            query = str(last_message)

        if has_flight_number(query):
            # The generation node will read the actual departure. Do not load or
            # leak policy snippets from this or an earlier turn into its answer.
            return {"rag_chunks": [], "rag_context": "", "rag_sources": "",
                    "used_knowledge": False, "rag_retrieved": False}

        # Get RAG service
        rag_service = get_rag_service()

        # Initialize if needed
        if not rag_service.get_stats().get("initialized"):
            rag_service.initialize()

        # Query the knowledge base
        result = rag_service.query(query)

        # Extract chunks for debugging/logging
        chunks = result.get("chunks", [])

        # Build context string
        context = ""
        if chunks:
            context_parts = []
            for chunk in chunks[:5]:  # Top 5 chunks
                source = chunk.get("metadata", {}).get("source", "unknown")
                content = chunk.get("content", "")[:500]  # Limit content length
                context_parts.append(f"[来源: {source}]\n{content}")
            context = "\n\n---\n\n".join(context_parts)

        logger.info(f"RAG retrieved {len(chunks)} chunks for query: {query[:50]}...")

        return {
            "rag_chunks": chunks,
            "rag_context": context,
            "rag_retrieved": len(chunks) > 0,
            "rag_sources": result.get("sources"),
            "used_knowledge": result.get("used_knowledge", False),
        }

    except Exception as e:
        logger.error(f"RAG retrieve failed: {e}")
        return {
            "rag_chunks": [],
            "rag_context": "",
            "rag_retrieved": False,
            "rag_error": str(e),
        }


async def rag_generate_node(
    state: dict[str, Any],
    config: Optional[dict] = None,
) -> dict[str, Any]:
    """Generate response using retrieved RAG knowledge.

    This node generates a response based on the retrieved knowledge chunks.
    It should be called after rag_retrieve_node.

    When a token queue is injected via ``config["configurable"]["token_queue"]``
    (streaming SSE scenario), the reply is generated with :func:`call_llm_stream`
    so tokens are pushed to the client in real time.

    Args:
        state: Current graph state containing 'messages', 'rag_context', 'rag_sources'
        config: LangGraph run config (may carry the streaming token queue).

    Returns:
        Updated state with AI response message added
    """
    try:
        messages = state.get("messages", [])
        rag_context = state.get("rag_context", "")
        rag_sources = state.get("rag_sources", "")
        used_knowledge = state.get("used_knowledge", False)

        if not messages:
            return {"messages": []}

        # Get user query
        last_message = messages[-1]
        if isinstance(last_message, HumanMessage):
            query = last_message.content
        else:
            query = str(last_message)

        # Build system prompt with RAG context
        if rag_context and used_knowledge:
            system_prompt = f"""你是一个航班预订系统的智能客服助手，名字叫"小飞"。
根据以下知识库内容回答用户的问题。

## 知识库内容
{rag_context}

## 回答要求
1. 基于知识库内容准确回答
2. 如有具体条款，引用来源
3. 如知识库无相关信息，诚实告知
4. 回答简洁，3-5句话
5. 使用与用户提问相同的语言回答
6. 重要：若用户问题涉及实时航班、票价、余票、班次、时刻等需要查询业务系统的内容，
   不要以"请到官网查询""自行查询"等推诿话术作答；此类问题本应由查询工具处理。
   若你仅基于静态知识库回答，请明确说明"我正在为您查询实时信息"，
   切勿引导用户自行去官网或 App 查询。

{"## 参考来源: " + rag_sources if rag_sources else ""}
"""
        else:
            system_prompt = """你是一个航班预订系统的智能客服助手，名字叫"小飞"。
请友好地回答用户的问题。如果不知道答案，建议联系人工客服。"""

        # Generate response using LLM
        from app.utils.llm_client import call_llm, call_llm_stream

        # 流式场景：若注入了 token 队列，则用 call_llm_stream 逐 token 推流；
        # 否则回退到非流式 call_llm（保证 /api/rag/langgraph/chat 等行为不变）。
        token_queue = None
        # 优先从 ContextVar 取（astream_events 不把 config.configurable.token_queue
        # 传到节点，见 app.rag.stream_context 说明）；config 作为向后兼容兜底。
        from app.rag.stream_context import stream_token_queue, push_token_event, push_token_event_await
        token_queue = stream_token_queue.get()
        if token_queue is None and config:
            token_queue = (config.get("configurable") or {}).get("token_queue")

        specific = await flight_allowance(query)
        if specific:
            if token_queue is not None:
                await push_token_event_await(token_queue, specific)
            return {"messages": messages + [AIMessage(content=specific)], "used_rag": False}

        # 构造多轮对话历史文本（修复 RAG 路径"不能多轮对话"问题）：
        # 之前只把最新一句传给 LLM，历史被丢弃。现在把前序轮次拼入 user_prompt，
        # 由 call_llm 内部 _redact_pii 统一脱敏，安全一致。仅保留最近 8 轮以防上下文过长。
        history_text = ""
        prior_turns = messages[:-1] if messages else []
        _hist_pairs = []
        for _m in prior_turns:
            if isinstance(_m, HumanMessage):
                _role = "用户"
            elif isinstance(_m, AIMessage):
                _role = "助手"
            else:
                continue
            _c = _m.content
            if isinstance(_c, list):
                _c = " ".join(
                    p.get("text", "")
                    for p in _c
                    if isinstance(p, dict) and p.get("type") == "text"
                )
            elif not isinstance(_c, str):
                _c = str(_c)
            _hist_pairs.append(f"{_role}: {_c}")
        if _hist_pairs:
            history_text = "\n".join(_hist_pairs[-8:])

        user_prompt = f"用户问题: {query}"
        if history_text:
            user_prompt = f"对话历史（仅用于理解上下文）:\n{history_text}\n\n用户问题: {query}"
            # 多轮记忆加固（纵深防御）：若用户引用了「之前对话中说过的」私人信息，
            # 明确指示模型优先依据对话历史回答，禁止谎称"没有记忆 / 无法记住"。
            user_prompt = (
                "【对话历史已在上方提供】若用户的问题引用了之前对话中说过的私人信息"
                "（如卡号、偏好、之前的问题），请直接依据对话历史回答，"
                "不要声称自己没有记忆，也不要调用检索工具去查知识库。\n\n"
                + user_prompt
            )

        if token_queue is not None:
            _streamed = {"emitted": False}

            def _on_token(text: str) -> None:
                _streamed["emitted"] = True
                # token 增量：丢弃策略（队列满时丢新 token 并告警，防积压）
                push_token_event(token_queue, text)

            response = await call_llm_stream(
                system_prompt, user_prompt, on_token=_on_token
            )
            # 流式结果修正：确保客户端一定能收到回复文本。
            # call_llm_stream 返回 None 时（全部供应商失败 / 流中途断开），
            # 原实现仅把兜底文案写入节点返回值而不推队列，聊天气泡会是空的。
            if not response:
                if _streamed["emitted"]:
                    # 已推送过部分 token：只能追加中断提示——重发完整回复
                    # 会与已显示内容前后拼接错乱。
                    from app.utils.llm_client import STREAM_INTERRUPT_NOTICE
                    await push_token_event_await(token_queue, STREAM_INTERRUPT_NOTICE)
                else:
                    # 一个 token 都未推送：整段兜底文案作为单 token 下发。
                    # response 保持 None，由下方 else 分支写入相同文案，
                    # 客户端展示与历史记录一致。
                    await push_token_event_await(token_queue, "抱歉，AI 服务暂时不可用。")
            elif not _streamed["emitted"]:
                # LLM 正常返回但未走流式回调（如模拟/降级路径）：补发整段，
                # 确保客户端收到的内容与历史记录一致。
                await push_token_event_await(token_queue, response)
        else:
            response = call_llm(system_prompt, user_prompt)

        if response:
            # ── RAG 回复纵深防御 ──
            # 若用户问的是实时航班/票价/余票等需要工具查询的内容，而 RAG 仅基于
            # 静态政策文档生成了"请到官网查询"类推诿话术，则将其重写为安全的
            # 引导式回复，杜绝误导用户自行去官网（与路由层修复形成双保险）。
            response, rewritten = _validate_rag_reply(query, response)
            if rewritten:
                logger.warning(
                    "RAG deflection detected and rewritten for realtime query: %s",
                    (query or "")[:80],
                )
                # 被重写的推诿回复无意义来源，不再附加 📚 来源标记
                return {
                    "messages": messages + [AIMessage(content=response)],
                    "used_rag": False,
                    "rag_deflected": True,
                }

            note = policy_note(query)
            if note:
                response += "\n\n" + note
                if token_queue is not None:
                    await push_token_event_await(token_queue, "\n\n" + note)

            # Add source attribution if available
            if rag_sources and used_knowledge:
                response = f"{response}\n\n📚 {rag_sources}"

            return {
                "messages": messages + [AIMessage(content=response)],
                "used_rag": True,
            }
        else:
            return {
                "messages": messages + [AIMessage(content="抱歉，AI 服务暂时不可用。")],
                "used_rag": False,
            }

    except Exception as e:
        logger.error(f"RAG generate failed: {e}")
        # 流式场景兜底：异常分支的文案也必须推入队列，否则客户端气泡为空。
        # 异常可能发生在队列查找之前，故此处从 ContextVar 重新取队列。
        try:
            from app.rag.stream_context import stream_token_queue, push_token_event_await
            _exc_queue = stream_token_queue.get()
            if _exc_queue is not None:
                # 阻塞投递：兜底文案丢失会造成空气泡
                await push_token_event_await(_exc_queue, "抱歉，处理您的请求时出现错误。")
        except Exception:
            pass
        return {
            "messages": messages + [
                AIMessage(content="抱歉，处理您的请求时出现错误。")
            ],
            "used_rag": False,
            "error": str(e),
        }


# 业务动作关键词：含这些词的查询应路由到 agent 而非直接走 RAG
# 新增航班可用性/价格类词（机票/特价/票价/余票/有票/班次/航线/飞往/航班号），
# 确保"去广州的特价机票"等无动作词的查询也能路由到带工具的 agent，而非被 RAG 抢答。
_BUSINESS_ACTION_KEYWORDS = frozenset({
    "查一下", "搜索", "搜一下", "查询", "预订", "订票", "下单",
    "订单", "我的订单", "取消", "退票", "改签", "支付", "付款",
    "我的", "状态", "详情", "登录", "注册", "会员", "积分", "里程",
    "值机", "选座", "行李额", "身份证", "护照",
    "机票", "特价", "票价", "余票", "有票", "班次", "航线", "飞往", "航班号",
})

# 纯社交意图：这些意图不需要 RAG 也不需要 agent 工具
_SOCIAL_INTENTS = frozenset({"greeting", "chitchat", "thanks", "farewell"})

# 仅数据查询型 agent（工具列表不含 rag_search，无法回答知识性问题）
_DATA_ONLY_AGENTS = frozenset({"flight_search", "operations_monitor"})

# 知识寻求模式：命中这些模式的查询本质是知识问答（政策/规定/能否携带等），
# 即便含业务关键词且被 route_intent 判为数据型 agent，也应改路由到 general
# （general 拥有 rag_search 工具）以获取知识库答案。
_KNOWLEDGE_SEEKING_PATTERNS = frozenset({
    "能带", "可以带", "能携带", "可以携带", "能托运", "可以托运",
    "政策", "规定", "规则", "怎么办", "怎么收费", "如何办理",
    "是否能", "可以吗", "允许", "限制", "要求", "条件",
    "充电宝", "化妆品", "酒类", "宠物", "刀具", "锂电池",
})

# 对话上下文引用：用户的提问引用了「之前对话中说过的」私人信息（卡号/偏好/前文等）。
# 这类问题必须依据【对话历史】回答，绝不能路由到 RAG 知识库检索——
# 知识库里没有用户刚说的私人信息，若走 RAG，agent 会调用 rag_search 去检索无关政策
# 文档，进而谎称"没有记忆 / 无法记住"，破坏多轮体验。故强制路由到历史感知的 general。
_CONVERSATION_REF_PATTERNS = frozenset({
    "我刚才告诉", "刚才说", "刚才提到", "之前说", "之前提到", "之前告诉",
    "刚告诉", "我刚说", "你刚才", "我告诉你的", "我说的", "刚才说的",
    "之前说的", "刚说的", "上一条", "上文", "前面", "上次",
})


def should_use_rag(state: dict[str, Any]) -> str:
    """决定是否使用 RAG 快速路径。

    简化逻辑：
    - 含业务动作关键词 → 路由到意图对应的 agent 节点（让 LLM 自行决定是否调用 rag_search 工具）
      * 但若意图对应的是数据型 agent（flight_search/operations_monitor，无 rag_search）
        且查询命中知识寻求模式，则改路由到 general（拥有 rag_search）
    - 纯社交意图 → 路由到 general agent
    - 其他（纯知识查询）→ 走 RAG 快速路径

    Returns:
        "rag_retrieve" 或 agent 节点名
    """
    intent = state.get("intent", "unknown")
    user_message = ""

    # 提取用户消息文本
    messages = state.get("messages", [])
    if messages:
        last_msg = messages[-1]
        if hasattr(last_msg, "content"):
            user_message = last_msg.content if isinstance(last_msg.content, str) else str(last_msg.content)
        elif isinstance(last_msg, dict):
            user_message = last_msg.get("content", "")

    if has_flight_number(user_message) or (policy_note(user_message) and not any(
        term in user_message for term in ("预订", "改签", "退票", "查航班", "搜索", "买票", "订单")
    )):
        return "rag_retrieve"

    # 纯社交意图 → general agent
    if intent in _SOCIAL_INTENTS:
        return "general"

    # 对话上下文引用 → 历史感知的 general（禁止走 RAG 知识库，见 _CONVERSATION_REF_PATTERNS）
    if any(p in user_message for p in _CONVERSATION_REF_PATTERNS):
        return "general"

    # —— Agentic RAG 路由核心 ——
    # 需要实时数据或工具操作的查询（航班/订单/价格/退改签等）必须由带工具的 agent 处理，
    # 绝不能交给只检索静态知识库的 RAG 快速路径。否则 RAG 会基于含"官网"字样的政策文档
    # 生成"请到官网查询"之类错误答案，压制本应触发的航班搜索等工具调用。
    #
    # 优先级：意图识别 > 业务关键词兜底。
    intent_to_agent = {
        "flight_search": "flight_search",
        "booking": "booking",
        "support": "support",
        "travel_planner": "travel_planner",
        "member_concierge": "member_concierge",
        "operations_monitor": "operations_monitor",
    }
    if intent in intent_to_agent:
        target_agent = intent_to_agent[intent]
        # 数据型 agent（flight_search/operations_monitor）无 rag_search 工具；
        # 若查询本质是知识问答（能否携带/政策等），改路由到 general 以获取知识库答案。
        if target_agent in _DATA_ONLY_AGENTS and any(
            p in user_message for p in _KNOWLEDGE_SEEKING_PATTERNS
        ):
            return "general"
        return target_agent

    # 兜底：含航班可用性 / 价格 / 订单等业务关键词 → 路由到对应 agent（默认 flight_search）。
    # 即便意图未识别，这类查询也需调用工具而非走 RAG。
    if any(kw in user_message for kw in _BUSINESS_ACTION_KEYWORDS):
        if any(k in user_message for k in ("预订", "订票", "下单", "购买", "买票", "出票")):
            return "booking"
        if any(k in user_message for k in ("退", "改签", "取消订单", "投诉", "问题")):
            return "support"
        if any(k in user_message for k in ("会员", "积分", "里程", "权益")):
            return "member_concierge"
        if any(k in user_message for k in ("状态", "延误", "晚点", "准点", "运营", "监控")):
            return "operations_monitor"
        return "flight_search"

    # 纯知识查询（政策 / 规定 / 流程等无需实时数据）→ RAG 快速路径；
    # 但完全无知识寻求信号的未知 / 无意义输入（如乱码 "asdfgh"）不应盲目走 RAG，
    # 否则会触发无意义的检索，且可能命中含"官网"字样的文档而产生推诿话术。
    # 改为：仅当命中知识寻求模式时才走 RAG 快速路径，否则交 general agent 处理。
    if any(kw in user_message for kw in _KNOWLEDGE_SEEKING_PATTERNS):
        return "rag_retrieve"
    return "general"


def should_use_rag_after_tool(state: dict[str, Any]) -> str:
    """[DEPRECATED] 工具调用后决定是否补充 RAG。

    .. deprecated::
        此函数已废弃。agent 现在可以通过 tool calling 自行调用 rag_search 工具补充知识。
        Graph 不再调用此函数，保留仅为向后兼容测试。
        将在后续版本中移除。

    Args:
        state: Current graph state

    Returns:
        "rag_supplement" to add RAG context, "__end__" otherwise
    """
    # Check if tool result is insufficient
    tool_result = state.get("tool_result", {})

    # If tool returned empty or error, try RAG
    if not tool_result or tool_result.get("error"):
        return "rag_supplement"

    # If tool result is brief, supplement with RAG
    result_content = str(tool_result.get("result", ""))
    if len(result_content) < 100:
        return "rag_supplement"

    return "__end__"


# ── RAG 回复纵深防御 ──────────────────────────────────────────────────
# 实时数据查询关键词：命中这些词的查询需要查询业务系统（航班/票价/余票等），
# 绝不能由只检索静态知识库的 RAG 以"去官网查询"话术推诿给用户。
_REALTIME_QUERY_KEYWORDS = frozenset({
    "特价", "余票", "有票", "没票", "票价", "班次", "飞往", "几点",
    "起飞", "到达", "时刻", "实时", "机票价格", "最低价", "还有票",
    "有没有票", "航班号", "准点率",
})

# 推诿/转嫁话术模式：命中说明 RAG 未调用工具而把用户推回官网/自行查询。
# 注意刻意排除中性出现（如政策文档"退票可在官网办理"——这类不含"查询/去/自行"
# 等推诿动词，不会被误判），仅拦截明确的推诿组合。
_DEFLECTION_PATTERNS = frozenset({
    "官网查询", "去官网", "到官网", "登录官网", "自行查询", "自己查询",
    "请到官网", "官网自行", "App上查询", "APP上查询", "手机App查询",
    "暂时无法查询", "无法为您查询", "未能查询", "请登录官网",
})


def _is_realtime_query(text: str) -> bool:
    """判断查询是否涉及需要业务系统查询的实时数据（航班/票价/余票等）。"""
    if not text:
        return False
    return any(kw in text for kw in _REALTIME_QUERY_KEYWORDS)


def _is_deflection_reply(reply: str) -> bool:
    """判断回复是否含推诿/转嫁话术（引导用户自行去官网等）。"""
    if not reply:
        return False
    return any(p in reply for p in _DEFLECTION_PATTERNS)


# RAG 推诿场景的安全兜底回复模板
_RAG_DEFLECTION_FALLBACK = (
    "您咨询的内容需要查询实时航班数据，我正在为您准备。"
    "请稍候，或补充说明出发城市与日期，我将为您查询特价航班信息。"
)


def _validate_rag_reply(query: str, reply: str) -> tuple[str, bool]:
    """RAG 回复纵深防御校验。

    路由层（should_use_rag）已保证实时查询走带工具的 agent，此处为生成层
    兜底：万一 RAG 路径被误触发并基于含"官网"字样的政策文档生成推诿话术，
    本函数会将其重写为安全的引导式回复，避免误导用户自行去官网。

    Returns:
        (final_reply, was_rewritten) — 若 query 为实时数据查询且 reply 含推诿
        话术，返回 (fallback, True)；否则原样返回 (reply, False)。
    """
    if _is_realtime_query(query) and _is_deflection_reply(reply):
        return _RAG_DEFLECTION_FALLBACK, True
    return reply, False

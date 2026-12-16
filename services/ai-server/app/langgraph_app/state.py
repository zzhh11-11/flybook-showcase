"""
Agent State Definition — State schema for LangGraph agent.
"""

from __future__ import annotations

from typing import Annotated, TypedDict, Any

from langgraph.graph import add_messages


class AgentState(TypedDict):
    """State schema for the flight booking agent.

    This defines the state that flows through the graph.
    """

    # Conversation messages
    messages: Annotated[list[Any], add_messages]

    # Intent classification
    intent: str

    # Current agent name
    agent_name: str

    # Confidence score
    confidence: float

    # Tool calls made
    tool_calls: list[dict[str, Any]]

    # Additional context
    context: dict[str, Any]

    # Next step in the graph
    next_step: str

    # Loop counter for safety
    loop_count: int

    # Public id (JWT ``sub``) of the account this conversation belongs to.
    # Set once in the initial state, never rewritten by any node; it is carried
    # into the checkpoint so GET /api/rag/langgraph/history can verify that the
    # caller is the owner before returning messages. An empty string marks a
    # conversation started anonymously (no credentials, so no private data).
    owner_user_id: str

    # RAG-specific fields
    rag_chunks: list[dict[str, Any]]
    rag_context: str
    rag_retrieved: bool
    used_knowledge: bool
    rag_sources: str
    used_rag: bool

    # rag_search 工具调用计数器（迭代限制：MAX_RAG_TOOL_CALLS=3）
    rag_tool_call_count: int

    # Compose Agent fields (for multi-agent orchestration)
    # List of agent types to execute sequentially (empty for single-agent requests)
    compose_agents: list[str]
    # Accumulated results from each agent in compose sequence
    compose_results: list[dict[str, Any]]

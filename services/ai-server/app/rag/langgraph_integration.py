"""
RAG-Enhanced LangGraph — LangGraph with RAG integration.
"""

from __future__ import annotations

import logging
from typing import Any

from langgraph.graph import StateGraph, END
from langgraph.prebuilt import ToolNode

from app.langgraph_app.state import AgentState
from app.langgraph_app.nodes import (
    route_intent,
    flight_search_node,
    booking_node,
    support_node,
    travel_planner_node,
    member_concierge_node,
    general_node,
    operations_monitor_node,
    aggregate_response_node,
)
from app.rag.langgraph_nodes import (
    rag_retrieve_node,
    rag_generate_node,
    should_use_rag,
    should_use_rag_after_tool,
)
from app.rag.persistence import get_checkpointer

logger = logging.getLogger(__name__)


def create_rag_enhanced_graph() -> StateGraph:
    """Create a RAG-enhanced LangGraph for the flight booking agent.

    This graph integrates RAG knowledge retrieval with the existing
    agent nodes for better policy/rule question answering.

    Graph structure:
        START -> route_intent -> [rag] -> rag_retrieve -> rag_generate -> END
                              -> [flight_search] -> aggregate_response -> END
                              -> [booking] -> aggregate_response -> END
                              -> [support] -> aggregate_response -> END
                              -> [travel_planner] -> aggregate_response -> END
                              -> [member_concierge] -> aggregate_response -> END
                              -> [general] -> aggregate_response -> END

    RAG supplementation after agent execution is handled via tool calling
    (rag_search) by the agent itself, rather than a hardcoded routing step.

    Returns:
        StateGraph configured with RAG integration
    """
    # Create the base graph
    graph = StateGraph(AgentState)

    # Add all nodes
    graph.add_node("route_intent", route_intent)
    graph.add_node("rag_retrieve", rag_retrieve_node)
    graph.add_node("rag_generate", rag_generate_node)

    # Agent nodes
    graph.add_node("flight_search", flight_search_node)
    graph.add_node("booking", booking_node)
    graph.add_node("support", support_node)
    graph.add_node("travel_planner", travel_planner_node)
    graph.add_node("member_concierge", member_concierge_node)
    graph.add_node("general", general_node)
    graph.add_node("operations_monitor", operations_monitor_node)

    # Response aggregation
    graph.add_node("aggregate_response", aggregate_response_node)

    # Set entry point
    graph.set_entry_point("route_intent")

    # Add conditional edges from route_intent
    graph.add_conditional_edges(
        "route_intent",
        should_use_rag,
        {
            "rag_retrieve": "rag_retrieve",
            "flight_search": "flight_search",
            "booking": "booking",
            "support": "support",
            "travel_planner": "travel_planner",
            "member_concierge": "member_concierge",
            "operations_monitor": "operations_monitor",
            "general": "general",
        },
    )

    # RAG path: retrieve -> generate -> end
    graph.add_edge("rag_retrieve", "rag_generate")
    graph.add_edge("rag_generate", END)

    # Agent nodes route directly to aggregate_response after execution.
    # RAG supplementation is now handled via tool calling (rag_search) by the agent itself.
    agent_nodes = [
        "flight_search",
        "booking",
        "support",
        "travel_planner",
        "member_concierge",
        "general",
        "operations_monitor",
    ]

    for node_name in agent_nodes:
        graph.add_edge(node_name, "aggregate_response")

    graph.add_edge("aggregate_response", END)

    return graph


# Global compiled graph instance
_compiled_graph = None


def get_rag_enhanced_graph():
    """Get the compiled RAG-enhanced graph.

    Returns:
        CompiledStateGraph ready for execution with checkpoint persistence
    """
    global _compiled_graph
    if _compiled_graph is None:
        graph = create_rag_enhanced_graph()
        _compiled_graph = graph.compile(checkpointer=get_checkpointer())
    return _compiled_graph


# Simplified RAG-first graph for knowledge-only queries
def create_rag_first_graph() -> StateGraph:
    """Create a RAG-first graph optimized for knowledge queries.

    This is a simpler graph that prioritizes RAG retrieval
    for FAQ and policy questions.

    Returns:
        StateGraph with RAG as primary path
    """
    graph = StateGraph(AgentState)

    # Add RAG nodes
    graph.add_node("rag_retrieve", rag_retrieve_node)
    graph.add_node("rag_generate", rag_generate_node)
    graph.add_node("aggregate_response", aggregate_response_node)

    # Set entry point
    graph.set_entry_point("rag_retrieve")

    # RAG flow: retrieve -> generate -> end
    graph.add_edge("rag_retrieve", "rag_generate")
    graph.add_edge("rag_generate", "aggregate_response")
    graph.add_edge("aggregate_response", END)

    return graph


_rag_first_graph = None


def get_rag_first_graph():
    """Get the compiled RAG-first graph.

    Returns:
        CompiledStateGraph for RAG-only queries
    """
    global _rag_first_graph
    if _rag_first_graph is None:
        graph = create_rag_first_graph()
        _rag_first_graph = graph.compile(checkpointer=get_checkpointer())
    return _rag_first_graph

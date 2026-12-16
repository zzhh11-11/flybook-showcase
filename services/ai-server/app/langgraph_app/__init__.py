"""
LangGraph App — LangGraph-based AI Agent for Flight Booking.

This module provides the core LangGraph agent implementation.

NOTE: The standalone agent graph that used to live here
(``create_agent_graph`` / ``get_agent_graph`` in ``graph.py``) was removed.
It was legacy dead code: it lacked the ``operations_monitor`` node and RAG
integration, and nothing in production or tests referenced it. The production
graph is ``app.rag.langgraph_integration.get_rag_enhanced_graph()``.
"""

from app.langgraph_app.state import AgentState

__all__ = ["AgentState"]

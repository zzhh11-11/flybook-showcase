"""
AI Agent system for the flight booking platform.

Provides:
- Sub-agent factory: prompt loading + cached BaseAgent instances (LangGraph 链路复用)
- BaseAgent: reusable base class with tool-registration and LLM calling
- Registry: unified tool schema definitions (JSON Schema) + executors
"""

from app.agents.base_agent import BaseAgent, Tool
from app.agents.registry import get_tools_for_agent, get_tool_schemas, execute_tool

__all__ = [
    "BaseAgent",
    "Tool",
    "get_tools_for_agent",
    "get_tool_schemas",
    "execute_tool",
]

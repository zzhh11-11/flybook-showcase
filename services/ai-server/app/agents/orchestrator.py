"""
Sub-agent 工厂 — 供 LangGraph 链路复用。

提供：
- 按 agent_type 加载 prompt 模板（prompts/ 目录，带缓存）
- 按 agent_type 获取/缓存已实例化的 BaseAgent（含 prompt + tools）

旧版 Orchestrator（意图分类 / 路由 / compose / 记忆）已随
双 Agent 系统并存重构移除，统一由 LangGraph 链路承担。
"""

from __future__ import annotations

import logging
from pathlib import Path
from typing import Dict

from app.agents.base_agent import BaseAgent
from app.agents.registry import get_tools_for_agent

logger = logging.getLogger(__name__)

# ── Prompt loading ──────────────────────────────────────────────────────

_PROMPT_DIR = Path(__file__).parent / "prompts"

_sub_agent_prompts: Dict[str, str] = {}


def _load_prompt(name: str) -> str:
    """Load a prompt template from the prompts/ directory, with caching."""
    if name in _sub_agent_prompts:
        return _sub_agent_prompts[name]

    prompt_file = _PROMPT_DIR / f"{name}.txt"
    try:
        text = prompt_file.read_text(encoding="utf-8")
        _sub_agent_prompts[name] = text
        return text
    except FileNotFoundError:
        logger.warning("Prompt file not found: %s, using fallback", prompt_file)
        fallback = f"You are the {name} assistant for a flight booking system."
        _sub_agent_prompts[name] = fallback
        return fallback


# ── Sub-agent factory ───────────────────────────────────────────────────

# Cache instantiated sub-agents to avoid re-reading prompt files every call.
_sub_agents_cache: Dict[str, BaseAgent] = {}


def _get_sub_agent(agent_type: str) -> BaseAgent:
    """Get or create a sub-agent instance."""
    if agent_type in _sub_agents_cache:
        return _sub_agents_cache[agent_type]

    system_prompt = _load_prompt(agent_type)
    tools = get_tools_for_agent(agent_type)
    agent = BaseAgent(name=agent_type, system_prompt=system_prompt, tools=tools)
    _sub_agents_cache[agent_type] = agent
    return agent

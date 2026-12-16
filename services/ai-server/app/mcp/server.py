"""
MCP Server — exposes flight booking tools via Model Context Protocol.

Supports stdio transport for external MCP clients (e.g. Claude Desktop).
Tools are proxied to the existing executors in app/agents/registry.py.
"""

from __future__ import annotations

import json
import logging
from typing import Any

logger = logging.getLogger(__name__)


def _get_tool_schemas() -> list[dict[str, Any]]:
    """获取所有工具的 MCP schema 定义。"""
    from app.agents.registry import TOOL_SCHEMAS
    schemas = []
    for name, schema in TOOL_SCHEMAS.items():
        schemas.append({
            "name": name,
            "description": schema.get("description", ""),
            "inputSchema": schema.get("parameters", {"type": "object", "properties": {}}),
        })
    return schemas


def _execute_tool(tool_name: str, args: dict[str, Any]) -> Any:
    """执行指定工具并返回结果。

    优先使用 registry.TOOL_EXECUTORS 字典做参数校验，再委托给统一的
    execute_tool 入口分发，避免对 executor 函数命名模式做硬编码假设。
    """
    from app.agents.registry import TOOL_EXECUTORS, execute_tool

    if tool_name not in TOOL_EXECUTORS:
        raise ValueError(f"Unknown tool: {tool_name}")

    # execute_tool 内部会再次查找 executor 并调用 executor(**kwargs)
    return execute_tool(tool_name, **(args or {}))


def _to_mcp_content(result: Any) -> list[dict[str, str]]:
    """将工具结果转为 MCP content 格式。"""
    if isinstance(result, str):
        text = result
    else:
        text = json.dumps(result, ensure_ascii=False, default=str)
    return [{"type": "text", "text": text}]


# MCP server 入口（stdio 传输）
def run_mcp_server():
    """启动 MCP server（stdio 传输模式）。

    使用 mcp 包创建标准 MCP server，通过 stdin/stdout 通信。
    外部 MCP 客户端（如 Claude Desktop）可通过配置连接。
    """
    try:
        from mcp.server import Server
        from mcp.server.stdio import stdio_server
        from mcp.types import Tool, TextContent
        import asyncio
    except ImportError:
        logger.error("mcp package not installed. Run: pip install mcp")
        return

    server = Server("flight-booking-mcp")

    @server.list_tools()
    async def list_tools() -> list[Tool]:
        """列出所有可用工具。"""
        schemas = _get_tool_schemas()
        return [
            Tool(
                name=s["name"],
                description=s["description"],
                inputSchema=s["inputSchema"],
            )
            for s in schemas
        ]

    @server.call_tool()
    async def call_tool(name: str, arguments: dict) -> list[TextContent]:
        """执行工具调用。"""
        try:
            result = _execute_tool(name, arguments or {})
            content = _to_mcp_content(result)
            return [TextContent(type="text", text=c["text"]) for c in content]
        except Exception as e:
            logger.error(f"MCP tool execution failed: {name} - {e}")
            error_content = json.dumps({"error": str(e)}, ensure_ascii=False)
            return [TextContent(type="text", text=error_content)]

    async def main():
        async with stdio_server() as (read_stream, write_stream):
            await server.run(read_stream, write_stream, server.create_initialization_options())

    asyncio.run(main())


if __name__ == "__main__":
    run_mcp_server()

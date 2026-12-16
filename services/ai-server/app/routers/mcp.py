"""
MCP HTTP Router — exposes MCP tools via HTTP endpoints.

Provides:
- GET /api/mcp/tools — list all available tools
- POST /api/mcp/call — call a specific tool
"""

from __future__ import annotations

import logging
from typing import Any

from fastapi import APIRouter
from pydantic import BaseModel, Field

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/api/mcp", tags=["mcp"])


class ToolCallRequest(BaseModel):
    """MCP tool call request."""
    tool: str = Field(..., description="Tool name to execute")
    args: dict[str, Any] = Field(default_factory=dict, description="Tool arguments")


@router.get("/tools")
async def list_tools():
    """列出所有可用的 MCP 工具。"""
    try:
        from app.mcp.server import _get_tool_schemas
        schemas = _get_tool_schemas()
        return {"code": 200, "data": {"tools": schemas, "count": len(schemas)}}
    except Exception as e:
        logger.exception("Failed to list MCP tools")
        return {"code": 500, "message": "Internal server error", "data": None}


@router.post("/call")
async def call_tool(req: ToolCallRequest):
    """调用指定的 MCP 工具。"""
    try:
        from app.mcp.server import _execute_tool, _to_mcp_content

        # 验证工具存在
        from app.agents.registry import TOOL_SCHEMAS
        if req.tool not in TOOL_SCHEMAS:
            return {"code": 404, "message": f"Tool not found: {req.tool}", "data": None}

        # 执行工具
        result = _execute_tool(req.tool, req.args)

        # 转为 MCP content 格式
        content = _to_mcp_content(result)

        return {
            "code": 200,
            "data": {
                "tool": req.tool,
                "content": content,
                "result": result,  # 原始结果（便于前端直接使用）
            },
        }

    except ValueError as e:
        return {"code": 404, "message": str(e), "data": None}
    except NotImplementedError as e:
        return {"code": 501, "message": str(e), "data": None}
    except Exception as e:
        logger.exception("MCP tool call failed: %s", req.tool)
        return {"code": 500, "message": "Internal server error", "data": None}

import logging
import os
import time

from fastapi import APIRouter
from app.config import settings

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/api", tags=["health"])
root_router = APIRouter(tags=["health"])


@router.get("/health")
@root_router.get("/health")
def health():
    """浅层健康检查 — accessible at both /api/health and /health.

    The Java backend calls /health without the /api prefix.
    """
    result = {"status": "ok"}
    version = os.environ.get("AI_SERVER_VERSION")
    if version:
        result["version"] = version
    return result


@router.get("/health/deep")
@root_router.get("/health/deep")
def deep_health():
    """深层健康检查 — 探测各组件的实际连通性。

    检查项：
    - Redis 连通性（ping）
    - LLM API Key 配置状态
    - ML 模型加载状态
    - Python 运行环境信息

    返回组件级健康状态，Java 后端可使用此端点做更精确的故障诊断。
    """
    checks = {}
    overall = "ok"

    # 1. Redis 连通性检查
    try:
        if settings.redis_enabled:
            # 这里必须导入同步客户端 `redis`（下面用的是 redis.Redis），
            # 之前误写成 `import redis.asyncio as aredis`，导致 NameError
            # 被 except 捕获后 Redis 永远显示 "error: name 'redis' is not defined"，
            # 即使 Redis 完全正常也会把 /api/health/deep 判成 degraded。
            import redis
            # 同步检查：创建临时连接并 ping
            r = redis.Redis.from_url(settings.redis_url, socket_connect_timeout=3)
            r.ping()
            r.close()
            checks["redis"] = "ok"
        else:
            checks["redis"] = "disabled"
    except Exception as e:
        checks["redis"] = f"error: {e}"
        overall = "degraded"
        logger.warning("Deep health check: Redis unreachable — %s", e)

    # 2. LLM API Key 配置状态
    has_openai = bool(settings.openai_api_key)
    has_anthropic = bool(settings.anthropic_api_key)
    has_kimi = bool(settings.kimi_api_key)
    if has_openai or has_anthropic or has_kimi:
        providers = []
        if has_openai: providers.append("openai")
        if has_anthropic: providers.append("anthropic")
        if has_kimi: providers.append("kimi")
        checks["llm"] = {"status": "configured", "providers": providers}
    else:
        checks["llm"] = {"status": "unconfigured", "providers": []}
        overall = "degraded"

    # 3. ML 模型状态
    try:
        import glob
        from app.config import settings as s
        model_dir = os.path.abspath(s.ml_models_dir)
        if os.path.isdir(model_dir):
            pkl_files = glob.glob(os.path.join(model_dir, "*.pkl"))
            checks["ml_models"] = {
                "status": "loaded" if pkl_files else "empty",
                "count": len(pkl_files),
                "dir": model_dir,
            }
        else:
            checks["ml_models"] = {"status": "no_directory", "dir": model_dir}
    except Exception as e:
        checks["ml_models"] = {"status": f"error: {e}", "count": 0}
        logger.warning("Deep health check: ML model scan failed — %s", e)

    # 4. 环境信息
    try:
        import sys, platform
        checks["runtime"] = {
            "python": sys.version.split()[0],
            "platform": platform.platform(),
            "host": platform.node(),
        }
    except Exception as e:
        checks["runtime"] = {"error": str(e)}

    return {"status": overall, "checks": checks}


@router.get("/health/tracing")
def get_tracing_status():
    """返回 tracing 配置状态。

    暴露 OpenTelemetry 是否启用、是否已初始化、endpoint 等信息，
    便于 Java 后端与运维侧诊断 tracing 链路是否生效。
    """
    from app.otel import get_tracing_config
    return {"code": 200, "data": get_tracing_config()}

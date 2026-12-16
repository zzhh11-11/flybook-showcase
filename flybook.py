"""Run the local FlyBook showcase with Python 3.10+ and Docker Compose."""
import argparse
from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import time
from urllib.request import build_opener, ProxyHandler, HTTPRedirectHandler

ROOT = Path(__file__).resolve().parent
ENV_FILE = ROOT / ".env"
COMPOSE = ROOT / "infra" / "docker-compose" / "compose.yaml"
PROJECT = "flybook-showcase"
HOME = "http://127.0.0.1:3100"
CORE = {"frontend", "nginx-lb", "api-gateway-1", "backend", "ai-service", "mysql", "redis", "rabbitmq"}
REQUIRED = (
    "MYSQL_ROOT_PASSWORD", "REDIS_PASSWORD", "RABBITMQ_DEFAULT_PASS", "JWT_SECRET",
    "ADMIN_INIT_PASSWORD", "MINIO_ROOT_PASSWORD", "AI_SERVICE_API_KEY",
)


def initialize():
    if ENV_FILE.exists():
        print("已有 .env，未修改。")
        return
    values = {name: secrets.token_hex(32) for name in REQUIRED}
    values["ADMIN_INIT_PASSWORD"] = "Fb9!" + values["ADMIN_INIT_PASSWORD"]
    body = (ROOT / ".env.example").read_text(encoding="utf-8")
    lines = []
    for line in body.splitlines():
        key = line.partition("=")[0]
        lines.append(key + "=" + values[key] if key in values else line)
    fd = os.open(ENV_FILE, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as out:
        out.write("\n".join(lines) + "\n")
    print("已生成独立的 .env。已有数据卷必须使用原来的配置。")


def compose(*options, uploads=False, capture=False):
    cmd = ["docker", "compose", "--project-name", PROJECT,
           "--env-file", str(ENV_FILE), "-f", str(COMPOSE)]
    if uploads:
        cmd.extend(["--profile", "uploads"])
    # Use this checkout's .env even when another project's variables are exported.
    env = os.environ.copy()
    for line in (ROOT / ".env.example").read_text(encoding="utf-8").splitlines():
        key, separator, _ = line.partition("=")
        if separator and key.isidentifier():
            env.pop(key, None)
    env.pop("COMPOSE_PROFILES", None)
    return subprocess.run(cmd + list(options), cwd=ROOT, env=env, check=True,
                          stdout=subprocess.PIPE if capture else None).stdout


def check():
    for uploads in (False, True):
        cfg = json.loads(compose("config", "--format", "json", uploads=uploads, capture=True))
        services = cfg["services"]
        expected = CORE | ({"minio"} if uploads else set())
        if cfg["name"] != PROJECT or set(services) != expected:
            raise ValueError("Compose 项目名或服务清单与演示配置不符。")
        ports = [(name, port.get("host_ip"), str(port["published"]), port["target"])
                 for name, svc in services.items() for port in svc.get("ports", [])]
        if ports != [("frontend", "127.0.0.1", "3100", 80)]:
            raise ValueError("演示站点只能在本机 3100 端口提供服务。")
        if services["frontend"].get("environment"):
            raise ValueError("前端容器不应加载应用凭据。")
        for name, svc in services.items():
            if svc.get("container_name"):
                raise ValueError(f"{name} 不得设置固定容器名。")
            for volume in svc.get("volumes", []):
                if volume["type"] == "bind" and not Path(volume["source"]).exists():
                    raise ValueError(f"{name} 缺少挂载文件。")
        for item in cfg.get("configs", {}).values():
            if "file" in item and not Path(item["file"]).is_file():
                raise ValueError("缺少航线初始化文件。")
        backend = services["backend"]["environment"]
        if len(backend["JWT_SECRET"]) < 32:
            raise ValueError("JWT_SECRET 至少需要 32 个字符。")
        if any(backend[key] != "false" for key in ("ALIPAY_ENABLED", "WECHAT_ENABLED")):
            raise ValueError("展示环境只允许模拟支付。")
        exclusions = backend.get("SPRING_AUTOCONFIGURE_EXCLUDE", "").split(",")
        if "org.springframework.boot.autoconfigure.security.oauth2.client.servlet.OAuth2ClientAutoConfiguration" not in exclusions:
            raise ValueError("本地登录模式需停用未配置的 OAuth 客户端。")
        if uploads and not all(services["minio"]["environment"].values()):
            raise ValueError("缺少对象存储配置。")
        print(f"{len(services)} 个服务的配置通过。")


class LocalOnly(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def probe(wait=0):
    opener = build_opener(ProxyHandler({}), LocalOnly())
    deadline = time.monotonic() + wait
    while True:
        today = datetime.now(timezone(timedelta(hours=8))).date()
        for offset in (1, 2, 3):
            date = today + timedelta(days=offset)
            with opener.open(f"{HOME}/api/flights/search?from=PEK&to=SHA&date={date}&size=100", timeout=15) as response:
                result = json.load(response)
            if result.get("code") != 200:
                raise ValueError("航班接口返回业务错误。")
            available = [f for f in result["data"]["content"]
                         if f["economySeats"] > 0 and f["economyPrice"] > 0
                         and f["status"] not in ("CANCELLED", "CANCELED", "取消")]
            if available:
                print(f"{date} 北京至上海，有经济舱余票的航班 {len(available)} 班。")
                print(HOME)
                return
        if time.monotonic() >= deadline:
            raise ValueError("未来三天尚无京沪余票。请检查班次生成任务，稍后执行 probe。")
        print("正在等待京沪演示航班生成，15 秒后重试。", flush=True)
        time.sleep(15)


def main():
    parser = argparse.ArgumentParser(description="FlyBook 本机演示")
    parser.add_argument("action", choices=["init", "check", "start", "resume", "status", "stop", "probe"])
    parser.add_argument("--uploads", action="store_true", help="启动时加入 MinIO")
    args = parser.parse_args()
    if args.action == "init":
        initialize()
        return
    if not ENV_FILE.is_file():
        raise ValueError("缺少 .env。全新环境先运行 init，已有数据请恢复原配置。")
    if not shutil.which("docker"):
        raise ValueError("未找到 Docker 命令。")
    if args.action == "check":
        check()
    elif args.action == "status":
        compose("ps", "--all", uploads=True)
    elif args.action == "stop":
        compose("stop", uploads=True)
    elif args.action == "probe":
        probe()
    else:
        check()
        running = compose("ps", "--services", "--status", "running", uploads=True, capture=True).decode().splitlines()
        if running and (("minio" in running) != args.uploads):
            raise ValueError("切换上传模式前请先运行 stop。")
        if args.action == "start":
            compose("build", uploads=args.uploads)
        compose("up", "-d", "--no-build", "--wait", "--wait-timeout", "1500", uploads=args.uploads)
        probe(wait=240)


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as exc:
        sys.exit(exc.returncode)
    except (OSError, KeyError, ValueError, TypeError) as exc:
        sys.exit(f"检查未通过。{exc}")

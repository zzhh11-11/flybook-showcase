import hashlib
import hmac
import logging
import os
import pickle

from pydantic_settings import BaseSettings, SettingsConfigDict
from typing import Optional


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file="../../.env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    # LLM
    llm_provider: str = "auto"
    kimi_api_key: str = ""
    openai_api_key: str = ""
    anthropic_api_key: str = ""
    openai_base_url: str = ""
    openai_model: str = "gpt-4o-mini"

    # ── LLM Resilience ────────────────────────────────────────────────────
    # Per-request timeout for all providers (SDK default is 600s — far too
    # long for a chat service; a hung provider would pin workers).
    llm_timeout_seconds: float = 30.0
    # Retries per provider on transient errors (5xx / network), with
    # exponential backoff: base_delay, base_delay*2, base_delay*4.
    llm_max_retries: int = 3
    llm_retry_base_delay: float = 1.0

    # Server
    host: str = "0.0.0.0"
    port: int = 8000

    # ── Java backend ──────────────────────────────────────────────────────
    # Base URL of the Java backend that serves orders / members / waitlist /
    # airlines / delay-stats.  In Docker the backend container listens on
    # 8082 (8080 is the api-gateway, a different container), so this default
    # matches docker-compose's `BACKEND_URL: http://flight-backend:8082`.
    # Override with BACKEND_URL for local dev (e.g. http://localhost:8082).
    backend_url: str = "http://flight-backend:8082"

    # ── Security ──────────────────────────────────────────────────────────
    # API key for authenticating requests to this service.
    # If set, all /api/* and /ws/* endpoints require the X-API-Key header.
    # Leave empty to disable (NOT recommended for production).
    api_key: str = ""

    # Development mode flag. When True, local-dev conveniences are permitted
    # (e.g. DEV_DISABLE_AUTH=1 bypasses API-key auth). This MUST be False in any
    # deployed environment — API-key auth can never be disabled outside dev.
    dev_mode: bool = False

    # CORS allowed origins (comma-separated, e.g. "http://localhost:3000,https://myapp.com")
    # Keep in sync with the gateway/backend defaults. :5173 was stale (Vite runs on 3000/4173).
    # localhost / 127.0.0.1 / [::1] are DIFFERENT browser origins: registering only
    # "localhost" makes every non-simple request from http://127.0.0.1:3000 fail CORS.
    cors_origins: str = (
        "http://localhost,http://localhost:3000,"
        "http://127.0.0.1,http://127.0.0.1:3000,"
        "http://[::1],http://[::1]:3000"
    )

    # Shared HS256 secret used by the Java backend to sign user access tokens.
    # Needed to verify the ``sub`` claim before trusting it for chat-history
    # ownership: the router's own base64 decode does NOT check the signature,
    # so an attacker could otherwise claim to be another user by editing the
    # payload. Empty means "cannot verify" -> ownership checks fail closed.
    jwt_secret: str = ""

    # Maximum request body size in bytes (default: 1 MB)
    max_request_body_bytes: int = 1_048_576

    # ML model pickle loading: must be explicitly enabled in production.
    # Set to "1" or "true" to allow pickle deserialization of saved models.
    ml_allow_pickle_load: bool = False

    # HMAC secret for verifying ML model file integrity.
    # If set, .pkl files must have a corresponding .hmac file.
    ml_hmac_secret: str = ""

    # Allowed directories for ML training CSV files (comma-separated absolute paths)
    ml_allowed_train_dirs: str = ""

    # Maximum CSV file size for training (bytes). Default: 50 MB.
    ml_train_max_csv_bytes: int = 52_428_800

    # ── Rate limiting ─────────────────────────────────────────────────────
    # Maximum LLM calls per minute per IP (0 = unlimited)
    llm_rate_limit_per_minute: int = 20

    # Redis (for WebSocket pub/sub and Agent shared memory)
    redis_url: str = "redis://localhost:6379/0"
    redis_enabled: bool = True
    # Separate Redis connection components (when set, redis_url is reconstructed
    # with proper URL-encoding of the password to avoid parsing issues with
    # passwords containing /, =, @, etc.)
    redis_host: str = ""
    redis_port: int = 6379
    redis_password: str = ""

    # ── LangGraph Checkpoint Persistence ─────────────────────────────────
    # Backend type: memory (dev), redis (prod), sqlite (simple deployments)
    langgraph_checkpoint_backend: str = "memory"
    # Redis URL override for checkpoint store; falls back to redis_url when None
    langgraph_redis_url: Optional[str] = None
    # SQLite checkpoint database file path
    langgraph_sqlite_path: str = "./data/checkpoints/checkpoints.db"

    # OpenFlights data path
    data_dir: str = "data/openflights"

    # ML model persistence
    ml_models_dir: str = "app/services/ml_models"

    # Demand forecast route master CSV path
    route_master_path: str = "/app/data/route_master.csv"

    # ── Metrics ──────────────────────────────────────────────────────────
    # Prometheus metrics export. Set to false to disable /metrics endpoint.
    metrics_enabled: bool = True


settings = Settings()

# If REDIS_HOST is set, reconstruct redis_url with URL-encoded password
# to handle passwords containing special characters (/, =, @, etc.)
if settings.redis_host:
    from urllib.parse import quote
    _pwd = f":{quote(settings.redis_password, safe='')}" if settings.redis_password else ""
    settings.redis_url = f"redis://{_pwd}@{settings.redis_host}:{settings.redis_port}/0"

# Security: immediately clear API key environment variables after loading them into
# the pydantic Settings object.  This prevents accidental leakage through:
#   - Child process environment dumps (subprocess, os.system, etc.)
#   - Automatic environment capture in crash reports or error-logging middleware
#   - Debug endpoints that expose os.environ (e.g. /debug, /actuator/env)
# The key values now live only in the `settings` object in process memory and are
# never written to logs.
os.environ.pop("OPENAI_API_KEY", None)
os.environ.pop("ANTHROPIC_API_KEY", None)
os.environ.pop("KIMI_API_KEY", None)
os.environ.pop("ML_HMAC_SECRET", None)
os.environ.pop("API_KEY", None)


# ── Helper: HMAC sign/verify for ML model files ──────────────────────────

def _hmac_key() -> bytes:
    """Return the HMAC key bytes, or an empty key if not configured."""
    secret = settings.ml_hmac_secret
    if not secret:
        return b""
    return secret.encode("utf-8")


def sign_file(file_path: str) -> None:
    """Write an HMAC signature file (.hmac) for the given file."""
    key = _hmac_key()
    if not key:
        return
    with open(file_path, "rb") as f:
        digest = hmac.digest(key, f.read(), hashlib.sha256)
    sig_path = file_path + ".hmac"
    with open(sig_path, "wb") as f:
        f.write(digest)


def verify_file_integrity(file_path: str) -> bool:
    """Check that file_path matches its .hmac signature. Returns True if ok.

    SECURITY: When ml_hmac_secret is not configured, verification FAILS.
    Set ML_HMAC_SECRET in your environment to enable model loading.
    """
    key = _hmac_key()
    if not key:
        import logging
        logging.getLogger(__name__).error(
            "HMAC secret not configured — refusing to verify %s. Set ML_HMAC_SECRET.", file_path)
        return False  # DENY when no secret configured
    sig_path = file_path + ".hmac"
    if not os.path.isfile(sig_path):
        return False
    with open(sig_path, "rb") as f:
        expected = f.read()
    with open(file_path, "rb") as f:
        actual = hmac.digest(key, f.read(), hashlib.sha256)
    return hmac.compare_digest(expected, actual)


def load_pickle_verified(file_path: str):
    """Deserialize a pickle file with consistent integrity verification.

    Centralized safe-pickle entry point used by ALL model loaders so behavior
    is identical regardless of caller (startup auto-load, the manual
    ``/models/load`` endpoint, or any service-layer ``load_models``).

    Policy
    ------
    * If ``ML_ALLOW_PICKLE_LOAD`` is False -> refuse (pickle deserialization
      disabled for security).
    * If ``ML_HMAC_SECRET`` is configured -> REQUIRE a valid ``.hmac``
      signature; reject (tamper detected) if missing or invalid.
    * If ``ML_HMAC_SECRET`` is NOT configured but pickle loading is allowed ->
      load WITHOUT verification (trusted local image files), logging a warning.
      This preserves the current compose behavior (ALLOW=true, no secret) while
      still enforcing integrity whenever a secret IS present.

    Returns the deserialized object.
    """
    if not settings.ml_allow_pickle_load:
        raise RuntimeError(
            "Pickle deserialization is disabled (ML_ALLOW_PICKLE_LOAD not set). "
            "Refusing to load untrusted model file."
        )
    key = _hmac_key()
    if key:
        if not verify_file_integrity(file_path):
            raise RuntimeError(
                f"Integrity check failed for {file_path}: HMAC signature missing "
                "or invalid. The model file may have been tampered with."
            )
    else:
        logging.getLogger(__name__).warning(
            "Loading pickle %s WITHOUT integrity verification "
            "(ML_HMAC_SECRET not set). Set ML_HMAC_SECRET in production.",
            file_path,
        )
    with open(file_path, "rb") as f:
        return pickle.load(f)


def redact_url_credentials(url: Optional[str]) -> Optional[str]:
    """Strip embedded credentials from a URL for safe logging.

    例如 redis://:password@host:6379/0 -> redis://***@host:6379/0。
    防止把含密码的 redis_url / 数据库连接串直接打进日志（密钥泄露）。
    """
    if not url:
        return url
    import re
    # 匹配 scheme://[userinfo]@host，把 userinfo 替换为 ***
    return re.sub(r"(^[a-zA-Z][a-zA-Z0-9+.-]*://)[^@/]*@", r"\1***@", url)

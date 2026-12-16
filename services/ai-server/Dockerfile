# syntax=docker/dockerfile:1
# ============================================================================
# Flight Booking System — AI Service (Python / FastAPI) Dockerfile
#
# [Req 3] Multi-stage build: a 'builder' stage compiles/installs Python deps
# into an isolated virtualenv (with a build toolchain); the 'runtime' stage
# copies ONLY the venv + app code, leaving gcc/build tools out of the final
# image -> smaller attack surface and smaller footprint.
# ============================================================================

# ----------------------------------------------------------------------------
# Stage 1: Builder — install dependencies into a pinned virtualenv
# [Req 4] Pinned base: python:3.12.7-slim-bookworm (Debian 12, reproducible).
# ----------------------------------------------------------------------------
FROM python:3.12.7-slim-bookworm AS builder

# Build toolchain needed to compile any C-extension wheels (numpy, chromadb,
# onnx, etc.). Lives ONLY in this builder stage -> NOT in the final image.
# [Req 6] --no-install-recommends + rm lists => no leftover apt cache.
RUN apt-get update \
 && apt-get install -y --no-install-recommends build-essential gcc g++ \
 && rm -rf /var/lib/apt/lists/*

WORKDIR /app

# [Req 2] Copy dependency manifests first; the pip layer is reused unless a
# requirements file changes.
COPY requirements.txt requirements-rag.txt ./

# Create an isolated venv and install deps.
# [Req 6] --no-cache-dir leaves no pip cache in the layer.
RUN python -m venv /opt/venv \
 && /opt/venv/bin/pip install --no-cache-dir --upgrade pip \
 && /opt/venv/bin/pip install --no-cache-dir -r requirements.txt -r requirements-rag.txt

# [Req 2] Copy app code & runtime data AFTER deps.
#   app/        : FastAPI source (required)
#   knowledge/  : RAG knowledge base loaded at runtime (app/rag/config.py)
#   data/       : route_master.csv etc. used by ML training (required)
COPY app ./app
COPY knowledge ./knowledge
COPY data ./data

# ----------------------------------------------------------------------------
# Stage 2: Runtime
# Same pinned base; carries only the venv + app, no compiler.
# ----------------------------------------------------------------------------
FROM python:3.12.7-slim-bookworm AS runtime

WORKDIR /app

# Make the venv the default Python so `uvicorn` (and compose's `command`)
# resolves without a hard-coded path.
# PYTHONUNBUFFERED streams logs to docker json-file logging (needed for
#   promtail/observability).
# PYTHONDONTWRITEBYTECODE avoids writing .pyc files into the container.
# [Req 6] No stale bytecode / intermediate products in the image.
ENV PATH="/opt/venv/bin:$PATH" \
    PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1

# [Req 1] Run as a non-root system user (no login shell).
RUN useradd --system --no-create-home --shell /usr/sbin/nologin appuser

# Bring in the compiled venv + app code from the builder stage.
COPY --from=builder /opt/venv /opt/venv
COPY --from=builder --chown=appuser:appuser /app/app /app/app
COPY --from=builder --chown=appuser:appuser /app/knowledge /app/knowledge
COPY --from=builder --chown=appuser:appuser /app/data /app/data

# Ensure the non-root user can read/execute the copied tree.
RUN chown appuser:appuser /app

USER appuser

# [Req 5] Only the uvicorn port is exposed.
EXPOSE 8000

# [Req 8] Health probe against the unauthenticated /health endpoint.
# Uses Python's stdlib (urllib) so no curl/wget package is needed.
HEALTHCHECK --interval=30s --timeout=10s --retries=5 --start-period=30s \
    CMD python -c "import urllib.request,sys; sys.exit(0 if urllib.request.urlopen('http://localhost:8000/health').status==200 else 1)"

CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000"]

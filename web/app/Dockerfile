# syntax=docker/dockerfile:1
# ============================================================================
# Flight Booking System — Frontend (React / Vite) Dockerfile
# Multi-stage build: Node compiles static assets -> Nginx serves them.
# ============================================================================

# ----------------------------------------------------------------------------
# Stage 1: Build static assets
# [Req 4] Pinned base image. `node:22-alpine` floats to the latest 22.x patch
# and can silently break the build; pinning to an exact patch (alpine3.20)
# makes builds reproducible.
# ----------------------------------------------------------------------------
FROM node:22.11.0-alpine3.20 AS builder
WORKDIR /app

# Build-time args for Vite env vars (injected by compose `args:`).
ARG VITE_API_BASE=
ARG VITE_WS_URL=
ARG VITE_OTEL_EXPORTER_URL=

# [Req 2] Layer caching: copy ONLY the dependency manifests first so the heavy
# `npm ci` layer is reused unless package-lock.json changes (source edits do
# not invalidate it).
COPY package.json package-lock.json ./

# Use a BuildKit cache mount for the npm cache -> faster rebuilds, no layer bloat.
# --legacy-peer-deps matches the project's install convention.
RUN --mount=type=cache,target=/root/.npm \
    npm ci --legacy-peer-deps

# [Req 2] Source + config copied AFTER deps: editing source invalidates only
# this small layer, not the npm cache layer above.
COPY public public
COPY src src
COPY tsconfig.json vite.config.ts index.html ./

# Build. Inject Vite env vars so import.meta.env.VITE_* is baked in.
# NODE_ENV=production shrinks the bundle and disables dev warnings.
ENV NODE_ENV=production
RUN VITE_API_BASE="${VITE_API_BASE}" \
    VITE_WS_URL="${VITE_WS_URL}" \
    VITE_OTEL_EXPORTER_URL="${VITE_OTEL_EXPORTER_URL}" \
    npm run build

# ----------------------------------------------------------------------------
# Stage 2: Serve static files
# [Req 4] Pinned base: nginx:1.27.4-alpine.
# [Req 1] Security note: the official nginx image starts the MASTER process as
# root (required to bind :80); worker processes drop to the 'nginx' user only
# if nginx.conf sets `user nginx;`. To run FULLY non-root, listen on a high
# port (e.g. 8080) and add `USER nginx`. We keep :80 here to preserve parity
# with the original image and the compose port mapping (3000:80).
# ----------------------------------------------------------------------------
FROM nginx:1.27.4-alpine AS runtime

# [Req 6] curl is installed only for the HEALTHCHECK probe (not for serving),
# and --no-cache leaves no apk index behind.
RUN apk add --no-cache curl

# Copy built assets from the builder (dist -> nginx html root).
COPY --from=builder /app/dist /usr/share/nginx/html

# Custom nginx routing config (reverse proxy to the API gateway, etc.).
COPY nginx.conf /etc/nginx/conf.d/default.conf

# Shared security-headers snippet, included by nginx.conf (see the file header
# for why it must be included in multiple locations).
COPY security-headers.conf /etc/nginx/security-headers.conf

# [Req 5] Only the port Nginx actually listens on is exposed (3000 on host is
# mapped by compose; the container listens on 80).
EXPOSE 80

# [Req 8] Liveness probe: fail fast if Nginx stops serving.
HEALTHCHECK --interval=30s --timeout=10s --retries=5 --start-period=30s \
    CMD curl -f http://localhost:80 || exit 1

CMD ["nginx", "-g", "daemon off;"]

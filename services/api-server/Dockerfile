# syntax=docker/dockerfile:1
# ============================================================================
# Flight Booking System — API Server (Spring Boot) Dockerfile
#
# [Req 3] Multi-stage: Maven (JDK) builds the fat jar -> JRE-only runtime stage.
# Debian (glibc) builder is required for protoc native binaries; Alpine musl
# causes "protoc-gen-grpc-java: program not found or is not executable".
# ============================================================================

# ----------------------------------------------------------------------------
# Stage 1: Build
# [Req 4] Pinned base: eclipse-temurin:17.0.13_11-jdk-jammy (fixed JDK 17 patch).
# ----------------------------------------------------------------------------
FROM maven:3.9-eclipse-temurin-17 AS builder
WORKDIR /app
# Preserve the parent and module layout so relativePath works without install:install-file.
COPY pom.xml ./
COPY api-server/ ./api-server/
RUN --mount=type=secret,id=maven_settings,target=/root/.m2/settings.xml \
    --mount=type=cache,id=flybook-maven,target=/root/.m2/repository \
    mvn -B -ntp -f api-server/pom.xml -Dmaven.test.skip=true -Dspotbugs.skip=true -Dcheckstyle.skip=true package

FROM eclipse-temurin:17.0.13_11-jre-jammy AS runtime
WORKDIR /app

# [Req 1] curl is needed only for the HEALTHCHECK (and compose healthcheck).
# [Req 6] --no-install-recommends + rm lists => no leftover apt cache.
# Create a dedicated non-root system user to run the JVM.
RUN apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system appgroup \
    && useradd --system --no-create-home --gid appgroup appuser \
    && mkdir -p /var/log/app /app/logs \
    && chown appuser:appgroup /var/log/app /app/logs

# Copy the built fat jar from the builder stage.
COPY --from=builder /app/api-server/flight-app/target/*.jar app.jar

# Set ownership so the non-root user can read/execute it.
RUN chown appuser:appgroup app.jar

USER appuser

# [Req 5] Only the app's port is exposed (internal — behind the API gateway).
EXPOSE 8082

# [Req 8] Liveness/readiness probe on Spring Boot Actuator health.
HEALTHCHECK --interval=30s --timeout=10s --retries=5 --start-period=70s \
    CMD curl -s http://localhost:8082/actuator/health --max-time 5 > /dev/null 2>&1 || exit 1

# ---- JVM Options (Production Tuning) ----
# G1GC: Low-pause collector, ideal for latency-sensitive services.
#   -Xms512m -Xmx1024m   Initial/max heap for a 2GB container limit
#   -XX:+ExitOnOutOfMemoryError  Crash and restart instead of limping
#   GC logging to /var/log/app/gc.log for post-mortem analysis
ENV JAVA_OPTS="-XX:+UseG1GC \
  -XX:MaxGCPauseMillis=200 \
  -XX:ParallelGCThreads=4 \
  -XX:ConcGCThreads=2 \
  -XX:InitiatingHeapOccupancyPercent=45 \
  -Xms512m \
  -Xmx1024m \
  -XX:MaxMetaspaceSize=256m \
  -XX:+ExitOnOutOfMemoryError \
  -Xlog:gc*:file=/var/log/app/gc.log:time,uptime,level,tags:filecount=10,filesize=50M \
  -Djava.security.egd=file:/dev/./urandom \
  -Duser.timezone=Asia/Shanghai"

ENTRYPOINT ["sh", "-c", "exec java ${JAVA_OPTS} -jar app.jar"]

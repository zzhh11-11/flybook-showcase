# syntax=docker/dockerfile:1
# ============================================================================
# Flight Booking System — API Gateway (Spring Cloud Gateway) Dockerfile
#
# [Req 3] Multi-stage: Maven (JDK) builds the jar -> JRE-only runtime stage.
# Maven is installed via apk in the BUILDER stage ONLY, so it never reaches the
# final runtime image.
# ============================================================================

# ----------------------------------------------------------------------------
# Stage 1: Build
# [Req 4] Pinned base: eclipse-temurin:17.0.13_11-jdk-alpine (fixed JDK 17 patch).
# ----------------------------------------------------------------------------
FROM eclipse-temurin:17.0.13_11-jdk-alpine AS builder

WORKDIR /app

# Install Maven (builder-only). --no-cache keeps the apk index out of the layer.
# [Req 6] Build toolchain stays in the builder stage, not the final image.
RUN apk add --no-cache maven

# Install the parent POM first because api-gateway inherits from flight-services.
# When built from the services/ context, ./pom.xml is the parent POM.
COPY pom.xml /tmp/parent-pom.xml
RUN --mount=type=secret,id=maven_settings,target=/root/.m2/settings.xml \
    mvn -ntp -q install:install-file \
      -Dfile=/tmp/parent-pom.xml \
      -DgroupId=com.flight -DartifactId=flight-services -Dversion=1.0.0-SNAPSHOT -Dpackaging=pom \
 && rm -f /tmp/parent-pom.xml

# [Req 2] Copy the module POM first -> dependency-download layer is cached and
# reused unless the POM changes (source edits won't invalidate it).
COPY api-gateway/pom.xml .
RUN --mount=type=secret,id=maven_settings,target=/root/.m2/settings.xml \
    mvn -ntp dependency:go-offline -B

# Copy source and build.
COPY api-gateway/src ./src
RUN --mount=type=secret,id=maven_settings,target=/root/.m2/settings.xml \
    mvn -ntp package -DskipTests -B

# ----------------------------------------------------------------------------
# Stage 2: Runtime
# [Req 4] Pinned base: eclipse-temurin:17.0.13_11-jre-alpine (JRE only -> smaller).
# ----------------------------------------------------------------------------
FROM eclipse-temurin:17.0.13_11-jre-alpine AS runtime

# [Req 1] Run as a non-root system user.
RUN addgroup -S appgroup && adduser -S appuser -G appgroup

WORKDIR /app

# [Req 6] curl installed only for the HEALTHCHECK probe; --no-cache leaves no
# apk index behind.
RUN apk add --no-cache curl

# Copy the built jar from the builder stage.
COPY --from=builder /app/target/*.jar app.jar

# Create logs directory and give the non-root user ownership.
RUN mkdir -p /app/logs && chown -R appuser:appgroup /app

USER appuser

# [Req 5] Only the gateway's port is exposed (accessed via Nginx LB).
EXPOSE 8080

# [Req 8] Liveness/readiness probe on Spring Boot Actuator health.
HEALTHCHECK --interval=30s --timeout=10s --start-period=60s --retries=5 \
    CMD curl -f http://localhost:8080/actuator/health || exit 1

# JVM tuning for containers (bounded heap; G1GC; OOM heap dump).
ENV JAVA_OPTS="-Xms256m -Xmx384m -XX:+UseG1GC -XX:+HeapDumpOnOutOfMemoryError -XX:MaxDirectMemorySize=256m -Dreactor.netty.ioWorkerCount=8 -Dio.netty.eventLoopThreads=16"

ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar app.jar"]

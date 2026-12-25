# ==============================================================================
# OrderShield AI - Multi-Stage Dockerfile
# Tuned for Render Free Tier (512 MB RAM, 0.1-0.5 vCPU)
# ==============================================================================

# Stage 1: Build with Gradle 8.14 + JDK 21
FROM gradle:8.14-jdk21-alpine AS builder
WORKDIR /workspace

# Copy Gradle metadata first for layer caching
COPY settings.gradle build.gradle gradle.properties ./
COPY gradle/ ./gradle/
COPY ordershield-saga/build.gradle ./ordershield-saga/
COPY ordershield-agent/build.gradle ./ordershield-agent/
COPY ordershield-mcp/build.gradle ./ordershield-mcp/
COPY ordershield-api/build.gradle ./ordershield-api/
COPY ordershield-eval/build.gradle ./ordershield-eval/

# Warm dependency cache (best-effort; continues cleanly if offline mirrors differ)
RUN gradle :ordershield-api:dependencies --no-daemon > /dev/null 2>&1 || true

# Copy full source tree
COPY ordershield-saga/src ./ordershield-saga/src
COPY ordershield-agent/src ./ordershield-agent/src
COPY ordershield-mcp/src ./ordershield-mcp/src
COPY ordershield-api/src ./ordershield-api/src
COPY ordershield-eval/src ./ordershield-eval/src

# Build executable fat jar (skip tests in image build; run tests in CI)
RUN gradle :ordershield-api:bootJar --no-daemon -x test

# Stage 2: Minimal JRE 21 runtime
FROM eclipse-temurin:21-jre-alpine AS runtime
WORKDIR /app

# Create unprivileged runtime user
RUN addgroup -S ordershield && adduser -S ordershield -G ordershield

COPY --from=builder /workspace/ordershield-api/build/libs/ordershield-api.jar /app/ordershield-api.jar
RUN chown -R ordershield:ordershield /app

USER ordershield

EXPOSE 8080

# JVM flags tuned for 512 MB container:
# - MaxRAMPercentage=75.0 => ~384 MB max heap ceiling, leaves headroom for metaspace/threads/OS
# - UseSerialGC => minimal GC memory overhead on low-vCPU containers
# - MaxMetaspaceSize=128m + Xss256k => predictable non-heap footprint
# - ExitOnOutOfMemoryError => clean container restart instead of zombie state
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0 -XX:InitialRAMPercentage=35.0 -XX:+UseSerialGC -XX:MaxMetaspaceSize=128m -Xss256k -XX:+ExitOnOutOfMemoryError -Djava.security.egd=file:/dev/./urandom"
ENV SPRING_PROFILES_ACTIVE=prod

HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
  CMD wget -qO- http://127.0.0.1:${PORT:-8080}/actuator/health/readiness || exit 1

ENTRYPOINT ["sh", "-c", "exec java -jar /app/ordershield-api.jar --server.port=${PORT:-8080}"]

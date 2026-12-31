# syntax=docker/dockerfile:1

FROM eclipse-temurin:25-jdk AS builder
WORKDIR /workspace

COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle ./gradle
COPY shared ./shared
COPY server ./server

# Собираем только :shared и :server без Android SDK и AGP
# (in-process компиляция Kotlin не форкает вторую JVM и укладывается в 1-2 ГБ VPS)
RUN chmod +x ./gradlew && \
    sed -i '/include(":app")/d' settings.gradle.kts && \
    sed -i '/android\.application\|kotlin\.compose\|plugins\.ksp/d' build.gradle.kts && \
    sed -i 's/-Xmx2048m/-Xmx640m/g' gradle.properties && \
    ./gradlew :server:installDist --no-daemon --max-workers=1 -Pkotlin.compiler.execution.strategy=in-process

FROM eclipse-temurin:21-jre-alpine AS runtime
RUN apk add --no-cache curl && \
    addgroup -S voicenote && \
    adduser -S -G voicenote voicenote

WORKDIR /app
COPY --from=builder /workspace/server/build/install/server ./

RUN mkdir -p /data && chown -R voicenote:voicenote /data /app
USER voicenote

ENV HOST=0.0.0.0 \
    PORT=8080 \
    DATA_DIR=/data \
    JAVA_OPTS="-Xms64m -Xmx384m"

VOLUME ["/data"]
EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=15s --retries=3 \
    CMD curl -fsS http://127.0.0.1:8080/api/v1/health || exit 1

ENTRYPOINT ["/app/bin/server"]

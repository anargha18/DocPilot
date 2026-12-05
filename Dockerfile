# Multi-stage Dockerfile for the DocPilot deployables. APP selects the module: api | worker (apps/<APP>).
ARG APP=api

FROM eclipse-temurin:25.0.5.1_2-jdk-alpine-3.24 AS builder
WORKDIR /workspace

RUN apk add --no-cache bash

# Gradle wrapper and build scripts first so the dependency download is cached
COPY gradlew settings.gradle build.gradle gradle.properties* ./
COPY gradle ./gradle
COPY libs/domain/build.gradle ./libs/domain/
COPY libs/observability/build.gradle ./libs/observability/
COPY libs/persistence/build.gradle ./libs/persistence/
COPY libs/messaging/build.gradle ./libs/messaging/
COPY libs/ai/build.gradle ./libs/ai/
COPY libs/storage/build.gradle ./libs/storage/
COPY apps/api/build.gradle ./apps/api/
COPY apps/worker/build.gradle ./apps/worker/

ARG APP=api
RUN ./gradlew :apps:${APP}:dependencies --no-daemon > /dev/null || true

COPY libs ./libs
COPY apps ./apps

RUN ./gradlew :apps:${APP}:bootJar --no-daemon -x test

FROM eclipse-temurin:25.0.5.1_2-jre-alpine-3.24 AS runtime
RUN apk add --no-cache curl \
    && addgroup -S docpilot && adduser -S docpilot -G docpilot \
    && mkdir -p /app/logs \
    && chown -R docpilot:docpilot /app

WORKDIR /app

ARG APP=api
COPY --from=builder --chown=docpilot:docpilot /workspace/apps/${APP}/build/libs/docpilot-${APP}.jar /app/app.jar

USER docpilot

ENV SPRING_PROFILES_ACTIVE=docker \
    JAVA_OPTS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0"

EXPOSE 8080 8081

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -Djava.security.egd=file:/dev/./urandom -jar /app/app.jar"]

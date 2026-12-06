# Multi-stage Dockerfile for the DocPilot deployables. APP selects the module: api | worker (apps/<APP>).
# Image layout (Phase 8, ADR-0012): a jlink runtime with only the JDK modules the application uses, and the Spring Boot
# jar extracted into layers (dependencies change rarely, application classes on every commit), so a new version
# pushes and pulls only the small top layers.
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

# Layers: dependencies/lib (third-party), spring-boot-loader, snapshot-dependencies/lib, application (app.jar plus the
# project's own libraries in lib/: domain, persistence, messaging, ...)
RUN ./gradlew :apps:${APP}:bootJar --no-daemon -x test \
    && java -Djarmode=tools -jar apps/${APP}/build/libs/docpilot-${APP}.jar extract --layers --destination /extracted \
    && mv /extracted/application/docpilot-${APP}.jar /extracted/application/app.jar

# Runtime with the modules jdeps finds, plus those loaded by name or through ServiceLoader, which jdeps cannot see:
# jdk.charsets (legacy document encodings, Tika), jdk.zipfs (zip-based formats), jdk.naming.dns (DNS lookups through
# JNDI). jcmd stays available for thread and heap dumps (jdk.jcmd).
RUN MODULES="$(jdeps --ignore-missing-deps -q --recursive --multi-release 25 --print-module-deps \
        --class-path '/extracted/dependencies/lib/*:/extracted/snapshot-dependencies/lib/*:/extracted/application/lib/*' \
        /extracted/application/app.jar)" \
    && echo "jdeps modules: ${MODULES}" \
    && jlink --add-modules "${MODULES},jdk.charsets,jdk.zipfs,jdk.naming.dns,jdk.jcmd" \
        --strip-debug --no-man-pages --no-header-files --compress=zip-6 --output /jre

FROM alpine:3.24 AS runtime
RUN apk add --no-cache curl \
    && addgroup -S -g 10001 docpilot && adduser -S -u 10001 -G docpilot docpilot

ENV JAVA_HOME=/opt/java \
    PATH="/opt/java/bin:${PATH}" \
    SPRING_PROFILES_ACTIVE=docker \
    JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError"
COPY --from=builder /jre /opt/java

WORKDIR /app
# Least to most frequently changed; app.jar finds lib/ through its manifest Class-Path
COPY --from=builder /extracted/dependencies/ ./
COPY --from=builder /extracted/spring-boot-loader/ ./
COPY --from=builder /extracted/snapshot-dependencies/ ./
COPY --from=builder /extracted/application/ ./

# Numeric, so Kubernetes can verify runAsNonRoot
USER 10001:10001
EXPOSE 8080 8081

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]

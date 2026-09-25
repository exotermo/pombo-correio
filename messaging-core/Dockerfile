# Base images are pinned by digest (reproducible builds). Refresh with: docker pull <tag> && docker image inspect <tag> --format '{{index .RepoDigests 0}}'
FROM maven:3.9-eclipse-temurin-21-alpine@sha256:d66dd3fe25f08b228cf13ce4a5b0aebceb1f609e898a7fa0a7c4997ff82f283c AS build
WORKDIR /workspace
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src src
# Unit tests run here; integration tests (Testcontainers) run in CI before the image is built.
RUN mvn -B -q package

FROM eclipse-temurin:21-jre-alpine@sha256:1a29e1fe337eb28b5bec30f0ee8ed29f0ff80ab6f75dcf9313efe82911065a52
ARG VERSION=dev
ARG REVISION=unknown
LABEL org.opencontainers.image.title="messaging-core" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.revision="${REVISION}"
# Fixed non-root uid/gid so volume permissions are predictable; no secrets are baked into the image (all config comes from the environment).
RUN addgroup -S -g 10001 messaging && adduser -S -u 10001 -G messaging messaging
WORKDIR /app
COPY --from=build --chown=messaging:messaging /workspace/target/messaging-core-*.jar app.jar
USER 10001:10001
EXPOSE 8090
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
HEALTHCHECK --interval=15s --timeout=5s --start-period=40s --retries=5 \
  CMD wget -qO- http://127.0.0.1:8090/actuator/health/liveness | grep -q '"UP"' || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]

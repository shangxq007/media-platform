FROM gradle:9.1-jdk25-noble AS build
WORKDIR /workspace
COPY . .
RUN ./gradlew :remote-render-worker:stageContainerJar --no-daemon

FROM build AS dev-tools
RUN ./gradlew :ffmpeg-provider-module:jar --no-daemon

FROM eclipse-temurin:25-jre-jammy AS runtime
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/*
RUN groupadd -g 10002 worker && useradd -u 10002 -g 10002 -d /app worker
WORKDIR /app
COPY --from=build /workspace/remote-render-worker/build/container/app.jar /app/app.jar
RUN chown root:root /app /app/app.jar && chmod 0755 /app && chmod 0644 /app/app.jar
COPY remote-render-worker/healthcheck.sh /app/healthcheck.sh
USER worker
EXPOSE 8090
HEALTHCHECK --interval=10s --timeout=3s --retries=3 CMD ["sh", "/app/healthcheck.sh"]
ENTRYPOINT ["sh", "/app/healthcheck.sh", "--start"]

# Both roles require the pinned v2 distribution as a read-only mount.
FROM runtime AS provisioned
USER root
RUN apt-get update && apt-get install -y --no-install-recommends bubblewrap \
    && chmod 0755 /usr/bin/bwrap && rm -rf /var/lib/apt/lists/*
COPY --from=dev-tools /workspace/ffmpeg-provider-module/build/libs/ffmpeg-provider-plugin-1.4.0.jar /app/plugins/
COPY --from=dev-tools /workspace/ffmpeg-provider-module/src/main/resources/ffmpeg-runtime-v2.sha256 /app/ffmpeg-runtime-v2.sha256
ENV APP_REMOTE_WORKER_PLUGINS_DIRECTORY=/app/plugins \
    APP_REMOTE_WORKER_EXECUTABLES_MEDIA_TRANSCODE_FFMPEG=/opt/media-platform/ffmpeg-v2/ffmpeg \
    APP_REMOTE_WORKER_FONT=/opt/media-platform/ffmpeg-v2/font.otf
USER worker

FROM provisioned AS development
FROM provisioned AS release

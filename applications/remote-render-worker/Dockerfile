FROM gradle:9.1-jdk25-noble AS build
WORKDIR /workspace
COPY . .
RUN ./gradlew :remote-render-worker:stageContainerJar --no-daemon

FROM build AS dev-tools
RUN ./gradlew :ffmpeg-provider-module:jar :ffmpeg-provider-module:stageFfmpegLinuxRuntime --no-daemon

FROM eclipse-temurin:25-jre-jammy AS runtime
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg curl && rm -rf /var/lib/apt/*
RUN groupadd -g 10002 worker && useradd -u 10002 -g 10002 -d /app worker
WORKDIR /app
COPY --from=build /workspace/applications/remote-render-worker/build/container/app.jar /app/app.jar
RUN chown -R worker:worker /app
COPY applications/remote-render-worker/healthcheck.sh /app/healthcheck.sh
USER worker
EXPOSE 8090
HEALTHCHECK --interval=10s --timeout=3s --retries=3 CMD ["sh", "/app/healthcheck.sh"]
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]

# Local, single-host exercise of the installed CPU binding. Keep the release host externally configured.
FROM runtime AS development
USER root
RUN apt-get update && apt-get install -y --no-install-recommends bubblewrap \
    && chmod 0755 /usr/bin/bwrap && rm -rf /var/lib/apt/lists/*
COPY --from=dev-tools /workspace/providers/ffmpeg-provider-module/build/libs/ffmpeg-provider-plugin-1.3.0.jar /app/plugins/
COPY --from=dev-tools /workspace/providers/ffmpeg-provider-module/build/ffmpeg-runtime/ /app/runtime/
ENV APP_REMOTE_WORKER_PLUGINS_DIRECTORY=/app/plugins \
    APP_REMOTE_WORKER_EXECUTABLES_MEDIA_TRANSCODE_FFMPEG=/app/runtime/org/bytedeco/ffmpeg/linux-x86_64-gpl/ffmpeg
USER worker

FROM runtime AS release

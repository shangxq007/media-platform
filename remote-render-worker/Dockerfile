FROM gradle:9.1-jdk25-noble AS build
WORKDIR /workspace
COPY . .
RUN ./gradlew :remote-render-worker:stageContainerJar --no-daemon

FROM eclipse-temurin:25-jre-jammy
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg curl && rm -rf /var/lib/apt/*
RUN groupadd -g 10002 worker && useradd -u 10002 -g 10002 -d /app worker
WORKDIR /app
COPY --from=build /workspace/remote-render-worker/build/container/app.jar /app/app.jar
RUN chown -R worker:worker /app
COPY remote-render-worker/healthcheck.sh /app/healthcheck.sh
USER worker
EXPOSE 8090
HEALTHCHECK --interval=10s --timeout=3s --retries=3 CMD ["sh", "/app/healthcheck.sh"]
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]

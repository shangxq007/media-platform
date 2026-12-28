FROM gradle:9.1-jdk25-noble AS build
WORKDIR /workspace
# Native C11 sampler packaged by :bmf-provider-module:compileSampler.
RUN apt-get update && apt-get install -y --no-install-recommends gcc libc6-dev \
    && command -v cc && rm -rf /var/lib/apt/lists/*
COPY . .
RUN ./gradlew :platform-app:stageContainerJar --no-daemon

FROM eclipse-temurin:25-jre-jammy
WORKDIR /app
RUN apt-get update && apt-get install -y --no-install-recommends curl ffmpeg bubblewrap \
    && chmod 0755 /usr/bin/bwrap && test -x /usr/bin/ffprobe && test -x /usr/bin/ffmpeg \
    && /usr/bin/bwrap --version && rm -rf /var/lib/apt/*
RUN groupadd --gid 10001 spring && useradd --uid 10001 --gid 10001 spring
# Seed writable mount roots for new, empty local Compose volumes.
# Retained data and existing volume permissions are managed separately.
RUN install -d -m 0750 -o spring -g spring /data/storage /data/platform
USER spring:spring
COPY --from=build /workspace/platform-app/build/container/app.jar /app/app.jar
EXPOSE 8080
ENV JAVA_OPTS=""
ENV SPRING_PROFILES_ACTIVE="preview"
HEALTHCHECK --interval=10s --timeout=3s --retries=3 --start-period=30s CMD curl -f http://localhost:8080/healthz || exit 1
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]

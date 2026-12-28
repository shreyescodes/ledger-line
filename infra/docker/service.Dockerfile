# Runtime image for any Ledgerline service. Build the jars first (./gradlew bootJar), then e.g.
#   docker build -f infra/docker/service.Dockerfile --build-arg SERVICE=ledger-service .
FROM eclipse-temurin:25.0.5_8-jre-noble

ARG SERVICE

# Pick up OS security fixes that landed after the base image was built.
RUN apt-get update \
    && apt-get upgrade -y \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system app \
    && useradd --system --gid app --no-create-home app

WORKDIR /app
COPY --chmod=0755 infra/docker/healthcheck.sh /app/healthcheck.sh
COPY services/${SERVICE}/build/libs/${SERVICE}.jar /app/app.jar

USER app
ENV SERVER_PORT=8080
# One JSON object per line, for whatever collects the logs. Outside a container they stay readable.
ENV LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs
EXPOSE 8080

HEALTHCHECK --interval=10s --timeout=3s --start-period=60s --retries=6 CMD ["/app/healthcheck.sh"]
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]

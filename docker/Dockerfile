# PromptBackup in a container: the app only. PostgreSQL 17 runs next to it (docker/compose.yml).
# Build from the repository root, after the release build of the app (see docker/README.md):
#   mvn -Prelease package -DskipTests
#   docker build -f docker/Dockerfile --build-arg VERSION=<version> -t promptbackup:<version> .
FROM eclipse-temurin:21-jre-noble

ARG VERSION
LABEL org.opencontainers.image.title="PromptBackup" \
      org.opencontainers.image.description="Keeps every Claude Code and GitHub Copilot answer in your own database and makes it searchable." \
      org.opencontainers.image.url="https://promptbackups.com" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.licenses="GPL-3.0-or-later"

RUN groupadd --system promptbackup \
    && useradd --system --gid promptbackup --home-dir /data --shell /usr/sbin/nologin promptbackup \
    && mkdir -p /data/backups && chown -R promptbackup:promptbackup /data

COPY target/prompt-store-${VERSION}.war /app/prompt-store.war
COPY LICENSE installer/THIRD-PARTY-NOTICES.txt /app/

# Inside the container the app listens on every interface, so that Docker can forward the port; publish it on
# 127.0.0.1 only (compose.yml does). The app itself still answers only requests addressed to localhost.
ENV SERVER_ADDRESS=0.0.0.0 \
    PORT=18080 \
    PROMPTSTORE_BACKUP_DIR=/data/backups

WORKDIR /data
USER promptbackup
EXPOSE 18080
VOLUME ["/data/backups"]
# out of memory: the app ends at once and the container is started again (restart policy), not left half broken
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/prompt-store.war"]

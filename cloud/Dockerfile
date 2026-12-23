# PromptBackup Cloud: the hosted edition. Build the war first (mvn -Prelease package -DskipTests).
FROM eclipse-temurin:21-jre-noble
RUN useradd --system --no-create-home promptbackup
COPY target/prompt-store-*.war /app/prompt-store.war
COPY LICENSE installer/THIRD-PARTY-NOTICES.txt /app/
ENV SPRING_PROFILES_ACTIVE=cloud SERVER_ADDRESS=0.0.0.0 PORT=8080
WORKDIR /tmp
USER promptbackup
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/prompt-store.war"]

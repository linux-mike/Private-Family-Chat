FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 --home-dir /app familychat && mkdir -p /app /state /data/media && chown familychat /state /data/media
WORKDIR /app
COPY familychat-server.jar /app/server.jar
COPY familychat-peer.jar /app/peer.jar
USER familychat
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/server.jar"]

# Job Hunter's container: Java 21 and the app's jar (built on the laptop: target\job-hunter-0.0.1-SNAPSHOT.jar,
# copied here as job-hunter.jar by make-package.ps1). The image is multi-architecture, so it runs on Oracle's free
# Arm (Ampere A1) machines as well as on x86.
FROM eclipse-temurin:21-jre

# Not as root: a separate user owns the app's folders
RUN groupadd --system app && useradd --system --gid app --home-dir /home/app --create-home app

WORKDIR /app
COPY job-hunter.jar /app/job-hunter.jar

# /app/data: logs and the import folder; /home/app/.jobhunter: the private folder (secret.key). Both are Docker
# volumes (docker-compose.yml), so they survive updates of the container.
RUN mkdir -p /app/data/logs /app/data/imports /home/app/.jobhunter \
    && chown -R app:app /app /home/app && chmod 700 /home/app/.jobhunter

USER app
ENV JOBHUNTER_HOME=/home/app/.jobhunter

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/job-hunter.jar"]

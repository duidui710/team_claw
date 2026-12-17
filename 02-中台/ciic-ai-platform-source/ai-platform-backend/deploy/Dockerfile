# Build context is prepared by scripts/release.py contexts; no compilation here.
ARG JAVA_IMAGE
FROM ${JAVA_IMAGE}
WORKDIR /app
COPY --chown=10001:10001 backend.jar /app/backend.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-Xms128m", "-Xmx384m", "-jar", "/app/backend.jar"]

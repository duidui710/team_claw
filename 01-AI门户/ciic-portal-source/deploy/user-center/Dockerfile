# Pin the Java runtime used for the local image acceptance, rather than a moving tag.
FROM eclipse-temurin:21-jre@sha256:ccbad9e7cb84c27092b12c40a4143e5733e050db9c3784d84f632dcf423fb2ef
WORKDIR /app
COPY --chown=10001:10001 service.jar /app/service.jar
ENV HOME=/tmp
USER 10001:10001
ENTRYPOINT ["java", "-jar", "/app/service.jar"]

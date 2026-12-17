# Multi-stage build for the standalone user-center-server.
# Unlike mateclaw-server this is a plain Spring Boot service: no bundled
# browser, no Python toolchain, so the runtime stage is a slim JRE image.
#
# Stage 1 — Backend (Maven)
# user-center-server is intentionally NOT part of the root reactor modules
# (kept standalone by design, see docs/三大目标评估与实施规划.md §7). Build
# identity-client from the root reactor first, then package user-center-server
# on its own via -f.
FROM maven:3.9-eclipse-temurin-21 AS builder

# Optional Maven extra flags passed at build time (e.g. -Paliyun-first).
ARG MAVEN_FLAGS=""

# Reuse the mainland-friendly mirror settings from mateclaw-server.
COPY mateclaw-server/settings.xml /root/.m2/settings.xml

WORKDIR /build
COPY pom.xml ./
COPY mateclaw-plugin-api/pom.xml mateclaw-plugin-api/pom.xml
COPY identity-client/pom.xml identity-client/pom.xml
COPY mateclaw-server/pom.xml mateclaw-server/pom.xml
COPY mateclaw-plugin-sample/pom.xml mateclaw-plugin-sample/pom.xml
COPY mateclaw-plugin-search-sample/pom.xml mateclaw-plugin-search-sample/pom.xml
COPY user-center-server/pom.xml user-center-server/pom.xml

# Pre-fetch dependencies through the root reactor for Docker layer caching.
RUN mvn -pl identity-client -am dependency:go-offline -q ${MAVEN_FLAGS}

COPY identity-client/src identity-client/src
COPY user-center-server/src user-center-server/src

RUN mvn -pl identity-client -am install -q -DskipTests ${MAVEN_FLAGS} \
    && mvn -f user-center-server/pom.xml package -q -DskipTests ${MAVEN_FLAGS}

# Stage 2 — Runtime
FROM eclipse-temurin:21-jre

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl tzdata \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 10001 --create-home usercenter

ENV TZ=Asia/Shanghai \
    LANG=C.UTF-8 \
    LC_ALL=C.UTF-8 \
    JAVA_TOOL_OPTIONS="-Duser.timezone=Asia/Shanghai -Dsun.jnu.encoding=UTF-8"

COPY --from=builder /build/user-center-server/target/*.jar /app/app.jar
RUN chown usercenter:usercenter /app/app.jar

USER usercenter
WORKDIR /app

EXPOSE 19090
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=5 \
    CMD curl --fail --silent http://localhost:19090/actuator/health || exit 1

ENTRYPOINT ["java", "-jar", "app.jar"]

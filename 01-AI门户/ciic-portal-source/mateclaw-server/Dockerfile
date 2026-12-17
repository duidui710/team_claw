# syntax=docker/dockerfile:1
# Multi-stage build
ARG RUNTIME_BASE_IMAGE=mcr.microsoft.com/playwright:v1.59.0-noble@sha256:11707c5282fec52f0705aad3a23f46b3409b3de4aed378b3dbe118d8b8c87b67
#
# Build-platform note: the frontend and Maven stages run on $BUILDPLATFORM (the
# host architecture); only the runtime stage is amd64. Both stages emit
# platform-independent output (JS assets / class files), so cross-building on
# Apple Silicon no longer pays for QEMU-emulated javac, node and test runs.
# Requires BuildKit (default in Docker Desktop and `docker compose build`).
#
# Stage 1 — Frontend (Node / pnpm)
#   Builds the Vue 3 admin SPA and emits static files to /static inside the
#   build container. These files are later copied into the JAR's classpath so
#   Spring Boot serves the SPA at the root URL.
FROM --platform=$BUILDPLATFORM node:22-alpine AS frontend-builder
ARG NPM_REGISTRY=https://registry.npmjs.org
ARG MATECLAW_PUBLIC_BASE=/
ARG VITE_IDENTITY_MODE=local
ENV MATECLAW_PUBLIC_BASE=${MATECLAW_PUBLIC_BASE} \
    VITE_IDENTITY_MODE=${VITE_IDENTITY_MODE}
# Pin pnpm to a major version so the Docker build doesn't break when the npm
# `latest` tag jumps majors. pnpm v10+ blocks dependency lifecycle scripts by
# default; build permissions and dependency overrides live in the UI workspace
# configuration and must be available during the frozen install.
RUN npm install -g pnpm@10 --silent
WORKDIR /frontend
# Install dependencies first (layer cache). The pnpm content-addressed store is
# a BuildKit cache mount so repeat builds do not re-download the whole tree.
COPY mateclaw-ui/package.json mateclaw-ui/pnpm-lock.yaml mateclaw-ui/pnpm-workspace.yaml ./
RUN --mount=type=cache,target=/root/.local/share/pnpm/store \
    pnpm config set registry "${NPM_REGISTRY}" \
    && pnpm install --frozen-lockfile
# Copy source and build
COPY mateclaw-ui/ ./
COPY scripts/check-snowflake-precision.mjs /opt/mateclaw/check-snowflake-precision.mjs
# Override outDir: vite.config.ts writes to ../mateclaw-server/…/static which
# is outside this container; call vite directly to control --outDir.
# NODE_OPTIONS=--max-old-space-size=6144 keeps Rollup's `rendering chunks`
# phase from getting SIGKILL'd by the host kernel's OOM-killer on memory-
# constrained servers. The earlier removal of this flag relied on lazy-
# loading + manualChunks dropping the per-chunk peak, but Rollup still
# minifies several vendor chunks (monaco / mermaid / echarts) in parallel
# so the cumulative working set blows past Node's default ~1.5 GB heap
# and trips the OOM-killer mid-build. The fix is not the heap flag
# itself; it is keeping the build reproducible on smaller hosts.
# Keep the image build independently safe: CI runs the same checks, but a local
# or downstream Docker build must not publish a UI with type/precision errors.
RUN MATECLAW_UI_ROOT=/frontend node /opt/mateclaw/check-snowflake-precision.mjs \
    && NODE_OPTIONS=--max-old-space-size=6144 pnpm exec vue-tsc --noEmit \
    && NODE_OPTIONS=--max-old-space-size=6144 pnpm exec vite build --outDir /static --emptyOutDir

# Stage 2 — Backend (Maven)
FROM --platform=$BUILDPLATFORM maven:3.9-eclipse-temurin-21 AS builder

# Optional Maven extra flags passed at build time.
# Set MAVEN_FLAGS=-Paliyun-first in .env (or via --build-arg) to put Aliyun
# repos first. This speeds up builds inside mainland China.
ARG MAVEN_FLAGS=""

# Inject mirror settings to avoid Maven Central timeouts in restricted networks.
# Kept outside /root/.m2 because that directory is a BuildKit cache mount below,
# and a mount would hide an image-baked settings.xml.
COPY mateclaw-server/settings.xml /build/settings.xml

# Copy the root parent plus module POMs first for Docker layer caching.
WORKDIR /build
COPY pom.xml ./pom.xml
COPY mateclaw-plugin-api/pom.xml mateclaw-plugin-api/pom.xml
COPY identity-client/pom.xml identity-client/pom.xml
COPY mateclaw-server/pom.xml mateclaw-server/pom.xml
COPY mateclaw-plugin-sample/pom.xml mateclaw-plugin-sample/pom.xml
COPY mateclaw-plugin-search-sample/pom.xml mateclaw-plugin-search-sample/pom.xml

# Pre-fetch backend dependencies through the reactor so the parent POM,
# dependencyManagement, and internal module versions all resolve consistently.
# The local repository is a cache mount: it survives between builds without
# invalidating the layer, so only genuinely new artifacts are downloaded.
RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    mvn -s /build/settings.xml -pl mateclaw-server -am dependency:go-offline -q ${MAVEN_FLAGS}

# Extra flags for the verification/package step only. Keeping these separate
# preserves the expensive dependency cache when a local smoke build skips tests.
ARG MAVEN_VERIFY_FLAGS=""

# Copy backend source and inject pre-built frontend into the right classpath location
COPY mateclaw-plugin-api/src mateclaw-plugin-api/src
COPY identity-client/src identity-client/src
COPY mateclaw-server/src mateclaw-server/src
COPY deploy/k8s deploy/k8s
COPY --from=frontend-builder /static mateclaw-server/src/main/resources/static

RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    mvn -s /build/settings.xml -pl mateclaw-server -am verify -q ${MAVEN_FLAGS} ${MAVEN_VERIFY_FLAGS}

# Split the executable jar into the layers declared in src/layers.xml so the
# runtime image can COPY them as separate, content-addressable layers:
#   dependencies ~390MB | spring-boot-loader | snapshot-dependencies
#   static ~20MB        | application ~20MB
# A Java-only fix then rewrites only `application`; a UI-only fix only `static`.
RUN java -Djarmode=tools -jar mateclaw-server/target/mateclaw-server-*.jar extract --layers --launcher --destination /layers \
    && mkdir -p /layers/static /layers/application /layers/dependencies /layers/snapshot-dependencies /layers/spring-boot-loader \
    && ls -1 /layers

# Stage 3 — Runtime
#
# Uses Microsoft's official Playwright image (Ubuntu Noble, glibc) with all three
# browsers (Chromium / Firefox / WebKit) and every system library Chromium needs
# pre-installed. This avoids the `playwright install` step and the Alpine/musl
# incompatibility that blocks browser_use on minimal images.
#
# We pin to the exact Playwright version declared in the root pom.xml. If you
# bump the Java dependency, bump this tag in lockstep — Microsoft rebuilds each
# tag with the matching driver, so mismatched versions cause the java driver to
# re-download browsers at runtime (defeating the whole point of this image).
# Resource-constrained trial hosts may override this with a smaller Ubuntu-based
# JRE image. That keeps the application usable but intentionally disables the
# bundled browser until the full Playwright base image is restored.
FROM ${RUNTIME_BASE_IMAGE}
WORKDIR /app

# JDK 21 is NOT part of the base image (it ships Node for the JS driver).
# Install openjdk-21 explicitly and add CJK fonts so Chinese pages render
# correctly in screenshots and snapshots.
#
# PDF extraction toolchain — DocumentExtractTool tries pdftotext first, then
# Python pdfplumber/pypdf, then falls through to a naive Java parser that
# reads bytes as ISO_8859_1 (mojibake for CJK). Without poppler-utils the
# Docker image always hits the naive path and feeds garbled text to the
# Wiki pipeline.
#
# We install poppler-utils (backend 1) and tesseract (backend 4), which
# together cover the vast majority of PDFs including scanned docs. The
# Python backend is intentionally skipped — pip install against aliyun
# mirrors in CN networks hits transient hash-mismatch failures on cffi /
# cryptography transitive deps, and RFC-051 PR-1c will replace the Python
# hop with JVM-native Tika extraction anyway. Leaving it out keeps the
# image ~200 MB smaller and the build reproducible.
RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        openjdk-21-jre-headless \
        fonts-noto-cjk \
        fonts-noto-color-emoji \
        poppler-utils \
        tesseract-ocr \
        tesseract-ocr-chi-sim \
        curl \
        tzdata \
        python3-pip \
        python-is-python3 \
        python3-dev \
        build-essential \
    && rm -rf /var/lib/apt/lists/*

# Remove PEP 668's EXTERNALLY-MANAGED marker so pip can install packages
# system-wide without --break-system-packages. This is a container — there is
# no host Python environment to protect. Skill scripts and LLM-generated code
# need to `pip install` on the fly; PEP 668 would block every install with
# "error: externally-managed-environment".
RUN rm -f /usr/lib/python3*/EXTERNALLY-MANAGED

# Run the application and every agent-launched subprocess as an unprivileged
# account. Writable state (skills, generated files, pip user packages and the
# browser profile) lives under /app/data, which is the persisted Compose volume.
RUN mkdir -p /app/data \
    && useradd --system --uid 10001 --create-home --home-dir /app/data/home mateclaw \
    && mkdir -p /app/data/python /app/data/tmp \
    && chown -R mateclaw:mateclaw /app

# Tell Playwright Java where Microsoft's image stored the browsers.
# BrowserLauncher's BUNDLED strategy will then succeed without extra config.
ENV PLAYWRIGHT_BROWSERS_PATH=/ms-playwright \
    HOME=/app/data/home \
    PYTHONUSERBASE=/app/data/python \
    PIP_USER=1 \
    PATH=/app/data/python/bin:$PATH \
    TMPDIR=/app/data/tmp \
    TZ=Asia/Shanghai \
    LANG=C.UTF-8 \
    LC_ALL=C.UTF-8 \
    JAVA_TOOL_OPTIONS="-Duser.timezone=Asia/Shanghai -Dsun.jnu.encoding=UTF-8"

# Default DB profile, overridable by the SPRING_PROFILES_ACTIVE env var
# (compose sets it explicitly: mysql / postgres / kingbase). It must be an ENV,
# not a -D system property on the ENTRYPOINT: a hardcoded
# -Dspring.profiles.active outranks the SPRING_PROFILES_ACTIVE env var and would
# silently pin the profile regardless of what compose passes.
ENV SPRING_PROFILES_ACTIVE=mysql

# Each layer is copied separately and in increasing order of change frequency.
# Rarely-changing dependencies land in a stable layer; the class files and the
# SPA bundle are the only layers an ordinary bug fix has to redistribute.
COPY --from=builder /layers/dependencies/ ./
COPY --from=builder /layers/spring-boot-loader/ ./
COPY --from=builder /layers/snapshot-dependencies/ ./
COPY --from=builder /layers/static/ ./
COPY --from=builder /layers/application/ ./

USER mateclaw

EXPOSE 18088
EXPOSE 1455
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=5 \
    CMD curl --fail --silent http://localhost:18088/actuator/health || exit 1
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]

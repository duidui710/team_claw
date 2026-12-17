# Built on the recipient's Apple Silicon Mac; app.jar is compiled at handoff.
FROM mcr.microsoft.com/playwright:v1.59.0-noble
WORKDIR /app
RUN test "$(dpkg --print-architecture)" = arm64 \
    && apt-get update \
    && apt-get install -y --no-install-recommends openjdk-21-jre-headless \
       fonts-noto-cjk fonts-noto-color-emoji poppler-utils tesseract-ocr \
       tesseract-ocr-chi-sim curl tzdata python3-pip python-is-python3 \
       python3-dev build-essential \
    && rm -rf /var/lib/apt/lists/* \
    && rm -f /usr/lib/python3*/EXTERNALLY-MANAGED \
    && useradd --system --uid 10001 --create-home --home-dir /app/data/home mateclaw \
    && mkdir -p /app/data/python /app/data/tmp \
    && chown -R 10001:10001 /app
COPY --chown=10001:10001 app.jar /app/app.jar
ENV PLAYWRIGHT_BROWSERS_PATH=/ms-playwright HOME=/app/data/home \
    PYTHONUSERBASE=/app/data/python PIP_USER=1 PATH=/app/data/python/bin:$PATH \
    TMPDIR=/app/data/tmp TZ=Asia/Shanghai LANG=C.UTF-8 LC_ALL=C.UTF-8 \
    JAVA_TOOL_OPTIONS="-Duser.timezone=Asia/Shanghai -Dsun.jnu.encoding=UTF-8"
USER 10001
EXPOSE 18088
ENTRYPOINT ["java", "-jar", "/app/app.jar"]

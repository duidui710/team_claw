# Base image must contain Python 3.12 and the pinned collector dependencies.
ARG PYTHON_IMAGE
FROM ${PYTHON_IMAGE}
WORKDIR /app
COPY --chown=10001:10001 collector /app/collector
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
USER 10001:10001
RUN python -B -c "import sys, cryptography; assert sys.version_info[:2] == (3,12); assert cryptography.__version__ == '48.0.0'; import collector.service"
EXPOSE 18872
ENTRYPOINT ["python", "-m", "collector.service"]

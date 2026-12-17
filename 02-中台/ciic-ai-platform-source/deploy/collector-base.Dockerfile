# Context: ai-platform-backend. Use an approved Python 3.12 base (pin its digest).
ARG PYTHON_RUNTIME
FROM ${PYTHON_RUNTIME}
USER root
COPY collector/requirements.txt /tmp/collector-requirements.txt
# If supplied, the pip_config secret points pip to the approved PyPI mirror.
RUN --mount=type=secret,id=pip_config \
    if [ -f /run/secrets/pip_config ]; then export PIP_CONFIG_FILE=/run/secrets/pip_config; fi; \
    python -m pip install --no-cache-dir -r /tmp/collector-requirements.txt \
    && python -c 'import sys, cryptography; assert sys.version_info[:2] == (3, 12); assert cryptography.__version__ == "48.0.0"' \
    && rm /tmp/collector-requirements.txt

FROM python:3.12-alpine
WORKDIR /app
COPY requirements.txt .
RUN --mount=type=cache,target=/root/.cache/pip pip install --timeout 90 --retries 5 -r requirements.txt
COPY server.py telemetry.py ./
USER 10001
CMD ["python", "server.py"]

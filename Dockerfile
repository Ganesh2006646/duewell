FROM python:3.12-slim

WORKDIR /app
COPY server/ ./server/

RUN useradd -m -u 10001 duewell && mkdir -p /data && chown duewell:duewell /data
USER duewell

ENV PYTHONUNBUFFERED=1
ENV BIND_HOST=0.0.0.0
ENV DUEWELL_DB=/data/duewell.sqlite3
ENV PORT=8765

EXPOSE 8765
CMD ["python3", "server/app.py"]

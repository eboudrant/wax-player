FROM python:3.14-slim

LABEL org.opencontainers.image.title="wax-player" \
      org.opencontainers.image.description="Self-hosted music library and UPnP/DLNA player" \
      org.opencontainers.image.source="https://github.com/eboudrant/wax-player" \
      org.opencontainers.image.licenses="MIT"

# ffprobe/ffmpeg read tags, durations and cover art (the server itself is standard library only);
# tzdata: TZ=Europe/Paris and the like, for the daily backup's time and the History's times
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg tzdata \
    && rm -rf /var/lib/apt/lists/*

RUN groupadd -r wax && useradd -r -g wax -d /app wax

WORKDIR /app
COPY server/ server/
COPY static/ static/
COPY server.py .
COPY docker-entrypoint.sh /usr/local/bin/docker-entrypoint.sh

RUN mkdir -p /data && chown -R wax:wax /app /data

ARG BUILD_VERSION=dev
ENV WAX_VERSION=${BUILD_VERSION}

ENV PYTHONUNBUFFERED=1 \
    DATA_DIR=/data \
    MUSIC_DIR=/music \
    HTTP_PORT=8780 \
    TZ=UTC

# Started as root only to give /data to PUID:PGID (default: wax, 999:999); the server itself never runs as root.
EXPOSE 8780
VOLUME /data

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
    CMD python3 -c "import os, urllib.request; urllib.request.urlopen(f'http://localhost:{os.environ.get(\"HTTP_PORT\", 8780)}/api/status')" || exit 1

ENTRYPOINT ["docker-entrypoint.sh"]
CMD ["python3", "server.py"]

# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

FROM python:3.12-slim

WORKDIR /app
COPY server.py /app/server.py

RUN useradd --system --uid 10001 --home-dir /app --shell /usr/sbin/nologin zheguang \
    && mkdir -p /data \
    && chown -R zheguang:zheguang /app /data

USER zheguang
ENV ZG_SYNC_HOST=0.0.0.0 \
    ZG_SYNC_PORT=8787 \
    ZG_SYNC_DATA=/data \
    PYTHONUNBUFFERED=1

EXPOSE 8787
VOLUME ["/data"]
CMD ["python3", "server.py"]

# App Logger container image.
#
#   docker build -t applogger .
#   docker run -d -p 127.0.0.1:8765:8765 \
#     -v /var/log/myapp:/logs:ro \
#     -v "$PWD/applogger.conf:/etc/applogger/applogger.conf:ro" \
#     applogger
#
# Inside a container the server must listen on all interfaces to be reachable
# through a published port, so the config needs `host = 0.0.0.0` in [server]
# together with a `token` (App Logger refuses a non-loopback bind without one,
# unless `allow-anonymous = true`). Mount the logs read-only and point each
# source's `path` at the mounted location.

# ---- build: JDK 25, the project's own build, no other tools ----------------------
FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY . .
# .git is not sent to the build; pass the commit id and a fixed timestamp if wanted.
ARG GITHUB_SHA=
ARG SOURCE_DATE_EPOCH=
RUN GITHUB_SHA="$GITHUB_SHA" SOURCE_DATE_EPOCH="$SOURCE_DATE_EPOCH" \
        java build/Build.java clean compile jar dist \
    && dist=$(find out/dist -mindepth 1 -maxdepth 1 -type d -name 'applogger-*') \
    && mkdir -p /opt/applogger \
    && cp -a "$dist/." /opt/applogger/

# ---- runtime: small glibc base + the distribution (bundled jlink runtime) --------
FROM debian:stable-slim
RUN useradd --system --uid 10001 --user-group --no-create-home --home-dir /nonexistent \
        --shell /usr/sbin/nologin applogger \
    && mkdir -p /etc/applogger
COPY --from=build /opt/applogger /opt/applogger
USER applogger:applogger
EXPOSE 8765
# No curl in the image: bash's /dev/tcp sends a plain HTTP/1.0 request to the
# health endpoint. Assumes the default port 8765; change it here if the config does.
HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 \
    CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/8765 && printf 'GET /api/v1/health HTTP/1.0\\r\\nHost: localhost\\r\\n\\r\\n' >&3 && grep -q '\"UP\"' <&3"]
ENTRYPOINT ["/opt/applogger/bin/applogger"]
CMD ["run", "--config", "/etc/applogger/applogger.conf"]

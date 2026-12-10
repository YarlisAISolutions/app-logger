#!/usr/bin/env bash
# Smoke test of a built App Logger distribution (Linux, macOS).
#
#   ci/smoke.sh <dist-dir>        e.g. ci/smoke.sh out/dist/applogger-0.1.0-linux-x64
#
# Copies the distribution to a directory whose path contains a space, then runs
# it with no JAVA_HOME and a PATH without any java, so only the bundled runtime
# can be used. Checks `version`, `check`, and a real `run`: health, the last N
# lines of a source, pick-up of an appended line, the dashboard, 404 handling,
# and that the port is released after the process is stopped.
#
# Environment:
#   SMOKE_PORT          port to use (default 18766)
#   APPLOGGER_DIAG_DIR  if set, the app output is copied there on failure
#
# Needs bash 3.2+ (macOS) and curl.
set -euo pipefail

if [ $# -ne 1 ] || [ ! -d "$1" ]; then
    echo "usage: $0 <dist-dir>" >&2
    exit 2
fi

DIST=$(cd "$1" && pwd)
NAME=$(basename "$DIST")
# applogger-<version>-<os>-<arch>; the version itself may contain '-'.
VERSION=$(printf '%s\n' "$NAME" | sed -E 's/^applogger-(.*)-[^-]+-[^-]+$/\1/')
PORT=${SMOKE_PORT:-18766}
BASE="http://127.0.0.1:$PORT"

WORK=$(mktemp -d "${TMPDIR:-/tmp}/applogger smoke.XXXXXX")
APP="$WORK/App Logger"
APP_OUT="$WORK/app-output.txt"
APP_PID=""

log() { printf '[smoke] %s\n' "$*"; }

cleanup() {
    if [ -n "$APP_PID" ] && kill -0 "$APP_PID" 2>/dev/null; then
        kill -9 "$APP_PID" 2>/dev/null || true
    fi
    rm -rf "$WORK"
}
trap cleanup EXIT

fail() {
    printf '[smoke] FAILED: %s\n' "$*" >&2
    if [ -f "$APP_OUT" ]; then
        echo "----- app output -----------------------------------------------" >&2
        cat "$APP_OUT" >&2 || true
        echo "----------------------------------------------------------------" >&2
        if [ -n "${APPLOGGER_DIAG_DIR:-}" ]; then
            mkdir -p "$APPLOGGER_DIAG_DIR" && cp "$APP_OUT" "$APPLOGGER_DIAG_DIR/smoke-app-output.txt" || true
        fi
    fi
    exit 1
}

# --- 1. copy the distribution to a path with a space -------------------------
cp -Rp "$DIST" "$APP"
log "distribution copied to '$APP'"

# --- 2. no system Java: empty JAVA_HOME, PATH with core utilities only --------
MINBIN="$WORK/min bin"
mkdir -p "$MINBIN"
for tool in sh dirname readlink; do
    src=$(command -v "$tool") || fail "core utility '$tool' not found"
    ln -s "$src" "$MINBIN/$tool"
done

# Runs the launcher in a clean environment where only the bundled runtime exists.
CLEAN_ENV="env -i JAVA_HOME= LANG=C.UTF-8"
applogger() {
    $CLEAN_ENV HOME="$HOME" TMPDIR="${TMPDIR:-/tmp}" PATH="$MINBIN" "$APP/bin/applogger" "$@"
}

if env -i PATH="$MINBIN" sh -c 'command -v java' >/dev/null 2>&1; then
    fail "the minimal PATH still contains a java"
fi

[ -x "$APP/bin/applogger" ] || fail "bin/applogger is not executable"
[ -x "$APP/runtime/bin/java" ] || fail "runtime/bin/java is missing"

out=$(applogger version) || fail "'applogger version' exited with $?"
first=$(printf '%s\n' "$out" | head -n 1)
[ "$first" = "App Logger $VERSION" ] || fail "'applogger version' printed '$first', expected 'App Logger $VERSION'"
log "version OK ($first, bundled runtime, no system Java)"

# --- 3. a real run -----------------------------------------------------------
LOG="$WORK/logs dir/smoke app.log"
CONF="$WORK/conf dir/applogger.conf"
mkdir -p "$(dirname "$LOG")" "$(dirname "$CONF")"
: > "$LOG"
for i in 01 02 03 04 05 06 07 08 09 10; do
    printf 'smoke line %s\n' "$i" >> "$LOG"
done
cat > "$CONF" <<EOF
# App Logger smoke test
[server]
port = $PORT

[source:smoke]
path = $LOG
interval = 1s
lines = 5
EOF

applogger check --config "$CONF" > "$WORK/check.txt" 2>&1 || {
    cat "$WORK/check.txt" >&2
    fail "'applogger check' failed"
}
log "check OK"

if curl -s --max-time 2 -o /dev/null "$BASE/api/v1/health"; then
    fail "something is already listening on port $PORT"
fi

# Not through the function: $! must be the launcher itself, which execs java.
$CLEAN_ENV HOME="$HOME" TMPDIR="${TMPDIR:-/tmp}" PATH="$MINBIN" \
    "$APP/bin/applogger" run --config "$CONF" > "$APP_OUT" 2>&1 &
APP_PID=$!
log "started 'applogger run' (pid $APP_PID)"

# Fetches a URL into $WORK/body; prints the HTTP status code.
fetch() {
    curl -s --max-time 5 -o "$WORK/body" -D "$WORK/headers" -w '%{http_code}' "$BASE$1" || echo 000
}

# Polls until $2 (a path) returns exactly the contents of file $3, for at most $1 seconds.
wait_for_text() {
    local seconds=$1 path=$2 expected=$3 i=0
    while [ "$i" -lt $((seconds * 4)) ]; do
        if [ "$(fetch "$path")" = 200 ] && cmp -s "$WORK/body" "$expected"; then
            return 0
        fi
        kill -0 "$APP_PID" 2>/dev/null || fail "the app exited unexpectedly"
        sleep 0.25
        i=$((i + 1))
    done
    return 1
}

up=no
for _ in $(seq 1 60); do
    kill -0 "$APP_PID" 2>/dev/null || fail "the app exited before it became healthy"
    if [ "$(fetch /api/v1/health)" = 200 ]; then
        up=yes
        break
    fi
    sleep 0.5
done
[ "$up" = yes ] || fail "/api/v1/health did not answer 200 within 30 s"
grep -q '"UP"' "$WORK/body" || fail "health body is not UP: $(cat "$WORK/body")"
log "health OK"

printf 'smoke line %s\n' 06 07 08 09 10 > "$WORK/expected"
wait_for_text 10 /api/v1/sources/smoke/text "$WORK/expected" ||
    fail "/api/v1/sources/smoke/text did not return the last 5 lines; got: $(cat "$WORK/body")"
log "last 5 lines OK"

printf 'smoke line 11\n' >> "$LOG"
printf 'smoke line %s\n' 07 08 09 10 11 > "$WORK/expected"
wait_for_text 5 /api/v1/sources/smoke/text "$WORK/expected" ||
    fail "the appended line did not show up within 5 s; got: $(cat "$WORK/body")"
log "appended line picked up"

status=$(fetch /)
[ "$status" = 200 ] || fail "GET / returned $status"
grep -qi '^content-type: *text/html' "$WORK/headers" || fail "GET / is not text/html"
grep -qi '<html' "$WORK/body" || fail "GET / does not look like HTML"
log "dashboard OK"

status=$(fetch /api/v1/sources/nope)
[ "$status" = 404 ] || fail "GET /api/v1/sources/nope returned $status, expected 404"
log "unknown source -> 404 OK"

# --- 4. stop and check the port is released -----------------------------------
kill -TERM "$APP_PID"
stopped=no
for _ in $(seq 1 40); do
    if ! kill -0 "$APP_PID" 2>/dev/null; then
        stopped=yes
        break
    fi
    sleep 0.25
done
[ "$stopped" = yes ] || fail "the app did not stop within 10 s of SIGTERM"
wait "$APP_PID" 2>/dev/null || true
APP_PID=""

released=no
for _ in $(seq 1 20); do
    if ! curl -s --max-time 1 -o /dev/null "$BASE/api/v1/health"; then
        released=yes
        break
    fi
    sleep 0.25
done
[ "$released" = yes ] || fail "port $PORT is still answering after the app stopped"
log "stopped, port $PORT released"

log "PASSED ($NAME)"

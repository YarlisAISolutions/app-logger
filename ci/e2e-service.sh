#!/usr/bin/env bash
# Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
# Licensed under the Apache License, Version 2.0. See the LICENSE file.
#
# End-to-end test of `applogger service` on a real Linux (systemd) or macOS (launchd)
# machine: install, serve, tail, status, stop, start, restart, the start modes
# (on demand, scheduled, always), uninstall.
#
# Usage: ci/e2e-service.sh <dist-dir> <user|system>
#
#   <dist-dir>  unpacked release directory (contains bin/applogger)
#   user        install for the current user (Linux: enables lingering via sudo)
#   system      install machine-wide (runs the service commands with sudo). A root
#               service must only run root-owned files, so this first proves that
#               installing from the runner-owned <dist-dir> is REFUSED, then installs
#               from a root-owned copy (e.g. /opt/applogger-e2e) with a root-owned config
#               (/etc/applogger-e2e/applogger.conf).
#
# Needs: bash, curl, sudo (passwordless, as on CI runners). Exit code 0 = pass.

set -u -o pipefail

if [ $# -ne 2 ] || { [ "$2" != user ] && [ "$2" != system ]; }; then
    echo "usage: $0 <dist-dir> <user|system>" >&2
    exit 2
fi

DIST=$(cd "$1" && pwd) || { echo "dist dir not found: $1" >&2; exit 2; }
SCOPE=$2
NAME=e2e
PORT=18765
BASE="http://127.0.0.1:$PORT"
APP="$DIST/bin/applogger"
OS=$(uname -s)
SUDO=""
[ "$SCOPE" = system ] && SUDO="sudo"

log() { printf '\n[e2e %s] %s\n' "$(date -u +%H:%M:%S)" "$*"; }

if [ ! -x "$APP" ]; then
    echo "launcher not found or not executable: $APP" >&2
    exit 2
fi
case "$OS" in
    Linux | Darwin) ;;
    *) echo "unsupported OS for this script: $OS" >&2; exit 2 ;;
esac

# ---------------------------------------------------------------- work dir with a space
WORK=$(mktemp -d "${TMPDIR:-/tmp}/applogger e2e.XXXXXX") || exit 1
WORK=$(cd "$WORK" && pwd -P)
chmod 755 "$WORK"
LOGFILE="$WORK/app.log"
CONFIG="$WORK/applogger.conf"
printf 'line one\nline two\nline three\nline four\nline five\n' >"$LOGFILE"
chmod 644 "$LOGFILE"
cat >"$CONFIG" <<EOF
[server]
host = 127.0.0.1
port = $PORT

[source:e2e]
path = $LOGFILE
lines = 50
interval = 1s
EOF
chmod 644 "$CONFIG"
log "work dir: $WORK"
log "config:"
cat "$CONFIG"

# ---------------------------------------------------------------- system scope: root-owned copies
owner_uid() { stat -c %u "$1" 2>/dev/null || stat -f %u "$1"; }

RUN_APP="$APP"          # launcher used for the service commands
RUN_CONFIG="$CONFIG"    # config passed to install
SYS_HOME=""
SYS_CONF_DIR=""
if [ "$SCOPE" = system ]; then
    # A root service is only installed from a directory chain that is root-owned and not
    # writable by group or others. Hosted runners differ: /opt is world-writable on the
    # Linux images, /usr/local belongs to the runner user on Intel Macs. Take the first
    # parent that qualifies (the same rule App Logger applies).
    trusted_dir() { [ -d "$1" ] && [ -n "$(find "$1" -maxdepth 0 -user 0 ! -perm -002 ! -perm -020 2>/dev/null)" ]; }
    for parent in /opt /usr/local/lib /usr/local /usr/lib /var/lib "/Library/Application Support" /Library; do
        if trusted_dir "$parent"; then
            SYS_HOME="$parent/applogger-e2e"
            break
        fi
        log "not using $parent as install location: $(ls -ld "$parent" 2>&1)"
    done
    if [ -z "$SYS_HOME" ]; then
        echo "E2E FAILED: no root-owned, non-writable directory found to install into" >&2
        exit 1
    fi
    log "system-scope install location: $SYS_HOME"
    SYS_CONF_DIR=/etc/applogger-e2e
fi

prepare_root_owned_copy() {
    log "copying the distribution to root-owned $SYS_HOME and the config to $SYS_CONF_DIR"
    sudo rm -rf "$SYS_HOME" "$SYS_CONF_DIR"
    sudo mkdir -p "$SYS_HOME" || return 1
    sudo cp -R "$DIST/." "$SYS_HOME/" || return 1
    sudo chown -R 0:0 "$SYS_HOME" || return 1
    sudo chmod -R go-w "$SYS_HOME" || return 1
    sudo chmod 755 "$SYS_HOME" || return 1
    sudo mkdir -p "$SYS_CONF_DIR" && sudo chown 0:0 "$SYS_CONF_DIR" && sudo chmod 755 "$SYS_CONF_DIR" || return 1
    sudo install -m 600 -o 0 -g 0 "$CONFIG" "$SYS_CONF_DIR/applogger.conf" || return 1
    RUN_APP="$SYS_HOME/bin/applogger"
    RUN_CONFIG="$SYS_CONF_DIR/applogger.conf"
    ls -ld "$SYS_HOME" "$SYS_HOME/bin/applogger" "$SYS_HOME/lib/applogger.jar" "$SYS_CONF_DIR" 2>&1
    sudo ls -l "$RUN_CONFIG" 2>&1
}

# ---------------------------------------------------------------- per-OS locations
if [ "$OS" = Linux ]; then
    if [ "$SCOPE" = system ]; then
        DEFINITION="/etc/systemd/system/$NAME.service"
    else
        DEFINITION="${XDG_CONFIG_HOME:-$HOME/.config}/systemd/user/$NAME.service"
    fi
    SERVICE_LOG=""
else
    LABEL="com.yarlis.applogger.$NAME"
    if [ "$SCOPE" = system ]; then
        DEFINITION="/Library/LaunchDaemons/$LABEL.plist"
        SERVICE_LOG="/Library/Logs/AppLogger/$NAME.log"
    else
        DEFINITION="$HOME/Library/LaunchAgents/$LABEL.plist"
        SERVICE_LOG="$HOME/Library/Logs/AppLogger/$NAME.log"
    fi
fi

# ---------------------------------------------------------------- Linux user services need a user manager
if [ "$OS" = Linux ] && [ "$SCOPE" = user ]; then
    log "enabling lingering for $USER so the user service manager runs without a login session"
    sudo loginctl enable-linger "$USER"
    XDG_RUNTIME_DIR="/run/user/$(id -u)"
    export XDG_RUNTIME_DIR
    export DBUS_SESSION_BUS_ADDRESS="unix:path=$XDG_RUNTIME_DIR/bus"
    for _ in $(seq 1 30); do
        [ -S "$XDG_RUNTIME_DIR/bus" ] && systemctl --user show-environment >/dev/null 2>&1 && break
        sleep 1
    done
    systemctl --user show-environment >/dev/null 2>&1 \
        || { ls -la "$XDG_RUNTIME_DIR" 2>&1; echo "user service manager not reachable" >&2; exit 1; }
fi

# ---------------------------------------------------------------- helpers
svc() {
    # shellcheck disable=SC2086
    $SUDO "$RUN_APP" service "$@" --scope "$SCOPE" --name "$NAME"
}

health_up() {
    curl -fsS --max-time 3 "$BASE/api/v1/health" 2>/dev/null | grep -Eq '"status" *: *"UP"'
}

wait_up() {   # <seconds>
    local i
    for i in $(seq 1 "$1"); do
        if health_up; then
            log "health is UP after ${i}s"
            return 0
        fi
        sleep 1
    done
    return 1
}

wait_down() {   # <seconds>
    local i
    for i in $(seq 1 "$1"); do
        if ! curl -sS --max-time 2 -o /dev/null "$BASE/api/v1/health" 2>/dev/null; then
            log "health is down after ${i}s"
            return 0
        fi
        sleep 1
    done
    return 1
}

diagnostics() {
    echo
    echo "==================== DIAGNOSTICS ===================="
    echo "--- service status"
    svc status || true
    echo "--- definition: $DEFINITION"
    $SUDO cat "$DEFINITION" 2>&1 || true
    if [ "$SCOPE" = system ]; then
        echo "--- ownership of the root-owned copy and config"
        ls -ld / /opt "$SYS_HOME" "$SYS_HOME/lib" "$SYS_HOME/lib/applogger.jar" "$SYS_HOME/runtime/bin/java" \
            /etc "$SYS_CONF_DIR" 2>&1 || true
        sudo ls -l "$SYS_CONF_DIR/applogger.conf" 2>&1 || true
    fi
    echo "--- health"
    curl -sS --max-time 3 "$BASE/api/v1/health" 2>&1 || true
    echo
    if [ "$OS" = Linux ]; then
        if [ "$SCOPE" = system ]; then
            echo "--- systemctl status"
            sudo systemctl status --no-pager -l "$NAME.service" 2>&1 || true
            echo "--- journalctl -u $NAME.service (last 50)"
            sudo journalctl -u "$NAME.service" -n 50 --no-pager 2>&1 || true
        else
            echo "--- systemctl --user status"
            systemctl --user status --no-pager -l "$NAME.service" 2>&1 || true
            echo "--- journalctl --user-unit $NAME.service (last 50)"
            journalctl --user-unit "$NAME.service" -n 50 --no-pager 2>&1 || true
            echo "--- system journal for the user unit (last 50)"
            sudo journalctl "_SYSTEMD_USER_UNIT=$NAME.service" -n 50 --no-pager 2>&1 || true
            echo "--- user manager (last 30)"
            sudo journalctl -u "user@$(id -u).service" -n 30 --no-pager 2>&1 || true
        fi
    else
        local uid
        uid=$(id -u)
        for domain in system "gui/$uid" "user/$uid"; do
            echo "--- launchctl print $domain/$LABEL"
            $SUDO launchctl print "$domain/$LABEL" 2>&1 | head -n 60 || true
        done
        echo "--- plutil -lint"
        $SUDO plutil -lint "$DEFINITION" 2>&1 || true
        echo "--- App Logger log $SERVICE_LOG (last 50)"
        $SUDO tail -n 50 "$SERVICE_LOG" 2>&1 || true
    fi
    echo "--- processes"
    ps -eo pid,user,args 2>/dev/null | grep '[a]pplogger\.jar' || true
    echo "--- listening on $PORT"
    if command -v ss >/dev/null 2>&1; then ss -ltnp 2>/dev/null | grep ":$PORT" || true; else
        netstat -an 2>/dev/null | grep "$PORT" || true; fi
    echo "======================================================"
}

fail() {
    echo
    echo "E2E FAILED: $*" >&2
    diagnostics
    exit 1
}

cleanup() {
    local code=$?
    log "cleanup: uninstalling (exit code so far: $code)"
    svc uninstall >/dev/null 2>&1 || true
    if [ "$SCOPE" = system ]; then
        # the refused install from the runner-owned dist must not have left anything, but be sure
        sudo "$APP" service uninstall --scope system --name "$NAME" >/dev/null 2>&1 || true
        sudo rm -rf "$SYS_HOME" "$SYS_CONF_DIR" 2>/dev/null || true
    fi
    rm -rf "$WORK" 2>/dev/null || $SUDO rm -rf "$WORK" 2>/dev/null || true
    exit "$code"
}
trap cleanup EXIT

expect_status() {   # <expected exit code> <word expected in output>
    local out rc
    out=$(svc status 2>&1)
    rc=$?
    echo "$out"
    [ "$rc" = "$1" ] || fail "service status exited with $rc, expected $1"
    echo "$out" | grep -qi "$2" || fail "service status output does not mention '$2'"
}

# ---------------------------------------------------------------- 1. clean slate
log "removing any leftover installation"
svc uninstall || true

# ---------------------------------------------------------------- 1b. system scope: refuse untrusted files
if [ "$SCOPE" = system ]; then
    log "NEGATIVE: installing a root service from the runner-owned $DIST must be refused"
    NEG_OUT=$(sudo "$APP" service install --scope system --name "$NAME" --config "$CONFIG" 2>&1)
    NEG_RC=$?
    echo "$NEG_OUT"
    echo "(exit code $NEG_RC)"
    [ "$NEG_RC" -ne 0 ] || fail "install from a runner-owned distribution was NOT refused"
    echo "$NEG_OUT" | grep -q "not owned by root" || fail "refusal does not mention ownership ('not owned by root')"
    if [ -f "$DEFINITION" ] || sudo test -f "$DEFINITION"; then
        fail "the refused install left $DEFINITION behind"
    fi
    prepare_root_owned_copy || fail "preparing the root-owned copy failed"
fi

# ---------------------------------------------------------------- 2. install
log "install ($SCOPE scope) with $RUN_APP"
INSTALL_OUT=$(svc install --config "$RUN_CONFIG" 2>&1)
INSTALL_RC=$?
echo "$INSTALL_OUT"
[ "$INSTALL_RC" = 0 ] || fail "service install exited with $INSTALL_RC"
if [ "$SCOPE" = system ]; then
    echo "$INSTALL_OUT" | grep -q "Runs as:    root" || fail "install output does not say the service runs as root"
    echo "$INSTALL_OUT" | grep -q "WARNING" && fail "install from root-owned files printed a WARNING"
fi
[ -f "$DEFINITION" ] || $SUDO test -f "$DEFINITION" || fail "definition $DEFINITION was not created"

# ---------------------------------------------------------------- 3. health
log "waiting for $BASE/api/v1/health"
wait_up 60 || fail "health did not report UP within 60s after install"

# ---------------------------------------------------------------- 4. tail
MARKER="e2e-marker-$$-$(date +%s)"
log "appending marker $MARKER"
echo "$MARKER" >>"$LOGFILE"
TEXT=""
for _ in $(seq 1 15); do
    TEXT=$(curl -fsS --max-time 5 "$BASE/api/v1/sources/e2e/text?refresh=true" 2>&1) || true
    echo "$TEXT" | grep -qF "$MARKER" && break
    sleep 1
done
echo "--- /api/v1/sources/e2e/text"
echo "$TEXT"
echo "$TEXT" | grep -qF "$MARKER" || fail "marker line not served"
for line in "line one" "line two" "line three" "line four" "line five"; do
    echo "$TEXT" | grep -qxF "$line" || fail "original line '$line' not served"
done

# ---------------------------------------------------------------- 5. status / stop / start / restart
log "status (expect running)"
expect_status 0 running

log "stop"
svc stop || fail "service stop exited with $?"
wait_down 30 || fail "health still answers 30s after stop"
log "status (expect stopped)"
expect_status 3 stopped

log "start"
svc start || fail "service start exited with $?"
wait_up 60 || fail "health did not come back within 60s after start"

log "restart"
svc restart || fail "service restart exited with $?"
wait_up 60 || fail "health not UP within 60s after restart"
expect_status 0 running

# ---------------------------------------------------------------- 5b. start modes
# A time of day <n> hours from now, as HH:MM (GNU date, then BSD date).
hhmm() { date -d "$1 hours" +%H:%M 2>/dev/null || date -v"$1"H +%H:%M; }

log "install --start on-demand over the running service (expect: stopped, not started)"
svc install --start on-demand --config "$RUN_CONFIG" || fail "install --start on-demand exited with $?"
wait_down 30 || fail "an on-demand service is still answering 30s after install"
expect_status 3 stopped
log "start the on-demand service"
svc start || fail "starting the on-demand service exited with $?"
wait_up 60 || fail "the on-demand service did not come up within 60s after start"
svc stop || fail "stopping the on-demand service exited with $?"
wait_down 30 || fail "the on-demand service still answers 30s after stop"

INSIDE="$(hhmm -1)-$(hhmm +2)"
OUTSIDE="$(hhmm +2)-$(hhmm +3)"
log "install --start scheduled inside its window $INSIDE (expect: running)"
SCHED_OUT=$(svc install --start scheduled --window "$INSIDE" --days daily --config "$RUN_CONFIG" 2>&1)
SCHED_RC=$?
echo "$SCHED_OUT"
[ "$SCHED_RC" = 0 ] || fail "install --start scheduled exited with $SCHED_RC"
echo "$SCHED_OUT" | grep -q "Starts:     scheduled: runs $INSIDE (daily)" \
    || fail "install output does not state the schedule"
wait_up 60 || fail "a scheduled service inside its window did not come up within 60s"
if [ "$OS" = Linux ]; then
    TIMER="${DEFINITION%.service}.timer"
    [ -f "$TIMER" ] || $SUDO test -f "$TIMER" || fail "timer $TIMER was not created"
fi

log "install --start scheduled outside its window $OUTSIDE (expect: exits by itself, stays stopped)"
svc install --window "$OUTSIDE" --config "$RUN_CONFIG" || fail "install --window (outside) exited with $?"
wait_down 30 || fail "a scheduled service outside its window is still answering after 30s"
sleep 15   # long enough for a wrong restart policy to bring it back
health_up && fail "a scheduled service outside its window was started again"
expect_status 3 stopped

log "install --start always again (expect: running, no timer left)"
svc install --config "$RUN_CONFIG" || fail "install (always) exited with $?"
wait_up 60 || fail "health did not report UP within 60s after going back to always"
if [ "$OS" = Linux ]; then
    if [ -f "$TIMER" ] || $SUDO test -f "$TIMER"; then
        fail "timer $TIMER still exists after going back to always"
    fi
fi

# ---------------------------------------------------------------- 6. uninstall
log "uninstall"
svc uninstall || fail "service uninstall exited with $?"
wait_down 30 || fail "health still answers 30s after uninstall"
expect_status 4 "not installed"
if [ -f "$DEFINITION" ] || $SUDO test -f "$DEFINITION"; then
    fail "definition $DEFINITION still exists after uninstall"
fi

log "PASS: service e2e ($OS, $SCOPE scope)"

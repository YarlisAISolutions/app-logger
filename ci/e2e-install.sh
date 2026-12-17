#!/usr/bin/env bash
# End-to-end test of install.sh (Linux, macOS) against a release built here.
#
#   ci/e2e-install.sh <dist-dir>     e.g. ci/e2e-install.sh out/dist/applogger-0.1.0-linux-x64
#
# Builds a copy of the GitHub release layout from the archive next to <dist-dir>
# (latest/download/SHA256SUMS and download/v<version>/...) and installs from it:
# from a local directory, over HTTP with curl and with wget (served by the JDK's
# jwebserver), piped through 'sh' like the documented one-liner, and offline from
# an archive. Also checks an upgrade, a pinned version, and that a damaged
# download, a missing release or a foreign directory change nothing.
#
# Every install goes into a temporary directory whose path contains a space.
# Needs bash 3.2+ (macOS). The HTTP part is skipped when jwebserver is missing.
set -euo pipefail

if [ $# -ne 1 ] || [ ! -d "$1" ]; then
    echo "usage: $0 <dist-dir>" >&2
    exit 2
fi

ROOT=$(cd "$(dirname "$0")/.." && pwd)
INSTALLER="$ROOT/install.sh"
DIST=$(cd "$1" && pwd)
NAME=$(basename "$DIST")
ARCHIVE="$DIST.tar.gz"
# applogger-<version>-<os>-<arch>; the version itself may contain '-'.
VERSION=$(printf '%s\n' "$NAME" | sed -E 's/^applogger-(.*)-[^-]+-[^-]+$/\1/')
PORT=${INSTALL_E2E_PORT:-18791}

[ -f "$ARCHIVE" ] || { echo "archive not found: $ARCHIVE" >&2; exit 2; }
[ -f "$INSTALLER" ] || { echo "installer not found: $INSTALLER" >&2; exit 2; }

WORK=$(mktemp -d "${TMPDIR:-/tmp}/applogger install e2e.XXXXXX")
# The PATH section below turns this back on, with a HOME of its own; everywhere else the
# installer must not write shell start-up files.
export APPLOGGER_NO_PATH_UPDATE=1
SERVER_PID=""
TLS_PID=""
STEP=0

log() { printf '[install-e2e] %s\n' "$*"; }

cleanup() {
    if [ -n "$SERVER_PID" ] && kill -0 "$SERVER_PID" 2>/dev/null; then
        kill "$SERVER_PID" 2>/dev/null || true
    fi
    if [ -n "$TLS_PID" ] && kill -0 "$TLS_PID" 2>/dev/null; then
        kill "$TLS_PID" 2>/dev/null || true
    fi
    rm -rf "$WORK"
}
trap cleanup EXIT

fail() {
    printf '[install-e2e] FAILED: %s\n' "$*" >&2
    if [ -f "$WORK/last-output.txt" ]; then
        echo "---- output of the last installer run ----" >&2
        cat "$WORK/last-output.txt" >&2
    fi
    exit 1
}

sha256_of() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | awk '{ print $1 }'
    else
        shasum -a 256 "$1" | awk '{ print $1 }'
    fi
}

# install <expected-exit> <args...>: runs the installer with a HOME of its own.
# Output goes to $WORK/last-output.txt.
install() {
    local expected=$1 code=0
    shift
    STEP=$((STEP + 1))
    HOME="$WORK/home" "${SHELL_UNDER_TEST:-sh}" "$INSTALLER" "$@" >"$WORK/last-output.txt" 2>&1 || code=$?
    if [ "$code" -ne "$expected" ]; then
        fail "step $STEP: expected exit $expected, got $code: install.sh $*"
    fi
}

expect_output() {
    grep -Fq -- "$1" "$WORK/last-output.txt" || fail "step $STEP: output does not contain: $1"
}

# installed <dir> <bin-dir>: the command link runs the bundled runtime and reports the version.
installed() {
    local out
    [ -f "$1/lib/applogger.jar" ] || fail "step $STEP: no $1/lib/applogger.jar"
    [ -x "$1/runtime/bin/java" ] || fail "step $STEP: no bundled runtime in $1"
    [ -h "$2/applogger" ] || fail "step $STEP: $2/applogger is not a link"
    out=$(env -i HOME="$WORK/home" PATH=/usr/bin:/bin "$2/applogger" version) \
        || fail "step $STEP: $2/applogger version failed"
    case $out in
        "App Logger $VERSION"*) ;;
        *) fail "step $STEP: unexpected version output: $out" ;;
    esac
    # nothing is left behind next to the install directory
    local left
    for left in "$(dirname "$1")"/.applogger-install*; do
        [ ! -e "$left" ] || fail "step $STEP: a staging directory was left behind: $left"
    done
}

mkdir -p "$WORK/home"
log "release $VERSION from $ARCHIVE"

# ---------------------------------------------------------------- a release, as GitHub lays it out
REL="$WORK/release mirror"
mkdir -p "$REL/download/v$VERSION" "$REL/latest/download"
cp "$ARCHIVE" "$REL/download/v$VERSION/"
SUM=$(sha256_of "$ARCHIVE")
{
    # other platforms and the JAR are listed too, as in a real release
    echo "0000000000000000000000000000000000000000000000000000000000000000  applogger-$VERSION-plan9-x64.tar.gz"
    echo "1111111111111111111111111111111111111111111111111111111111111111  applogger-$VERSION.jar"
    echo "$SUM  $NAME.tar.gz"
    echo "2222222222222222222222222222222222222222222222222222222222222222  applogger-$VERSION-windows-x64.zip"
} >"$REL/download/v$VERSION/SHA256SUMS"
cp "$REL/download/v$VERSION/SHA256SUMS" "$REL/latest/download/SHA256SUMS"

# ---------------------------------------------------------------- 1. latest, from a local mirror
A="$WORK/install a/App Logger"
A_BIN="$WORK/install a/bin"
install 0 --base-url "$REL" --dir "$A" --bin-dir "$A_BIN"
installed "$A" "$A_BIN"
expect_output "App Logger $VERSION is installed."
expect_output "Checksum verified (SHA-256)."
expect_output "is not on your PATH"
expect_output "$A_BIN/applogger setup"
log "ok: fresh install of the latest release, checksum verified"

# ---------------------------------------------------------------- 2. upgrade keeps a config kept in the install directory
mkdir -p "$A/conf"
printf '[source:kept]\npath = /var/log/kept.log\n' >"$A/conf/applogger.conf"
touch "$A/lib/left-over-from-the-old-version"
install 0 --base-url "$REL" --dir "$A" --bin-dir "$A_BIN" --version "$VERSION"
installed "$A" "$A_BIN"
expect_output "replaced the previous version"
expect_output "service restart"
grep -q 'kept.log' "$A/conf/applogger.conf" || fail "the configuration in conf/ was lost by the upgrade"
[ ! -e "$A/lib/left-over-from-the-old-version" ] || fail "files of the old version survived the upgrade"
log "ok: upgrade to a pinned version replaces the files and keeps conf/applogger.conf"

# ---------------------------------------------------------------- 3. the settings as environment variables, 'v' prefix, on PATH
B="$WORK/install b/applogger"
STEP=$((STEP + 1))
HOME="$WORK/home" PATH="$WORK/install b/bin:$PATH" APPLOGGER_BASE_URL="file://$REL" APPLOGGER_VERSION="v$VERSION" \
    APPLOGGER_INSTALL_DIR="$B" APPLOGGER_BIN_DIR="$WORK/install b/bin" \
    sh "$INSTALLER" --quiet >"$WORK/last-output.txt" 2>&1 || fail "step $STEP: install from environment variables"
installed "$B" "$WORK/install b/bin"
[ ! -s "$WORK/last-output.txt" ] || fail "step $STEP: --quiet printed something"
log "ok: environment variables, file:// mirror, --quiet"

# ---------------------------------------------------------------- 4. default locations under HOME
install 0 --base-url "$REL"
installed "$WORK/home/.local/share/applogger" "$WORK/home/.local/bin"
log "ok: default directories under HOME"

# ---------------------------------------------------------------- PATH: one line in the shell's start-up file
# path_case <shell> <start-up file the line must go to> [files that exist beforehand...]
# The paths are relative to HOME. Without a third argument the start-up file itself exists
# beforehand; '-' means that none does.
path_case() {
    local shell=$1 file=$2 home found existing expected
    shift 2
    home="$WORK/path home $(basename "$shell") $STEP"
    mkdir -p "$home"
    if [ $# -eq 0 ]; then
        set -- "$file"
    fi
    expected=$#
    for existing in "$@"; do
        if [ "$existing" = - ]; then
            expected=1
        else
            echo "# my own line" >"$home/$existing"
        fi
    done
    STEP=$((STEP + 1))
    HOME="$home" SHELL="$shell" APPLOGGER_NO_PATH_UPDATE=0 sh "$INSTALLER" --base-url "$REL" \
        >"$WORK/last-output.txt" 2>&1 || fail "step $STEP: install with SHELL=$shell"
    expect_output "Added $home/.local/bin to your PATH in $home/$file"
    expect_output "New terminals can run 'applogger'"
    installed "$home/.local/share/applogger" "$home/.local/bin"
    for existing in "$@"; do
        if [ "$existing" != - ]; then
            [ "$(head -n 1 "$home/$existing")" = "# my own line" ] || fail "step $STEP: $existing lost its own content"
            if [ "$existing" != "$file" ] && grep -q 'App Logger installer' "$home/$existing"; then
                fail "step $STEP: the PATH line went to $existing instead of $file"
            fi
        fi
    done
    found=$(find "$home" -maxdepth 1 -type f -name '.*' | wc -l | tr -d ' ')
    [ "$found" -eq "$expected" ] || fail "step $STEP: $found start-up files in $home, expected $expected"
    # a second run does not add the line again
    STEP=$((STEP + 1))
    HOME="$home" SHELL="$shell" APPLOGGER_NO_PATH_UPDATE=0 sh "$INSTALLER" --base-url "$REL" \
        >"$WORK/last-output.txt" 2>&1 || fail "step $STEP: second install with SHELL=$shell"
    expect_output "is already added to your PATH in $home/$file"
    [ "$(grep -c 'App Logger installer' "$home/$file")" = 1 ] || fail "step $STEP: the PATH line is in $file more than once"
    # a new shell that reads the file finds the command
    found=$(HOME="$home" PATH=/usr/bin:/bin sh -c '. "$1" && command -v applogger' _ "$home/$file") \
        || fail "step $STEP: after reading $file the command is not found"
    [ "$found" = "$home/.local/bin/applogger" ] || fail "step $STEP: after reading $file, applogger is $found"
}
path_case /bin/zsh .zshrc
if [ "$(uname -s)" = Darwin ]; then
    # macOS terminals start login shells: bash reads the first that exists of
    # ~/.bash_profile, ~/.bash_login and ~/.profile, so that is where the line must go
    path_case /bin/bash .bash_profile
    path_case /bin/bash .bash_profile .bash_profile .bash_login .profile
    path_case /bin/bash .bash_login .bash_login .profile
    path_case /bin/bash .bash_login
    path_case /bin/bash .profile
    path_case /bin/bash .bash_profile -          # none exists: ~/.bash_profile is created
else
    path_case /usr/bin/bash .bashrc
    path_case /usr/bin/bash .bashrc -
fi
path_case /bin/dash .profile

# fish has its own syntax and its own directory
FISH_HOME="$WORK/path home fish"
mkdir -p "$FISH_HOME"
STEP=$((STEP + 1))
HOME="$FISH_HOME" SHELL=/usr/local/bin/fish APPLOGGER_NO_PATH_UPDATE=0 XDG_CONFIG_HOME="" sh "$INSTALLER" \
    --base-url "$REL" >"$WORK/last-output.txt" 2>&1 || fail "step $STEP: install with SHELL=fish"
expect_output "Added $FISH_HOME/.local/bin to your PATH in $FISH_HOME/.config/fish/conf.d/applogger.fish"
expect_output "set -gx PATH"
# shellcheck disable=SC2016  # the file must contain the text $HOME and $PATH, not their values
grep -Fq 'set -gx PATH "$HOME/.local/bin" $PATH' "$FISH_HOME/.config/fish/conf.d/applogger.fish" \
    || fail "step $STEP: the fish start-up file does not set the PATH"

# cases where no start-up file is touched: asked not to, already on the PATH, a directory
# name that is not plain text, a start-up file that cannot be written, sudo
no_path_edit() {
    local home=$1 message=$2 files
    shift 2
    mkdir -p "$home"
    STEP=$((STEP + 1))
    env HOME="$home" SHELL=/bin/zsh "$@" sh "$INSTALLER" --base-url "$REL" >"$WORK/last-output.txt" 2>&1 \
        || fail "step $STEP: install ($message)"
    files=$(find "$home" -maxdepth 1 -type f -name '.*')
    [ -z "$files" ] || fail "step $STEP: a start-up file was written although $message: $files"
    installed "$home/.local/share/applogger" "$home/.local/bin"
}
no_path_edit "$WORK/path home optout" "APPLOGGER_NO_PATH_UPDATE=1" APPLOGGER_NO_PATH_UPDATE=1
expect_output "is not on your PATH"
# the line to add by hand is for the file the installer would have changed
expect_output "add this line to $WORK/path home optout/.zshrc"
no_path_edit "$WORK/path home zdotdir" "APPLOGGER_NO_PATH_UPDATE=1" APPLOGGER_NO_PATH_UPDATE=1 \
    ZDOTDIR="$WORK/path home zdotdir/zsh config"
expect_output "add this line to $WORK/path home zdotdir/zsh config/.zshrc"
no_path_edit "$WORK/path home fish optout" "APPLOGGER_NO_PATH_UPDATE=1" APPLOGGER_NO_PATH_UPDATE=1 \
    SHELL=/usr/bin/fish XDG_CONFIG_HOME="$WORK/path home fish optout/xdg"
expect_output "add this line to $WORK/path home fish optout/xdg/fish/conf.d/applogger.fish"
expect_output "set -gx PATH"
no_path_edit "$WORK/path home on path" "the directory is on the PATH" APPLOGGER_NO_PATH_UPDATE=0 \
    PATH="$WORK/path home on path/.local/bin:$PATH"
if grep -q "your PATH" "$WORK/last-output.txt"; then fail "step $STEP: a PATH hint although the directory is on the PATH"; fi
mkdir -p "$WORK/path home unwritable/.zshrc"       # a directory where the file would be
no_path_edit "$WORK/path home unwritable" "the start-up file cannot be written" APPLOGGER_NO_PATH_UPDATE=0
expect_output "is not on your PATH"
if [ "$(id -u)" = 0 ]; then
    no_path_edit "$WORK/path home sudo" "it runs under sudo" APPLOGGER_NO_PATH_UPDATE=0 SUDO_USER=someone
    expect_output "is not on your PATH"
fi
ODD="$WORK/path home odd"
mkdir -p "$ODD"
STEP=$((STEP + 1))
HOME="$ODD" SHELL=/bin/zsh APPLOGGER_NO_PATH_UPDATE=0 sh "$INSTALLER" --base-url "$REL" \
    --bin-dir "$ODD/a\$b/bin" --no-path-update >"$WORK/last-output.txt" 2>&1 || fail "step $STEP: --no-path-update"
[ ! -e "$ODD/.zshrc" ] || fail "step $STEP: --no-path-update still wrote a start-up file"
STEP=$((STEP + 1))
HOME="$ODD" SHELL=/bin/zsh APPLOGGER_NO_PATH_UPDATE=0 sh "$INSTALLER" --base-url "$REL" \
    --bin-dir "$ODD/a\$b/bin" >"$WORK/last-output.txt" 2>&1 || fail "step $STEP: a link directory with a \$ in its name"
[ ! -e "$ODD/.zshrc" ] || fail "step $STEP: a directory name with a \$ was written into a start-up file"
expect_output "is not on your PATH"
[ -h "$ODD/a\$b/bin/applogger" ] || fail "step $STEP: the command link is missing"
log "ok: PATH line added once for zsh, bash, fish and sh; left alone when asked, not needed or not safe"

# ---------------------------------------------------------------- 5. piped through sh, like the documented one-liner
C="$WORK/install c/applogger"
STEP=$((STEP + 1))
# shellcheck disable=SC2002  # the pipe is the point: this is 'curl ... | sh'
cat "$INSTALLER" | HOME="$WORK/home" sh -s -- --base-url "$REL" --dir "$C" --bin-dir "$WORK/install c/bin" \
    >"$WORK/last-output.txt" 2>&1 || fail "step $STEP: piped install"
installed "$C" "$WORK/install c/bin"
log "ok: installer piped into sh"

# --setup hands over to the wizard on a terminal; without one it must say so and still succeed
if (exec </dev/tty) 2>/dev/null; then
    log "skipped: --setup without a terminal (this session has one)"
else
    install 0 --base-url "$REL" --dir "$C" --bin-dir "$WORK/install c/bin" --setup
    expect_output "--setup needs a terminal"
    installed "$C" "$WORK/install c/bin"
    log "ok: --setup without a terminal"
fi

# ---------------------------------------------------------------- 6. things that must change nothing
install 1 --base-url "$REL" --dir "$A" --bin-dir "$A_BIN" --version 9.9.9
expect_output "could not download"
installed "$A" "$A_BIN"

install 1 --base-url "$REL" --dir "$A" --bin-dir "$A_BIN" --version "1.0;rm -rf /"
expect_output "is not a version"

BAD="$WORK/tampered mirror"
cp -R "$REL" "$BAD"
printf 'tampered' >>"$BAD/download/v$VERSION/$NAME.tar.gz"
install 1 --base-url "$BAD" --dir "$A" --bin-dir "$A_BIN"
expect_output "checksum mismatch"
installed "$A" "$A_BIN"
install 1 --base-url "$BAD" --dir "$WORK/never/applogger" --bin-dir "$WORK/never/bin"
[ ! -e "$WORK/never/applogger" ] || fail "a damaged download was installed"
[ ! -e "$WORK/never/bin/applogger" ] || fail "a command link was made for a damaged download"

# a SHA256SUMS that tries to name a path instead of a release file, or holds no real checksum
EVIL="$WORK/evil mirror"
mkdir -p "$EVIL/latest/download"
SUFFIX=${NAME#applogger-"$VERSION"}
echo "$SUM  applogger-../../../../tmp/x$SUFFIX.tar.gz" >"$EVIL/latest/download/SHA256SUMS"
install 1 --base-url "$EVIL" --dir "$WORK/never/applogger" --bin-dir "$WORK/never/bin"
expect_output "names an unexpected file"
echo "abc123  $NAME.tar.gz" >"$EVIL/latest/download/SHA256SUMS"
install 1 --base-url "$EVIL" --dir "$WORK/never/applogger" --bin-dir "$WORK/never/bin"
expect_output "malformed checksum"

# a release whose program does not run here must not replace the one that does
BROKEN="$WORK/broken mirror"
TOP="applogger-9.9.9$SUFFIX"
mkdir -p "$BROKEN/download/v9.9.9" "$BROKEN/download/v$VERSION" "$BROKEN/latest/download" \
    "$WORK/broken build/$TOP/bin" "$WORK/broken build/$TOP/lib"
printf '#!/bin/sh\necho "this build is broken" >&2\nexit 1\n' >"$WORK/broken build/$TOP/bin/applogger"
chmod +x "$WORK/broken build/$TOP/bin/applogger"
echo "not a jar" >"$WORK/broken build/$TOP/lib/applogger.jar"
tar -czf "$BROKEN/download/v9.9.9/$TOP.tar.gz" -C "$WORK/broken build" "$TOP"
echo "$(sha256_of "$BROKEN/download/v9.9.9/$TOP.tar.gz")  $TOP.tar.gz" >"$BROKEN/download/v9.9.9/SHA256SUMS"
cp "$BROKEN/download/v9.9.9/SHA256SUMS" "$BROKEN/latest/download/SHA256SUMS"
install 1 --base-url "$BROKEN" --dir "$A" --bin-dir "$A_BIN"
expect_output "does not run on this machine"
expect_output "this build is broken"
installed "$A" "$A_BIN"

# a pinned version must be the version the release's SHA256SUMS lists
cp "$BROKEN/download/v9.9.9/SHA256SUMS" "$BROKEN/download/v$VERSION/SHA256SUMS"
install 1 --base-url "$BROKEN" --dir "$A" --bin-dir "$A_BIN" --version "$VERSION"
expect_output "asked for version $VERSION but SHA256SUMS lists 9.9.9"
installed "$A" "$A_BIN"

mkdir -p "$WORK/foreign/dir"
echo "mine" >"$WORK/foreign/dir/notes.txt"
install 1 --base-url "$REL" --dir "$WORK/foreign/dir" --bin-dir "$WORK/foreign/bin"
expect_output "is not an App Logger installation"
[ "$(cat "$WORK/foreign/dir/notes.txt")" = mine ] || fail "a foreign directory was touched"

install 1 --base-url "$REL" --dir "$WORK/home"
expect_output "refusing to install into"
install 1 --base-url "$REL" --dir "$WORK/home/../home"
expect_output "refusing to install into"
install 1 --base-url "$REL" --dir "$WORK/not there/../x"
expect_output "write it without '.' and '..'"
install 1 --frobnicate
expect_output "unknown option"

# The HTTPS download options must be ones this machine's curl and wget accept: nothing
# listens on port 1, so the download fails, but not because of an option.
for tool in curl wget; do
    if command -v "$tool" >/dev/null 2>&1; then
        STEP=$((STEP + 1))
        HOME="$WORK/home" APPLOGGER_DOWNLOADER=$tool sh "$INSTALLER" --base-url "https://127.0.0.1:1" \
            --dir "$WORK/never/applogger" --bin-dir "$WORK/never/bin" >"$WORK/last-output.txt" 2>&1 \
            && fail "step $STEP: a download from a closed port succeeded"
        expect_output "could not download https://127.0.0.1:1/latest/download/SHA256SUMS"
        if grep -Eiq 'unknown option|is unknown|unrecognized option|invalid option|usage:' "$WORK/last-output.txt"; then
            fail "step $STEP: $tool rejected an option of the HTTPS download"
        fi
    fi
done

# An 'insecure' line in ~/.curlrc must not switch certificate checks off for the download:
# a server whose certificate nobody signed is refused even then.
if command -v curl >/dev/null 2>&1 && command -v openssl >/dev/null 2>&1; then
    TLS="$WORK/tls"
    TLS_PORT=$((PORT + 2))
    mkdir -p "$TLS" "$WORK/curlrc home"
    echo "insecure" >"$WORK/curlrc home/.curlrc"
    if openssl req -x509 -newkey rsa:2048 -nodes -keyout "$TLS/key.pem" -out "$TLS/cert.pem" -days 1 \
        -subj "/CN=localhost" >/dev/null 2>&1; then
        (cd "$REL" && exec openssl s_server -accept "$TLS_PORT" -cert "$TLS/cert.pem" -key "$TLS/key.pem" \
            -WWW >"$WORK/tls-server.txt" 2>&1) &
        TLS_PID=$!
        i=0
        tls_up=yes
        # With that ~/.curlrc, plain curl does trust the server: that is what makes the check
        # below meaningful. 'localhost', because some builds of s_server listen on IPv6 only.
        until HOME="$WORK/curlrc home" curl -fsS -o /dev/null \
            "https://localhost:$TLS_PORT/latest/download/SHA256SUMS" 2>"$WORK/tls-probe.txt"; do
            i=$((i + 1))
            if [ "$i" -gt 75 ] || ! kill -0 "$TLS_PID" 2>/dev/null; then
                tls_up=no
                break
            fi
            sleep 0.2
        done
        if [ "$tls_up" = yes ]; then
            STEP=$((STEP + 1))
            HOME="$WORK/curlrc home" APPLOGGER_DOWNLOADER=curl sh "$INSTALLER" \
                --base-url "https://localhost:$TLS_PORT" --dir "$WORK/never/applogger" --bin-dir "$WORK/never/bin" \
                >"$WORK/last-output.txt" 2>&1 \
                && fail "step $STEP: installed from a server with an untrusted certificate because ~/.curlrc says 'insecure'"
            expect_output "could not download"
            [ ! -e "$WORK/never/applogger" ] || fail "step $STEP: something was installed from the untrusted server"
            log "ok: 'insecure' in ~/.curlrc does not switch certificate checks off"
        else
            # The helper server is not what is under test. It must work on Linux, so the check
            # runs somewhere on every CI run; elsewhere say why it did not.
            echo "---- openssl s_server ----"
            cat "$WORK/tls-server.txt" 2>/dev/null || true
            echo "---- curl ----"
            cat "$WORK/tls-probe.txt" 2>/dev/null || true
            if [ "$(uname -s)" = Linux ]; then
                fail "the local HTTPS server with a self-signed certificate did not start on port $TLS_PORT"
            fi
            log "skipped: untrusted-certificate test (the local HTTPS test server did not answer)"
        fi
        kill "$TLS_PID" 2>/dev/null || true
        wait "$TLS_PID" 2>/dev/null || true
        TLS_PID=""
    else
        log "skipped: untrusted-certificate test (could not create a certificate)"
    fi
fi
install 0 --help
expect_output "Usage: install.sh"

# an upgrade that fails halfway (here: the second 'mv', which moves the new version into
# place) puts the previous version back
SHIM="$WORK/shim"
mkdir -p "$SHIM"
cat >"$SHIM/mv" <<'EOS'
#!/bin/sh
n=$(cat "$MV_COUNT_FILE" 2>/dev/null || echo 0)
n=$((n + 1))
echo "$n" >"$MV_COUNT_FILE"
if [ "$n" -eq 2 ]; then
    echo "mv: simulated failure" >&2
    exit 1
fi
exec /bin/mv "$@"
EOS
chmod +x "$SHIM/mv"
STEP=$((STEP + 1))
HOME="$WORK/home" MV_COUNT_FILE="$WORK/mv-count" PATH="$SHIM:$PATH" sh "$INSTALLER" --base-url "$REL" \
    --dir "$A" --bin-dir "$A_BIN" >"$WORK/last-output.txt" 2>&1 \
    && fail "step $STEP: the upgrade succeeded although moving the new version into place failed"
expect_output "the previous version is kept"
[ "$(cat "$WORK/mv-count")" = 3 ] || fail "step $STEP: expected three moves (aside, failed, back), saw $(cat "$WORK/mv-count")"
installed "$A" "$A_BIN"

# a command that is already there and is not our link is left alone: a file, a link to
# another program, a link to a directory
mkdir -p "$WORK/taken/bin" "$WORK/taken/some dir"
echo "#!/bin/sh" >"$WORK/taken/bin/applogger"
install 0 --base-url "$REL" --dir "$WORK/taken/applogger" --bin-dir "$WORK/taken/bin"
expect_output "left as it is"
[ ! -h "$WORK/taken/bin/applogger" ] || fail "an existing command file was replaced by a link"
rm "$WORK/taken/bin/applogger"
ln -s /bin/sh "$WORK/taken/bin/applogger"
install 0 --base-url "$REL" --dir "$WORK/taken/applogger" --bin-dir "$WORK/taken/bin"
expect_output "left as it is"
[ "$(readlink "$WORK/taken/bin/applogger")" = /bin/sh ] || fail "a link to another program was replaced"
rm "$WORK/taken/bin/applogger"
ln -s "$WORK/taken/some dir" "$WORK/taken/bin/applogger"
install 0 --base-url "$REL" --dir "$WORK/taken/applogger" --bin-dir "$WORK/taken/bin"
expect_output "left as it is"
[ -z "$(ls -A "$WORK/taken/some dir")" ] || fail "a link was created inside the directory the old link pointed to"

# two spellings of the install directory are one directory: through '..', and through a link
STEP=$((STEP + 1))
(cd "$A" && HOME="$WORK/home" sh "$INSTALLER" --base-url "$REL" --dir "../App Logger" --bin-dir "$A_BIN") \
    >"$WORK/last-output.txt" 2>&1 || fail "step $STEP: upgrade with a '..' spelling of the install directory"
expect_output "replaced the previous version"
installed "$A" "$A_BIN"
ln -s "$A" "$WORK/link to a"
install 0 --base-url "$REL" --dir "$WORK/link to a" --bin-dir "$A_BIN"
expect_output "replaced the previous version"
[ -h "$WORK/link to a" ] || fail "the link to the install directory was replaced by a directory"
installed "$A" "$A_BIN"
log "ok: missing release, bad version, damaged download, hostile SHA256SUMS, broken build, foreign directory, failed move: nothing changed"

# ---------------------------------------------------------------- 7. offline, from an archive
D="$WORK/install d/applogger"
cp "$ARCHIVE" "$WORK/offline.tar.gz"
install 0 --archive "$WORK/offline.tar.gz" --dir "$D" --bin-dir "$WORK/install d/bin"
installed "$D" "$WORK/install d/bin"
expect_output "installing it unverified"
echo "$SUM  offline.tar.gz" >"$WORK/offline.tar.gz.sha256"
install 0 --archive "$WORK/offline.tar.gz" --dir "$D" --bin-dir "$WORK/install d/bin"
expect_output "Checksum verified against offline.tar.gz.sha256"
echo "3333333333333333333333333333333333333333333333333333333333333333  offline.tar.gz" >"$WORK/offline.tar.gz.sha256"
install 1 --archive "$WORK/offline.tar.gz" --dir "$D" --bin-dir "$WORK/install d/bin"
expect_output "checksum mismatch"
installed "$D" "$WORK/install d/bin"
log "ok: offline install from an archive, with and without its .sha256"

# ---------------------------------------------------------------- 8. other shells
for shell in dash bash zsh; do
    if command -v "$shell" >/dev/null 2>&1; then
        SHELL_UNDER_TEST=$shell install 0 --base-url "$REL" --dir "$WORK/shell $shell/applogger" \
            --bin-dir "$WORK/shell $shell/bin"
        installed "$WORK/shell $shell/applogger" "$WORK/shell $shell/bin"
        log "ok: runs under $shell"
    fi
done

# ---------------------------------------------------------------- 9. over HTTP, as from GitHub
JWEBSERVER=""
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/jwebserver" ]; then
    JWEBSERVER="$JAVA_HOME/bin/jwebserver"
elif command -v jwebserver >/dev/null 2>&1; then
    JWEBSERVER=$(command -v jwebserver)
fi
if [ -z "$JWEBSERVER" ]; then
    log "skipped: HTTP download (no jwebserver in this JDK)"
else
    "$JWEBSERVER" -b 127.0.0.1 -p "$PORT" -d "$REL" >"$WORK/server.txt" 2>&1 &
    SERVER_PID=$!
    i=0
    until curl -fsS -o /dev/null "http://127.0.0.1:$PORT/latest/download/SHA256SUMS" 2>/dev/null; do
        i=$((i + 1))
        if [ "$i" -gt 50 ] || ! kill -0 "$SERVER_PID" 2>/dev/null; then
            cat "$WORK/server.txt" >&2
            fail "the local release server did not start on port $PORT"
        fi
        sleep 0.2
    done
    for tool in curl wget; do
        if command -v "$tool" >/dev/null 2>&1; then
            E="$WORK/http $tool/applogger"
            STEP=$((STEP + 1))
            HOME="$WORK/home" APPLOGGER_DOWNLOADER=$tool sh "$INSTALLER" --base-url "http://127.0.0.1:$PORT" \
                --dir "$E" --bin-dir "$WORK/http $tool/bin" >"$WORK/last-output.txt" 2>&1 \
                || fail "step $STEP: HTTP install with $tool"
            installed "$E" "$WORK/http $tool/bin"
            expect_output "is not HTTPS"
            STEP=$((STEP + 1))
            HOME="$WORK/home" APPLOGGER_DOWNLOADER=$tool sh "$INSTALLER" --base-url "http://127.0.0.1:$PORT" \
                --dir "$E" --bin-dir "$WORK/http $tool/bin" --version 9.9.9 >"$WORK/last-output.txt" 2>&1 \
                && fail "step $STEP: a release that does not exist was installed with $tool"
            expect_output "could not download"
            log "ok: HTTP download with $tool, and a 404 is an error"
        fi
    done
fi

# ---------------------------------------------------------------- 10. the installed command can install the agent skill
env -i HOME="$WORK/home" PATH=/usr/bin:/bin "$A_BIN/applogger" skill install --dir "$WORK/skills" >/dev/null \
    || fail "applogger skill install failed"
grep -q '^name: app-logger$' "$WORK/skills/app-logger/SKILL.md" || fail "the agent skill was not written"
log "ok: applogger skill install"

# ---------------------------------------------------------------- 11. 'applogger upgrade' replaces the install it runs from
# A mirror that offers the same archive as a newer release.
UP="$WORK/upgrade mirror"
UP_NAME="applogger-9.9.9${NAME#applogger-"$VERSION"}"
mkdir -p "$UP/download/v9.9.9" "$UP/latest/download"
cp "$ARCHIVE" "$UP/download/v9.9.9/$UP_NAME.tar.gz"
echo "$SUM  $UP_NAME.tar.gz" >"$UP/download/v9.9.9/SHA256SUMS"
cp "$UP/download/v9.9.9/SHA256SUMS" "$UP/latest/download/SHA256SUMS"
touch "$A/lib/left-over-from-before-the-upgrade"
# Earlier steps may have left a link in the default place; the upgrade must not touch it.
DEFAULT_LINK_BEFORE=$(readlink "$WORK/home/.local/bin/applogger" 2>/dev/null || echo none)

STEP=$((STEP + 1))
env -i HOME="$WORK/home" PATH=/usr/bin:/bin "$A_BIN/applogger" upgrade --check --base-url "$REL" \
    >"$WORK/last-output.txt" 2>&1 || fail "step $STEP: upgrade --check failed"
expect_output "App Logger $VERSION is up to date."

STEP=$((STEP + 1))
env -i HOME="$WORK/home" PATH=/usr/bin:/bin "$A_BIN/applogger" upgrade --check --base-url "$UP" \
    >"$WORK/last-output.txt" 2>&1 || fail "step $STEP: upgrade --check failed"
expect_output "App Logger 9.9.9 is available (installed: $VERSION)."
[ -e "$A/lib/left-over-from-before-the-upgrade" ] || fail "upgrade --check changed the install"

STEP=$((STEP + 1))
env -i HOME="$WORK/home" PATH="$A_BIN:/usr/bin:/bin" "$A_BIN/applogger" upgrade --base-url "$UP" \
    >"$WORK/last-output.txt" 2>&1 || fail "step $STEP: applogger upgrade failed"
expect_output "Upgrading App Logger $VERSION to 9.9.9"
expect_output "App Logger 9.9.9 is installed. Your conf/applogger.conf was kept."
expect_output "applogger restart"
installed "$A" "$A_BIN"
grep -q 'kept.log' "$A/conf/applogger.conf" || fail "the configuration in conf/ was lost by applogger upgrade"
[ ! -e "$A/lib/left-over-from-before-the-upgrade" ] || fail "applogger upgrade did not replace the files"
DEFAULT_LINK_AFTER=$(readlink "$WORK/home/.local/bin/applogger" 2>/dev/null || echo none)
[ "$DEFAULT_LINK_BEFORE" = "$DEFAULT_LINK_AFTER" ] \
    || fail "applogger upgrade changed the default command link instead of the one on the PATH"
log "ok: applogger upgrade checks, then replaces its own install and keeps the config and the link"

log "PASSED"

#!/bin/sh
# App Logger installer for macOS and Linux. Tail any log. Any app. Any OS.
#
#   curl -fsSL https://raw.githubusercontent.com/YarlisAISolutions/app-logger/main/install.sh | sh
#
# It downloads the release archive for this machine (it bundles its own Java
# runtime), checks its SHA-256 against the release's SHA256SUMS, unpacks it and
# links the 'applogger' command. No root needed. If the link's directory is not on
# your PATH yet, one line is added to your shell's start-up file so that it is
# (--no-path-update to leave that to you). Nothing else is changed outside the
# install directory and the command link. No JAVA_HOME or other variable is needed.
#
# Options (after 'sh -s --') or environment variables:
#
#   --version X.Y.Z   APPLOGGER_VERSION       install this release (default: the latest)
#   --dir DIR         APPLOGGER_INSTALL_DIR   install directory (default: ~/.local/share/applogger)
#   --bin-dir DIR     APPLOGGER_BIN_DIR       directory for the command link (default: ~/.local/bin)
#   --base-url URL    APPLOGGER_BASE_URL      release mirror: an https URL or a local directory
#   --archive FILE                            install this already-downloaded archive (offline)
#   --no-path-update  APPLOGGER_NO_PATH_UPDATE  do not add the link's directory to your PATH
#   --no-bin-link                               do not create or replace the command link
#   --setup                                   start the guided setup when the install is done
#   --quiet                                   print errors only
#   --help
#
# Example: curl -fsSL .../install.sh | sh -s -- --version 0.1.0 --setup
# System-wide: run it as root with --dir /opt/applogger --bin-dir /usr/local/bin
#
# Needs: sh, uname, tar, mktemp, and curl or wget, and sha256sum, shasum or openssl.

set -eu

REPO="YarlisAISolutions/app-logger"
DEFAULT_BASE_URL="https://github.com/$REPO/releases"

quiet=0
tmp=""
stage=""
dir=""
previous=""

say() {
    if [ "$quiet" -eq 0 ]; then
        printf '%s\n' "$*"
    fi
}

warn() {
    printf 'applogger install: %s\n' "$*" >&2
}

die() {
    printf 'applogger install: %s\n' "$*" >&2
    exit 1
}

cleanup() {
    # An upgrade that stops between "old version moved aside" and "new version in place"
    # (Ctrl+C, a failed move) must not lose the old version: put it back, and if even
    # that fails, keep it and say where it is.
    if [ -n "$previous" ] && [ -d "$previous" ]; then
        if [ ! -e "$dir" ]; then
            if ! mv "$previous" "$dir"; then
                warn "the previous installation was kept in $previous; move it back to $dir"
                stage=""
            fi
        elif [ ! -f "$dir/lib/applogger.jar" ]; then
            # Something is at $dir but it is not a complete installation (a move that had
            # to copy was interrupted). Do not guess: keep the complete copy.
            warn "the previous installation was kept in $previous; $dir is incomplete"
            stage=""
        fi
    fi
    if [ -n "$stage" ] && [ -d "$stage" ]; then
        rm -rf "$stage" || warn "could not remove $stage"
    fi
    if [ -n "$tmp" ] && [ -d "$tmp" ]; then
        rm -rf "$tmp" || warn "could not remove $tmp"
    fi
}

usage() {
    cat <<'EOF'
App Logger installer for macOS and Linux.

Usage: install.sh [options]
  --version X.Y.Z   install this release (default: the latest)
  --dir DIR         install directory (default: ~/.local/share/applogger)
  --bin-dir DIR     directory for the 'applogger' command link (default: ~/.local/bin)
  --base-url URL    release mirror: an https URL or a local directory
  --archive FILE    install this already-downloaded archive (offline)
  --no-path-update  do not add the link's directory to your PATH (shell start-up file)
  --no-bin-link     do not create or replace the 'applogger' command link
  --setup           start the guided setup when the install is done
  --quiet           print errors only
  --help            show this help

The same settings can be given as APPLOGGER_VERSION, APPLOGGER_INSTALL_DIR,
APPLOGGER_BIN_DIR, APPLOGGER_BASE_URL and APPLOGGER_NO_PATH_UPDATE=1.
EOF
}

# startup_file: set path_file to the file a new terminal of the user's shell reads.
#
#   zsh   ~/.zshrc (or $ZDOTDIR/.zshrc)
#   bash  ~/.bashrc. On macOS, where terminals start login shells, the file bash itself
#         would read: the first that exists of ~/.bash_profile, ~/.bash_login and
#         ~/.profile, and ~/.bash_profile when there is none. Creating ~/.bash_profile
#         next to an existing ~/.bash_login would make bash stop reading the latter.
#   fish  ~/.config/fish/conf.d/applogger.fish (or under $XDG_CONFIG_HOME)
#   other ~/.profile
startup_file() {
    case ${SHELL:-} in
        */fish) path_file="${XDG_CONFIG_HOME:-$HOME/.config}/fish/conf.d/applogger.fish" ;;
        */zsh) path_file="${ZDOTDIR:-$HOME}/.zshrc" ;;
        */bash)
            if [ "$os" != macos ]; then
                path_file="$HOME/.bashrc"
            elif [ -f "$HOME/.bash_profile" ]; then
                path_file="$HOME/.bash_profile"
            elif [ -f "$HOME/.bash_login" ]; then
                path_file="$HOME/.bash_login"
            elif [ -f "$HOME/.profile" ]; then
                path_file="$HOME/.profile"
            else
                path_file="$HOME/.bash_profile"
            fi ;;
        *) path_file="$HOME/.profile" ;;
    esac
}

# update_path: make new terminals find the command by adding $bin_dir to the PATH in the
# start-up file of the user's shell (see startup_file). Sets path_added=1 when this run
# wrote the line; returns 1 when nothing was or could be done, and then the caller prints
# the line for the user to add to that same file.
update_path() {
    startup_file
    path_added=0
    # Only plain characters are ever written into a shell file.
    case $bin_dir in
        *[!A-Za-z0-9_./\ +@%,=-]*) return 1 ;;
    esac
    # Under sudo, HOME can still be the invoking user's: do not write root-owned lines there.
    if [ "$(id -u 2>/dev/null || echo 0)" = 0 ] && [ -n "${SUDO_USER:-}" ]; then
        return 1
    fi
    # "$HOME" stays symbolic, so the line survives a home directory that moves.
    case $bin_dir in
        "$HOME"/*) shown="\$HOME/${bin_dir#"$HOME"/}" ;;
        *) shown=$bin_dir ;;
    esac
    case ${SHELL:-} in
        */fish)
            if [ -f "$path_file" ] && grep -Fq "\"$shown\"" "$path_file"; then
                return 0
            fi
            mkdir -p "$(dirname "$path_file")" 2>/dev/null || return 1
            {
                printf '# Added by the App Logger installer (https://github.com/%s)\n' "$REPO"
                printf 'if not contains "%s" $PATH\n    set -gx PATH "%s" $PATH\nend\n' "$shown" "$shown"
            } 2>/dev/null >"$path_file" || return 1
            path_added=1
            return 0 ;;
    esac
    line="export PATH=\"$shown:\$PATH\""
    if [ -f "$path_file" ] && grep -Fq "$line" "$path_file"; then
        return 0
    fi
    {
        printf '\n# Added by the App Logger installer (https://github.com/%s)\n' "$REPO"
        printf '%s\n' "$line"
    } 2>/dev/null >>"$path_file" || return 1
    path_added=1
    return 0
}

have() {
    command -v "$1" >/dev/null 2>&1
}

# canonical PATH: an absolute path without '.', '..' or symbolic links in the part that
# exists; what does not exist yet is appended as given. Two spellings of one directory
# must not look like two directories to the checks and moves below.
canonical() {
    existing=$(absolute "$1")
    rest=""
    while [ ! -d "$existing" ]; do
        rest="/$(basename "$existing")$rest"
        existing=$(dirname "$existing")
    done
    existing=$(cd "$existing" && pwd -P)
    case "$rest/" in
        */../* | */./*) die "cannot work with the path '$1': write it without '.' and '..'" ;;
    esac
    printf '%s%s\n' "${existing%/}" "$rest"
}

# absolute PATH: print an absolute form of PATH (which need not exist yet)
absolute() {
    case $1 in
        /*) printf '%s\n' "$1" ;;
        *) printf '%s/%s\n' "$(pwd)" "$1" ;;
    esac
}

detect_os() {
    case $(uname -s) in
        Linux) printf 'linux\n' ;;
        Darwin) printf 'macos\n' ;;
        MINGW* | MSYS* | CYGWIN*)
            die "this is Windows: use the PowerShell installer instead:
  irm https://raw.githubusercontent.com/$REPO/main/install.ps1 | iex" ;;
        *)
            die "no bundled build for $(uname -s). With Java 17 or newer you can run the plain JAR:
  https://github.com/$REPO#install" ;;
    esac
}

detect_arch() {
    machine=$(uname -m)
    case $machine in
        x86_64 | amd64)
            # A shell running under Rosetta reports x86_64 on Apple silicon.
            if [ "$1" = macos ] && [ "$(sysctl -n hw.optional.arm64 2>/dev/null || true)" = 1 ]; then
                printf 'arm64\n'
            else
                printf 'x64\n'
            fi ;;
        aarch64 | arm64) printf 'arm64\n' ;;
        *)
            die "no bundled build for the $machine processor. With Java 17 or newer you can run the plain JAR:
  https://github.com/$REPO#install" ;;
    esac
}

# The bundled Java runtime is built for glibc.
refuse_musl() {
    if [ -e /etc/alpine-release ] || { have ldd && ldd --version 2>&1 | grep -qi musl; }; then
        die "this system uses musl libc (Alpine); the bundled Java runtime needs glibc.
  Install Java 17 or newer (apk add openjdk17-jre-headless) and run the plain JAR:
  https://github.com/$REPO#install"
    fi
}

# fetch SOURCE DEST: SOURCE is an http(s) URL, a file:// URL or a local path
fetch() {
    case $1 in
        https://*)
            case $downloader in
                # --no-insecure: a 'insecure' line in ~/.curlrc must not switch certificate
                # checks off here. The rest of ~/.curlrc (a proxy, a CA bundle) still applies.
                curl) curl --fail --silent --show-error --location --retry 2 --no-insecure \
                    --proto '=https' --proto-redir '=https' -o "$2" "$1" ;;
                wget) wget -q -O "$2" "$1" ;;
            esac ;;
        http://*)
            case $downloader in
                curl) curl --fail --silent --show-error --location --retry 2 -o "$2" "$1" ;;
                wget) wget -q -O "$2" "$1" ;;
            esac ;;
        file://*) cp -- "${1#file://}" "$2" ;;
        *) cp -- "$1" "$2" ;;
    esac
}

sha256_of() {
    if have sha256sum; then
        sha256sum "$1" | awk '{ print $1 }'
    elif have shasum; then
        shasum -a 256 "$1" | awk '{ print $1 }'
    elif have openssl; then
        openssl dgst -sha256 -r "$1" | awk '{ print $1 }'
    else
        die "need sha256sum, shasum or openssl to verify the download"
    fi
}

# The 'case' lines reject every other character first, line breaks included: grep works
# line by line and would accept a value whose first line alone looks right.
is_sha256() {
    case $1 in
        *[!0-9A-Fa-f]*) return 1 ;;
    esac
    printf '%s' "$1" | grep -Eq '^[0-9A-Fa-f]{64}$'
}

is_version() {
    case $1 in
        *[!0-9A-Za-z.+-]*) return 1 ;;
    esac
    printf '%s' "$1" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+([.+-][0-9A-Za-z.+-]*)?$'
}

lower() {
    printf '%s' "$1" | tr 'ABCDEF' 'abcdef'
}

main() {
    version=${APPLOGGER_VERSION:-}
    dir=${APPLOGGER_INSTALL_DIR:-}
    bin_dir=${APPLOGGER_BIN_DIR:-}
    base_url=${APPLOGGER_BASE_URL:-}
    archive=""
    setup=0
    path_update=1
    make_link=1
    case ${APPLOGGER_NO_PATH_UPDATE:-} in
        "" | 0 | false | no | off) ;;
        *) path_update=0 ;;
    esac

    while [ $# -gt 0 ]; do
        case $1 in
            --version | --dir | --bin-dir | --base-url | --archive)
                [ $# -ge 2 ] || die "option $1 needs a value"
                case $1 in
                    --version) version=$2 ;;
                    --dir) dir=$2 ;;
                    --bin-dir) bin_dir=$2 ;;
                    --base-url) base_url=$2 ;;
                    --archive) archive=$2 ;;
                esac
                shift 2 ;;
            --version=*) version=${1#*=}; shift ;;
            --dir=*) dir=${1#*=}; shift ;;
            --bin-dir=*) bin_dir=${1#*=}; shift ;;
            --base-url=*) base_url=${1#*=}; shift ;;
            --archive=*) archive=${1#*=}; shift ;;
            --setup) setup=1; shift ;;
            --no-path-update) path_update=0; shift ;;
            --no-bin-link) make_link=0; shift ;;
            --quiet) quiet=1; shift ;;
            --help | -h) usage; exit 0 ;;
            *) die "unknown option '$1' (try --help)" ;;
        esac
    done

    [ -n "${HOME:-}" ] || die "HOME is not set"
    version=${version#v}
    if [ -n "$version" ] && ! is_version "$version"; then
        die "'$version' is not a version like 0.1.0"
    fi
    [ -n "$dir" ] || dir="$HOME/.local/share/applogger"
    [ -n "$bin_dir" ] || bin_dir="$HOME/.local/bin"
    for tool in uname tar mktemp awk grep tr dirname basename; do
        have "$tool" || die "'$tool' is needed but was not found"
    done
    dir=$(canonical "$dir")
    home=$(canonical "$HOME")
    # The link directory keeps the spelling it was given: that is how it appears in PATH.
    bin_dir=$(absolute "$bin_dir")
    bin_dir=${bin_dir%/}
    case $dir in
        "" | / | "$home")
            die "refusing to install into '$dir': choose a directory of its own" ;;
    esac
    if [ -n "$archive" ]; then
        # an absolute name can never be taken for an option, an assignment or a remote host
        archive=$(absolute "$archive")
    fi
    base_url=${base_url:-$DEFAULT_BASE_URL}
    base_url=${base_url%/}

    os=$(detect_os)
    arch=$(detect_arch "$os")
    if [ "$os" = linux ]; then
        refuse_musl
    fi

    # The directory must be free, or hold an earlier App Logger.
    upgrade=0
    if [ -e "$dir" ] || [ -h "$dir" ]; then
        [ -d "$dir" ] || die "$dir exists and is not a directory"
        if [ -f "$dir/lib/applogger.jar" ]; then
            upgrade=1
        elif [ -n "$(ls -A "$dir" 2>/dev/null)" ]; then
            die "$dir exists and is not an App Logger installation; choose another --dir"
        fi
    fi

    umask 022
    tmp=$(mktemp -d "${TMPDIR:-/tmp}/applogger-install.XXXXXX")
    trap cleanup EXIT
    trap 'exit 129' HUP
    trap 'exit 130' INT
    trap 'exit 143' TERM

    if [ -n "$archive" ]; then
        # ---- offline: an archive that is already here
        [ -f "$archive" ] || die "archive not found: $archive"
        file=$archive
        if [ -f "$archive.sha256" ]; then
            expected=$(awk 'NR == 1 { print $1 }' "$archive.sha256")
            is_sha256 "$expected" || die "$archive.sha256 does not hold a SHA-256 checksum"
            actual=$(sha256_of "$archive")
            [ "$(lower "$actual")" = "$(lower "$expected")" ] \
                || die "checksum mismatch for $archive
  expected $expected
  actual   $actual"
            say "Checksum verified against $(basename "$archive").sha256"
        else
            warn "no $(basename "$archive").sha256 next to the archive: installing it unverified"
        fi
    else
        # ---- download: read SHA256SUMS first; it names the archive and so the version
        downloader=${APPLOGGER_DOWNLOADER:-}
        case $base_url in
            http://* | https://*)
                if [ -z "$downloader" ]; then
                    if have curl; then
                        downloader=curl
                    elif have wget; then
                        downloader=wget
                    else
                        die "curl or wget is needed to download App Logger"
                    fi
                fi
                case $downloader in
                    curl | wget) have "$downloader" || die "'$downloader' was not found" ;;
                    *) die "APPLOGGER_DOWNLOADER must be curl or wget" ;;
                esac ;;
        esac
        case $base_url in
            http://*) warn "$base_url is not HTTPS: the download is not protected in transit" ;;
        esac

        if [ -n "$version" ]; then
            sums_url="$base_url/download/v$version/SHA256SUMS"
        else
            sums_url="$base_url/latest/download/SHA256SUMS"
        fi
        fetch "$sums_url" "$tmp/SHA256SUMS" || die "could not download $sums_url
  Is there a release${version:+ $version}? See https://github.com/$REPO/releases"

        suffix="-$os-$arch.tar.gz"
        line=$(awk -v suffix="$suffix" '
            NF >= 2 {
                name = $2
                sub(/^\*/, "", name)
                tail = substr(name, length(name) - length(suffix) + 1)
                if (index(name, "applogger-") == 1 && length(name) > length(suffix) && tail == suffix) {
                    print $1 " " name
                    exit
                }
            }' "$tmp/SHA256SUMS")
        [ -n "$line" ] || die "this release has no build for $os-$arch (looked for *$suffix in SHA256SUMS)"
        expected=${line%% *}
        asset=${line#* }
        is_sha256 "$expected" || die "SHA256SUMS holds a malformed checksum for $asset"
        found=${asset#applogger-}
        found=${found%"$suffix"}
        # The name comes from a downloaded file: accept only what a release name can be.
        is_version "$found" || die "SHA256SUMS names an unexpected file: $asset"
        if [ -n "$version" ] && [ "$found" != "$version" ]; then
            die "asked for version $version but SHA256SUMS lists $found"
        fi
        version=$found

        file="$tmp/$asset"
        say "Downloading App Logger $version for $os-$arch ..."
        fetch "$base_url/download/v$version/$asset" "$file" \
            || die "could not download $base_url/download/v$version/$asset"
        actual=$(sha256_of "$file")
        [ "$(lower "$actual")" = "$(lower "$expected")" ] \
            || die "checksum mismatch for $asset: the download is damaged or was changed
  expected $expected
  actual   $actual"
        say "Checksum verified (SHA-256)."
    fi

    # ---- unpack next to the install directory, so the final move is a rename
    parent=$(dirname "$dir")
    mkdir -p "$parent"
    stage=$(mktemp -d "$parent/.applogger-install.XXXXXX")
    tar -xzf "$file" -C "$stage" || die "could not unpack $file"
    top=$(ls -A "$stage")
    case $top in
        applogger-*) ;;
        *) die "unexpected archive layout (found: $top)" ;;
    esac
    new="$stage/$top"
    if [ ! -f "$new/lib/applogger.jar" ] || [ ! -f "$new/bin/applogger" ]; then
        die "unexpected archive layout: $top has no bin/applogger and lib/applogger.jar"
    fi

    # ---- it must run here before it replaces anything
    if ! banner=$("$new/bin/applogger" version 2>"$tmp/version-error.txt"); then
        die "the downloaded App Logger does not run on this machine:
$(cat "$tmp/version-error.txt")"
    fi
    installed=$(printf '%s\n' "$banner" | awk '/^App Logger / { print $3; exit }')
    installed=${installed:-$version}

    # ---- the command link: settle it before anything is replaced
    link="$bin_dir/applogger"
    if [ "$make_link" -eq 1 ]; then
        linked=1
        mkdir -p "$bin_dir" || die "could not create $bin_dir"
        if [ -h "$link" ]; then
            # Replace only a link to an App Logger launcher (an earlier install); a link to
            # anything else is somebody else's.
            case $(readlink "$link" 2>/dev/null || true) in
                */bin/applogger) ;;
                *) linked=0 ;;
            esac
        elif [ -e "$link" ]; then
            linked=0
        fi
    else
        linked=0
    fi

    # ---- put it in place
    if [ "$upgrade" -eq 1 ]; then
        # A configuration kept in the install directory survives the upgrade.
        if [ -f "$dir/conf/applogger.conf" ] && [ ! -e "$new/conf/applogger.conf" ]; then
            mkdir -p "$new/conf"
            cp -p "$dir/conf/applogger.conf" "$new/conf/applogger.conf"
        fi
        previous="$stage/previous"
        mv "$dir" "$previous"
        # If this move fails, cleanup() puts the previous version back.
        mv "$new" "$dir" || die "could not move the new version into $dir; the previous version is kept"
    else
        if [ -d "$dir" ]; then
            rmdir "$dir"
        fi
        mv "$new" "$dir"
    fi
    # Clean up now: with --setup this shell is replaced below and the exit trap never runs.
    cleanup
    stage=""
    tmp=""

    if [ "$linked" -eq 1 ]; then
        # remove first: 'ln -sf' onto a link to a directory would create the link inside it
        rm -f "$link"
        if ! ln -s "$dir/bin/applogger" "$link"; then
            warn "could not create the command link $link"
            linked=0
        fi
    elif [ "$make_link" -eq 1 ]; then
        warn "$link exists and is not a link made by this installer; left as it is"
    fi

    command_name=applogger
    on_path=0
    case ":${PATH:-}:" in
        *":$bin_dir:"*) on_path=1 ;;
    esac
    if [ "$linked" -eq 0 ]; then
        command_name="$dir/bin/applogger"
    elif [ "$on_path" -eq 0 ]; then
        command_name="$link"
    fi

    say ""
    if [ "$upgrade" -eq 1 ]; then
        say "App Logger $installed is installed (replaced the previous version)."
    else
        say "App Logger $installed is installed."
    fi
    say ""
    if [ "$linked" -eq 1 ]; then
        say "  Command  $link"
    else
        say "  Command  $dir/bin/applogger"
    fi
    say "  Files    $dir"
    if [ "$linked" -eq 1 ] && [ "$on_path" -eq 0 ]; then
        case ${SHELL:-} in
            */fish) now="set -gx PATH \"$bin_dir\" \$PATH" ;;
            *) now="export PATH=\"$bin_dir:\$PATH\"" ;;
        esac
        say ""
        if [ "$path_update" -eq 1 ] && update_path; then
            if [ "$path_added" -eq 1 ]; then
                say "  Added $bin_dir to your PATH in $path_file"
            else
                say "  $bin_dir is already added to your PATH in $path_file"
            fi
            say "  New terminals can run 'applogger'. This terminal cannot be changed from here;"
            say "  to use the short name in it too, run:"
            say ""
            say "    $now"
        else
            # the same file the installer would have changed
            startup_file
            say "  $bin_dir is not on your PATH. To type just 'applogger', add this line to $path_file"
            say "  and open a new terminal:"
            say ""
            say "    $now"
        fi
    fi
    if [ "$upgrade" -eq 1 ]; then
        say ""
        say "  If App Logger runs as a service, restart it to use the new version:"
        say "    $command_name service restart"
    fi
    say ""
    say "Next steps"
    say "  1. Guided setup: asks which log files to tail, the port and how to run it"
    say "       $command_name setup"
    say "  2. Or try it now on one file, then open http://127.0.0.1:8765/"
    say "       $command_name run --file /path/to/your.log"
    say "  3. Using an AI coding agent? Teach it App Logger"
    say "       $command_name skill install"
    say ""
    say "  Help: $command_name help     Docs: https://github.com/$REPO"

    if [ "$setup" -eq 1 ]; then
        # Standard input is the pipe from curl; the wizard needs the terminal.
        if (exec </dev/tty) 2>/dev/null; then
            say ""
            exec "$dir/bin/applogger" setup </dev/tty
        else
            warn "--setup needs a terminal; run '$command_name setup' yourself"
        fi
    fi
}

# Everything above only defines functions: nothing runs until the whole script has
# arrived, so a download cut short cannot run half an installer.
main "$@"

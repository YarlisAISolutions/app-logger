/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.cli;

/**
 * The annotated example configuration written by {@code applogger init}.
 *
 * <p>Must stay identical to {@code src/dist/conf/applogger.conf.example};
 * {@code ExampleConfigTest} compares the two.
 */
final class ExampleConfig {

    private ExampleConfig() {
    }

    /** The example text with {@code \n} line endings. */
    static String text() {
        return TEXT;
    }

    private static final String TEXT = """
# =============================================================================
#  App Logger configuration  -  Tail any log. Any app. Any OS.
# =============================================================================
#
#  Copy this file to "applogger.conf", edit the [source:...] sections, then:
#
#      applogger check     validate the file and show which log files it finds
#      applogger run       start serving (dashboard at http://127.0.0.1:8765/)
#
#  Syntax
#  ------
#  * "key = value" lines inside [sections]. Keys are case-insensitive.
#  * Lines starting with # or ; are comments. There are NO inline comments:
#    a # after a value is part of the value.
#  * Values are taken literally: no quotes, no escapes. Backslashes in Windows
#    paths are fine as they are (C:\\logs\\app.log).
#  * ${NAME} is replaced by environment variable NAME (or Java system property
#    NAME). ${NAME:-fallback} uses "fallback" when NAME is unset or empty.
#    $$ is a literal $.
#  * A path starting with ~/ or ~\\ is relative to your home directory. Other
#    relative paths are relative to the directory of this file.
#  * An empty value means "use the default".
#  * Durations: 500ms, 30s, 2m, 1h, 1d (a bare number means seconds).
#  * Sizes: 4096, 64KB, 16MB, 1GB (powers of 1024).
#  * Unknown sections or keys are errors, so typos never go unnoticed.

# -----------------------------------------------------------------------------
[server]
# -----------------------------------------------------------------------------
# Address to listen on. 127.0.0.1 = this machine only (the safe default).
# Use 0.0.0.0 (or ::) to accept connections from other machines; that
# requires a token below, or allow-anonymous = true.
host = 127.0.0.1

# TCP port.
port = 8765

# Shared secret for the API (at least 8 characters). Clients send it as
#   Authorization: Bearer <token>    or    X-AppLogger-Token: <token>
# Keep it out of this file by reading it from the environment:
#   token = ${APPLOGGER_TOKEN}
token =

# Allow a non-loopback host without a token. Only on a trusted network.
allow-anonymous = false

# Serve the web dashboard at http://<host>:<port>/
dashboard = true

# Send Access-Control-Allow-Origin with this value (for another web app that
# calls the API from the browser). Empty = no CORS. Requires a token: without
# one, any website could read the logs through a visitor's browser.
cors-origin =

# -----------------------------------------------------------------------------
[defaults]
# -----------------------------------------------------------------------------
# Every source inherits these values unless it sets its own.

# How many of the last lines to keep per file (1-10000).
lines = 200

# How often each source is re-read (200ms-24h).
interval = 2m

# Character set of the log files (UTF-8, ISO-8859-1, windows-1252, UTF-16LE...).
charset = UTF-8

# Longer lines are cut and end with an ellipsis (64-1048576 characters).
max-line-length = 8192

# Never read more than this many bytes from the end of one file per scan.
max-scan-bytes = 16MB

# When a path is a glob that matches several files:
#   newest = tail only the most recently modified file
#   all    = tail the newest max-files files, newest first
match = newest
max-files = 10

# Tail a log file even when it is a symbolic link. Off by default: whoever can
# write to the log directory could otherwise replace app.log with a link to any
# file App Logger can read (for example /etc/shadow when it runs as root).
# With "false", a literal path that is a link is reported as an error and glob
# matches that are links are skipped. Directories in the path itself may be
# links either way; links to directories below a glob's base are never entered.
# Turn it on per source only for links you control (e.g. current.log -> app-2026-12-09.log).
follow-symlinks = false

# -----------------------------------------------------------------------------
[log]
# -----------------------------------------------------------------------------
# App Logger's own diagnostic log (not the logs it tails).

# debug, info, warn or error
level = info

# Write to this file as well as stderr. Empty = stderr only.
#   file = ~/.local/state/applogger/applogger.log
file =

# Rotate the file at this size and keep this many old files.
max-size = 5MB
keep = 3

# =============================================================================
#  Sources: one [source:<name>] section per log. The name appears in URLs:
#  http://127.0.0.1:8765/api/v1/sources/<name>
#  Names: letters, digits, '.', '_' and '-' (1-64 characters).
# =============================================================================

# --- Tomcat on Linux ---------------------------------------------------------
# Tomcat writes one catalina file per day (catalina.2026-12-09.log). The glob
# picks the newest automatically, so rotation needs no extra setup.
# CATALINA_BASE comes from the environment, with /opt/tomcat as the fallback.
[source:tomcat]
label = Tomcat (catalina)
path = ${CATALINA_BASE:-/opt/tomcat}/logs/catalina.*.log
lines = 500
interval = 1m
match = newest

# --- Application on Windows (path with spaces and backslashes) ----------------
# Written exactly as Windows Explorer shows it: no quotes, no doubled backslashes.
# On other operating systems this file simply does not exist and the source is
# reported as "missing" - harmless.
[source:orders-service]
label = Orders service (Windows)
path = C:\\Program Files\\Acme Orders\\logs\\orders.log
charset = windows-1252
interval = 30s

# --- Several files, only the interesting lines -------------------------------
# All rolled access logs under any sub-directory of /var/log/nginx, the 3 newest,
# keeping only server errors and timeouts but not health checks.
# include/exclude are Java regular expressions searched anywhere in the line;
# exclude is applied after include.
[source:nginx-errors]
label = nginx 5xx and timeouts
path = /var/log/nginx/**/access*.log
match = all
max-files = 3
lines = 100
# (The leading " is part of the regex: it matches the end of the quoted request.)
include = " 5\\d\\d |timed out|upstream
exclude = /healthz|/ready
""";
}

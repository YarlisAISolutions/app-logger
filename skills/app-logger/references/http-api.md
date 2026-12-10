# HTTP API reference

Base URL: `http://<host>:<port>` (default `http://127.0.0.1:8765`). Only `GET` and
`HEAD` are accepted. Request bodies are ignored. Nothing in the API can change a
file or choose a path on disk: clients pick a configured source by name.

## Routes

| Route | Token needed | Returns |
|---|---|---|
| `GET /` | no | Dashboard (HTML). 404 when `dashboard = false`. |
| `GET /api/v1/health` | no | `{"status":"UP","version":"…"}` |
| `GET /api/v1/info` | yes | Version, uptime, Java, OS, config file, source count |
| `GET /api/v1/sources` | yes | `{"sources":[…]}`: a summary of every source |
| `GET /api/v1/sources/{name}` | yes | One source with its files and lines (JSON) |
| `GET /api/v1/sources/{name}/text` | yes | The same lines as `text/plain` |

"Token needed" applies only when a token is configured.

## Query parameters (the two source routes)

| Parameter | Meaning |
|---|---|
| `lines=<n>` | Only the last n lines per file (1 up to the configured `lines`). |
| `q=<text>` | Only lines containing the text. Case-insensitive substring, not a regex, at most 200 characters. Applied before `lines`. |
| `refresh=true` | Scan now before answering. Rate-limited to about once a second per source. |
| `format=text` | On the JSON route: answer as plain text. |

An invalid value is `400`.

## Authentication

When `[server] token` is set, send it in a header:

```sh
curl -s -H "Authorization: Bearer $APPLOGGER_TOKEN" http://127.0.0.1:8765/api/v1/sources
curl -s -H "X-AppLogger-Token: $APPLOGGER_TOKEN"   http://127.0.0.1:8765/api/v1/sources
```

The token is never accepted in the query string.

Without a token, App Logger only answers direct local requests:

- the `Host` header must be `localhost`, `127.0.0.1`, `[::1]` or the configured
  loopback `host`; anything else is `403`;
- a request carrying a proxy header (`Forwarded`, `X-Forwarded-For`,
  `X-Forwarded-Host`, `X-Real-IP`) is `403`. Behind a reverse proxy, set a token.

## Shapes

Summary (each item of `/api/v1/sources`):

```json
{ "name": "tomcat", "label": "Tomcat (catalina)",
  "path": "/opt/tomcat/logs/catalina.*.log",
  "status": "ok", "error": null,
  "scannedAt": "2026-12-09T23:40:00.120Z", "nextScanAt": "2026-12-09T23:41:00.120Z",
  "scanDurationMs": 3, "intervalMs": 60000, "linesRequested": 500,
  "fileCount": 1, "lineCount": 500 }
```

`/api/v1/sources/{name}` adds:

```json
"files": [ {
  "file": "/opt/tomcat/logs/catalina.2026-12-09.log",
  "size": 123456, "modifiedAt": "2026-12-09T23:39:58Z",
  "lineCount": 500, "truncated": false, "error": null,
  "lines": [ "oldest line", "…", "newest line" ]
} ]
```

Lines are ordered oldest to newest. Timestamps are ISO-8601 UTC.

`status` values: `ok`; `pending` (not scanned yet); `missing` (no file matches the
path); `error` (see `error`). On the JSON route a `missing` or `error` source still
answers `200` with an empty `files` array. On the text route: `pending` is `503`
with `Retry-After: 1`, `missing` is `404`, `error` is `500`.

Plain text: lines joined with `\n`. With several files each block starts with
`==> <file> <==`, like `tail`. Control characters in log lines are replaced, so
log content cannot send terminal escape sequences.

## Errors

`{"error":"<code>","message":"<text>"}` with:

| Status | Code | Typical cause |
|---|---|---|
| 400 | `bad_request` | Invalid `lines`, `q` or path |
| 401 | `unauthorized` | Token missing or wrong |
| 403 | `forbidden` | No token configured and the request is not a direct local one |
| 404 | `not_found` | Unknown source or route |
| 405 | `method_not_allowed` | Anything other than `GET`/`HEAD` |
| 500 | `internal_error` | Unexpected failure |

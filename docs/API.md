# HTTP API reference

App Logger serves a small, read-only HTTP API. Everything the dashboard shows comes
from these routes, so anything the dashboard does, a script can do too.

All examples were captured from App Logger 0.1.0 with `curl`. Long JSON is re-indented
for reading; the server sends compact JSON.

## Contents

- [Basics](#basics)
- [Authentication](#authentication)
- [Routes](#routes)
- [Query parameters](#query-parameters)
- [JSON fields](#json-fields)
- [Text format](#text-format)
- [Status codes and errors](#status-codes-and-errors)
- [Headers](#headers)
- [CORS](#cors)
- [Requests the JDK rejects](#requests-the-jdk-rejects)
- [Clients](#clients)

## Basics

| Item | Value |
|---|---|
| Base URL | `http://<host>:<port>`, default `http://127.0.0.1:8765` |
| Protocol | Plain HTTP/1.1. For TLS put a reverse proxy in front. |
| Methods | `GET` and `HEAD`. `OPTIONS` only when `cors-origin` is set. Anything else: 405. |
| Versioning | All API routes start with `/api/v1/`. |
| Encoding | UTF-8. JSON is `application/json; charset=utf-8`; text is `text/plain; charset=utf-8`. |
| Timestamps | ISO-8601 in UTC, as produced by Java's `Instant.toString()`, e.g. `2026-12-10T00:43:04.746981767Z`. |
| Caching | Every response App Logger generates carries `Cache-Control: no-store`. |
| Limits | A request must be fully received within 10 s and a response read within 60 s; idle keep-alive connections close after 10 s; at most 512 open connections; 32 worker threads. Request bodies are never read. |
| Freshness | Data is the latest scan snapshot. Use `refresh=true` to scan first. |

`HEAD` returns the same status and headers as `GET` (including `Content-Length`) without a body.

## Authentication

When `[server] token` is set, every route except `/api/v1/health`, the dashboard page
and its assets requires the token in one of two headers:

```text
Authorization: Bearer <token>
X-AppLogger-Token: <token>
```

- The comparison runs in constant time.
- A token in the query string (`?token=…`) is **not** accepted.
- A missing or wrong token gives `401` with `WWW-Authenticate: Bearer realm="App Logger"`.

When no token is set, the API is open to anyone who can connect, including every local
user and process. That is why App Logger refuses to listen on a non-loopback address
without a token unless `allow-anonymous = true`.

**Proxy guard.** When no token is set, a request that carries any of the headers
`Forwarded`, `X-Forwarded-For`, `X-Forwarded-Host` or `X-Real-IP` gets `403`. Behind a
reverse proxy every client would look like a local one, so anonymous access is only
for direct local clients:

```text
$ curl -s -H 'X-Forwarded-For: 10.0.0.5' http://127.0.0.1:8765/api/v1/health
{"error":"forbidden","message":"anonymous access is only for direct local clients; set [server] token to use App Logger behind a proxy"}
```

Behind any proxy, set a token and have the client (or the proxy) send it. You may also
authenticate users at the proxy, but keep the App Logger token.

**Host header check.** When App Logger listens on a loopback address **and** no token
is set, every request (including `/api/v1/health` and the dashboard) must carry a
`Host` header naming `localhost`, `127.0.0.1` or `[::1]`, with or without a port.
If `[server] host` is set to another loopback address (for example `127.0.0.2`), that
exact address is accepted too, and the 403 message then lists it as well. Anything
else gets `403`. This stops a malicious web page from reaching your local App
Logger through DNS rebinding. With a token configured, the check is off.

```text
$ curl -s -H 'Host: evil.example.com' http://127.0.0.1:8765/api/v1/health
{"error":"forbidden","message":"Host header must be localhost, 127.0.0.1 or [::1]"}
```

## Routes

| Method and path | Token | Response |
|---|---|---|
| `GET /api/v1/health` | no | Liveness and version |
| `GET /api/v1/info` | yes | Server details |
| `GET /api/v1/sources` | yes | Summaries of all sources, in configuration order |
| `GET /api/v1/sources/{name}` | yes | Full snapshot of one source (JSON) |
| `GET /api/v1/sources/{name}/text` | yes | Lines of one source (plain text) |
| `GET /` and `GET /index.html` | no | Dashboard HTML; 404 when `dashboard = false` |
| `GET /assets/{file}` | no | Dashboard asset; `{file}` must match `[A-Za-z0-9._-]+`; 404 when `dashboard = false` |
| `GET /favicon.ico` | no | `302` to `/assets/favicon.svg` |

`{name}` is a configured source name. It is looked up in the configuration and never
used to build a file path. An unknown or invalid name gives 404.

### GET /api/v1/health

Always available, never needs a token. Use it for load-balancer and container health checks.

```sh
curl -s http://127.0.0.1:8765/api/v1/health
```
```json
{"status":"UP","version":"0.1.0"}
```

### GET /api/v1/info

```sh
curl -s http://127.0.0.1:8765/api/v1/info
```
```json
{
  "name": "App Logger",
  "version": "0.1.0",
  "startedAt": "2026-12-10T00:43:04.678724985Z",
  "uptimeSeconds": 2,
  "java": "21.0.13.1 (Ubuntu)",
  "os": "Linux 6.18.44-fc-v1478 (x64)",
  "pid": 18483,
  "configFile": null,
  "sourceCount": 1,
  "authRequired": false
}
```

| Field | Type | Meaning |
|---|---|---|
| `name` | string | Always `App Logger` |
| `version` | string | App Logger version |
| `startedAt` | timestamp | When the HTTP server was created |
| `uptimeSeconds` | integer | Seconds since `startedAt` |
| `java` | string | Java version and vendor |
| `os` | string | OS name, version and architecture |
| `pid` | integer | Process id |
| `configFile` | string or null | Absolute path of the config file; `null` in ad-hoc mode |
| `sourceCount` | integer | Number of configured sources |
| `authRequired` | boolean | Whether a token is configured |

### GET /api/v1/sources

```sh
curl -s http://127.0.0.1:8765/api/v1/sources
```
```json
{
  "sources": [
    {
      "name": "app",
      "label": "app",
      "path": "/var/log/myapp/app.log",
      "status": "ok",
      "error": null,
      "scannedAt": "2026-12-10T00:43:04.746981767Z",
      "nextScanAt": "2026-12-10T00:43:34.756511937Z",
      "scanDurationMs": 9,
      "intervalMs": 30000,
      "linesRequested": 100,
      "fileCount": 1,
      "lineCount": 100
    }
  ]
}
```

This route takes no query parameters. The summary has no lines; fetch a source for those.

### GET /api/v1/sources/{name}

```sh
curl -s "http://127.0.0.1:8765/api/v1/sources/app?lines=2"
```
```json
{
  "name": "app",
  "label": "app",
  "path": "/var/log/myapp/app.log",
  "status": "ok",
  "error": null,
  "scannedAt": "2026-12-10T00:43:04.746981767Z",
  "nextScanAt": "2026-12-10T00:43:34.756511937Z",
  "scanDurationMs": 9,
  "intervalMs": 30000,
  "linesRequested": 2,
  "fileCount": 1,
  "lineCount": 2,
  "files": [
    {
      "file": "/var/log/myapp/app.log",
      "size": 147875,
      "modifiedAt": "2026-12-10T00:43:04.543960252Z",
      "lineCount": 2,
      "truncated": false,
      "error": null,
      "lines": [
        "2026-12-09 15:00:00.200 INFO  4127 --- [nio-8080-exec-1] c.acme.orders.OrderController : GET /api/orders/1200 -> 200 in 50ms",
        "2026-12-09 15:00:04.211 ERROR 4127 --- [nio-8080-exec-3] c.acme.orders.OrderController : payment declined for order 1201"
      ]
    }
  ]
}
```

A source that is `missing` or `error` still answers `200` on this route, with an empty
`files` array:

```json
{"name":"later","label":"later","path":"logs/later-*.log","status":"missing","error":null,
 "scannedAt":"2026-12-10T00:40:52.553162753Z","nextScanAt":"2026-12-10T00:40:57.553581784Z",
 "scanDurationMs":0,"intervalMs":5000,"linesRequested":200,"fileCount":0,"lineCount":0,"files":[]}
```

```json
{"name":"dir","label":"dir","path":"logs/adir","status":"error",
 "error":"not a regular file: /srv/app/logs/adir",
 "scannedAt":"2026-12-10T00:40:52.541728841Z","nextScanAt":"2026-12-10T00:40:57.541811281Z",
 "scanDurationMs":0,"intervalMs":5000,"linesRequested":200,"fileCount":0,"lineCount":0,"files":[]}
```

### GET /api/v1/sources/{name}/text

```sh
curl -s "http://127.0.0.1:8765/api/v1/sources/app/text?lines=3"
```
```text
2026-12-09 14:59:57.199 WARN  4127 --- [nio-8080-exec-8] c.acme.orders.OrderController : slow query (2199 ms): select * from orders
2026-12-09 15:00:00.200 INFO  4127 --- [nio-8080-exec-1] c.acme.orders.OrderController : GET /api/orders/1200 -> 200 in 50ms
2026-12-09 15:00:04.211 ERROR 4127 --- [nio-8080-exec-3] c.acme.orders.OrderController : payment declined for order 1201
```

`/api/v1/sources/{name}?format=text` returns exactly the same.

## Query parameters

The two source routes (`/api/v1/sources/{name}` and `…/text`) accept:

| Parameter | Values | Default | Meaning |
|---|---|---|---|
| `lines` | 1 … the source's configured `lines` | all lines in the snapshot | Return only the last *n* lines of each file. |
| `q` | up to 200 characters (Unicode code points) | none | Keep only lines that contain this text, case-insensitive. A plain substring, not a regex. |
| `refresh` | boolean (`true`, `false`, `yes`, `no`, `on`, `off`, `1`, `0`) | `false` | Scan the source now, then answer. |
| `format` | `json` or `text` | `json` | On the JSON route, `text` gives the text response. |

Rules:

- `q` and `lines` filter **the snapshot**, which holds at most the configured `lines`
  per file. `q` does not search the whole file. To search further back, configure a
  source with `include` and a larger `lines`.
- `q` is applied first, then `lines`: `?q=slow+query&lines=3` returns the last 3 lines
  that contain "slow query".
- `refresh=true` scans before answering. If a scan of that source is already running,
  the request waits up to 3 seconds for that scan's result instead of starting another;
  at most 4 requests wait per source and further ones get the current snapshot at once,
  so a blocked source cannot tie up the server. Forced scans are limited to one per
  source per second, counted
  from the end of the previous forced scan; within that second the current snapshot is
  returned. It does not change the regular schedule.
- Each parameter may appear once. Unknown parameters are ignored.
- Invalid values give `400`.

```text
$ curl -s "http://127.0.0.1:8765/api/v1/sources/app/text?q=slow+query&lines=3"
2026-12-09 14:59:21.187 WARN  4127 --- [nio-8080-exec-4] c.acme.orders.OrderController : slow query (2187 ms): select * from orders
2026-12-09 14:59:39.193 WARN  4127 --- [nio-8080-exec-2] c.acme.orders.OrderController : slow query (2193 ms): select * from orders
2026-12-09 14:59:57.199 WARN  4127 --- [nio-8080-exec-8] c.acme.orders.OrderController : slow query (2199 ms): select * from orders
```

Parameter errors (all `400`, real messages):

| Request | Body |
|---|---|
| `?lines=101` on a source with `lines = 100` | `{"error":"bad_request","message":"lines: 101 is out of range (1 to 100)"}` |
| `?lines=abc` | `{"error":"bad_request","message":"lines: 'abc' is not a whole number"}` |
| `?refresh=maybe` | `{"error":"bad_request","message":"refresh: 'maybe' is not a boolean (use true or false)"}` |
| `?format=xml` | `{"error":"bad_request","message":"format: must be 'json' or 'text'"}` |
| `?lines=1&lines=2` | `{"error":"bad_request","message":"parameter 'lines' given more than once"}` |
| `?q=` + 201 characters | `{"error":"bad_request","message":"q: at most 200 characters"}` |

## JSON fields

### Source summary

Returned by `/api/v1/sources` (one per source) and as the top level of a full snapshot.

| Field | Type | Meaning |
|---|---|---|
| `name` | string | Source name from `[source:<name>]` |
| `label` | string | Display name (`label`, else the name) |
| `path` | string | The configured path or glob, after `${…}` and `~` expansion |
| `status` | string | `pending` (not scanned yet), `ok`, `missing` (no file matches) or `error` (every file failed) |
| `error` | string or null | Error message when `status` is `error` |
| `scannedAt` | timestamp or null | When the last scan started; `null` while `pending` |
| `nextScanAt` | timestamp or null | When the next scheduled scan is due |
| `scanDurationMs` | integer | Duration of the last scan |
| `intervalMs` | integer | Configured `interval` in milliseconds |
| `linesRequested` | integer | Configured `lines`, or the `lines` query parameter when given |
| `fileCount` | integer | Number of files read |
| `lineCount` | integer | Total lines over all files. In `/sources` it is unfiltered; in a full snapshot it counts the lines actually returned after `q` and `lines`. |

### File entry

Each element of `files` in a full snapshot, newest file first.

| Field | Type | Meaning |
|---|---|---|
| `file` | string | Absolute path of the file read |
| `size` | integer or null | File size in bytes when read |
| `modifiedAt` | timestamp or null | Last-modified time |
| `lineCount` | integer | Number of lines in `lines` |
| `truncated` | boolean | `true` when `max-scan-bytes` was reached before `lines` lines were found |
| `error` | string or null | Read error for this file (for example `permission denied: /var/log/secure`); the source can still be `ok` if another file was read |
| `lines` | array of strings | The lines, oldest first, without line terminators |

Strings are JSON-escaped: control characters become `\u00XX`, and invalid surrogate
pairs are replaced with U+FFFD. Treat line content as untrusted text.

## Text format

`/api/v1/sources/{name}/text` (or `?format=text`):

- Lines joined with `\n`, with a final `\n`.
- One file: just the lines.
- Several files (`match = all`): each block starts with `==> <file> <==`, blocks are
  separated by a blank line, newest file first.
- A file with a read error contributes a line `[error: <message>]`.
- Control characters (U+0000–U+001F except TAB, U+007F, U+0080–U+009F) in lines, file
  names and messages are replaced with U+FFFD (`�`), so a log line cannot send escape
  sequences to the terminal that prints it. The JSON routes keep the original characters,
  escaped (`\u001b`). `applogger tail` applies the same replacement.

```text
$ printf 'ansi \033[31mred\033[0m and bell\007 end\n' >> esc.log
$ curl -s http://127.0.0.1:8765/api/v1/sources/esc/text
ansi �[31mred�[0m and bell� end
```

```json
"lines":["ansi \u001b[31mred\u001b[0m and bell\u0007 end"]
```

```text
==> /var/log/workers/worker-3.log <==
worker-3 line 3
worker-3 line 4

==> /var/log/workers/worker-2.log <==
worker-2 line 3
worker-2 line 4
```

When the source is not `ok`, the text route answers with a one-line plain-text message
and a matching status code:

| Source status | Code | Body |
|---|---|---|
| `pending` | `503` with `Retry-After: 1` | `source 'app' has not been scanned yet` |
| `missing` | `404` | `source 'later': no file matches logs/later-*.log` |
| `error` | `500` | `source 'dir': not a regular file: /srv/app/logs/adir` |

## Status codes and errors

API errors are JSON:

```json
{"error":"<code>","message":"<human-readable text>"}
```

| Status | `error` | When |
|---|---|---|
| 200 | | Success |
| 204 | | `OPTIONS` preflight (only with `cors-origin`) |
| 302 | | `/favicon.ico` |
| 400 | `bad_request` | Invalid query parameter, or a path containing `..`, `\`, `%2e`, `%2f`, `%5c`, `%00` or NUL (`"Invalid path"`) |
| 401 | `unauthorized` | Token missing or wrong |
| 403 | `forbidden` | No token configured and the Host header check failed (`Host header must be localhost, 127.0.0.1 or [::1]`), or a proxy header was present (`anonymous access is only for direct local clients; …`) |
| 404 | `not_found` | Unknown route, source or asset; dashboard disabled |
| 405 | `method_not_allowed` | Method other than `GET`, `HEAD` (or `OPTIONS` with CORS). Carries `Allow: GET, HEAD`. |
| 500 | `internal_error` | Unexpected failure (logged by App Logger) |
| 503 | | Text route of a source that has not been scanned yet |

Examples:

```text
$ curl -s http://127.0.0.1:8765/api/v1/sources/nope
{"error":"not_found","message":"No such source: nope"}

$ curl -s -X POST http://127.0.0.1:8765/api/v1/health
{"error":"method_not_allowed","message":"Method POST is not allowed"}

$ curl -s http://127.0.0.1:8765/api/v1/sources        # token configured, none sent
{"error":"unauthorized","message":"A valid token is required (Authorization: Bearer <token>)"}
```

## Headers

Every response App Logger generates:

| Header | Value |
|---|---|
| `Cache-Control` | `no-store` |
| `X-Content-Type-Options` | `nosniff` |
| `Referrer-Policy` | `no-referrer` |

Dashboard HTML additionally:

| Header | Value |
|---|---|
| `Content-Security-Policy` | `default-src 'self'; frame-ancestors 'none'` |

```text
$ curl -sI http://127.0.0.1:8765/
HTTP/1.1 200 OK
Referrer-policy: no-referrer
Content-security-policy: default-src 'self'; frame-ancestors 'none'
Content-type: text/html; charset=utf-8
X-content-type-options: nosniff
Cache-control: no-store
```

## CORS

Browsers block a page on another origin from reading the API unless the server allows
it. Set `[server] cors-origin` to the exact origin of the calling web application:

```ini
[server]
token = ${APPLOGGER_TOKEN}
cors-origin = https://ops.example.com
```

Then every response carries `Access-Control-Allow-Origin: https://ops.example.com` and
`Vary: Origin`, and preflight requests are answered:

```text
$ curl -si -X OPTIONS -H 'Origin: https://ops.example.com' http://127.0.0.1:8765/api/v1/sources
HTTP/1.1 204 No Content
Access-control-allow-headers: Authorization, X-AppLogger-Token
Access-control-max-age: 600
Access-control-allow-methods: GET, HEAD, OPTIONS
Access-control-allow-origin: https://ops.example.com
Vary: Origin
```

Only one origin can be configured. `cors-origin` requires a `token` (a configuration
error otherwise), and the browser application must send it. Without `cors-origin`,
`OPTIONS` gets 405.

## Requests the JDK rejects

A few malformed requests are rejected by the JDK's HTTP server before App Logger's
handler runs. They get the JDK's own plain page, without App Logger's JSON format or
security headers:

```text
HTTP/1.1 400 Bad Request
Content-Length: 40
Content-Type: text/html
Connection: close

<h1>400 Bad Request</h1>Bad request line
```

A client that does not finish sending its request within 10 s is disconnected without
a response.

## Clients

The examples read the last 50 lines of source `app` with a token from the environment
variable `APPLOGGER_TOKEN`. Drop the header when no token is configured.

### curl

```sh
curl -fsS -H "Authorization: Bearer $APPLOGGER_TOKEN" \
  "http://127.0.0.1:8765/api/v1/sources/app/text?lines=50"
```

Only errors from the last scan, forced fresh:

```sh
curl -fsS -H "Authorization: Bearer $APPLOGGER_TOKEN" \
  "http://127.0.0.1:8765/api/v1/sources/app/text?q=error&refresh=true"
```

### PowerShell

```powershell
$headers = @{ Authorization = "Bearer $env:APPLOGGER_TOKEN" }
$snap = Invoke-RestMethod -Uri 'http://127.0.0.1:8765/api/v1/sources/app?lines=50' -Headers $headers
$snap.status
$snap.files[0].lines
```

Plain text:

```powershell
Invoke-RestMethod -Uri 'http://127.0.0.1:8765/api/v1/sources/app/text?lines=50' -Headers $headers
```

### Java (`java.net.http.HttpClient`, Java 11+)

```java
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

public class TailApp {
    public static void main(String[] args) throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:8765/api/v1/sources/app/text?lines=50"))
                .header("Authorization", "Bearer " + System.getenv("APPLOGGER_TOKEN"))
                .GET()
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("HTTP " + response.statusCode() + ": " + response.body());
        }
        System.out.print(response.body());
    }
}
```

`HttpClient` sets the `Host` header from the URI, so `127.0.0.1` passes the Host check.

### Python (standard library only)

```python
import json
import os
import urllib.request

req = urllib.request.Request(
    "http://127.0.0.1:8765/api/v1/sources/app?lines=50",
    headers={"Authorization": "Bearer " + os.environ.get("APPLOGGER_TOKEN", "")},
)
with urllib.request.urlopen(req, timeout=10) as resp:
    snap = json.load(resp)

print(snap["status"])
for f in snap["files"]:
    print("==>", f["file"])
    for line in f["lines"]:
        print(line)
```

`urlopen` raises `urllib.error.HTTPError` for 4xx and 5xx; its `read()` returns the JSON
error body.

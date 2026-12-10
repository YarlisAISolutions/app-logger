# Troubleshooting

Start with these three commands; they answer most questions:

```sh
applogger version                          # is it installed, which Java and OS
applogger check --config <file>            # is the config valid, what does each source resolve to
curl -s http://127.0.0.1:8765/api/v1/sources   # what does the running server see
```

| Symptom | Cause | Fix |
|---|---|---|
| `applogger: command not found` | Not installed, or its directory is not on `PATH` | Run the installer; use the full path it printed, or open a new terminal. |
| `configuration error` with a line number, exit code 2 | Unknown key, duplicate, bad value | Fix that line. Remember: no inline comments, no quotes. |
| Source status `missing` | No file matches `path` | Run `applogger check`; check the path, the glob and that the account can list the directory. Relative paths resolve against the config file's directory. |
| Source status `error: permission denied` | The account running App Logger cannot read the file | Grant read access, or run the service as an account that has it. |
| Source status `error` mentioning a symbolic link | The file is a symlink and `follow-symlinks` is `false` | Point `path` at the real file, or set `follow-symlinks = true` for that source if the link is trusted. |
| Fewer lines than expected | `include`/`exclude` filter, or `max-scan-bytes` reached | Check the filters; raise `max-scan-bytes` for files with very long lines. |
| `the port is already in use` | Another process, often another App Logger | Pick another `port`, or stop the other instance (`applogger service status`). |
| `401 unauthorized` | Token missing or wrong | Send `Authorization: Bearer <token>`; the token is not accepted in the URL. |
| `403 Host header must be …` | No token and the request used another host name | Use `127.0.0.1` or `localhost`, or set a token. |
| `403 anonymous access is only for direct local clients` | No token and the request came through a proxy | Set `[server] token` and send it from the proxy or client. |
| Refuses to start: non-loopback host without a token | `host` is not loopback and no `token` | Set a token. Do not use `allow-anonymous = true` unless the user insists. |
| Text route answers `503` | Source is `pending`: first scan not finished | Retry in a second, or add `refresh=true`. |
| `scan timed out` / `previous scan is still blocked` | Reading the file hung (network share, FIFO) | Check the storage; the source recovers by itself when the read returns. |
| Service installs but is not running | See `applogger service status` and the log path it prints | Often the config path was relative, or a system service cannot read a file in a user's home. |
| System service install refused: files not root-owned | Install directory or config can be changed by a non-root user | Reinstall as root into a root-owned directory; fix ownership. Avoid `--force`. |
| Non-ASCII characters show as `?` or wrong letters | Wrong `charset` for that file | Set `charset` on the source, for example `windows-1252` or `UTF-16`. |
| Out of memory | Very large `lines` × `max-line-length` | Lower `lines` or `max-scan-bytes`, or set `APPLOGGER_JAVA_OPTS=-Xmx512m`. |

Exit codes: `0` success, `1` runtime failure, `2` usage or configuration error.
`applogger service status`: `0` running, `3` stopped, `4` not installed.

More detail: <https://github.com/YarlisAISolutions/app-logger/blob/main/docs/TROUBLESHOOTING.md>

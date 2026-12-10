<#
.SYNOPSIS
    Smoke test of a built App Logger distribution (Windows).

.DESCRIPTION
    Copies the distribution to a directory whose path contains a space, then runs
    bin\applogger.bat with no JAVA_HOME and a PATH without any java, so only the
    bundled runtime can be used. Checks `version`, `check`, and a real `run`:
    health, the last N lines of a source, pick-up of an appended line, the
    dashboard, 404 handling, and that the port is released after the process is
    stopped. Compatible with Windows PowerShell 5.1 and PowerShell 7.

    Environment: SMOKE_PORT (default 18766); APPLOGGER_DIAG_DIR - if set, the app
    output is copied there on failure.

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File ci\smoke.ps1 -DistDir out\dist\applogger-0.1.0-windows-x64
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string] $DistDir
)

Set-StrictMode -Version 2.0
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # Invoke-WebRequest progress bars are very slow in 5.1

if (-not (Test-Path -LiteralPath $DistDir -PathType Container)) {
    Write-Error "usage: smoke.ps1 -DistDir <dist-dir> ('$DistDir' is not a directory)"
    exit 2
}

$dist = (Resolve-Path -LiteralPath $DistDir).ProviderPath
$name = Split-Path -Leaf $dist
# applogger-<version>-<os>-<arch>; the version itself may contain '-'.
$version = $name -replace '^applogger-(.*)-[^-]+-[^-]+$', '$1'
$port = if ($env:SMOKE_PORT) { [int] $env:SMOKE_PORT } else { 18766 }
$base = "http://127.0.0.1:$port"

$work = Join-Path ([IO.Path]::GetTempPath()) ("applogger smoke " + [Guid]::NewGuid().ToString('N').Substring(0, 8))
$app = Join-Path $work 'App Logger'
$appOut = Join-Path $work 'app-stdout.txt'
$appErr = Join-Path $work 'app-stderr.txt'
$bat = Join-Path $app 'bin\applogger.bat'
$script:proc = $null

function Log([string] $message) { Write-Host "[smoke] $message" }

function Stop-App {
    if ($script:proc -and -not $script:proc.HasExited) {
        # The .bat runs in cmd.exe; java.exe is its child, so stop the whole tree.
        & taskkill.exe /PID $script:proc.Id /T /F 2>&1 | Out-Null
        $script:proc.WaitForExit(10000) | Out-Null
    }
}

function Fail([string] $message) {
    Write-Host "[smoke] FAILED: $message" -ForegroundColor Red
    Stop-App
    foreach ($file in @($appOut, $appErr)) {
        if (Test-Path -LiteralPath $file) {
            Write-Host "----- $(Split-Path -Leaf $file) -----"
            Get-Content -LiteralPath $file | ForEach-Object { Write-Host $_ }
            if ($env:APPLOGGER_DIAG_DIR) {
                New-Item -ItemType Directory -Force -Path $env:APPLOGGER_DIAG_DIR | Out-Null
                Copy-Item -LiteralPath $file -Destination (Join-Path $env:APPLOGGER_DIAG_DIR ("smoke-" + (Split-Path -Leaf $file)))
            }
        }
    }
    exit 1
}

# Returns @{ Status = <int>; Body = <string>; ContentType = <string> }; never throws on HTTP errors.
function Fetch([string] $path) {
    try {
        $r = Invoke-WebRequest -Uri ($base + $path) -UseBasicParsing -TimeoutSec 5
        $content = $r.Content
        if ($content -is [byte[]]) { $content = [Text.Encoding]::UTF8.GetString($content) }
        return @{ Status = [int] $r.StatusCode; Body = [string] $content; ContentType = [string] $r.Headers['Content-Type'] }
    } catch {
        $response = $null
        if ($_.Exception.PSObject.Properties['Response']) { $response = $_.Exception.Response }
        if ($response) { return @{ Status = [int] $response.StatusCode; Body = ''; ContentType = '' } }
        return @{ Status = 0; Body = ''; ContentType = '' }
    }
}

function Test-PortOpen {
    $client = New-Object Net.Sockets.TcpClient
    try {
        $client.Connect('127.0.0.1', $port)
        return $true
    } catch {
        return $false
    } finally {
        $client.Close()
    }
}

# Polls until $path returns exactly $expected, for at most $seconds.
function Wait-ForText([int] $seconds, [string] $path, [string] $expected) {
    $deadline = (Get-Date).AddSeconds($seconds)
    $last = ''
    while ((Get-Date) -lt $deadline) {
        $r = Fetch $path
        if ($r.Status -eq 200 -and $r.Body -ceq $expected) { return $null }
        $last = "HTTP $($r.Status): $($r.Body)"
        if ($script:proc.HasExited) { Fail 'the app exited unexpectedly' }
        Start-Sleep -Milliseconds 250
    }
    return $last
}

$savedPath = $env:PATH
$savedJavaHome = $env:JAVA_HOME
try {
    # --- 1. copy the distribution to a path with a space -------------------------
    New-Item -ItemType Directory -Force -Path $work | Out-Null
    Copy-Item -LiteralPath $dist -Destination $app -Recurse
    Log "distribution copied to '$app'"

    # --- 2. no system Java: no JAVA_HOME, PATH with system directories only -------
    $env:JAVA_HOME = $null
    Remove-Item Env:JAVA_HOME -ErrorAction SilentlyContinue
    $env:PATH = "$env:SystemRoot\System32;$env:SystemRoot;$env:SystemRoot\System32\WindowsPowerShell\v1.0"
    if (Get-Command java.exe -ErrorAction SilentlyContinue) { Fail "the minimal PATH still contains a java.exe" }
    if (-not (Test-Path -LiteralPath (Join-Path $app 'runtime\bin\java.exe'))) { Fail 'runtime\bin\java.exe is missing' }

    $out = @(& $bat version)
    if ($LASTEXITCODE -ne 0) { Fail "'applogger version' exited with $LASTEXITCODE" }
    $first = if ($out.Count -gt 0) { [string] $out[0] } else { '' }
    if ($first -ne "App Logger $version") { Fail "'applogger version' printed '$first', expected 'App Logger $version'" }
    Log "version OK ($first, bundled runtime, no system Java)"

    # --- 3. a real run -----------------------------------------------------------
    $logDir = Join-Path $work 'logs dir'
    $confDir = Join-Path $work 'conf dir'
    New-Item -ItemType Directory -Force -Path $logDir, $confDir | Out-Null
    $log = Join-Path $logDir 'smoke app.log'
    $conf = Join-Path $confDir 'applogger.conf'
    $utf8 = New-Object Text.UTF8Encoding($false)
    $lines = 1..10 | ForEach-Object { 'smoke line {0:D2}' -f $_ }
    [IO.File]::WriteAllText($log, (($lines -join "`n") + "`n"), $utf8)
    $confText = "# App Logger smoke test`n[server]`nport = $port`n`n[source:smoke]`npath = $log`ninterval = 1s`nlines = 5`n"
    [IO.File]::WriteAllText($conf, $confText, $utf8)

    $checkOut = @(& $bat check --config $conf)
    if ($LASTEXITCODE -ne 0) {
        $checkOut | ForEach-Object { Write-Host $_ }
        Fail "'applogger check' exited with $LASTEXITCODE"
    }
    Log 'check OK'

    if (Test-PortOpen) { Fail "something is already listening on port $port" }

    # Start-Process does not quote arguments in 5.1: quote the path ourselves.
    $script:proc = Start-Process -FilePath $bat -ArgumentList @('run', '--config', "`"$conf`"") `
        -RedirectStandardOutput $appOut -RedirectStandardError $appErr -NoNewWindow -PassThru
    Log "started 'applogger run' (pid $($script:proc.Id))"

    $deadline = (Get-Date).AddSeconds(30)
    $health = $null
    while ((Get-Date) -lt $deadline) {
        if ($script:proc.HasExited) { Fail 'the app exited before it became healthy' }
        $health = Fetch '/api/v1/health'
        if ($health.Status -eq 200) { break }
        Start-Sleep -Milliseconds 500
    }
    if (-not $health -or $health.Status -ne 200) { Fail '/api/v1/health did not answer 200 within 30 s' }
    if ($health.Body -notmatch '"UP"') { Fail "health body is not UP: $($health.Body)" }
    Log 'health OK'

    $expected = ((6..10 | ForEach-Object { 'smoke line {0:D2}' -f $_ }) -join "`n") + "`n"
    $got = Wait-ForText 10 '/api/v1/sources/smoke/text' $expected
    if ($null -ne $got) { Fail "/api/v1/sources/smoke/text did not return the last 5 lines; got: $got" }
    Log 'last 5 lines OK'

    [IO.File]::AppendAllText($log, "smoke line 11`n", $utf8)
    $expected = ((7..11 | ForEach-Object { 'smoke line {0:D2}' -f $_ }) -join "`n") + "`n"
    $got = Wait-ForText 5 '/api/v1/sources/smoke/text' $expected
    if ($null -ne $got) { Fail "the appended line did not show up within 5 s; got: $got" }
    Log 'appended line picked up'

    $r = Fetch '/'
    if ($r.Status -ne 200) { Fail "GET / returned $($r.Status)" }
    if ($r.ContentType -notmatch '^text/html') { Fail "GET / is not text/html ($($r.ContentType))" }
    if ($r.Body -notmatch '(?i)<html') { Fail 'GET / does not look like HTML' }
    Log 'dashboard OK'

    $r = Fetch '/api/v1/sources/nope'
    if ($r.Status -ne 404) { Fail "GET /api/v1/sources/nope returned $($r.Status), expected 404" }
    Log 'unknown source -> 404 OK'

    # --- 4. stop and check the port is released -----------------------------------
    Stop-App
    if (-not $script:proc.HasExited) { Fail 'the app did not stop within 10 s' }
    $released = $false
    for ($i = 0; $i -lt 40; $i++) {
        if (-not (Test-PortOpen)) { $released = $true; break }
        Start-Sleep -Milliseconds 250
    }
    if (-not $released) { Fail "port $port is still open after the app stopped" }
    Log "stopped, port $port released"

    Log "PASSED ($name)"
} finally {
    Stop-App
    $env:PATH = $savedPath
    if ($savedJavaHome) { $env:JAVA_HOME = $savedJavaHome }
    Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue
}
exit 0

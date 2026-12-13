# Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
# Licensed under the Apache License, Version 2.0. See the LICENSE file.
#
# End-to-end test of `applogger service` on a real Windows machine: install, serve,
# tail, status, stop, start, restart, uninstall. Windows PowerShell 5.1 compatible.
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File ci\e2e-service.ps1 `
#       -DistDir <dir> -Scope <user|system> [-Mode auto|native|task]
#
#   -DistDir  unpacked release directory (contains bin\applogger.bat)
#   -Scope    user (Task Scheduler at logon) or system (needs an elevated prompt)
#   -Mode     auto (default), native (Windows service, system scope) or task
#
# Exit code 0 = pass.

param(
    [Parameter(Mandatory = $true)] [string] $DistDir,
    [Parameter(Mandatory = $true)] [ValidateSet('user', 'system')] [string] $Scope,
    [ValidateSet('auto', 'native', 'task')] [string] $Mode = 'auto'
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$Name = 'e2e'
$Port = 18765
$Base = "http://127.0.0.1:$Port"
$App = Join-Path (Resolve-Path -LiteralPath $DistDir).Path 'bin\applogger.bat'
if (-not (Test-Path -LiteralPath $App)) {
    Write-Host "launcher not found: $App"
    exit 2
}
$ServiceName = "AppLogger-$Name"
$TaskName = "\AppLogger\$Name"
# Helper programs by absolute path (never from the current folder).
$Sc = Join-Path $env:SystemRoot 'System32\sc.exe'
$Schtasks = Join-Path $env:SystemRoot 'System32\schtasks.exe'
$Netstat = Join-Path $env:SystemRoot 'System32\netstat.exe'
if ($Scope -eq 'system') {
    $ServiceLog = Join-Path $env:ProgramData "AppLogger\logs\$Name.log"
} else {
    $ServiceLog = Join-Path $env:LOCALAPPDATA "AppLogger\logs\$Name.log"
}

function Log([string] $Message) {
    Write-Host ""
    Write-Host ("[e2e {0}] {1}" -f (Get-Date).ToUniversalTime().ToString('HH:mm:ss'), $Message)
}

# Runs `applogger service <args> --scope <scope> --name e2e --mode <mode>`; returns
# @{ Code = <exit code>; Output = <text> } and echoes the output.
function Invoke-Service([string[]] $Arguments) {
    $all = @('service') + $Arguments + @('--scope', $Scope, '--name', $Name, '--mode', $Mode)
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'   # the launcher writes notes to stderr
    try {
        $output = & $App @all 2>&1 | ForEach-Object { "$_" }
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previous
    }
    $text = ($output | Out-String).TrimEnd()
    if ($text) { Write-Host $text }
    return @{ Code = $code; Output = $text }
}

function Get-Health {
    try {
        $response = Invoke-WebRequest -UseBasicParsing -TimeoutSec 3 -Uri "$Base/api/v1/health"
        return $response.Content
    } catch {
        return $null
    }
}

function Test-HealthUp {
    $content = Get-Health
    return ($null -ne $content) -and ($content -match '"status"\s*:\s*"UP"')
}

function Wait-Up([int] $Seconds) {
    for ($i = 1; $i -le $Seconds; $i++) {
        if (Test-HealthUp) { Log "health is UP after ${i}s"; return $true }
        Start-Sleep -Seconds 1
    }
    return $false
}

function Wait-Down([int] $Seconds) {
    for ($i = 1; $i -le $Seconds; $i++) {
        if ($null -eq (Get-Health)) { Log "health is down after ${i}s"; return $true }
        Start-Sleep -Seconds 1
    }
    return $false
}

function Show-Diagnostics {
    # Native tools write to stderr; under 'Stop' PowerShell 5.1 would turn that into errors.
    $ErrorActionPreference = 'Continue'
    Write-Host ""
    Write-Host "==================== DIAGNOSTICS ===================="
    Write-Host "--- service status"
    try { Invoke-Service @('status') | Out-Null } catch { Write-Host $_ }
    Write-Host "--- health"
    Write-Host (Get-Health)
    Write-Host "--- scheduled task $TaskName"
    & $Schtasks /Query /TN $TaskName /V /FO LIST 2>&1 | ForEach-Object { Write-Host "$_" }
    & $Schtasks /Query /TN $TaskName /XML 2>&1 | ForEach-Object { Write-Host "$_" }
    try {
        Get-ScheduledTaskInfo -TaskPath '\AppLogger\' -TaskName $Name -ErrorAction Stop | Format-List | Out-String | Write-Host
    } catch { Write-Host "no task info: $_" }
    Write-Host "--- Windows service $ServiceName"
    & $Sc qc $ServiceName 8192 2>&1 | ForEach-Object { Write-Host "$_" }
    & $Sc query $ServiceName 2>&1 | ForEach-Object { Write-Host "$_" }
    & $Sc qfailure $ServiceName 8192 2>&1 | ForEach-Object { Write-Host "$_" }
    & $Sc qfailureflag $ServiceName 2>&1 | ForEach-Object { Write-Host "$_" }
    Write-Host "--- Service Control Manager events (last 15)"
    try {
        Get-WinEvent -FilterHashtable @{ LogName = 'System'; ProviderName = 'Service Control Manager' } -MaxEvents 15 -ErrorAction Stop |
            Format-Table -AutoSize -Wrap TimeCreated, Id, Message | Out-String -Width 220 | Write-Host
    } catch { Write-Host "no events: $_" }
    Write-Host "--- App Logger log $ServiceLog (last 50)"
    if (Test-Path -LiteralPath $ServiceLog) {
        Get-Content -LiteralPath $ServiceLog -Tail 50 | ForEach-Object { Write-Host $_ }
    } else {
        Write-Host "(missing)"
    }
    Write-Host "--- java processes"
    try {
        Get-CimInstance Win32_Process -Filter "Name = 'java.exe' OR Name = 'javaw.exe'" |
            ForEach-Object { Write-Host ("{0} {1}" -f $_.ProcessId, $_.CommandLine) }
    } catch { Write-Host "cannot list processes: $_" }
    Write-Host "--- listening on $Port"
    & $Netstat -ano 2>&1 | Select-String ":$Port " | ForEach-Object { Write-Host "$_" }
    Write-Host "======================================================"
}

function Fail([string] $Message) {
    Write-Host ""
    Write-Host "E2E FAILED: $Message"
    Show-Diagnostics
    throw "E2E FAILED: $Message"
}

# Runs a native tool and returns its output as one string (stderr included).
function Get-ToolOutput([string] $Program, [string[]] $Arguments) {
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        return ((& $Program @Arguments 2>&1 | ForEach-Object { "$_" }) | Out-String)
    } finally {
        $ErrorActionPreference = $previous
    }
}

function Assert-Status([int] $ExpectedCode, [string] $Word) {
    $result = Invoke-Service @('status')
    if ($result.Code -ne $ExpectedCode) {
        Fail "service status exited with $($result.Code), expected $ExpectedCode"
    }
    if ($result.Output -notmatch [regex]::Escape($Word)) {
        Fail "service status output does not mention '$Word'"
    }
}

# ---------------------------------------------------------------- work dir with a space
$Work = Join-Path ([IO.Path]::GetTempPath()) ("applogger e2e " + [Guid]::NewGuid().ToString('N').Substring(0, 8))
New-Item -ItemType Directory -Path $Work | Out-Null
$Work = (Resolve-Path -LiteralPath $Work).Path
$LogFile = Join-Path $Work 'app.log'
$Config = Join-Path $Work 'applogger.conf'
$utf8 = New-Object System.Text.UTF8Encoding($false)
[IO.File]::WriteAllText($LogFile, "line one`nline two`nline three`nline four`nline five`n", $utf8)
$configText = @(
    '[server]',
    'host = 127.0.0.1',
    "port = $Port",
    '',
    '[source:e2e]',
    "path = $LogFile",
    'lines = 50',
    'interval = 1s',
    ''
) -join "`n"
[IO.File]::WriteAllText($Config, $configText, $utf8)
Log "work dir: $Work"
Write-Host $configText

$exitCode = 1
try {
    # ------------------------------------------------------------ 1. clean slate
    Log "removing any leftover installation"
    Invoke-Service @('uninstall') | Out-Null

    # ------------------------------------------------------------ 2. install
    Log "install ($Scope scope, mode $Mode)"
    # Invoke-Service echoes the output, so warnings about unsafe folders are visible in the log.
    $result = Invoke-Service @('install', '--config', $Config)
    if ($result.Code -ne 0) { Fail "service install exited with $($result.Code)" }
    if ($Scope -eq 'system') {
        # The distribution and config live in the runner's workspace/TEMP, not under Program Files.
        if ($result.Output -notmatch 'WARNING: .* is outside Program Files') {
            Fail "system install from outside Program Files printed no WARNING"
        }
        if ($result.Output -notmatch 'Runs as:\s+LocalSystem') { Fail "install output does not say LocalSystem" }
    }

    # ------------------------------------------------------------ 2b. hardening of the registered definition
    $native = ($Scope -eq 'system') -and ($result.Output -match 'as a Windows service')
    if ($Mode -eq 'native' -and -not $native) { Fail "-Mode native did not install a Windows service" }
    if ($native) {
        Log "checking the Windows service definition"
        $qc = Get-ToolOutput $Sc @('qc', $ServiceName, '8192')
        Write-Host $qc
        $binaryLine = ($qc -split "`r?`n" | Where-Object { $_ -match 'BINARY_PATH_NAME' }) -join ''
        if ($binaryLine -notmatch 'BINARY_PATH_NAME\s*:\s*"') { Fail "binary path does not start with a quoted java.exe" }
        if ($binaryLine -notmatch ' -Xrs ') { Fail "binary path lacks -Xrs" }
        if ($binaryLine -notmatch 'run-native') { Fail "binary path lacks 'service run-native'" }
        $qfailure = Get-ToolOutput $Sc @('qfailure', $ServiceName, '8192')
        Write-Host $qfailure
        if ($qfailure -notmatch 'RESTART') { Fail "sc.exe qfailure shows no restart actions" }
        $qflag = Get-ToolOutput $Sc @('qfailureflag', $ServiceName)
        Write-Host $qflag
        if ($qflag -notmatch 'TRUE') { Fail "failure actions are not enabled for non-crash failures (failureflag)" }
    } elseif ($Scope -eq 'system') {
        Log "checking the scheduled task definition"
        $xml = Get-ToolOutput $Schtasks @('/Query', '/TN', $TaskName, '/XML')
        if ($xml -notmatch '-Xrs') { Write-Host $xml; Fail "system-scope task arguments lack -Xrs" }
        if ($xml -notmatch 'S-1-5-18') { Write-Host $xml; Fail "system-scope task does not run as SYSTEM (S-1-5-18)" }
    }

    # ------------------------------------------------------------ 3. health
    Log "waiting for $Base/api/v1/health"
    if (-not (Wait-Up 60)) { Fail "health did not report UP within 60s after install" }

    # ------------------------------------------------------------ 4. tail
    $marker = "e2e-marker-$PID-" + [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
    Log "appending marker $marker"
    [IO.File]::AppendAllText($LogFile, "$marker`n", $utf8)
    $text = ''
    for ($i = 0; $i -lt 15; $i++) {
        try {
            $text = (Invoke-WebRequest -UseBasicParsing -TimeoutSec 5 -Uri "$Base/api/v1/sources/e2e/text?refresh=true").Content
        } catch {
            $text = "request failed: $_"
        }
        if ($text -is [byte[]]) { $text = [Text.Encoding]::UTF8.GetString($text) }
        if ($text.Contains($marker)) { break }
        Start-Sleep -Seconds 1
    }
    Write-Host "--- /api/v1/sources/e2e/text"
    Write-Host $text
    if (-not $text.Contains($marker)) { Fail "marker line not served" }
    $served = $text -split "`r?`n"
    foreach ($line in @('line one', 'line two', 'line three', 'line four', 'line five')) {
        if ($served -notcontains $line) { Fail "original line '$line' not served" }
    }

    # ------------------------------------------------------------ 5. status / stop / start / restart
    Log "status (expect running)"
    Assert-Status 0 'running'

    Log "stop"
    $result = Invoke-Service @('stop')
    if ($result.Code -ne 0) { Fail "service stop exited with $($result.Code)" }
    if (-not (Wait-Down 30)) { Fail "health still answers 30s after stop" }
    Log "status (expect stopped)"
    Assert-Status 3 'stopped'

    Log "start"
    $result = Invoke-Service @('start')
    if ($result.Code -ne 0) { Fail "service start exited with $($result.Code)" }
    if (-not (Wait-Up 60)) { Fail "health did not come back within 60s after start" }

    Log "restart"
    $result = Invoke-Service @('restart')
    if ($result.Code -ne 0) { Fail "service restart exited with $($result.Code)" }
    if (-not (Wait-Up 60)) { Fail "health not UP within 60s after restart" }
    Assert-Status 0 'running'

    # ------------------------------------------------------------ 5b. start modes
    Log "install --start on-demand over the running service (expect: stopped, not started)"
    $result = Invoke-Service @('install', '--start', 'on-demand', '--config', $Config)
    if ($result.Code -ne 0) { Fail "install --start on-demand exited with $($result.Code)" }
    if (-not (Wait-Down 30)) { Fail "an on-demand service is still answering 30s after install" }
    Assert-Status 3 'stopped'
    Log "start the on-demand service"
    $result = Invoke-Service @('start')
    if ($result.Code -ne 0) { Fail "starting the on-demand service exited with $($result.Code)" }
    if (-not (Wait-Up 60)) { Fail "the on-demand service did not come up within 60s after start" }
    $result = Invoke-Service @('stop')
    if ($result.Code -ne 0) { Fail "stopping the on-demand service exited with $($result.Code)" }
    if (-not (Wait-Down 30)) { Fail "the on-demand service still answers 30s after stop" }

    $now = Get-Date
    # 'HH\:mm' with the invariant culture: a bare ':' is the culture's time separator.
    function Format-Clock([datetime]$time) { $time.ToString('HH\:mm', [cultureinfo]::InvariantCulture) }
    $inside = "$(Format-Clock $now.AddHours(-1))-$(Format-Clock $now.AddHours(2))"
    $outside = "$(Format-Clock $now.AddHours(2))-$(Format-Clock $now.AddHours(3))"
    if ($Mode -eq 'native') {
        Log "install --start scheduled with --mode native (expect: refused, exit code 2)"
        $result = Invoke-Service @('install', '--start', 'scheduled', '--window', $inside, '--config', $Config)
        if ($result.Code -ne 2) { Fail "scheduled with --mode native exited with $($result.Code), expected 2" }
        if ($result.Output -notmatch 'cannot be combined with --mode native') {
            Fail "scheduled with --mode native did not explain why"
        }
    } else {
        Log "install --start scheduled inside its window $inside (expect: running)"
        $result = Invoke-Service @('install', '--start', 'scheduled', '--window', $inside, '--days', 'daily', '--config', $Config)
        if ($result.Code -ne 0) { Fail "install --start scheduled exited with $($result.Code)" }
        if ($result.Output -notmatch 'Starts:\s+scheduled: runs') { Fail "install output does not state the schedule" }
        if (-not (Wait-Up 60)) { Fail "a scheduled service inside its window did not come up within 60s" }
        $triggers = (Get-ScheduledTask -TaskPath '\AppLogger\' -TaskName $Name).Triggers |
            ForEach-Object { $_.CimClass.CimClassName }
        Log "task triggers: $($triggers -join ', ')"
        if (-not ($triggers -match 'Weekly')) { Fail "the scheduled task has no weekly trigger" }

        Log "install --start scheduled outside its window $outside (expect: exits by itself, stays stopped)"
        $result = Invoke-Service @('install', '--window', $outside, '--config', $Config)
        if ($result.Code -ne 0) { Fail "install --window (outside) exited with $($result.Code)" }
        if (-not (Wait-Down 30)) { Fail "a scheduled service outside its window is still answering after 30s" }
        Start-Sleep -Seconds 75   # Task Scheduler would restart a failed task after one minute
        if (Test-HealthUp) { Fail "a scheduled service outside its window was started again" }
        Assert-Status 3 'stopped'
    }

    Log "install --start always again (expect: running)"
    $result = Invoke-Service @('install', '--config', $Config)
    if ($result.Code -ne 0) { Fail "install (always) exited with $($result.Code)" }
    if (-not (Wait-Up 60)) { Fail "health did not report UP within 60s after going back to always" }

    # ------------------------------------------------------------ 6. uninstall
    Log "uninstall"
    $result = Invoke-Service @('uninstall')
    if ($result.Code -ne 0) { Fail "service uninstall exited with $($result.Code)" }
    if (-not (Wait-Down 30)) { Fail "health still answers 30s after uninstall" }
    Assert-Status 4 'not installed'

    Log "PASS: service e2e (Windows, $Scope scope, mode $Mode)"
    $exitCode = 0
} catch {
    if ("$_" -notlike 'E2E FAILED:*') {
        Write-Host "E2E FAILED with an unexpected error: $_"
        Write-Host $_.ScriptStackTrace
        Show-Diagnostics
    }
    $exitCode = 1
} finally {
    Log "cleanup: uninstalling"
    try { Invoke-Service @('uninstall') | Out-Null } catch { Write-Host "cleanup uninstall failed: $_" }
    Remove-Item -LiteralPath $Work -Recurse -Force -ErrorAction SilentlyContinue
}
exit $exitCode

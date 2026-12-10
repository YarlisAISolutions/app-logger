<#
.SYNOPSIS
    End-to-end test of install.ps1 (Windows) against a release built here.

.DESCRIPTION
    Builds a copy of the GitHub release layout from the .zip next to <dist-dir>
    (latest\download\SHA256SUMS and download\v<version>\...) and installs from it:
    from a local folder, over HTTP (served by the JDK's jwebserver), piped to
    Invoke-Expression like the documented one-liner, as a script block with
    arguments, and offline from an archive. Also checks an upgrade, a pinned
    version, the user PATH, that a running App Logger is not replaced, and that a
    damaged download, a missing release or a foreign folder change nothing.

    Every install goes into a temporary folder whose path contains a space. The
    installer runs in a fresh PowerShell of the same kind as this one, so run this
    script under both Windows PowerShell 5.1 and PowerShell 7.

    Environment: INSTALL_E2E_PORT (default 18791).

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File ci\e2e-install.ps1 -DistDir out\dist\applogger-0.1.0-windows-x64
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string] $DistDir
)

Set-StrictMode -Version 2.0
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

if (-not (Test-Path -LiteralPath $DistDir -PathType Container)) {
    Write-Error "usage: e2e-install.ps1 -DistDir <dist-dir> ('$DistDir' is not a directory)"
    exit 2
}

$root = Split-Path -Parent $PSScriptRoot
$installer = Join-Path $root 'install.ps1'
$dist = (Resolve-Path -LiteralPath $DistDir).ProviderPath
$name = Split-Path -Leaf $dist
$zip = "$dist.zip"
# applogger-<version>-<os>-<arch>; the version itself may contain '-'.
$version = $name -replace '^applogger-(.*)-[^-]+-[^-]+$', '$1'
$port = if ($env:INSTALL_E2E_PORT) { [int] $env:INSTALL_E2E_PORT } else { 18791 }
$shellExe = (Get-Process -Id $PID).Path
$work = Join-Path ([IO.Path]::GetTempPath()) ("applogger install e2e " + [Guid]::NewGuid().ToString('N').Substring(0, 8))
$script:step = 0
$script:last = ''
$script:server = $null
$script:app = $null

function Log([string] $Message) { Write-Host "[install-e2e] $Message" }

function Stop-Tree($Process) {
    if ($Process -and -not $Process.HasExited) {
        & taskkill.exe /PID $Process.Id /T /F 2>&1 | Out-Null
        $Process.WaitForExit(10000) | Out-Null
    }
}

function Fail([string] $Message) {
    Write-Host "[install-e2e] FAILED: $Message" -ForegroundColor Red
    if ($script:last) {
        Write-Host '---- output of the last installer run ----'
        Write-Host $script:last
    }
    Stop-Tree $script:app
    Stop-Tree $script:server
    exit 1
}

# Runs a PowerShell of the same kind as this one with the given arguments.
# Returns the exit code; the output is kept in $script:last.
function Invoke-Shell([string[]] $Arguments) {
    $script:step++
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'   # a failing installer writes to stderr
    try {
        $output = & $shellExe @Arguments 2>&1 | ForEach-Object { "$_" }
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previous
    }
    $script:last = ($output | Out-String).TrimEnd()
    return $code
}

# install.ps1 run as a file, the way a downloaded copy is run.
function Install([int] $Expected, [string[]] $Arguments) {
    $code = Invoke-Shell (@('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $installer) + $Arguments)
    if ($Expected -eq 0 -and $code -ne 0) {
        Fail "step $($script:step): expected success, got exit code ${code}: install.ps1 $Arguments"
    }
    if ($Expected -ne 0 -and $code -eq 0) {
        Fail "step $($script:step): expected a failure, got success: install.ps1 $Arguments"
    }
}

function Expect-Output([string] $Text) {
    if (-not $script:last.Contains($Text)) {
        Fail "step $($script:step): output does not contain: $Text"
    }
}

# The launcher runs the bundled runtime and reports the version; nothing is left behind.
function Assert-Installed([string] $Dir) {
    $bat = Join-Path $Dir 'bin\applogger.bat'
    if (-not (Test-Path -LiteralPath $bat -PathType Leaf)) { Fail "step $($script:step): no bin\applogger.bat in $Dir" }
    if (-not (Test-Path -LiteralPath (Join-Path $Dir 'lib\applogger.jar'))) { Fail "step $($script:step): no lib\applogger.jar in $Dir" }
    if (-not (Test-Path -LiteralPath (Join-Path $Dir 'runtime\bin\java.exe'))) { Fail "step $($script:step): no bundled runtime in $Dir" }
    $out = & $bat version
    if ($LASTEXITCODE -ne 0) { Fail "step $($script:step): $bat version failed" }
    if (-not (@($out) -join "`n").StartsWith("App Logger $version")) { Fail "step $($script:step): unexpected version output: $out" }
    $left = @(Get-ChildItem -LiteralPath (Split-Path -Parent $Dir) -Force | Where-Object { $_.Name -like '.applogger-install-*' })
    if ($left.Count -gt 0) { Fail "step $($script:step): a staging folder was left behind: $($left[0].FullName)" }
}

function Quote([string] $Text) { return "'" + $Text.Replace("'", "''") + "'" }

try {
    if (-not (Test-Path -LiteralPath $zip -PathType Leaf)) { Fail "archive not found: $zip" }
    if (-not (Test-Path -LiteralPath $installer -PathType Leaf)) { Fail "installer not found: $installer" }
    New-Item -ItemType Directory -Path $work | Out-Null
    Log "release $version from $zip, PowerShell $($PSVersionTable.PSVersion)"

    # ---------------------------------------------------------------- a release, as GitHub lays it out
    $rel = Join-Path $work 'release mirror'
    New-Item -ItemType Directory -Path (Join-Path $rel "download\v$version") -Force | Out-Null
    New-Item -ItemType Directory -Path (Join-Path $rel 'latest\download') -Force | Out-Null
    Copy-Item -LiteralPath $zip -Destination (Join-Path $rel "download\v$version")
    $sum = (Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash.ToLowerInvariant()
    $sums = @(
        "0000000000000000000000000000000000000000000000000000000000000000  applogger-$version-linux-x64.tar.gz",
        "1111111111111111111111111111111111111111111111111111111111111111  applogger-$version.jar",
        "$sum  $name.zip"
    ) -join "`n"
    foreach ($target in @((Join-Path $rel "download\v$version\SHA256SUMS"), (Join-Path $rel 'latest\download\SHA256SUMS'))) {
        [IO.File]::WriteAllText($target, $sums + "`n", (New-Object System.Text.UTF8Encoding($false)))
    }

    # ---------------------------------------------------------------- 1. latest, from a local mirror
    $a = Join-Path $work 'install a\App Logger'
    Install 0 @('-BaseUrl', $rel, '-InstallDir', $a, '-NoPathUpdate')
    Assert-Installed $a
    Expect-Output "App Logger $version is installed."
    Expect-Output 'Checksum verified (SHA-256).'
    Expect-Output "applogger.bat`" setup"
    Log 'ok: fresh install of the latest release, checksum verified'

    # ---------------------------------------------------------------- 2. upgrade keeps a config kept in the install folder
    New-Item -ItemType Directory -Path (Join-Path $a 'conf') -Force | Out-Null
    Set-Content -LiteralPath (Join-Path $a 'conf\applogger.conf') -Value "[source:kept]`npath = C:\logs\kept.log"
    Set-Content -LiteralPath (Join-Path $a 'lib\left-over-from-the-old-version') -Value 'x'
    Install 0 @('-BaseUrl', $rel, '-InstallDir', $a, '-NoPathUpdate', '-Version', "v$version")
    Assert-Installed $a
    Expect-Output 'replaced the previous version'
    if (-not (Select-String -LiteralPath (Join-Path $a 'conf\applogger.conf') -Pattern 'kept.log' -SimpleMatch -Quiet)) {
        Fail 'the configuration in conf\ was lost by the upgrade'
    }
    if (Test-Path -LiteralPath (Join-Path $a 'lib\left-over-from-the-old-version')) { Fail 'files of the old version survived the upgrade' }
    Log 'ok: upgrade to a pinned version replaces the files and keeps conf\applogger.conf'

    # a junction to the install folder: the real folder is upgraded and the junction stays
    $junction = Join-Path $work 'link to a'
    New-Item -ItemType Junction -Path $junction -Target $a | Out-Null
    Install 0 @('-BaseUrl', $rel, '-InstallDir', $junction, '-NoPathUpdate')
    Expect-Output 'replaced the previous version'
    if ((Get-Item -LiteralPath $junction -Force).LinkType -ne 'Junction') { Fail 'the junction to the install folder was replaced by a folder' }
    Assert-Installed $a
    Assert-Installed $junction
    Log 'ok: an install folder given as a junction is upgraded in place'

    # ---------------------------------------------------------------- 3. piped to Invoke-Expression, settings from the environment
    $b = Join-Path $work 'install b\App Logger'
    $command = "`$env:APPLOGGER_BASE_URL = $(Quote $rel); `$env:APPLOGGER_INSTALL_DIR = $(Quote $b); " +
        "`$env:APPLOGGER_NO_PATH_UPDATE = '1'; Get-Content -Raw -LiteralPath $(Quote $installer) | Invoke-Expression; " +
        "if (Test-Path variable:installDir) { Write-Output 'LEAKED a variable into the session' }"
    $code = Invoke-Shell @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', $command)
    if ($code -ne 0) { Fail "step $($script:step): install piped to Invoke-Expression failed with $code" }
    Assert-Installed $b
    if ($script:last.Contains('LEAKED')) { Fail 'the installer left variables behind in the session' }
    Log 'ok: installer piped to Invoke-Expression, nothing left in the session'

    # ---------------------------------------------------------------- 4. as a script block with arguments, file:// mirror, -Quiet
    $c = Join-Path $work 'install c\App Logger'
    $fileUrl = ([System.Uri]$rel).AbsoluteUri
    $command = "& ([scriptblock]::Create((Get-Content -Raw -LiteralPath $(Quote $installer)))) -BaseUrl $(Quote $fileUrl) " +
        "-InstallDir $(Quote $c) -NoPathUpdate -Quiet"
    $code = Invoke-Shell @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', $command)
    if ($code -ne 0) { Fail "step $($script:step): install as a script block failed with $code" }
    Assert-Installed $c
    if ($script:last) { Fail "step $($script:step): -Quiet printed something: $($script:last)" }
    Log 'ok: script block with arguments, file:// mirror, -Quiet'

    # ---------------------------------------------------------------- 5. things that must change nothing
    Install 1 @('-BaseUrl', $rel, '-InstallDir', $a, '-NoPathUpdate', '-Version', '9.9.9')
    Expect-Output 'could not download'
    Assert-Installed $a

    Install 1 @('-BaseUrl', $rel, '-InstallDir', $a, '-NoPathUpdate', '-Version', '1.0;calc')
    Expect-Output 'is not a version'

    $bad = Join-Path $work 'tampered mirror'
    Copy-Item -LiteralPath $rel -Destination $bad -Recurse
    Add-Content -LiteralPath (Join-Path $bad "download\v$version\$name.zip") -Value 'tampered'
    Install 1 @('-BaseUrl', $bad, '-InstallDir', $a, '-NoPathUpdate')
    Expect-Output 'checksum mismatch'
    Assert-Installed $a
    $never = Join-Path $work 'never\App Logger'
    Install 1 @('-BaseUrl', $bad, '-InstallDir', $never, '-NoPathUpdate')
    if (Test-Path -LiteralPath $never) { Fail 'a damaged download was installed' }

    # a SHA256SUMS that tries to name a path instead of a release file
    $evil = Join-Path $work 'evil mirror'
    New-Item -ItemType Directory -Path (Join-Path $evil 'latest\download') -Force | Out-Null
    $suffix = $name.Substring("applogger-$version".Length)
    [IO.File]::WriteAllText((Join-Path $evil 'latest\download\SHA256SUMS'), "$sum  applogger-..\..\..\x$suffix.zip`n")
    Install 1 @('-BaseUrl', $evil, '-InstallDir', $never, '-NoPathUpdate')
    Expect-Output 'names an unexpected file'
    [IO.File]::WriteAllText((Join-Path $evil 'latest\download\SHA256SUMS'), "abc123  $name.zip`n")
    Install 1 @('-BaseUrl', $evil, '-InstallDir', $never, '-NoPathUpdate')
    Expect-Output 'malformed checksum'

    # a release whose program does not run here must not replace the one that does
    $broken = Join-Path $work 'broken mirror'
    $top = "applogger-9.9.9$suffix"
    $build = Join-Path $work 'broken build'
    foreach ($folder in @((Join-Path $broken 'download\v9.9.9'), (Join-Path $broken "download\v$version"),
            (Join-Path $broken 'latest\download'), (Join-Path $build "$top\bin"), (Join-Path $build "$top\lib"))) {
        New-Item -ItemType Directory -Path $folder -Force | Out-Null
    }
    Set-Content -LiteralPath (Join-Path $build "$top\bin\applogger.bat") -Value "@echo this build is broken 1>&2`r`n@exit /b 1" -Encoding Ascii
    Set-Content -LiteralPath (Join-Path $build "$top\lib\applogger.jar") -Value 'not a jar'
    $brokenZip = Join-Path $broken "download\v9.9.9\$top.zip"
    Compress-Archive -Path (Join-Path $build $top) -DestinationPath $brokenZip
    $brokenSums = (Get-FileHash -LiteralPath $brokenZip -Algorithm SHA256).Hash.ToLowerInvariant() + "  $top.zip`n"
    foreach ($target in @((Join-Path $broken 'download\v9.9.9\SHA256SUMS'), (Join-Path $broken 'latest\download\SHA256SUMS'),
            (Join-Path $broken "download\v$version\SHA256SUMS"))) {
        [IO.File]::WriteAllText($target, $brokenSums)
    }
    Install 1 @('-BaseUrl', $broken, '-InstallDir', $a, '-NoPathUpdate')
    Expect-Output 'does not run on this machine'
    Expect-Output 'this build is broken'
    Assert-Installed $a

    # a pinned version must be the version the release's SHA256SUMS lists
    Install 1 @('-BaseUrl', $broken, '-InstallDir', $a, '-NoPathUpdate', '-Version', $version)
    Expect-Output "asked for version $version but SHA256SUMS lists 9.9.9"
    Assert-Installed $a

    $foreign = Join-Path $work 'foreign\dir'
    New-Item -ItemType Directory -Path $foreign -Force | Out-Null
    Set-Content -LiteralPath (Join-Path $foreign 'notes.txt') -Value 'mine'
    Install 1 @('-BaseUrl', $rel, '-InstallDir', $foreign, '-NoPathUpdate')
    Expect-Output 'is not an App Logger installation'
    if ((Get-Content -LiteralPath (Join-Path $foreign 'notes.txt')) -ne 'mine') { Fail 'a foreign folder was touched' }

    Install 1 @('-BaseUrl', $rel, '-InstallDir', $env:USERPROFILE, '-NoPathUpdate')
    Expect-Output 'refusing to install into'
    Install 1 @('-Frobnicate')
    Expect-Output 'unknown option'
    Install 0 @('-Help')
    Expect-Output 'Usage: install.ps1'
    Log 'ok: missing release, bad version, damaged download, hostile SHA256SUMS, broken build, foreign folder: nothing changed'

    # ---------------------------------------------------------------- 6. offline, from an archive
    $d = Join-Path $work 'install d\App Logger'
    $offline = Join-Path $work 'offline.zip'
    Copy-Item -LiteralPath $zip -Destination $offline
    Install 0 @('-Archive', $offline, '-InstallDir', $d, '-NoPathUpdate')
    Assert-Installed $d
    Expect-Output 'installing it unverified'
    Set-Content -LiteralPath "$offline.sha256" -Value "$sum  offline.zip"
    Install 0 @('-Archive', $offline, '-InstallDir', $d, '-NoPathUpdate')
    Expect-Output 'Checksum verified against offline.zip.sha256'
    Set-Content -LiteralPath "$offline.sha256" -Value '3333333333333333333333333333333333333333333333333333333333333333  offline.zip'
    Install 1 @('-Archive', $offline, '-InstallDir', $d, '-NoPathUpdate')
    Expect-Output 'checksum mismatch'
    Assert-Installed $d
    Log 'ok: offline install from an archive, with and without its .sha256'

    # ---------------------------------------------------------------- 7. a running App Logger is not replaced
    $log = Join-Path $work 'busy.log'
    Set-Content -LiteralPath $log -Value 'line'
    $appPort = $port + 1
    $script:app = Start-Process -FilePath (Join-Path $d 'bin\applogger.bat') `
        -ArgumentList @('run', '--file', "`"$log`"", '--port', "$appPort") `
        -RedirectStandardOutput (Join-Path $work 'busy-out.txt') -RedirectStandardError (Join-Path $work 'busy-err.txt') `
        -NoNewWindow -PassThru
    $up = $false
    for ($i = 0; $i -lt 60 -and -not $up; $i++) {
        try {
            $up = (Invoke-WebRequest -Uri "http://127.0.0.1:$appPort/api/v1/health" -UseBasicParsing -TimeoutSec 2).StatusCode -eq 200
        } catch {
            Start-Sleep -Milliseconds 500
        }
    }
    if (-not $up) { Fail 'the App Logger used for the in-use test did not start' }
    Set-Content -LiteralPath "$offline.sha256" -Value "$sum  offline.zip"   # step 6 left a wrong checksum there
    Install 1 @('-Archive', $offline, '-InstallDir', $d, '-NoPathUpdate')
    Expect-Output 'is in use'
    try {
        $still = (Invoke-WebRequest -Uri "http://127.0.0.1:$appPort/api/v1/health" -UseBasicParsing -TimeoutSec 5).StatusCode
    } catch {
        $still = 0
    }
    if ($still -ne 200) { Fail 'the running App Logger was disturbed by the refused upgrade' }
    Stop-Tree $script:app
    $script:app = $null
    Assert-Installed $d
    Install 0 @('-Archive', $offline, '-InstallDir', $d, '-NoPathUpdate')
    Assert-Installed $d
    Log 'ok: a running App Logger is not replaced, and the upgrade works once it is stopped'

    # ---------------------------------------------------------------- 8. over HTTP, as from GitHub
    $jwebserver = $null
    if ($env:JAVA_HOME -and (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\jwebserver.exe'))) {
        $jwebserver = Join-Path $env:JAVA_HOME 'bin\jwebserver.exe'
    }
    if (-not $jwebserver) {
        Log 'skipped: HTTP download (no jwebserver in this JDK)'
    } else {
        $script:server = Start-Process -FilePath $jwebserver `
            -ArgumentList @('-b', '127.0.0.1', '-p', "$port", '-d', "`"$rel`"") `
            -RedirectStandardOutput (Join-Path $work 'server-out.txt') -RedirectStandardError (Join-Path $work 'server-err.txt') `
            -NoNewWindow -PassThru
        $up = $false
        for ($i = 0; $i -lt 60 -and -not $up; $i++) {
            try {
                $up = (Invoke-WebRequest -Uri "http://127.0.0.1:$port/latest/download/SHA256SUMS" -UseBasicParsing -TimeoutSec 2).StatusCode -eq 200
            } catch {
                Start-Sleep -Milliseconds 500
            }
        }
        if (-not $up) { Fail "the local release server did not start on port $port" }
        $e = Join-Path $work 'install http\App Logger'
        Install 0 @('-BaseUrl', "http://127.0.0.1:$port", '-InstallDir', $e, '-NoPathUpdate')
        Assert-Installed $e
        Expect-Output 'is not HTTPS'
        Install 1 @('-BaseUrl', "http://127.0.0.1:$port", '-InstallDir', $e, '-NoPathUpdate', '-Version', '9.9.9')
        Expect-Output 'could not download'
        Assert-Installed $e
        Stop-Tree $script:server
        $script:server = $null
        Log 'ok: HTTP download, and a 404 is an error'
    }

    # ---------------------------------------------------------------- 9. the user PATH (changes the registry: CI only)
    if ($env:GITHUB_ACTIONS -eq 'true') {
        $f = Join-Path $work 'install path\App Logger'
        $bin = Join-Path $f 'bin'
        $key = 'HKCU:\Environment'
        $before = (Get-Item -LiteralPath $key).GetValue('Path', '', 'DoNotExpandEnvironmentNames')
        Install 0 @('-BaseUrl', $rel, '-InstallDir', $f)
        Assert-Installed $f
        Expect-Output 'is on your user PATH'
        $after = (Get-Item -LiteralPath $key).GetValue('Path', '', 'DoNotExpandEnvironmentNames')
        if (-not (($after -split ';') -contains $bin)) { Fail "the user PATH does not contain ${bin}: $after" }
        if ($before -and -not $after.StartsWith($before.TrimEnd(';'))) { Fail "the existing user PATH was changed: '$before' became '$after'" }
        Install 0 @('-BaseUrl', $rel, '-InstallDir', $f)
        $again = (Get-Item -LiteralPath $key).GetValue('Path', '', 'DoNotExpandEnvironmentNames')
        if ($again -ne $after) { Fail 'installing again added the folder to the user PATH a second time' }
        # put the runner's PATH back
        $kind = if ($before) { (Get-Item -LiteralPath $key).GetValueKind('Path') } else { 'ExpandString' }
        Set-ItemProperty -LiteralPath $key -Name 'Path' -Value $before -Type $kind
        Log 'ok: bin folder added to the user PATH once, existing entries untouched'
    } else {
        Log 'skipped: user PATH (only changed on CI)'
    }

    # ---------------------------------------------------------------- 10. the installed command can install the agent skill
    $skills = Join-Path $work 'skills'
    & (Join-Path $a 'bin\applogger.bat') skill install --dir $skills | Out-Null
    if ($LASTEXITCODE -ne 0) { Fail 'applogger skill install failed' }
    if (-not (Select-String -LiteralPath (Join-Path $skills 'app-logger\SKILL.md') -Pattern '^name: app-logger$' -Quiet)) {
        Fail 'the agent skill was not written'
    }
    Log 'ok: applogger skill install'

    Log 'PASSED'
} finally {
    Stop-Tree $script:app
    Stop-Tree $script:server
    if (Test-Path -LiteralPath $work) {
        Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue
    }
}

# App Logger installer for Windows. Tail any log. Any app. Any OS.
#
#   irm https://raw.githubusercontent.com/YarlisAISolutions/app-logger/main/install.ps1 | iex
#
# It downloads the release archive for this machine (it bundles its own Java
# runtime), checks its SHA-256 against the release's SHA256SUMS, unpacks it and
# adds its bin folder to your user PATH. No administrator rights needed.
#
# Settings, as environment variables or as arguments:
#
#   -Version X.Y.Z    $env:APPLOGGER_VERSION         install this release (default: the latest)
#   -InstallDir DIR   $env:APPLOGGER_INSTALL_DIR     install folder (default: %LOCALAPPDATA%\Programs\AppLogger)
#   -BaseUrl URL      $env:APPLOGGER_BASE_URL        release mirror: an https URL or a local folder
#   -Archive FILE                                    install this already-downloaded .zip (offline)
#   -NoPathUpdate     $env:APPLOGGER_NO_PATH_UPDATE  do not add the bin folder to your user PATH
#   -Setup                                           start the guided setup when the install is done
#   -Quiet                                           print errors only
#   -Help
#
# With arguments, run the script as a block instead of piping it to iex:
#
#   & ([scriptblock]::Create((irm https://raw.githubusercontent.com/YarlisAISolutions/app-logger/main/install.ps1))) -Version 0.1.0 -Setup
#
# Works in Windows PowerShell 5.1 and PowerShell 7. Everything runs inside one
# script block, so nothing is left behind in your session. Piped to iex from inside
# a script that uses its own $args, those are passed on: run it as a block there.

& {
    Set-StrictMode -Version 2.0
    $ErrorActionPreference = 'Stop'
    $ProgressPreference = 'SilentlyContinue'

    $repo = 'YarlisAISolutions/app-logger'
    $defaultBaseUrl = "https://github.com/$repo/releases"
    $versionPattern = '^[0-9]+\.[0-9]+\.[0-9]+([.+-][0-9A-Za-z.+-]*)?$'

    # ---------------------------------------------------------------- arguments
    $version = $env:APPLOGGER_VERSION
    $installDir = $env:APPLOGGER_INSTALL_DIR
    $baseUrl = $env:APPLOGGER_BASE_URL
    $archive = $null
    $noPathUpdate = $env:APPLOGGER_NO_PATH_UPDATE -and (@('0', 'false', 'no', 'off') -notcontains $env:APPLOGGER_NO_PATH_UPDATE.Trim().ToLowerInvariant())
    $setup = $false
    $quiet = $false
    $help = $false

    $i = 0
    while ($i -lt $args.Count) {
        $name = [string]$args[$i]
        $key = $name.TrimStart('-').TrimEnd(':').ToLowerInvariant()
        if (-not $name.StartsWith('-')) {
            throw "applogger install: unexpected argument '$name' (try -Help)"
        }
        if (@('version', 'installdir', 'baseurl', 'archive') -contains $key) {
            if ($i + 1 -ge $args.Count) {
                throw "applogger install: option $name needs a value"
            }
            $i++
            $value = [string]$args[$i]
            switch ($key) {
                'version' { $version = $value }
                'installdir' { $installDir = $value }
                'baseurl' { $baseUrl = $value }
                'archive' { $archive = $value }
            }
        } elseif ($key -eq 'nopathupdate') {
            $noPathUpdate = $true
        } elseif ($key -eq 'setup') {
            $setup = $true
        } elseif ($key -eq 'quiet') {
            $quiet = $true
        } elseif ($key -eq 'help' -or $key -eq 'h' -or $key -eq '?') {
            $help = $true
        } else {
            throw "applogger install: unknown option '$name' (try -Help)"
        }
        $i++
    }

    function Say([string] $Text) {
        if (-not $quiet) {
            Write-Host $Text
        }
    }

    if ($help) {
        Write-Host 'App Logger installer for Windows.'
        Write-Host ''
        Write-Host 'Usage: install.ps1 [options]'
        Write-Host '  -Version X.Y.Z    install this release (default: the latest)'
        Write-Host '  -InstallDir DIR   install folder (default: %LOCALAPPDATA%\Programs\AppLogger)'
        Write-Host '  -BaseUrl URL      release mirror: an https URL or a local folder'
        Write-Host '  -Archive FILE     install this already-downloaded .zip (offline)'
        Write-Host '  -NoPathUpdate     do not add the bin folder to your user PATH'
        Write-Host '  -Setup            start the guided setup when the install is done'
        Write-Host '  -Quiet            print errors only'
        Write-Host '  -Help             show this help'
        Write-Host ''
        Write-Host 'The same settings can be given as APPLOGGER_VERSION, APPLOGGER_INSTALL_DIR,'
        Write-Host 'APPLOGGER_BASE_URL and APPLOGGER_NO_PATH_UPDATE.'
        return
    }

    if ([System.Environment]::OSVersion.Platform -ne [System.PlatformID]::Win32NT) {
        throw "applogger install: this installer is for Windows. On macOS and Linux use:`n  curl -fsSL https://raw.githubusercontent.com/$repo/main/install.sh | sh"
    }

    if ($version) {
        $version = $version.Trim()
        if ($version.StartsWith('v')) {
            $version = $version.Substring(1)
        }
        if ($version -notmatch $versionPattern) {
            throw "applogger install: '$version' is not a version like 0.1.0"
        }
    }

    if (-not $installDir) {
        if (-not $env:LOCALAPPDATA) {
            throw 'applogger install: LOCALAPPDATA is not set; give -InstallDir'
        }
        $installDir = Join-Path $env:LOCALAPPDATA 'Programs\AppLogger'
    }
    $installDir = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($installDir).TrimEnd('\')
    # A junction or symbolic link to the real folder: work on the real folder. Renaming the
    # link itself would leave the real installation behind.
    for ($hop = 0; $hop -lt 8 -and (Test-Path -LiteralPath $installDir); $hop++) {
        $item = Get-Item -LiteralPath $installDir -Force
        if (-not $item.LinkType) {
            break
        }
        $linkTarget = [string]@($item.Target)[0]
        if (-not $linkTarget) {
            throw "applogger install: $installDir is a link that cannot be resolved; give the folder it points to"
        }
        if (-not [System.IO.Path]::IsPathRooted($linkTarget)) {
            $linkTarget = Join-Path (Split-Path -Parent $installDir) $linkTarget
        }
        $installDir = [System.IO.Path]::GetFullPath($linkTarget).TrimEnd('\')
    }
    $parent = Split-Path -Parent $installDir
    $protected = @($env:USERPROFILE, $env:LOCALAPPDATA, $env:APPDATA, $env:ProgramFiles, $env:SystemRoot) |
        Where-Object { $_ } | ForEach-Object { $_.TrimEnd('\') }
    if (-not $parent -or ($protected -contains $installDir)) {
        throw "applogger install: refusing to install into '$installDir': choose a folder of its own"
    }

    if (-not $baseUrl) {
        $baseUrl = $defaultBaseUrl
    }
    $baseUrl = $baseUrl.TrimEnd('/')

    # ---------------------------------------------------------------- this machine
    $arch = $null
    try {
        $arch = [System.Runtime.InteropServices.RuntimeInformation]::OSArchitecture.ToString()
    } catch {
        $arch = $null
    }
    $envArch = $env:PROCESSOR_ARCHITEW6432
    if (-not $envArch) {
        $envArch = $env:PROCESSOR_ARCHITECTURE
    }
    if ($arch -eq 'Arm64' -or $envArch -eq 'ARM64') {
        $arch = 'arm64'
    } elseif ($arch -eq 'X64' -or $envArch -eq 'AMD64') {
        $arch = 'x64'
    } else {
        throw "applogger install: no bundled build for this processor ($arch $envArch). With Java 17 or newer you can run the plain JAR: https://github.com/$repo#install"
    }

    # ---------------------------------------------------------------- the folder must be free, or hold an earlier App Logger
    $upgrade = $false
    if (Test-Path -LiteralPath $installDir) {
        if (-not (Test-Path -LiteralPath $installDir -PathType Container)) {
            throw "applogger install: $installDir exists and is not a folder"
        }
        if (Test-Path -LiteralPath (Join-Path $installDir 'lib\applogger.jar') -PathType Leaf) {
            $upgrade = $true
            # A running App Logger keeps these two files open. Find out now, before anything is
            # downloaded or touched: Windows cannot replace files that are in use.
            foreach ($held in @('lib\applogger.jar', 'runtime\lib\modules')) {
                $heldPath = Join-Path $installDir $held
                if (Test-Path -LiteralPath $heldPath -PathType Leaf) {
                    try {
                        $probe = [System.IO.File]::Open($heldPath, [System.IO.FileMode]::Open,
                            [System.IO.FileAccess]::Read, [System.IO.FileShare]::None)
                        $probe.Close()
                    } catch {
                        throw "applogger install: App Logger in $installDir is in use, so it cannot be replaced.`n  Stop it first ('applogger service stop', or close the window that runs it), then run the installer again."
                    }
                }
            }
        } elseif (@(Get-ChildItem -LiteralPath $installDir -Force).Count -gt 0) {
            throw "applogger install: $installDir exists and is not an App Logger installation; choose another -InstallDir"
        }
    }

    function Join-Source([string] $Base, [string[]] $Parts) {
        if ($Base -match '^https?://') {
            return $Base + '/' + ($Parts -join '/')
        }
        $path = $Base
        if ($path -match '^file://') {
            $path = ([System.Uri]$path).LocalPath
        }
        foreach ($part in $Parts) {
            $path = Join-Path $path $part
        }
        return $path
    }

    function Get-Source([string] $Source, [string] $Destination) {
        if ($Source -match '^https?://') {
            Invoke-WebRequest -Uri $Source -OutFile $Destination -UseBasicParsing
        } else {
            Copy-Item -LiteralPath $Source -Destination $Destination
        }
    }

    $tlsBefore = $null
    try {
        # Windows PowerShell 5.1 may still default to TLS 1.0. The setting is process-wide,
        # so it is put back when the installer is done.
        $tlsBefore = [Net.ServicePointManager]::SecurityProtocol
        [Net.ServicePointManager]::SecurityProtocol = $tlsBefore -bor [Net.SecurityProtocolType]::Tls12
    } catch {
        Write-Verbose 'could not adjust the TLS settings'
    }

    $tmp = Join-Path ([System.IO.Path]::GetTempPath()) ('applogger-install-' + [System.Guid]::NewGuid().ToString('N'))
    $stage = $null
    New-Item -ItemType Directory -Path $tmp | Out-Null
    try {
        if ($archive) {
            # ---- offline: an archive that is already here
            $archive = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($archive)
            if (-not (Test-Path -LiteralPath $archive -PathType Leaf)) {
                throw "applogger install: archive not found: $archive"
            }
            if ([System.IO.Path]::GetExtension($archive) -ne '.zip') {
                throw "applogger install: -Archive needs the Windows .zip archive, got $archive"
            }
            $file = $archive
            $sidecar = "$archive.sha256"
            if (Test-Path -LiteralPath $sidecar -PathType Leaf) {
                $expected = ((Get-Content -LiteralPath $sidecar -TotalCount 1) -split '\s+')[0]
                if ($expected -notmatch '^[0-9A-Fa-f]{64}$') {
                    throw "applogger install: $sidecar does not hold a SHA-256 checksum"
                }
                $actual = (Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash
                if ($actual -ne $expected) {
                    throw "applogger install: checksum mismatch for $archive`n  expected $expected`n  actual   $actual"
                }
                Say "Checksum verified against $(Split-Path -Leaf $sidecar)"
            } else {
                Write-Warning "no $(Split-Path -Leaf $sidecar) next to the archive: installing it unverified"
            }
        } else {
            # ---- download: read SHA256SUMS first; it names the archive and so the version
            if ($baseUrl -match '^http://') {
                Write-Warning "$baseUrl is not HTTPS: the download is not protected in transit"
            }
            if ($version) {
                $sumsSource = Join-Source $baseUrl @('download', "v$version", 'SHA256SUMS')
            } else {
                $sumsSource = Join-Source $baseUrl @('latest', 'download', 'SHA256SUMS')
            }
            $sumsFile = Join-Path $tmp 'SHA256SUMS'
            try {
                Get-Source $sumsSource $sumsFile
            } catch {
                throw "applogger install: could not download $sumsSource`n  $($_.Exception.Message)`n  Is there such a release? See https://github.com/$repo/releases"
            }

            $prefix = 'applogger-'
            $suffix = "-windows-$arch.zip"
            $expected = $null
            $asset = $null
            foreach ($line in (Get-Content -LiteralPath $sumsFile)) {
                $parts = @($line.Trim() -split '\s+', 2)
                if ($parts.Count -ne 2) {
                    continue
                }
                $candidate = $parts[1].TrimStart('*')
                if ($candidate.StartsWith($prefix) -and $candidate.EndsWith($suffix) -and
                        $candidate.Length -gt ($prefix.Length + $suffix.Length)) {
                    $expected = $parts[0]
                    $asset = $candidate
                    break
                }
            }
            if (-not $asset) {
                throw "applogger install: this release has no build for windows-$arch (looked for *$suffix in SHA256SUMS)"
            }
            if ($expected -notmatch '^[0-9A-Fa-f]{64}$') {
                throw "applogger install: SHA256SUMS holds a malformed checksum for $asset"
            }
            $found = $asset.Substring($prefix.Length, $asset.Length - $prefix.Length - $suffix.Length)
            # The name comes from a downloaded file: accept only what a release name can be.
            if ($found -notmatch $versionPattern) {
                throw "applogger install: SHA256SUMS names an unexpected file: $asset"
            }
            if ($version -and $found -ne $version) {
                throw "applogger install: asked for version $version but SHA256SUMS lists $found"
            }
            $version = $found

            $file = Join-Path $tmp $asset
            $assetSource = Join-Source $baseUrl @('download', "v$version", $asset)
            Say "Downloading App Logger $version for windows-$arch ..."
            try {
                Get-Source $assetSource $file
            } catch {
                throw "applogger install: could not download $assetSource`n  $($_.Exception.Message)"
            }
            $actual = (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash
            if ($actual -ne $expected) {
                throw "applogger install: checksum mismatch for ${asset}: the download is damaged or was changed`n  expected $expected`n  actual   $actual"
            }
            Say 'Checksum verified (SHA-256).'
        }

        # ---- unpack next to the install folder, so the final move is a rename
        if (-not (Test-Path -LiteralPath $parent)) {
            New-Item -ItemType Directory -Path $parent -Force | Out-Null
        }
        $stage = Join-Path $parent ('.applogger-install-' + [System.Guid]::NewGuid().ToString('N'))
        Expand-Archive -LiteralPath $file -DestinationPath $stage -Force
        $top = @(Get-ChildItem -LiteralPath $stage -Force)
        if ($top.Count -ne 1 -or -not $top[0].PSIsContainer -or $top[0].Name -notlike 'applogger-*') {
            throw "applogger install: unexpected archive layout in $file"
        }
        $new = $top[0].FullName
        $launcher = Join-Path $new 'bin\applogger.bat'
        if (-not (Test-Path -LiteralPath $launcher -PathType Leaf) -or
                -not (Test-Path -LiteralPath (Join-Path $new 'lib\applogger.jar') -PathType Leaf)) {
            throw "applogger install: unexpected archive layout: $($top[0].Name) has no bin\applogger.bat and lib\applogger.jar"
        }

        # ---- it must run here before it replaces anything
        # 'Continue' for this one call: under 'Stop' some hosts (ISE, remoting) turn a line
        # the JVM writes to stderr into a terminating error.
        $ErrorActionPreference = 'Continue'
        try {
            $banner = @(& $launcher version 2>&1 | ForEach-Object { "$_" })
            $ranOk = ($LASTEXITCODE -eq 0)
        } finally {
            $ErrorActionPreference = 'Stop'
        }
        if (-not $ranOk) {
            throw "applogger install: the downloaded App Logger does not run on this machine:`n$($banner -join "`n")"
        }
        $installed = @($banner | Where-Object { $_ -match '^App Logger ' } | Select-Object -First 1)
        if ($installed.Count -eq 1) {
            $installed = ([string]$installed[0] -replace '^App Logger\s+', '').Trim()
        } else {
            $installed = $version
        }

        # ---- put it in place
        if ($upgrade) {
            # A configuration kept in the install folder survives the upgrade.
            $oldConf = Join-Path $installDir 'conf\applogger.conf'
            $newConf = Join-Path $new 'conf\applogger.conf'
            if ((Test-Path -LiteralPath $oldConf -PathType Leaf) -and -not (Test-Path -LiteralPath $newConf)) {
                New-Item -ItemType Directory -Path (Split-Path -Parent $newConf) -Force | Out-Null
                Copy-Item -LiteralPath $oldConf -Destination $newConf
            }
            # Directory.Move is a plain rename: it either happens completely or not at all.
            # (Move-Item falls back to copying and deleting file by file when the rename is
            # refused, which would take a running installation apart.)
            $old = Join-Path $stage 'previous'
            try {
                [System.IO.Directory]::Move($installDir, $old)
            } catch {
                throw "applogger install: App Logger in $installDir is in use, so it cannot be replaced.`n  Stop it first ('applogger service stop', or close the window that runs it), then run the installer again.`n  $($_.Exception.Message)"
            }
            try {
                [System.IO.Directory]::Move($new, $installDir)
            } catch {
                # the finally block below puts the previous version back
                throw "applogger install: could not move the new version into $installDir; the previous version is kept.`n  $($_.Exception.Message)"
            }
        } else {
            if (Test-Path -LiteralPath $installDir) {
                [System.IO.Directory]::Delete($installDir)   # empty: checked above; fails if it is not
            }
            [System.IO.Directory]::Move($new, $installDir)
        }
    } finally {
        if ($stage -and (Test-Path -LiteralPath $stage)) {
            # An upgrade that stops between "old version moved aside" and "new version in
            # place" (Ctrl+C, a failed move) must not lose the old version: put it back,
            # and if even that fails, keep it and say where it is.
            $keepStage = $false
            $previous = Join-Path $stage 'previous'
            if ((Test-Path -LiteralPath $previous) -and -not (Test-Path -LiteralPath $installDir)) {
                try {
                    [System.IO.Directory]::Move($previous, $installDir)
                } catch {
                    $keepStage = $true
                    Write-Warning "the previous installation was kept in $previous; move it back to $installDir"
                }
            }
            if (-not $keepStage) {
                Remove-Item -LiteralPath $stage -Recurse -Force -ErrorAction SilentlyContinue
            }
        }
        Remove-Item -LiteralPath $tmp -Recurse -Force -ErrorAction SilentlyContinue
        if ($null -ne $tlsBefore) {
            [Net.ServicePointManager]::SecurityProtocol = $tlsBefore
        }
    }

    # ---------------------------------------------------------------- PATH
    $bin = Join-Path $installDir 'bin'
    $onPath = $false
    if (-not $noPathUpdate) {
        # The install itself is complete here: a PATH that cannot be read or written is a
        # warning with the fix, not a failure.
        $key = $null
        try {
            # Read and write the raw registry value, so entries such as %USERPROFILE%\bin stay as they are.
            $key = [Microsoft.Win32.Registry]::CurrentUser.OpenSubKey('Environment', $true)
            if ($null -eq $key) {
                throw 'HKCU\Environment cannot be opened'
            }
            if ($key.GetValue('Path') -is [array]) {
                throw 'the user PATH has an unexpected registry type'
            }
            $raw = [string]$key.GetValue('Path', '', [Microsoft.Win32.RegistryValueOptions]::DoNotExpandEnvironmentNames)
            $kind = [Microsoft.Win32.RegistryValueKind]::ExpandString
            if ($raw) {
                $kind = $key.GetValueKind('Path')
            }
            $present = $false
            foreach ($entry in ($raw -split ';')) {
                $expanded = [System.Environment]::ExpandEnvironmentVariables($entry).Trim().TrimEnd('\')
                if ($expanded -and [string]::Equals($expanded, $bin, [System.StringComparison]::OrdinalIgnoreCase)) {
                    $present = $true
                }
            }
            if (-not $present) {
                if ($raw -and -not $raw.EndsWith(';')) {
                    $raw = $raw + ';'
                }
                $key.SetValue('Path', $raw + $bin, $kind)
                # Tell running programs that the environment changed.
                [System.Environment]::SetEnvironmentVariable('APPLOGGER_INSTALL_NOTIFY', $null, 'User')
            }
            $onPath = $true
        } catch {
            Write-Warning "could not update your user PATH ($($_.Exception.Message)). Add this folder to it yourself: $bin"
        } finally {
            if ($null -ne $key) {
                $key.Close()
            }
        }
        # This session too, so 'applogger' works right away.
        $sessionHas = $false
        foreach ($entry in ($env:Path -split ';')) {
            if ([string]::Equals($entry.Trim().TrimEnd('\'), $bin, [System.StringComparison]::OrdinalIgnoreCase)) {
                $sessionHas = $true
            }
        }
        if (-not $sessionHas) {
            $env:Path = $bin + ';' + $env:Path
        }
    }

    $command = 'applogger'
    if (-not $onPath) {
        $command = '& "' + (Join-Path $bin 'applogger.bat') + '"'
    }

    Say ''
    if ($upgrade) {
        Say "App Logger $installed is installed (replaced the previous version)."
    } else {
        Say "App Logger $installed is installed."
    }
    Say ''
    Say "  Command  $(Join-Path $bin 'applogger.bat')"
    Say "  Files    $installDir"
    if ($onPath) {
        Say ''
        Say "  $bin is on your user PATH. Other terminals that are already open need to be reopened."
    }
    if ($upgrade) {
        Say ''
        Say '  If App Logger runs as a service, start it again:'
        Say "    $command service start"
    }
    Say ''
    Say 'Next steps'
    Say '  1. Guided setup: asks which log files to tail, the port and how to run it'
    Say "       $command setup"
    Say '  2. Or try it now on one file, then open http://127.0.0.1:8765/'
    Say "       $command run --file C:\path\to\your.log"
    Say '  3. Using an AI coding agent? Teach it App Logger'
    Say "       $command skill install"
    Say ''
    Say "  Help: $command help     Docs: https://github.com/$repo"

    if ($setup) {
        Say ''
        & (Join-Path $bin 'applogger.bat') setup
    }
} @args

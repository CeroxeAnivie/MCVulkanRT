<# Launch a prepared MCVulkanRT Trailer Studio session directly via rtrenderer_jvm_host.exe (PS 5.1 + PS 7 compatible). #>
param(
    [Parameter(Mandatory = $true)][string]$SessionDirectory,
    [int]$TimeoutSeconds = 900,
    [switch]$RecordDesktop,
    [switch]$AssembleAfter,
    [string]$BgmPath = '',
    [double]$BgmStart = 82.0,
    [switch]$Bilingual
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
if ($BgmPath -and !(Test-Path -LiteralPath $BgmPath -PathType Leaf)) {
    throw "Background music file not found: $BgmPath"
}

$sessionDir = (Resolve-Path -LiteralPath $SessionDirectory).Path
$metaPath = Join-Path $sessionDir 'trailer-session.json'
if (!(Test-Path -LiteralPath $metaPath -PathType Leaf)) {
    throw "Missing trailer-session.json in $sessionDir. Run Prepare-TrailerStudio.ps1 first."
}
$meta = Get-Content -LiteralPath $metaPath -Raw -Encoding UTF8 | ConvertFrom-Json
$descriptor = [string]$meta.descriptor
if (!(Test-Path -LiteralPath $descriptor -PathType Leaf)) {
    throw "Missing launch descriptor: $descriptor"
}

$launch = Get-Content -LiteralPath $descriptor -Raw -Encoding UTF8 | ConvertFrom-Json
if ($launch.schema -ne 1) { throw "Unsupported launch schema: $($launch.schema)" }
foreach ($req in @($launch.host, $launch.jvm)) {
    if (!(Test-Path -LiteralPath $req -PathType Leaf)) { throw "Missing native launch binary: $req" }
}
if ((Get-FileHash -LiteralPath $launch.host -Algorithm SHA256).Hash.ToLowerInvariant() -ne $launch.hostSha256) {
    throw "Native JVM host SHA256 mismatch: $($launch.host)"
}
if (!(Test-Path -LiteralPath $launch.directory -PathType Container)) {
    New-Item -ItemType Directory -Force -Path $launch.directory | Out-Null
}

$clientLog = Join-Path $sessionDir 'client.log'
$clientErr = Join-Path $sessionDir 'client.err.log'
$desktopCaptureFile = Join-Path $sessionDir 'realtime-desktop-capture.mp4'
$screenRecorder = $null
$sinkProcesses = @()
$manifest = Join-Path $sessionDir 'trailer-manifest.json'
$planPath = Join-Path $sessionDir 'trailer-plan.json'
if ((Test-Path -LiteralPath $manifest) -or (Test-Path -LiteralPath $planPath)) {
    throw 'This session was already started. Prepare a fresh output directory to retry.'
}

# The RTXPT native JVM host forbids child process creation (CreateProcess error=367), so FFmpeg can
# never be spawned from inside the game. Instead we wait for the director's trailer-plan.json and
# pre-launch one listening FFmpeg sink per shot; the recorder streams raw RGBA over loopback TCP.
function Start-ExternalSink {
    param([string]$Ffmpeg, [int]$Port, [string]$OutputFile, [string]$LogFile, [int]$Width, [int]$Height, [int]$Fps)
    $args = @(
        '-hide_banner', '-loglevel', 'error', '-y',
        '-f', 'rawvideo',
        '-pixel_format', 'rgba',
        '-video_size', "${Width}x${Height}",
        '-framerate', "$Fps",
        '-i', "tcp://127.0.0.1:${Port}?listen=1",
        '-vf', 'vflip',
        '-c:v', 'h264_nvenc',
        '-preset', 'p4', '-rc', 'constqp', '-qp', '16',
        '-pix_fmt', 'yuv420p',
        '-movflags', '+faststart',
        $OutputFile
    )
    return Start-Process -FilePath $Ffmpeg -ArgumentList $args -PassThru -WindowStyle Hidden `
        -RedirectStandardError $LogFile
}

function Stop-ExternalSinks {
    foreach ($p in $sinkProcesses) {
        try {
            if ($p -and !$p.HasExited) { $p.Kill() }
        } catch {}
    }
}

# Prepare native JVM host environment
$oldEnv = @{}
foreach ($k in @(Get-ChildItem Env: | Where-Object { $_.Name -like 'RTR_JVM_*' } | Select-Object -ExpandProperty Name)) {
    $oldEnv[$k] = [Environment]::GetEnvironmentVariable($k, 'Process')
    [Environment]::SetEnvironmentVariable($k, $null, 'Process')
}

$vmList = @($launch.vm)
$progList = @($launch.program)
$cpList = @($launch.classpath)

[Environment]::SetEnvironmentVariable('RTR_JVM_DLL', [string]$launch.jvm, 'Process')
[Environment]::SetEnvironmentVariable('RTR_JVM_CLASSPATH', ($cpList -join [IO.Path]::PathSeparator), 'Process')
[Environment]::SetEnvironmentVariable('RTR_JVM_MAIN', [string]$launch.main, 'Process')
[Environment]::SetEnvironmentVariable('RTR_JVM_OPTION_COUNT', $vmList.Count.ToString(), 'Process')
for ($i = 0; $i -lt $vmList.Count; $i++) {
    [Environment]::SetEnvironmentVariable("RTR_JVM_OPTION_$i", [string]$vmList[$i], 'Process')
}
[Environment]::SetEnvironmentVariable('RTR_JVM_ARG_COUNT', $progList.Count.ToString(), 'Process')
for ($i = 0; $i -lt $progList.Count; $i++) {
    [Environment]::SetEnvironmentVariable("RTR_JVM_ARG_$i", [string]$progList[$i], 'Process')
}
if ($launch.environmentOverrides) {
    foreach ($prop in $launch.environmentOverrides.PSObject.Properties) {
        [Environment]::SetEnvironmentVariable($prop.Name, [string]$prop.Value, 'Process')
    }
}

$exitCode = -1
try {
    Write-Host "Launching MCVulkanRT Trailer Studio ($($meta.mode))..."
    Write-Host "  Host : $($launch.host)"
    Write-Host "  Work : $($launch.directory)"
    Write-Host "  Log  : $clientLog"

    $windowOptions = @{}
    if (!$meta.visible) { $windowOptions.WindowStyle = 'Hidden' }
    $proc = Start-Process -FilePath $launch.host `
        -WorkingDirectory $launch.directory `
        -RedirectStandardOutput $clientLog `
        -RedirectStandardError $clientErr `
        -PassThru @windowOptions

    # Wait for the director's plan, then start one listening FFmpeg sink per shot.
    if ($meta.mode -eq 'internal') {
        $planPath = Join-Path $sessionDir 'trailer-plan.json'
        $deadline = (Get-Date).AddSeconds(300)
        while (!(Test-Path -LiteralPath $planPath -PathType Leaf) -and (Get-Date) -lt $deadline) {
            if ($proc.HasExited) { break }
            Start-Sleep -Milliseconds 250
        }
        if (Test-Path -LiteralPath $planPath -PathType Leaf) {
            $plan = Get-Content -LiteralPath $planPath -Raw -Encoding UTF8 | ConvertFrom-Json
            $ffmpeg = [string]$meta.ffmpegPath
            $shotsDir = Join-Path $sessionDir 'shots'
            New-Item -ItemType Directory -Force -Path $shotsDir | Out-Null
            $width = [int]$meta.width
            $height = [int]$meta.height
            $fps = [int]$meta.fps
            foreach ($entry in @($plan.shots)) {
                $outFile = Join-Path $shotsDir "$($entry.id).mp4"
                $logFile = Join-Path $shotsDir "$($entry.id).ffmpeg.log"
                $sink = Start-ExternalSink -Ffmpeg $ffmpeg -Port ([int]$entry.sinkPort) `
                    -OutputFile $outFile -LogFile $logFile -Width $width -Height $height -Fps $fps
                $sinkProcesses += $sink
                Write-Host "  Sink : $($entry.id) -> 127.0.0.1:$($entry.sinkPort) (pid $($sink.Id))"
            }
        } else {
            Write-Warning "trailer-plan.json never appeared; recorder will fall back to raw RGBA."
        }
    }

    if ($RecordDesktop -and $meta.visible) {
        $ffmpeg = [string]$meta.ffmpegPath
        if (!$ffmpeg -or !(Test-Path -LiteralPath $ffmpeg -PathType Leaf)) {
            throw "Desktop recording requested (-RecordDesktop) but FFmpeg was not found."
        }
        # Give window a few seconds to appear before starting gdigrab
        Start-Sleep -Seconds 3
        Write-Host "Starting synchronized FFmpeg window capture -> $desktopCaptureFile"
        $recArgs = @(
            '-y',
            '-f', 'gdigrab',
            '-framerate', "$($meta.fps)",
            '-i', 'title=MCVulkanRT - Trailer Studio',
            '-c:v', 'libx264',
            '-preset', 'veryfast',
            '-crf', '15',
            '-pix_fmt', 'yuv420p',
            $desktopCaptureFile
        )
        $screenRecorder = Start-Process -FilePath $ffmpeg -ArgumentList $recArgs -PassThru -NoNewWindow `
            -RedirectStandardError (Join-Path $sessionDir 'desktop-capture.ffmpeg.log')
    }

    if ($TimeoutSeconds -gt 0) {
        $finished = $proc.WaitForExit($TimeoutSeconds * 1000)
        if (!$finished) {
            Write-Warning "Trailer Studio timed out after ${TimeoutSeconds}s; terminating host process..."
            try { $proc.Kill() } catch {}
            throw "Trailer Studio timed out after ${TimeoutSeconds}s. Check $clientLog"
        }
    } else {
        $proc.WaitForExit()
    }
    $proc.Refresh()
    $exitCode = if ($null -eq $proc.ExitCode) { 0 } else { [int]$proc.ExitCode }
    Write-Host "Trailer Studio host exited with code $exitCode"
} finally {
    if ($screenRecorder -and !$screenRecorder.HasExited) {
        Write-Host "Stopping desktop capture gracefully..."
        try {
            $screenRecorder.CloseMainWindow() | Out-Null
            if (!$screenRecorder.WaitForExit(5000)) { $screenRecorder.Kill() }
        } catch {}
    }
    # Give any sink still finalizing its MP4 a moment, then clean up strays.
    foreach ($p in $sinkProcesses) {
        try { if ($p -and !$p.HasExited) { $p.WaitForExit(10000) | Out-Null } } catch {}
    }
    Stop-ExternalSinks
    # Restore process env
    foreach ($k in @(Get-ChildItem Env: | Where-Object { $_.Name -like 'RTR_JVM_*' } | Select-Object -ExpandProperty Name)) {
        [Environment]::SetEnvironmentVariable($k, $null, 'Process')
    }
    foreach ($kv in $oldEnv.GetEnumerator()) {
        [Environment]::SetEnvironmentVariable($kv.Key, $kv.Value, 'Process')
    }
}

if ($exitCode -ne 0) {
    Write-Host "--- Last 40 lines of client.log ---"
    if (Test-Path -LiteralPath $clientLog) { Get-Content -LiteralPath $clientLog -Tail 40 }
    if (Test-Path -LiteralPath $clientErr) {
        $errText = Get-Content -LiteralPath $clientErr -Raw
        if ($errText) { Write-Host "--- client.err.log ---"; Write-Host $errText }
    }
    throw "Trailer Studio failed with exit code $exitCode"
}

if (!(Select-String -LiteralPath $clientLog -SimpleMatch 'TRAILER_STUDIO_COMPLETE:' -Quiet) -or
    ($meta.mode -ne 'build-only' -and !(Test-Path -LiteralPath $manifest -PathType Leaf))) {
    throw "Trailer Studio did not finish. Check $clientLog and $clientErr"
}

# Sync companion optical resource pack to HMCL instance when available
$packSrc = Join-Path $launch.directory 'resourcepacks\mcvulkanrt-trailer-optics.zip'
$hmclDir = [string]$meta.hmclDirectory
if ($hmclDir -and (Test-Path -LiteralPath $packSrc -PathType Leaf)) {
    $hmclPacks = Join-Path $hmclDir 'resourcepacks'
    New-Item -ItemType Directory -Force -Path $hmclPacks | Out-Null
    Copy-Item -LiteralPath $packSrc -Destination (Join-Path $hmclPacks 'mcvulkanrt-trailer-optics.zip') -Force
    Write-Host "Companion optical pack synced -> $hmclPacks\mcvulkanrt-trailer-optics.zip"
}

$manifest = Join-Path $sessionDir 'trailer-manifest.json'
if (Test-Path -LiteralPath $manifest -PathType Leaf) {
    Write-Host ""
    Write-Host "Manifest ready: $manifest"
    if ($AssembleAfter) {
        $assembleScript = Join-Path $PSScriptRoot 'Assemble-Trailer.py'
        $outVideo = Join-Path $sessionDir 'MCVulkanRT_Trailer_60s_Master.mp4'
        $pyArgs = @($assembleScript, '--manifest', $manifest, '--output', $outVideo)
        if ($BgmPath -and (Test-Path -LiteralPath $BgmPath -PathType Leaf)) {
            $pyArgs += @('--bgm', $BgmPath, '--bgm-start', "$BgmStart")
        }
        if ($Bilingual) { $pyArgs += '--bilingual' }
        if ($RecordDesktop -and (Test-Path -LiteralPath $desktopCaptureFile)) {
            $pyArgs += @('--realtime-capture', $desktopCaptureFile)
        }
        & python @pyArgs
        if ($LASTEXITCODE -ne 0) { throw "Assemble-Trailer.py failed with exit code $LASTEXITCODE" }
    } else {
        Write-Host "Assemble the 60s benchmark-style trailer with:"
        $command = "  python tools/Assemble-Trailer.py --manifest `"$manifest`" --output `"$sessionDir\MCVulkanRT_Trailer_60s_Master.mp4`""
        if ($BgmPath) { $command += " --bgm `"$BgmPath`" --bgm-start $BgmStart" }
        if ($Bilingual) { $command += ' --bilingual' }
        Write-Host $command
    }
}

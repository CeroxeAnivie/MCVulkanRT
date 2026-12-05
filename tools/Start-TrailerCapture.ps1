<# Launch a prepared MCVulkanRT Trailer Studio session, optionally recording the visible desktop/window via FFmpeg. #>
param(
    [Parameter(Mandatory = $true)][string]$SessionDirectory,
    [int]$TimeoutSeconds = 900,
    [switch]$RecordDesktop,
    [switch]$AssembleAfter,
    [string]$BgmPath = $env:MCVULKANRT_TRAILER_BGM,
    [double]$BgmStart = 82.0,
    [switch]$Bilingual
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)

$sessionDir = (Resolve-Path -LiteralPath $SessionDirectory).Path
$metaPath = Join-Path $sessionDir 'trailer-session.json'
if (!(Test-Path -LiteralPath $metaPath -PathType Leaf)) {
    throw "Missing trailer-session.json in $sessionDir. Run Prepare-TrailerStudio.ps1 first."
}
$meta = Get-Content -LiteralPath $metaPath -Raw -Encoding UTF8 | ConvertFrom-Json
$descriptor = $meta.descriptor
$starter = Join-Path $PSScriptRoot 'Start-AcceptanceSuite.ps1'

$screenRecorder = $null
$desktopCaptureFile = Join-Path $sessionDir 'realtime-desktop-capture.mp4'

if ($RecordDesktop -and $meta.visible) {
    $ffmpeg = $meta.ffmpegPath
    if (!$ffmpeg -or !(Test-Path -LiteralPath $ffmpeg -PathType Leaf)) {
        throw "Desktop recording requested (-RecordDesktop) but FFmpeg was not found."
    }
    Write-Host "Starting synchronized FFmpeg desktop capture -> $desktopCaptureFile"
    $recArgs = @(
        '-y',
        '-f', 'gdigrab',
        '-framerate', "$($meta.fps)",
        '-i', 'title=MCVulkanRT · Trailer Studio',
        '-c:v', 'libx264',
        '-preset', 'veryfast',
        '-crf', '16',
        '-pix_fmt', 'yuv420p',
        $desktopCaptureFile
    )
    $screenRecorder = Start-Process -FilePath $ffmpeg -ArgumentList $recArgs -PassThru -NoNewWindow `
        -RedirectStandardError (Join-Path $sessionDir 'desktop-capture.ffmpeg.log')
}

try {
    $launchArgs = @{
        Descriptor = $descriptor
        TimeoutSeconds = $TimeoutSeconds
    }
    if ($meta.visible) { $launchArgs['ShowWindow'] = $true }
    & $starter @launchArgs
} finally {
    if ($screenRecorder -and !$screenRecorder.HasExited) {
        Write-Host "Stopping desktop capture gracefully..."
        try {
            $screenRecorder.CloseMainWindow() | Out-Null
            if (!$screenRecorder.WaitForExit(5000)) { $screenRecorder.Kill() }
        } catch {}
    }
}

$manifest = Join-Path $sessionDir 'trailer-manifest.json'
if (Test-Path -LiteralPath $manifest -PathType Leaf) {
    Write-Host ""
    Write-Host "Manifest ready: $manifest"
    if ($AssembleAfter) {
        $assembleScript = Join-Path $PSScriptRoot 'Assemble-Trailer.py'
        $pyArgs = @($assembleScript, '--manifest', $manifest, '--output', (Join-Path $sessionDir 'MCVulkanRT_Trailer_60s_Master.mp4'))
        if ($BgmPath -and (Test-Path -LiteralPath $BgmPath -PathType Leaf)) {
            $pyArgs += @('--bgm', $BgmPath, '--bgm-start', "$BgmStart")
        }
        if ($Bilingual) { $pyArgs += '--bilingual' }
        if ($RecordDesktop -and (Test-Path -LiteralPath $desktopCaptureFile)) {
            $pyArgs += @('--realtime-capture', $desktopCaptureFile)
        }
        & python @pyArgs
    } else {
        Write-Host "Assemble the final benchmark-style trailer with:"
        Write-Host "  python tools/Assemble-Trailer.py --manifest `"$manifest`" --output `"$sessionDir\MCVulkanRT_Trailer_Master.mp4`" --generate-placeholder-bgm"
    }
}

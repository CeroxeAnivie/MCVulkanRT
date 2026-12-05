<# Prepare an isolated MCVulkanRT Trailer Studio launch descriptor (build-only, internal, or realtime). #>
param(
    [ValidateSet('build-only', 'internal', 'realtime')][string]$Mode = 'internal',
    [string]$Shots = 'all',
    [ValidateRange(640, 7680)][int]$Width = 1920,
    [ValidateRange(480, 4320)][int]$Height = 1080,
    [ValidateRange(4, 32)][int]$RenderDistance = 14,
    [ValidateRange(1, 5)][int]$ShadowScale = 2,
    [ValidateRange(24, 120)][int]$Fps = 60,
    [ValidatePattern('^[1-9][0-9]*[mMgG]$')][string]$Heap = '6g',
    [string]$OutputDirectory = '',
    [string]$ExportSave = '',
    [string]$OpenSave = '',
    [string]$ClientInstanceDirectory = '',
    [string]$JvmHost = '',
    [string]$RtxptRuntime = '',
    [string]$FfmpegPath = '',
    [switch]$DisableFrameGeneration,
    [switch]$NoOpticalPack
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)

function Resolve-FullPath([string]$PathValue, [string]$BaseDir) {
    if ([IO.Path]::IsPathRooted($PathValue)) { return [IO.Path]::GetFullPath($PathValue) }
    return [IO.Path]::GetFullPath((Join-Path $BaseDir $PathValue))
}

$repo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$stamp = [DateTime]::UtcNow.ToString('yyyyMMdd-HHmmss')
$defaultOutputBase = if (Test-Path -LiteralPath 'D:\2' -PathType Container) {
    'D:\2\mcvulkanrt-trailer'
} else {
    Join-Path $repo 'build/trailer-studio'
}
$output = if ($OutputDirectory) {
    Resolve-FullPath $OutputDirectory $repo
} else {
    Join-Path $defaultOutputBase ($Mode + '-' + $stamp)
}

# Enforce 5 GB storage guard when writing under D:\2
if ($output.StartsWith('D:\2', [StringComparison]::OrdinalIgnoreCase) -and (Test-Path -LiteralPath 'D:\2' -PathType Container)) {
    $usedBytes = (Get-ChildItem -LiteralPath 'D:\2' -Recurse -File -ErrorAction SilentlyContinue | Measure-Object -Property Length -Sum).Sum
    if ($usedBytes -ge 4.5GB) {
        throw ("D:\2 is already using {0:N2} GB (approaching 5 GB limit). Clean older recordings before continuing." -f ($usedBytes / 1GB))
    }
}

$descriptor = Join-Path $output 'launch.json'
$visible = ($Mode -eq 'realtime')

# Resolve HMCL instance via environment variable first (ASCII-safe for both PS 5.1 and PS 7)
$hmclDir = if ($env:MCVULKANRT_ACCEPTANCE_DIRECTORY -and (Test-Path -LiteralPath $env:MCVULKANRT_ACCEPTANCE_DIRECTORY -PathType Container)) {
    [IO.Path]::GetFullPath($env:MCVULKANRT_ACCEPTANCE_DIRECTORY)
} else {
    ''
}

$runDirectory = if ($ClientInstanceDirectory) {
    Resolve-FullPath $ClientInstanceDirectory $repo
} elseif ($visible -and $hmclDir) {
    $hmclDir
} else {
    Join-Path $output 'game'
}

# Resolve native RTXPT JVM host
if ($RtxptRuntime) {
    $RtxptRuntime = Resolve-FullPath $RtxptRuntime $repo
    if (!$JvmHost) { $JvmHost = Join-Path $RtxptRuntime 'rtrenderer_jvm_host.exe' }
}
if (!$JvmHost) { $JvmHost = $env:RTR_JVM_HOST }
if (!$JvmHost) {
    $hostRoot = Join-Path $env:LOCALAPPDATA 'RTRendererAPI/RTXPT'
    $discovered = Get-ChildItem -LiteralPath $hostRoot -Filter rtrenderer_jvm_host.exe -File -Recurse -ErrorAction SilentlyContinue |
        Where-Object { $visible -or (Test-Path -LiteralPath (Join-Path $_.DirectoryName 'D3D12/D3D12Core.dll') -PathType Leaf) } |
        Sort-Object LastWriteTimeUtc -Descending | Select-Object -First 1
    if ($discovered) { $JvmHost = $discovered.FullName }
}
if (!$JvmHost) {
    throw 'Could not locate rtrenderer_jvm_host.exe. Pass -JvmHost, -RtxptRuntime, or set RTR_JVM_HOST.'
}
$JvmHost = Resolve-FullPath $JvmHost $repo

# Auto-discover FFmpeg (PATH or Python imageio_ffmpeg bundled binary) for compact internal CRF-14 recording
if (!$FfmpegPath) {
    $cmd = Get-Command ffmpeg -ErrorAction SilentlyContinue
    if ($cmd) {
        $FfmpegPath = $cmd.Source
    } else {
        $py = Get-Command python -ErrorAction SilentlyContinue
        if ($py) {
            $bundled = & $py.Source -c "import imageio_ffmpeg; print(imageio_ffmpeg.get_ffmpeg_exe())" 2>$null
            if ($LASTEXITCODE -eq 0 -and $bundled -and (Test-Path -LiteralPath $bundled.Trim() -PathType Leaf)) {
                $FfmpegPath = $bundled.Trim()
            }
        }
    }
}

New-Item -ItemType Directory -Force -Path $output | Out-Null
New-Item -ItemType Directory -Force -Path $runDirectory | Out-Null

# Default export save path: directly into HMCL saves during build-only when MCVULKANRT_ACCEPTANCE_DIRECTORY is present
if (!$ExportSave -and $Mode -eq 'build-only' -and $hmclDir) {
    $ExportSave = Join-Path $hmclDir 'saves\MCVulkanRT-Trailer-Studio'
}

$gradleArgs = @(
    '--no-daemon',
    'prepareAcceptanceClient',
    "-PacceptanceLaunchDescriptor=$descriptor",
    "-PacceptanceJvmHost=$JvmHost",
    "-PacceptanceRunDirectory=$runDirectory",
    "-PacceptanceHeap=$Heap",
    "-PbenchmarkWidth=$Width",
    "-PbenchmarkHeight=$Height",
    "-PbenchmarkRenderDistance=$RenderDistance",
    "-PshadowScale=$ShadowScale",
    "-PtrailerMode=$Mode",
    "-PtrailerShots=$Shots",
    "-PtrailerOutput=$output",
    "-PtrailerFps=$Fps",
    "-PtrailerOpticalPack=$(if ($NoOpticalPack) { 'false' } else { 'true' })"
)
if ($visible) {
    $gradleArgs += '-PvisibleAcceptance=true'
    if ($DisableFrameGeneration) { $gradleArgs += '-PframeGeneration=false' }
} else {
    $gradleArgs += '-PframeGeneration=false'
    if ($Mode -eq 'build-only') { $gradleArgs += '-Pdisabled=true' }
}
if ($RtxptRuntime) { $gradleArgs += "-PacceptanceRtxptRuntime=$RtxptRuntime" }
if ($ExportSave) { $gradleArgs += "-PtrailerExportSave=$(Resolve-FullPath $ExportSave $repo)" }
if ($OpenSave) { $gradleArgs += "-PtrailerOpenSave=$OpenSave" }
if ($FfmpegPath) { $gradleArgs += "-PtrailerFfmpeg=$FfmpegPath" }

$patchedRtxpt = Join-Path $repo 'build\frame-generation\renderer-rtxpt-8.0.0.jar'
if (!$env:MCVULKANRT_STREAMLINE_SDK_ROOT -and (Test-Path -LiteralPath $patchedRtxpt -PathType Leaf)) {
    $gradleArgs += @('-x', 'buildFrameDeliveryBridge', '-x', 'bundleFrameGeneration')
}

Write-Host "Preparing MCVulkanRT Trailer Studio..."
Write-Host "  Mode        : $Mode"
Write-Host "  Shots       : $Shots"
Write-Host "  Resolution  : ${Width}x${Height} @ ${Fps}fps (shadowScale=$ShadowScale)"
Write-Host "  RunDir      : $runDirectory"
Write-Host "  OutputDir   : $output"
if ($ExportSave) { Write-Host "  ExportSave  : $ExportSave" }
if ($FfmpegPath) { Write-Host "  FFmpeg      : $FfmpegPath" }

Push-Location $repo
try {
    & (Join-Path $repo 'gradlew.bat') @gradleArgs
    if ($LASTEXITCODE -ne 0) { throw "gradlew prepareAcceptanceClient failed with exit code $LASTEXITCODE" }
} finally {
    Pop-Location
}

$meta = [ordered]@{
    mode = $Mode
    shots = $Shots
    width = $Width
    height = $Height
    fps = $Fps
    visible = $visible
    descriptor = $descriptor
    outputDirectory = $output
    runDirectory = $runDirectory
    hmclDirectory = $hmclDir
    exportSave = $ExportSave
    ffmpegPath = $FfmpegPath
}
[IO.File]::WriteAllText((Join-Path $output 'trailer-session.json'), ($meta | ConvertTo-Json -Depth 4) + "`n", [Text.UTF8Encoding]::new($false))

Write-Host ""
Write-Host "TRAILER_STUDIO_PREPARED: $descriptor"
Write-Host "Next step:"
Write-Host "  .\tools\Start-TrailerCapture.ps1 -SessionDirectory `"$output`""

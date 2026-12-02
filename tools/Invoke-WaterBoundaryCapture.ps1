# Stage the current build and run the hidden 1122 boundary route with the same warm cache and diagnostics as its baseline.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$SaveDirectory,
    [Parameter(Mandatory)][string]$RuntimeDirectory,
    [Parameter(Mandatory)][string]$CacheSeed,
    [Parameter(Mandatory)][string]$Baseline,
    [Parameter(Mandatory)][string]$StageDirectory,
    [Parameter(Mandatory)][string]$ReplayDirectory,
    [switch]$ReuseStage,
    [switch]$GlFrameTimeline,
    [ValidateRange(1,1000)][double]$NativeSlowFrameMillis=14
)
$ErrorActionPreference='Stop'
if(Test-Path -LiteralPath $ReplayDirectory){throw "Replay directory already exists: $ReplayDirectory"}
if(!$ReuseStage -and (Test-Path -LiteralPath $StageDirectory)){throw "Stage directory already exists: $StageDirectory"}
$cacheFile=Get-Item -LiteralPath $CacheSeed
$baselineReport=Get-Item -LiteralPath (Join-Path $Baseline 'performance-capture/performance-summary.json')
$reference=Get-Content -Raw -Encoding utf8 -LiteralPath $baselineReport.FullName | ConvertFrom-Json
if($reference.route -ne 'ocean-floor' -or $reference.resolution -ne '2560x1494' -or $reference.frames.frames -ne 1407){
    throw "Baseline does not match the 16-cycle 2560x1494 ocean-floor route: $Baseline"
}
$cache=Join-Path $StageDirectory 'game/mcvulkanrt/D3D12PipelineCache/pipeline-library.bin'
if($ReuseStage){
    if((Get-FileHash -LiteralPath $cache).Hash -ne (Get-FileHash -LiteralPath $cacheFile.FullName).Hash){throw 'Frozen stage uses a different PSO seed'}
}else{
    & (Join-Path $PSScriptRoot 'Prepare-AcceptanceSuite.ps1') -Suite WaterSweep -Width 2560 -Height 1494 `
        -WaterSweepSave $SaveDirectory -WaterSweepRoute ocean-floor -WaterSweepTiming -WaterSweepSteadyTimingCycles 16 `
        -RtxptRuntime $RuntimeDirectory -OutputDirectory $StageDirectory
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $cache) | Out-Null
    Copy-Item -LiteralPath $cacheFile.FullName -Destination $cache
}
& python (Join-Path $PSScriptRoot 'Prepare-WaterSweepReplay.py') $StageDirectory $SaveDirectory $ReplayDirectory
if($LASTEXITCODE){throw 'Preparing the hidden replay failed'}
$file=Join-Path $ReplayDirectory 'launch.json'
$launch=Get-Content -Raw -Encoding utf8 -LiteralPath $file | ConvertFrom-Json
$launch.vm+=@('-Dmcvulkanrt.nativeSampleStride=12','-Dmcvulkanrt.scheduledLighting=true')
if($GlFrameTimeline){$launch.vm+='-Dmcvulkanrt.glFrameTimeline=true'}
[IO.File]::WriteAllText($file,($launch | ConvertTo-Json -Depth 32),[Text.UTF8Encoding]::new($false))
$previousOutput=$env:RTR_RTXPT_GPU_PROFILE
$previousStride=$env:RTR_RTXPT_GPU_PROFILE_STRIDE
try{
    $env:RTR_RTXPT_GPU_PROFILE=Join-Path $ReplayDirectory 'gpu-stages.csv'
    $env:RTR_RTXPT_GPU_PROFILE_STRIDE='3'
    & (Join-Path $PSScriptRoot 'Invoke-PerformanceCapture.ps1') -Descriptor $file -Baseline $Baseline `
        -NativeSlowFrameMillis $NativeSlowFrameMillis -NativeSlowFrameLimit 256 -RequireSteadyDeep
    if($LASTEXITCODE){throw "Performance capture failed ($LASTEXITCODE)"}
    $owner=& python (Join-Path $PSScriptRoot 'Report-NativeOwner.py') $ReplayDirectory
    if($LASTEXITCODE){throw 'Attributing native owner work failed'}
    $owner | Out-File -LiteralPath (Join-Path $ReplayDirectory 'performance-capture/native-owner.json') -Encoding utf8
}finally{
    $env:RTR_RTXPT_GPU_PROFILE=$previousOutput
    $env:RTR_RTXPT_GPU_PROFILE_STRIDE=$previousStride
}

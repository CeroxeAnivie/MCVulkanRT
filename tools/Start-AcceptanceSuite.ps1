<# Starts an already prepared suite or checks its launch inputs without running it. #>
[CmdletBinding(DefaultParameterSetName='Descriptor')]
param(
    [Parameter(Mandatory,ParameterSetName='Descriptor')][string]$Descriptor,
    [Parameter(ParameterSetName='Descriptor')][switch]$ShowWindow,
    [Parameter(ParameterSetName='Descriptor')][switch]$CheckOnly,
    [Parameter(ParameterSetName='Descriptor')][ValidateRange(0,43200)][int]$TimeoutSeconds=600,
    [Parameter(ParameterSetName='Descriptor')][ValidateRange(0,1024)][double]$MemoryLimitGB=0,
    [Parameter(Mandatory,ParameterSetName='Host')][string]$JvmHost,
    [Parameter(Mandatory,ParameterSetName='Host')][string]$RunDirectory,
    [Parameter(ParameterSetName='Host')][string]$RtxptRuntime
)
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
$repo=(Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path

function Assert-HiddenAcceptanceHost([string]$HostPath,[string]$GameDirectory,[string]$RuntimeBin){
    if(!$HostPath -or !(Test-Path -LiteralPath $HostPath -PathType Leaf)){
        throw "Native JVM host is missing: $HostPath"
    }
    $hostDirectory=[IO.Path]::GetDirectoryName([IO.Path]::GetFullPath($HostPath,$repo))
    $managedRoot=[IO.Path]::GetFullPath((Join-Path $GameDirectory 'mcvulkanrt'))
    $hostInManagedRuntime=$hostDirectory.Equals($managedRoot,[StringComparison]::OrdinalIgnoreCase) -or
        $hostDirectory.StartsWith($managedRoot+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)
    if($RuntimeBin){
        $RuntimeBin=[IO.Path]::GetFullPath($RuntimeBin,$GameDirectory)
        if(!(Test-Path -LiteralPath (Join-Path $RuntimeBin 'rtrenderer_rtxpt.dll') -PathType Leaf)){
            throw "RTXPT runtime is missing rtrenderer_rtxpt.dll. Set -RtxptRuntime to the installed runtime's bin directory: $RuntimeBin"
        }
        if($hostInManagedRuntime -and
           (!$hostDirectory.Equals($RuntimeBin,[StringComparison]::OrdinalIgnoreCase) -or
            !(Test-Path -LiteralPath (Join-Path (Split-Path -Parent $RuntimeBin) '.complete') -PathType Leaf))){
            throw 'The JVM host is inside a refreshable RTXPT cache. A cached host is usable only when it is in the explicitly selected, complete runtime bin directory.'
        }
    }else{
        # TerrainRenderer uses this game-local cache. Refreshing it would delete the running host.
        if($hostInManagedRuntime){
            throw 'The JVM host is inside the refreshable RTXPT cache. Use a host outside the cache or prepare with -RtxptRuntime pointing to an installed runtime bin directory.'
        }
    }
    # The host's Agility SDK path is relative to its executable, even with a separate runtime override.
    $agilityCore=Join-Path $hostDirectory 'D3D12/D3D12Core.dll'
    if(!(Test-Path -LiteralPath $agilityCore -PathType Leaf)){
        throw "The JVM host is missing its Agility SDK DLL: $agilityCore. Use a host with D3D12\D3D12Core.dll beside it."
    }
}

if($PSCmdlet.ParameterSetName -eq 'Host'){
    Assert-HiddenAcceptanceHost $JvmHost ([IO.Path]::GetFullPath($RunDirectory,$repo)) $RtxptRuntime
    return
}
$path=[IO.Path]::GetFullPath($Descriptor,$repo)
$directory=Split-Path -Parent $path
$manifest=Get-Content -LiteralPath (Join-Path $directory 'suite.json') -Raw -Encoding UTF8|ConvertFrom-Json
if($manifest.schema -ne 1 -or $manifest.suite -notin @('HiddenCombinedStress','WindowedCombinedStress','HiddenFastFlight','HiddenRainShadows','WindowedManual','LightingCorrectness','ChunkBuild','OpticalCaustics','LocalCaustics','TorchCorners','LampFaces','ModelGlass','ContentBlocks','VanillaWaterSmoke','WaterSweep','WaterfallFaces','AtmosphericFog','CinematicAtmosphere','OreVeins','NativeTests')){throw 'Unknown acceptance suite'}
if([IO.Path]::GetFullPath([string]$manifest.descriptor) -ne $path){throw 'The descriptor does not belong to this suite manifest'}
$visible=$manifest.suite -in @('WindowedManual','WindowedCombinedStress')
if($visible -and !$ShowWindow){throw 'Pass -ShowWindow to open this visible suite'}
if(!$visible -and $ShowWindow){throw 'Automatic suites remain hidden; prepare WindowedManual for human inspection'}
$log=Join-Path $directory 'client.log'
$launcher=Get-Content -LiteralPath $path -Raw -Encoding UTF8|ConvertFrom-Json
$runDirectory=[IO.Path]::TrimEndingDirectorySeparator([IO.Path]::GetFullPath([string]$launcher.directory,$repo))
if($runDirectory -ne [IO.Path]::TrimEndingDirectorySeparator([IO.Path]::GetFullPath([string]$manifest.runDirectory,$repo))){
    throw 'The descriptor game directory differs from the suite manifest; prepare a fresh suite'
}
if(!$visible -and $manifest.suite -ne 'NativeTests'){
    $isolatedDirectory=Join-Path $directory 'game'
    if($runDirectory -ne $isolatedDirectory -or
       ((Get-Item -LiteralPath $isolatedDirectory -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){
        throw 'Hidden clients require an isolated game directory inside this run; prepare a fresh suite'
    }
}
$flags=@($launcher.vm)
$actualVisible=($flags -contains '-Dmcvulkanrt.visibleAcceptance=true') -or ($flags -contains '-Dmcvulkanrt.visibleMotionDemo=true')
if($actualVisible -ne $visible){throw 'Launch visibility differs from the suite manifest'}
if($visible -and ($flags -contains '-Dmcvulkanrt.debugSpecularPlane=true')){throw 'The reflection diagnostic is only available in hidden suites'}
if($visible -and !(($flags -contains '-Dmcvulkanrt.normalTerrain=true') -and ($flags -contains '-Dmcvulkanrt.creativeBenchmark=true'))){throw 'Manual acceptance requires normal terrain and creative mode'}
if(!$visible -and $manifest.suite -ne 'NativeTests'){
    $runtimePrefix='-Dtop.ceroxe.rt.rtxpt.runtime='
    $runtimeFlags=@($flags | Where-Object {$_.StartsWith($runtimePrefix,[StringComparison]::Ordinal)})
    $runtimeBin=if($runtimeFlags.Count){$runtimeFlags[-1].Substring($runtimePrefix.Length)}
    Assert-HiddenAcceptanceHost $launcher.host $runDirectory $runtimeBin
}
if($manifest.suite -eq 'WaterSweep'){
    $fixturePath=Join-Path $directory 'water-fixture.json'
    $fixtureSave=Join-Path $runDirectory 'saves/water-sweep/level.dat'
    if(!(Test-Path -LiteralPath $fixturePath -PathType Leaf) -or !(Test-Path -LiteralPath $fixtureSave -PathType Leaf)){
        throw 'WaterSweep fixture metadata or save is missing; prepare a fresh suite'
    }
    $fixture=Get-Content -LiteralPath $fixturePath -Raw -Encoding UTF8|ConvertFrom-Json
    if($fixture.vanillaWater -isnot [bool]){throw 'WaterSweep fixture is missing its expected water mode'}
    if($fixture.vanillaWater -ne ($flags -contains '-Dmcvulkanrt.vanillaWater=true')){
        throw 'WaterSweep launch options do not match the fixture water mode; prepare a fresh suite'
    }
    if($fixture.skipOpticalDiffuse -isnot [bool] -or
       $fixture.skipOpticalDiffuse -ne ($flags -contains '-Dmcvulkanrt.disableOpticalDiffuse=true')){
        throw 'WaterSweep launch options do not match the fixture optical diffuse mode; prepare a fresh suite'
    }
}
if($manifest.suite -eq 'WindowedManual'){
    if(!$CheckOnly -and (Test-Path -LiteralPath $log)){throw 'This suite already ran; prepare a fresh suite to preserve its log'}
    $manualArgs=@('-NoProfile','-File',(Join-Path $PSScriptRoot 'Invoke-PreparedRtxptClient.ps1'),'-Descriptor',$path,'-LogPath',$log,'-UnprofiledManual')
    if($CheckOnly){
        & (Join-Path $PSScriptRoot 'Invoke-PreparedRtxptClient.ps1') -Descriptor $path -LogPath $log -UnprofiledManual -CheckOnly
        return
    }
    $pwsh=(Get-Command pwsh.exe -CommandType Application -ErrorAction Stop).Source
    & (Join-Path $PSScriptRoot 'Invoke-BoundedBuild.ps1') -FilePath $pwsh -ArgumentList $manualArgs -WorkingDirectory $repo -MemoryLimitGB $MemoryLimitGB -ResultLogPath (Join-Path $directory 'process-result.json') -TimeoutSeconds $TimeoutSeconds
    exit $LASTEXITCODE
}
if($CheckOnly){
    & (Join-Path $PSScriptRoot 'Invoke-PreparedRtxptClient.ps1') -Descriptor $path -LogPath $log -CheckOnly
    return
}
if(Test-Path -LiteralPath $log){throw 'This suite already ran; prepare a fresh suite to preserve its evidence'}
# Always record pre-launch GPU load. Busy GPUs still permit work/correctness analysis,
# but their wall-clock latency and FPS are not performance references.
$gpuSamples=@()
$gpuReadFailure=$null
$gpuCommand=Get-Command nvidia-smi -CommandType Application -ErrorAction SilentlyContinue
if($gpuCommand){
    try{
        for($sample=0;$sample -lt 3;$sample++){
            $gpuLines=@(& $gpuCommand.Source --query-gpu=timestamp,index,uuid,utilization.gpu,clocks.current.graphics,memory.used --format=csv,noheader,nounits)
            if($LASTEXITCODE -ne 0){throw 'nvidia-smi could not read pre-launch GPU load'}
            $devices=@($gpuLines|ConvertFrom-Csv -Header @('timestamp','index','uuid','utilization_percent','graphics_mhz','memory_mib'))
            if($devices.Count -eq 0){throw 'No GPU samples returned'}
            foreach($device in $devices){
                $gpuLoad=0
                if(![int]::TryParse($device.utilization_percent.Trim(),[ref]$gpuLoad)){throw 'GPU utilization is unavailable'}
                $gpuSamples+=[pscustomobject]@{sample=$sample;timestamp=$device.timestamp.Trim();index=$device.index.Trim();uuid=$device.uuid.Trim();utilizationPercent=$gpuLoad;graphicsMHz=$device.graphics_mhz.Trim();memoryMiB=$device.memory_mib.Trim()}
            }
            if($sample -lt 2){Start-Sleep -Seconds 1}
        }
    }catch{$gpuReadFailure=$_.Exception.Message}
}else{$gpuReadFailure='nvidia-smi is unavailable'}
$referenceEligible=($null -eq $gpuReadFailure) -and $gpuSamples.Count -ge 3 -and @($gpuSamples|Where-Object {$_.utilizationPercent -gt 10}).Count -eq 0
$referenceMode=if($referenceEligible){'performance-reference'}else{'internal-work-only'}
$referencePolicy=[ordered]@{schema=1;recordedUtc=[DateTime]::UtcNow.ToString('o');thresholdPercent=10;mode=$referenceMode;latencyAndFpsReferenceEligible=$referenceEligible;gpuReadFailure=$gpuReadFailure;samples=$gpuSamples}
[IO.File]::WriteAllText((Join-Path $directory 'reference-policy.json'),($referencePolicy|ConvertTo-Json -Depth 6)+[Environment]::NewLine,[Text.UTF8Encoding]::new($false))
if($gpuSamples.Count -gt 0){$gpuSamples|Export-Csv -LiteralPath (Join-Path $directory 'gpu-before.csv') -Encoding utf8}
Write-Output ('BENCHMARK_REFERENCE_MODE: '+$referenceMode+'; pre-launch GPU >10% or unavailable means internal work only; samples='+($gpuSamples.utilizationPercent -join ','))
$env:RTR_RTXPT_BACKGROUND_WINDOW='1'
$env:RTR_RTXPT_REQUIRE_PRECOMPILED='1'
$pwsh=(Get-Command pwsh.exe -CommandType Application -ErrorAction Stop).Source
$arguments=@('-NoProfile','-File',(Join-Path $PSScriptRoot 'Invoke-PreparedRtxptClient.ps1'),'-Descriptor',$path,'-LogPath',$log)
# Sample outside the render/JVM process: one driver query per second, no frame callbacks.
$gpuSampler=$null
if($gpuCommand){
    try{
        $query='--query-gpu=timestamp,utilization.gpu,utilization.memory,clocks.current.graphics,clocks.current.memory,power.draw,temperature.gpu,memory.used,clocks_event_reasons.active,clocks_event_reasons.sw_power_cap,clocks_event_reasons.hw_thermal_slowdown,clocks_event_reasons.hw_power_brake_slowdown,clocks_event_reasons.sw_thermal_slowdown'
        $gpuSampler=Start-Process -FilePath $gpuCommand.Source -ArgumentList @($query,'--format=csv,noheader,nounits','-lms','1000') -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $directory 'gpu-during.csv') -RedirectStandardError (Join-Path $directory 'gpu-sampler-errors.txt')
        Write-Output 'BENCHMARK_GPU_TELEMETRY: intervalMs=1000; utilization, clocks, power, temperature, VRAM and limit reasons'
    }catch{Write-Warning ('GPU sampler unavailable; client will continue: '+$_.Exception.Message)}
}
try{
    & (Join-Path $PSScriptRoot 'Invoke-BoundedBuild.ps1') -FilePath $pwsh -ArgumentList $arguments -WorkingDirectory $repo -MemoryLimitGB $MemoryLimitGB -MemoryLogPath (Join-Path $directory 'memory.csv') -ResultLogPath (Join-Path $directory 'process-result.json') -TimeoutSeconds $TimeoutSeconds
    $clientExit=$LASTEXITCODE
}finally{
    if($gpuSampler){
        if(!$gpuSampler.HasExited){Stop-Process -Id $gpuSampler.Id -ErrorAction SilentlyContinue}
        $gpuSampler.Dispose()
    }
}
if($clientExit -eq 0 -and $manifest.suite -eq 'WaterSweep'){
    $expected=if($fixture.vanillaWater){'enabled=false residentWaterMeshes=0'}else{'enabled=true residentWaterMeshes=[1-9][0-9]*'}
    if(!(Select-String -LiteralPath $log -Pattern ("WATER_SWEEP_MODE $expected\b") -Quiet)){
        throw "WaterSweep did not observe the requested water mode and geometry in the running client: $expected"
    }
}
if($clientExit -eq 0 -and $manifest.suite -eq 'AtmosphericFog' -and
    !(Select-String -LiteralPath $log -SimpleMatch 'ATMOSPHERIC_FOG_GAME_PASS' -Quiet)){
    throw 'AtmosphericFog client exited without completing the air, rain, and submerged views'
}
if($clientExit -eq 0 -and $manifest.suite -eq 'TorchCorners' -and !(Select-String -LiteralPath $log -SimpleMatch 'TORCH_CORNERS_PASS' -Quiet)) {throw 'Missing final torch corner verification'}
if($clientExit -eq 0 -and $manifest.suite -eq 'LightingCorrectness' -and !(Select-String -LiteralPath $log -SimpleMatch 'LIGHT_BRIGHTNESS_ACCEPTANCE_OK' -Quiet)) {throw 'Missing final static and dynamic lighting verification'}
if($clientExit -eq 0 -and $manifest.suite -eq 'ChunkBuild' -and
    (!(Select-String -LiteralPath $log -SimpleMatch 'CHUNK_BUILD_SMOKE_PASS' -Quiet) -or
     !(Select-String -LiteralPath $log -SimpleMatch 'LOCAL_CHUNK_ROUND_TRIP_PASS' -Quiet))){throw 'Missing chunk mesh or unload/reload verification'}
if($clientExit -eq 0 -and $manifest.suite -eq 'LampFaces'){
    & python (Join-Path $PSScriptRoot 'Verify-LampFaces.py') $directory
    if($LASTEXITCODE -ne 0){throw 'Lamp face image verification failed'}
}
if($clientExit -eq 0 -and $manifest.suite -eq 'OreVeins' -and !(Select-String -LiteralPath $log -SimpleMatch 'ORE_VEIN_ROOM_PASS' -Quiet)){throw 'Missing diamond ore dark-room verification'}
if($clientExit -eq 0 -and $manifest.suite -eq 'CinematicAtmosphere'){
    if(!(Select-String -LiteralPath $log -SimpleMatch 'CINEMATIC_ATMOSPHERE_GAME_PASS' -Quiet) -or
       @(Select-String -LiteralPath $log -SimpleMatch 'ATMOSPHERE_TIMING enabled=').Count -ne 4){
        throw 'Missing atmosphere views or one of the four steady frame windows'
    }
}
if($clientExit -eq 0 -and $manifest.suite -eq 'WaterfallFaces'){
    $mode=if($flags -contains '-Dmcvulkanrt.vanillaWater=true'){'vanilla'}else{'effect'}
    if(!(Select-String -LiteralPath $log -SimpleMatch "WATERFALL_FACES_PASS mode=$mode" -Quiet)){throw "Missing WaterfallFaces verification for $mode"}
}
if($clientExit -eq 0 -and $manifest.suite -eq 'ModelGlass' -and !(Select-String -LiteralPath $log -SimpleMatch 'MODEL_GLASS_PASS' -Quiet)) {throw 'Missing glass transmission verification'}
if($clientExit -eq 0 -and $manifest.suite -eq 'ContentBlocks' -and !(Select-String -LiteralPath $log -SimpleMatch 'CONTENT_BLOCKS_PASS' -Quiet)) {throw 'Missing content block verification'}
exit $clientExit

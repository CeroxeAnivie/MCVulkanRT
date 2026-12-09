<# Prepare a fresh launch. Start-AcceptanceSuite.ps1 starts it after the build exits. #>
param(
    [ValidateSet('HiddenCombinedStress','WindowedCombinedStress','HiddenFastFlight','HiddenRainShadows','WindowedManual','LightingCorrectness','ChunkBuild','OpticalCaustics','LocalCaustics','TorchCorners','LampFaces','ModelGlass','ContentBlocks','VanillaWaterSmoke','WaterSweep','WaterfallFaces','AtmosphericFog','CinematicAtmosphere','OreVeins')][string]$Suite='HiddenCombinedStress',
    [string[]]$FixtureMods,
    [string]$FixtureSlab='minecraft:quartz_slab',
    [string]$OutputDirectory='',
    [ValidateRange(640,7680)][int]$Width=2560,
    [ValidateRange(480,4320)][int]$Height=1600,
    [ValidateRange(2,32)][int]$RenderDistance=12,
    [ValidateRange(1,5)][int]$ShadowScale=3,
    [ValidatePattern('^[1-9][0-9]*[mMgG]$')][string]$Heap='6g',
    [string]$JvmHost='',
    [string]$RtxptRuntime='',
    [string]$GradleExecutable='',
    [string]$InitScript='',
    [string]$FrameDeliveryProbe='',
    [string]$FrameGenerationSdk='',
    [switch]$DisableFrameGeneration,
    [switch]$RainShadows,
    [switch]$DebugSpecularPlane,
    [ValidateSet('clear','dyed')][string]$DielectricProbeScene,
    [string]$DielectricStageOutput='',
    [string]$DielectricStagePhases='',
    [ValidateSet('ocean','ocean-up','ocean-floor','ocean-top','ocean-far-top','pool-top','pool-top-open','pool-shadow-top','pool-flow','pool-up','pool-up-night','pool-up-angle','pool-up-critical','pool-up-critical-night','pool-up-open','pool-up-layered','pool-floor','pool-reload','pool-waterlogged','pool-side')][string]$WaterSweepRoute='ocean',
    [string]$WaterSweepSave,
    [string]$CompositionSave,
    [ValidatePattern('^\s*-?\d+(?:\.\d+)?(?:\s+-?\d+(?:\.\d+)?){4}\s*$')][string]$CompositionPose,
    [ValidateRange(1,120)][int]$CompositionFrames=1,
    [string]$CombinedStressSave,
    [ValidateSet('live','camera','waves','combined')][string]$WaterSweepMotion='live',
    [switch]$WaterSweepStaticOccluders,
    [switch]$VanillaWater,
    [switch]$WaterSweepTiming,
    [ValidateRange(0,32)][int]$WaterSweepSteadyTimingCycles=0,
    [switch]$WaterSweepSkipOpticalDiffuse,
    [switch]$PlanOnly
)
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
$visible=$Suite -in @('WindowedManual','WindowedCombinedStress')
if($DebugSpecularPlane -and $visible){throw 'The reflection diagnostic is only available in hidden suites'}
if($Suite -eq 'LampFaces'){
    if(!$PSBoundParameters.ContainsKey('Width')){$Width=1280}
    if(!$PSBoundParameters.ContainsKey('Height')){$Height=960}
}
if($DielectricProbeScene -and $visible){throw 'The fixed dielectric probe is only available in hidden suites'}
if($VanillaWater -and $Suite -notin @('WaterSweep','WaterfallFaces')){throw 'VanillaWater requires WaterSweep or WaterfallFaces'}
if($DisableFrameGeneration -and !$visible){throw 'Frame generation can only be disabled for a visible suite'}
if($WaterSweepTiming -and $Suite -ne 'WaterSweep'){throw 'WaterSweepTiming requires the hidden WaterSweep suite'}
if($WaterSweepSteadyTimingCycles -and !$WaterSweepTiming){throw 'Steady timing cycles require WaterSweepTiming'}
if($WaterSweepSkipOpticalDiffuse -and $Suite -notin @('WaterSweep','VanillaWaterSmoke')){throw 'WaterSweepSkipOpticalDiffuse requires WaterSweep or VanillaWaterSmoke'}
if($Suite -eq 'WindowedManual'){
    if(!$PSBoundParameters.ContainsKey('Width')){$Width=1600}
    if(!$PSBoundParameters.ContainsKey('Height')){$Height=900}
}
$repo=(Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
if($CompositionSave -or $CompositionPose -or $PSBoundParameters.ContainsKey('CompositionFrames')){
    if($Suite -ne 'CinematicAtmosphere' -or !$CompositionPose -or !$CompositionSave -or !(Test-Path -LiteralPath (Join-Path $CompositionSave 'level.dat') -PathType Leaf)){throw 'Composition capture requires CinematicAtmosphere, CompositionPose and a CompositionSave with level.dat'}
    $CompositionSave=(Resolve-Path -LiteralPath $CompositionSave).Path
}
if($Suite -eq 'WaterSweep'){
    if(!$WaterSweepSave){throw 'WaterSweep requires the path to the 1122 fixture save'}
    $WaterSweepSave=(Resolve-Path -LiteralPath $WaterSweepSave).Path
    if(!(Test-Path -LiteralPath (Join-Path $WaterSweepSave 'level.dat') -PathType Leaf)){throw 'WaterSweep source must be a closed fixture save with level.dat'}
}
if($CombinedStressSave){
    if($Suite -ne 'HiddenCombinedStress'){throw 'CombinedStressSave requires HiddenCombinedStress'}
    $CombinedStressSave=(Resolve-Path -LiteralPath $CombinedStressSave).Path
    if(!(Test-Path -LiteralPath (Join-Path $CombinedStressSave 'level.dat') -PathType Leaf)){throw 'CombinedStressSave must contain level.dat'}
}
$stamp=[DateTime]::UtcNow.ToString('yyyyMMdd-HHmmss-fff')
$runPrefix=if($Suite -eq 'LampFaces'){'lamp-face'}else{$Suite.ToLowerInvariant()}
$output=if($OutputDirectory){[IO.Path]::GetFullPath($OutputDirectory,$repo)}else{Join-Path $repo ('build/acceptance/'+$runPrefix+'-'+$stamp)}
$descriptor=Join-Path $output 'launch.json'
$manualDirectory=$env:MCVULKANRT_ACCEPTANCE_DIRECTORY
if($manualDirectory){
    $manualDirectory=[IO.Path]::TrimEndingDirectorySeparator([IO.Path]::GetFullPath($manualDirectory))
    if($output.Equals($manualDirectory,[StringComparison]::OrdinalIgnoreCase) -or
       $output.StartsWith($manualDirectory+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)){
        throw 'Use an OutputDirectory outside the HMCL instance'
    }
}
$runDirectory=if($visible){$manualDirectory}else{Join-Path $output 'game'}
if(!$runDirectory){throw 'Set the user-level MCVULKANRT_ACCEPTANCE_DIRECTORY to the HMCL 26.2-RT-TEST instance directory'}
$reports=Join-Path $output 'benchmark'
$release=Join-Path $output 'inspection-finished'
if($visible -and (!(Test-Path -LiteralPath (Join-Path $runDirectory '26.2-RT-TEST.json') -PathType Leaf) -or
   !(Test-Path -LiteralPath (Join-Path $runDirectory '26.2-RT-TEST.jar') -PathType Leaf))){
    throw "The configured Minecraft acceptance instance is missing its 26.2-RT-TEST profile: $runDirectory"
}
if($RtxptRuntime){
    $RtxptRuntime=[IO.Path]::GetFullPath($RtxptRuntime,$repo)
    if(!$JvmHost){$JvmHost=Join-Path $RtxptRuntime 'rtrenderer_jvm_host.exe'}
}
if(!$JvmHost){$JvmHost=$env:RTR_JVM_HOST}
if(!$JvmHost){
    $hostRoot=Join-Path $env:LOCALAPPDATA 'RTRendererAPI/RTXPT'
    $discovered=Get-ChildItem -LiteralPath $hostRoot -Filter rtrenderer_jvm_host.exe -File -Recurse -ErrorAction SilentlyContinue |
        Where-Object {$visible -or (Test-Path -LiteralPath (Join-Path $_.DirectoryName 'D3D12/D3D12Core.dll') -PathType Leaf)} |
        Sort-Object LastWriteTimeUtc -Descending | Select-Object -First 1
    if($discovered){$JvmHost=$discovered.FullName}
}
if(!$JvmHost){throw 'Specify a native JVM launcher with -JvmHost, RTR_JVM_HOST, or -RtxptRuntime <bin directory>'}
$JvmHost=[IO.Path]::GetFullPath($JvmHost,$repo)
if(!$visible){
    & (Join-Path $PSScriptRoot 'Start-AcceptanceSuite.ps1') -JvmHost $JvmHost -RunDirectory $runDirectory -RtxptRuntime $RtxptRuntime
}elseif(!(Test-Path -LiteralPath $JvmHost -PathType Leaf)){
    throw "Native JVM host is missing: $JvmHost"
}
if(!$GradleExecutable){$GradleExecutable=Join-Path $repo 'gradlew.bat'}
if(!(Test-Path -LiteralPath $GradleExecutable -PathType Leaf)){throw 'Gradle executable is missing'}
$arguments=@('--offline','--no-daemon','--no-parallel','--max-workers=1','--console=plain','prepareAcceptanceClient',
    '-PacceptanceSuite','-PrtOnly',"-PacceptanceRunDirectory=$runDirectory","-PbenchmarkOutput=$reports",
    "-PacceptanceLaunchDescriptor=$descriptor","-PacceptanceJvmHost=$JvmHost","-PbenchmarkWidth=$Width","-PbenchmarkHeight=$Height",
    "-PbenchmarkRenderDistance=$RenderDistance","-PshadowScale=$ShadowScale","-PacceptanceHeap=$Heap")
if($InitScript){$arguments+=@('-I',[IO.Path]::GetFullPath($InitScript,$repo))}
if($FrameDeliveryProbe){$arguments+='-PframeDeliveryProbe='+[IO.Path]::GetFullPath($FrameDeliveryProbe,$repo)}
if($FrameGenerationSdk){$arguments+='-PframeGenerationSdk='+[IO.Path]::GetFullPath($FrameGenerationSdk,$repo)}
if($DisableFrameGeneration){$arguments+='-PframeGeneration=false'}
switch($Suite){
    'HiddenCombinedStress' {$arguments+=@('-PcombinedStress','-PfastFlight','-PnormalTerrain','-PcreativeBenchmark')}
    'WindowedCombinedStress' {$arguments+=@('-PcombinedStress','-PvisibleAcceptance','-PnormalTerrain','-PcreativeBenchmark')}
    'HiddenFastFlight' {$arguments+=@('-PfastFlight','-PnormalTerrain','-PcreativeBenchmark')}
    'HiddenRainShadows' {$arguments+=@('-PrainShadowsAcceptance','-PnormalTerrain')}
    'WindowedManual' {$arguments+=@('-PvisibleAcceptance','-PmanualAcceptanceOnly','-PnormalTerrain','-PcreativeBenchmark',"-PacceptanceReleaseFile=$release")}
    'LightingCorrectness' {$arguments+='-PlightBrightnessTest'}
    'ChunkBuild' {$arguments+=@('-PchunkBuildSmoke','-Pdisabled=true','-PhideHud=true')}
    'AtmosphericFog' {$arguments+='-PatmosphericFogTest'}
    'CinematicAtmosphere' {$arguments+='-PcinematicAtmosphereTest'}
    'OreVeins' {$arguments+='-PoreVeinTest'}
    'OpticalCaustics' {$arguments+='-PopticalCausticTest'}
    'LocalCaustics' {$arguments+='-PlocalCausticTest'}
    'TorchCorners' {$arguments+='-PtorchCornerTest'}
    'LampFaces' {$arguments+='-PlampFaceTest'}
    'WaterfallFaces' {$arguments+=@('-PwaterfallFacesTest','-PhideHud')}
    'ModelGlass' {$arguments+=@('-PtorchCornerTest',"-PmodelGlassFixtureSlab=$FixtureSlab")}
    'ContentBlocks' {$arguments+='-PcontentBlocksTest'}
}
if($RainShadows){
    if($Suite -ne 'WindowedManual'){throw 'RainShadows requires WindowedManual'}
    $arguments+='-PrainShadowsAcceptance'
}
if($Suite -eq 'VanillaWaterSmoke'){$arguments+=@('-PvanillaWaterSmoke','-PvanillaWater')}
if($Suite -eq 'WaterSweep'){$arguments+="-PwaterSweepRoute=$WaterSweepRoute"}
if($CombinedStressSave){$arguments+='-PcombinedStress1122'}
if($CompositionSave){$arguments+=@('-PcaptureWorldStages=true',"-PcapturePose=$CompositionPose","-PcaptureFrames=$CompositionFrames")}
if($VanillaWater){$arguments+='-PvanillaWater'}
if($WaterSweepTiming){$arguments+='-PwaterSweepTiming'}
if($WaterSweepSteadyTimingCycles){$arguments+="-PwaterSweepSteadyTimingCycles=$WaterSweepSteadyTimingCycles"}
if($Suite -eq 'WaterSweep'){$arguments+="-PwaterSweepMotion=$WaterSweepMotion"}
if($WaterSweepStaticOccluders){
    if($Suite -ne 'WaterSweep' -or $visible -or $WaterSweepTiming){throw 'Static occluders require an isolated visual WaterSweep'}
    $arguments+='-PwaterSweepStaticOccluders=true'
}
if($WaterSweepSkipOpticalDiffuse){$arguments+='-PdisableOpticalDiffuse'}
if($DebugSpecularPlane){$arguments+='-PdebugSpecularPlane'}
if($DielectricProbeScene){$arguments+='-PdielectricProbeScene='+$DielectricProbeScene}
if($DielectricStageOutput){$arguments+='-PdielectricStageOutput='+[IO.Path]::GetFullPath($DielectricStageOutput,$repo)}
if($DielectricStagePhases){$arguments+='-PdielectricStagePhases='+$DielectricStagePhases}
if($RtxptRuntime){
    $arguments+="-PacceptanceRtxptRuntime=$RtxptRuntime"
}
$plan=[ordered]@{schema=1;suite=$Suite;descriptor=$descriptor;directory=$output;runDirectory=$runDirectory;
    reports=$reports;releaseFile=$release;width=$Width;height=$Height;renderDistance=$RenderDistance;shadowScale=$ShadowScale;
    windowVisible=$visible;clientStarted=$false;heap=$Heap;gradleArguments=$arguments}
if($PlanOnly){[pscustomobject]$plan;return}
$fixtureJars=@(foreach($mod in $FixtureMods){(Get-Item -LiteralPath $mod -ErrorAction Stop).FullName})
. (Join-Path $PSScriptRoot 'AcceptancePreparation.ps1')
Invoke-AcceptancePreparation -Plan $plan -Repository $repo -GradleExecutable $GradleExecutable `
    -MemoryLimitGB 0 -MemoryLogPath (Join-Path $output 'prepare-memory.csv')
$utf8=[Text.UTF8Encoding]::new($false)
foreach($jar in $fixtureJars){Copy-Item -LiteralPath $jar -Destination (Join-Path $output 'mods') -ErrorAction Stop}
if($CombinedStressSave){
    $fixtureWorld=Join-Path $runDirectory 'saves/combined-stress-fixture'
    & robocopy.exe $CombinedStressSave $fixtureWorld /E /XF session.lock /XJ /R:0 /W:0 /NFL /NDL /NJH /NJS /NP | Out-Null
    if($LASTEXITCODE -ge 8){throw "Could not copy combined stress fixture (robocopy exit $LASTEXITCODE)"}
    $launch=Get-Content -LiteralPath $descriptor -Raw -Encoding UTF8|ConvertFrom-Json
    $modFlag=@($launch.vm | Where-Object {$_.StartsWith('-Dfabric.addMods=',[StringComparison]::Ordinal)})
    if($modFlag.Count -ne 1){throw 'Combined stress requires exactly one packaged MCVulkanRT artifact'}
    $fixture=[ordered]@{route='1122-combined-stress'; vanillaWater=$false;
        levelDatSha256=(Get-FileHash -LiteralPath (Join-Path $fixtureWorld 'level.dat')).Hash;
        modJarSha256=(Get-FileHash -LiteralPath $modFlag[0].Substring('-Dfabric.addMods='.Length)).Hash;
        jvmHostSha256=$launch.hostSha256}
    if($RtxptRuntime){$fixture.rtxptDllSha256=(Get-FileHash -LiteralPath (Join-Path $RtxptRuntime 'rtrenderer_rtxpt.dll')).Hash}
    [IO.File]::WriteAllText((Join-Path $output 'combined-stress-fixture.json'),($fixture|ConvertTo-Json)+[Environment]::NewLine,$utf8)
}
if($Suite -eq 'WaterSweep'){
    $saves=Join-Path $runDirectory 'saves'
    New-Item -ItemType Directory -Path $saves -Force | Out-Null
    $fixtureWorld=Join-Path $saves 'water-sweep'
    if($WaterSweepStaticOccluders){
        & robocopy.exe $WaterSweepSave $fixtureWorld /E /XD entities /R:0 /W:0 /NFL /NDL /NJH /NJS /NP | Out-Null
        if($LASTEXITCODE -ge 8){throw "Could not copy static-occluder fixture (robocopy exit $LASTEXITCODE)"}
    }else{Copy-Item -LiteralPath $WaterSweepSave -Destination $fixtureWorld -Recurse}
    $savedLevel=Join-Path $saves 'water-sweep/level.dat'
    if(!(Test-Path -LiteralPath $savedLevel -PathType Leaf)){throw 'WaterSweep fixture copy is missing level.dat'}
    $launch=Get-Content -LiteralPath $descriptor -Raw -Encoding UTF8|ConvertFrom-Json
    $modFlag=@($launch.vm | Where-Object {$_.StartsWith('-Dfabric.addMods=',[StringComparison]::Ordinal)})
    if($modFlag.Count -ne 1){throw 'WaterSweep requires exactly one packaged MCVulkanRT artifact'}
    $modJar=$modFlag[0].Substring('-Dfabric.addMods='.Length)
    $fixture=[ordered]@{route=$WaterSweepRoute; vanillaWater=[bool]$VanillaWater;
        timingOnly=[bool]$WaterSweepTiming; motion=$WaterSweepMotion; skipOpticalDiffuse=[bool]$WaterSweepSkipOpticalDiffuse;
        staticOccluders=[bool]$WaterSweepStaticOccluders;
        levelDatSha256=(Get-FileHash -LiteralPath $savedLevel).Hash; modJarSha256=(Get-FileHash -LiteralPath $modJar).Hash;
        jvmHostSha256=$launch.hostSha256}
    if($RtxptRuntime){
        $fixture.rtxptDllSha256=(Get-FileHash -LiteralPath (Join-Path $RtxptRuntime 'rtrenderer_rtxpt.dll')).Hash
        foreach($stage in 'Deposit','Resolve'){
            $fixture["flux${stage}ShaderSha256"]=(Get-FileHash -LiteralPath (Join-Path $RtxptRuntime "AdapterShaders/app/ProcessingPasses/RtrNativeFlux$stage.bin")).Hash
        }
    }
    [IO.File]::WriteAllText((Join-Path $output 'water-fixture.json'),($fixture|ConvertTo-Json)+[Environment]::NewLine,$utf8)
}
$optionsPath=Join-Path $runDirectory 'options.txt'
if($Suite -in @('CinematicAtmosphere','LampFaces','OreVeins')){
    $source=if($CompositionSave){$CompositionSave}else{Join-Path $manualDirectory 'saves/1122'}
    if(!(Test-Path -LiteralPath (Join-Path $source 'level.dat'))){throw "$Suite requires the 1122 acceptance save"}
    $saveName=if($Suite -eq 'LampFaces'){'lamp-face-1122'}else{'atmosphere-fixture'}
    & robocopy.exe $source (Join-Path $runDirectory "saves/$saveName") /E /XF session.lock /XJ /R:0 /W:0 /NFL /NDL /NJH /NJS /NP | Out-Null
    if($LASTEXITCODE -ge 8){throw "Could not copy 1122 (robocopy exit $LASTEXITCODE)"}
}
$optionsLines=if(Test-Path -LiteralPath $optionsPath -PathType Leaf){[IO.File]::ReadAllLines($optionsPath,[Text.Encoding]::UTF8)}else{@()}
$anisotropyEntries=@($optionsLines|Where-Object {$_ -match '^maxAnisotropyBit:'})
$anisotropyValue=1
if($anisotropyEntries.Count -gt 0 -and $anisotropyEntries[-1] -match '^maxAnisotropyBit:([1-3])$'){$anisotropyValue=[int]$Matches[1]}
$optionsLines=@($optionsLines|Where-Object {$_ -notmatch '^maxAnisotropyBit:'})+"maxAnisotropyBit:$anisotropyValue"
[IO.File]::WriteAllLines($optionsPath,[string[]]$optionsLines,[Text.UTF8Encoding]::new($false))
Write-Output "ACCEPTANCE_PREPARED suite=$Suite clientStarted=false descriptor=$descriptor"

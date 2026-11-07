param(
    [Parameter(Mandatory=$true)][ValidatePattern('^[0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z]+(?:[.-][0-9A-Za-z]+)*)?$')][string]$RendererVersion,
    [Parameter(Mandatory=$true)][ValidateSet('compile','native','deep','off','package','manual')][string]$Mode,
    [Parameter(Mandatory=$true)][ValidatePattern('^[a-zA-Z0-9-]+$')][string]$RunTag,
    [switch]$AllowBusyGpu,
    [switch]$IncludeNativeControls,
    [switch]$SynchronousLighting,
    [switch]$SeparateLightingApply,
    [switch]$VisibleAcceptance,
    [string]$ProjectionClasses='',
    [string]$HostContractJar='',
    [switch]$InputContract,
    [switch]$FastFlight,
    [switch]$NativeMemoryProfile,
    [ValidateSet('summary','detail')][string]$NativeMemoryTracking='detail',
    [switch]$NormalTerrain,
    [ValidateRange(2,32)][int]$BenchmarkRenderDistance=12,
    [string]$ManualWorld='',
    [ValidateRange(640,7680)][int]$ManualWidth=1600,
    [ValidateRange(480,4320)][int]$ManualHeight=1000,
    [ValidateSet('off','summary','deep')][string]$ManualDiagnostics='off',
    [ValidateRange(0,64)][int]$CompilerCount=2
)
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
if($VisibleAcceptance -and $Mode -notin @('deep','off','manual')){throw 'VisibleAcceptance requires a client acceptance mode.'}
if($Mode -eq 'manual' -and !$VisibleAcceptance){throw 'Manual mode opens a visible client. Use hidden deep/off acceptance unless visible inspection was explicitly requested.'}
if($VisibleAcceptance -and $IncludeNativeControls){throw 'VisibleAcceptance starts with RT; omit IncludeNativeControls.'}
if($NativeMemoryProfile -and !($Mode -eq 'deep' -or ($Mode -eq 'manual' -and $ManualDiagnostics -eq 'deep'))){throw 'NativeMemoryProfile requires deep diagnostics.'}
$taskRoot=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$taskOutput=Join-Path $taskRoot "build/renderer-audit/$RunTag"
if(Test-Path -LiteralPath $taskOutput){throw "Run output already exists: $taskOutput"}
[IO.Directory]::CreateDirectory($taskOutput) | Out-Null
$taskJava=(Get-Command java -CommandType Application | Select-Object -First 1).Source
$taskGradle='LOCAL_ROOT/wrapper/dists/gradle-9.8.2-bin/8wepis63pzuhrlfaiy04bagwu/gradle-9.8.2/lib/gradle-gradle-cli-main-9.8.2.jar'
$taskArgs=@(switch($Mode){
    'compile' {@('compileJava','compileGametestJava','test','verifyRendererRuntime')}
    'native' {@('nativeLightingSmoke')}
    'deep' {@('runRtxptClientGameTest','-PterrainBenchmark','-PcostLevel=deep','-PbenchmarkWidth=2560','-PbenchmarkHeight=1600');if(!$IncludeNativeControls){'-PrtOnly'}}
    'off' {@('runRtxptClientGameTest','-PterrainBenchmark','-PdisableRenderDiagnostics','-PbenchmarkWidth=2560','-PbenchmarkHeight=1600');if(!$IncludeNativeControls){'-PrtOnly'}}
    'package' {@('build','verifyRendererRuntime')}
    'manual' {@('runRtxptClient','-PmanualPlay',"-PquickPlayWorld=$ManualWorld","-PclientWidth=$ManualWidth","-PclientHeight=$ManualHeight");if($ManualDiagnostics -eq 'off'){'-PdisableRenderDiagnostics'}else{"-PcostLevel=$ManualDiagnostics"}}
})
if($Mode -eq 'manual' -and (!$ManualWorld -or !(Test-Path -LiteralPath (Join-Path $ManualWorld 'level.dat')))){throw 'Manual mode requires an existing isolated test world.'}
if($Mode -in @('deep','off','manual')){$taskArgs=@('verifyRendererRuntime')+$taskArgs}
$taskPreparedLaunch=$Mode -in @('deep','off','manual')
$taskDescriptor=Join-Path $taskOutput 'native-launch.json'
if($taskPreparedLaunch){
    $taskArgs=@($taskArgs | ForEach-Object {
        if($_ -eq 'runRtxptClient'){'prepareRunRtxptClient'}
        elseif($_ -eq 'runRtxptClientGameTest'){'prepareRunRtxptClientGameTest'}
        else{$_}
    })
    $taskArgs+="-PrtxptLaunchDescriptor=$taskDescriptor"
}
if($InputContract){$taskArgs+='-PinputContract'}
if($FastFlight){
    $taskArgs+='-PfastFlight'
    if($Mode -in @('deep','off')){
        $taskArgs+='-PcreativeBenchmark'
        if(!$VisibleAcceptance){$taskArgs+='-PmovementOnly'}
    }
}
if($NativeMemoryProfile){$taskArgs+=@('-PnativeMemoryProfile',"-PnativeMemoryTracking=$NativeMemoryTracking")}
if($NormalTerrain){$taskArgs+='-PnormalTerrain'}
$taskArgs+="-PbenchmarkRenderDistance=$BenchmarkRenderDistance"
if($VisibleAcceptance){$taskArgs+='-PvisibleAcceptance'}
$taskArgs+=@("-Prenderer_version=$RendererVersion",'--no-daemon','--max-workers=1','--offline','--console=plain','--init-script',(Join-Path $PSScriptRoot 'renderer-repositories.init.gradle'))
$taskProjectionOverride=$null
if($HostContractJar){
    if($ProjectionClasses){throw 'Choose the unified host candidate or the old projection-only candidate.'}
    $taskCandidate=(Resolve-Path -LiteralPath $HostContractJar).Path
    $taskCandidateHash=(Get-FileHash -LiteralPath $taskCandidate -Algorithm SHA256).Hash.ToLowerInvariant()
    $taskProjectionOverride=@{path=$taskCandidate;sha256=$taskCandidateHash;kind='host-contract'}
    $taskCandidateGroovy=$taskCandidate.Replace('\','/').Replace("'","\'")
    $taskCandidateInit=Join-Path $taskOutput 'host-contract.init.gradle'
    [IO.File]::WriteAllText($taskCandidateInit,@"
gradle.projectsEvaluated {
    allprojects {
        tasks.withType(JavaExec).configureEach {
            classpath = files('$taskCandidateGroovy') + classpath
        }
        tasks.withType(JavaCompile).configureEach {
            classpath = files('$taskCandidateGroovy') + classpath
        }
        tasks.withType(Test).configureEach {
            classpath = files('$taskCandidateGroovy') + classpath
        }
    }
}
"@,[Text.UTF8Encoding]::new($false))
    $taskArgs+=@('--init-script',$taskCandidateInit)
}
if($ProjectionClasses){
    $taskProjectionPath=(Resolve-Path -LiteralPath $ProjectionClasses -ErrorAction Stop).Path
    $taskProjectionFiles=@(Get-ChildItem -LiteralPath $taskProjectionPath -Recurse -File)
    if($taskProjectionFiles.Count -ne 8){throw 'Expected exactly eight verified projection candidate classes.'}
    $taskProjectionOverride=@{path=$taskProjectionPath;classes=@($taskProjectionFiles | ForEach-Object {
        @{path=[IO.Path]::GetRelativePath($taskProjectionPath,$_.FullName);sha256=(Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()}
    })}
    $taskProjectionInit=Join-Path $taskOutput 'projection-candidate.init.gradle'
    $taskProjectionGroovy=$taskProjectionPath.Replace('\','/').Replace("'","\'")
    $taskProjectionScript=@"
gradle.projectsEvaluated {
    allprojects {
        tasks.withType(JavaExec).configureEach {
            if (name == 'runClientGameTest') {
                classpath = files('$taskProjectionGroovy') + classpath
                println('PROJECTION_CANDIDATE_CLASSPATH: ' + classpath.files.first())
            }
        }
    }
}
"@
    [IO.File]::WriteAllText($taskProjectionInit,$taskProjectionScript,[Text.UTF8Encoding]::new($false))
    $taskArgs+=@('--init-script',$taskProjectionInit)
}
# 8.0.0 enforces precompiled inputs in the native host/session unconditionally.
$env:RTR_RTXPT_BACKGROUND_WINDOW='1'
$env:RTR_RTXPT_DISABLE_SIGNAL_REUSE='1'
# Memory profiling uses JVM NMT/JFR and the external VMMap observer. The
# retired native resource-census switches have no implementation in this API.
$env:JAVA_TOOL_OPTIONS="$env:JAVA_TOOL_OPTIONS -Dfile.encoding=UTF-8"
$env:JAVA_TOOL_OPTIONS+=' -XX:-UseJVMCICompiler'
$env:JAVA_TOOL_OPTIONS+=" -Dmcvulkanrt.asyncLighting=$((!$SynchronousLighting).ToString().ToLowerInvariant())"
$env:JAVA_TOOL_OPTIONS+=" -Dmcvulkanrt.batchLighting=$((!$SeparateLightingApply).ToString().ToLowerInvariant())"
if($CompilerCount){$env:JAVA_TOOL_OPTIONS+=" -XX:CICompilerCount=$CompilerCount"}
$taskBenchmark="benchmark/$RunTag"
if($Mode -in @('deep','off','native','manual')){
    & (Join-Path $PSScriptRoot 'Measure-GpuBaseline.ps1') -Samples 3 -OutputDirectory $taskOutput
    $taskBaselineFile=(Get-ChildItem -LiteralPath $taskOutput -Filter 'gpu-baseline-*.json' | Select-Object -First 1).FullName
    $env:MCVULKANRT_GPU_BASELINE=$taskBaselineFile
    $taskBaseline=Get-Content -LiteralPath $taskBaselineFile -Raw -Encoding UTF8 | ConvertFrom-Json
    if(!$taskBaseline.absolute_fps_eligible -and !$AllowBusyGpu){throw 'Initial GPU baseline is busy or unavailable; no renderer launched.'}
}
if($Mode -in @('deep','off') -or ($Mode -eq 'manual' -and $ManualDiagnostics -ne 'off')){
    $taskDiagnostics=Join-Path $taskOutput 'diagnostics'
    $env:JAVA_TOOL_OPTIONS+=" -Dmcvulkanrt.benchmarkOutput=$taskBenchmark -Dmcvulkanrt.benchmarkWatchdog=true -Dmcvulkanrt.costDiagnosticDir=$taskDiagnostics"
    if($VisibleAcceptance){
        $taskAcceptanceRelease=Join-Path $taskOutput 'visual-inspection-finished'
        $env:JAVA_TOOL_OPTIONS+=" -Dmcvulkanrt.acceptanceReleaseFile=$taskAcceptanceRelease"
    }
}
$taskModules=@('renderer-api','renderer-rtxpt')
$taskArtifacts=@(foreach($taskModule in $taskModules){
    $taskJar=Join-Path 'LOCAL_ROOT/repository/top/ceroxe/rt' "$taskModule/$RendererVersion/$taskModule-$RendererVersion.jar"
    if(!(Test-Path -LiteralPath $taskJar)){throw "Missing Maven Local artifact: $taskJar"}
    @{module=$taskModule;path=$taskJar;sha256=(Get-FileHash -LiteralPath $taskJar -Algorithm SHA256).Hash.ToLowerInvariant()}
})
$taskSourceIdentity=@(Get-ChildItem -LiteralPath (Join-Path $taskRoot 'src/main'),(Join-Path $taskRoot 'src/gametest') -Recurse -File | Sort-Object FullName | ForEach-Object {
    @{path=[IO.Path]::GetRelativePath($taskRoot,$_.FullName);sha256=(Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()}
})
$taskContext=@{rendererVersion=$RendererVersion;mode=$Mode;runTag=$RunTag;startedUtc=[DateTime]::UtcNow.ToString('o');
    java=$taskJava;javaToolOptions=$env:JAVA_TOOL_OPTIONS;arguments=$taskArgs;modules=$taskArtifacts;sources=$taskSourceIdentity;
    benchmark=$taskBenchmark;diagnostics=$taskDiagnostics;hidden=(!$VisibleAcceptance);signalReuse=$false;compilerCount=$CompilerCount;
    visibleAcceptance=[bool]$VisibleAcceptance;acceptanceReleaseFile=$taskAcceptanceRelease;projectionCandidate=$taskProjectionOverride;
    acceptanceScenario=$(if($Mode -eq 'manual'){'manual-normal-terrain'}elseif($VisibleAcceptance){'motion-then-manual'}else{'standard'});
    movementMode=$(if($Mode -eq 'manual'){'manual-user-controlled'}elseif($FastFlight){'fast-flight'}elseif($VisibleAcceptance -or $InputContract){'survival-walk'}else{'spectator-fixed-route'});
    nativeControls=[bool]$IncludeNativeControls;asyncLighting=(!$SynchronousLighting);batchLighting=(!$SeparateLightingApply);
    lightingModel='host-response-ratio-v1';indirectSamples=0;reconstruction='none';encoding='compact-response-unorm8';
    absoluteFpsEligible=($null -ne $taskBaseline -and $taskBaseline.absolute_fps_eligible);
    busyGpuAuthorized=[bool]$AllowBusyGpu;
    inputContract=[bool]$InputContract;manualWorld=$ManualWorld;nativeMemoryProfile=[bool]$NativeMemoryProfile;nativeResourceCensus=$false;
    creativeBenchmark=($FastFlight -and $Mode -in @('deep','off'));movementOnly=($FastFlight -and !$VisibleAcceptance -and $Mode -in @('deep','off'));
    nativeResourceCensusUnavailable='No supported native resource-census interface';
    nativeMemoryTracking=$(if($NativeMemoryProfile){$NativeMemoryTracking}else{'off'});
    worldPreset=$(if($Mode -eq 'manual'){'existing-isolated-world'}elseif($NormalTerrain){'normal'}else{'amplified'});
    benchmarkRenderDistance=$(if($Mode -eq 'manual'){$null}else{$BenchmarkRenderDistance});
    sparseQueryControls=@{disableRegions=$env:RTR_RTXPT_DISABLE_SPARSE_REGIONS;disableNodeBounds=$env:RTR_RTXPT_DISABLE_SPARSE_NODE_BOUNDS;disableChannelExecutor=$env:RTR_RTXPT_DISABLE_SPARSE_CHANNEL_EXECUTOR;disableUploadCoalescing=$env:RTR_RTXPT_DISABLE_SPARSE_UPLOAD_COALESCING}}
[IO.File]::WriteAllText((Join-Path $taskOutput 'run.json'),($taskContext | ConvertTo-Json -Depth 8),[Text.UTF8Encoding]::new($false))
$ErrorActionPreference='Continue'
& $taskJava '-Xmx64m' '-Dfile.encoding=UTF-8' '-jar' $taskGradle @taskArgs *> (Join-Path $taskOutput 'run.log')
$taskExit=$LASTEXITCODE
$taskPrepareExit=$taskExit
if($taskExit -eq 0 -and $taskPreparedLaunch){
    Move-Item -LiteralPath (Join-Path $taskOutput 'run.log') -Destination (Join-Path $taskOutput 'prepare.log')
    $ErrorActionPreference='Stop'
    try{
        & (Join-Path $PSScriptRoot 'Invoke-PreparedRtxptClient.ps1') -Descriptor $taskDescriptor -LogPath (Join-Path $taskOutput 'run.log')
        $taskExit=$LASTEXITCODE
    }catch{
        $taskExit=1
        [IO.File]::WriteAllText((Join-Path $taskOutput 'launch-error.txt'),$_.ToString(),[Text.UTF8Encoding]::new($false))
        Write-Warning ('Prepared client launch failed: '+$_.Exception.Message)
    }
}
$taskResult=@{schema=1;exitCode=$taskExit;preparedLaunch=[bool]$taskPreparedLaunch;prepareExitCode=$taskPrepareExit;finishedUtc=[DateTime]::UtcNow.ToString('o')}
[IO.File]::WriteAllText((Join-Path $taskOutput 'run-result.json'),($taskResult|ConvertTo-Json),[Text.UTF8Encoding]::new($false))
if(Test-Path -LiteralPath (Join-Path $taskOutput 'run.log')){Get-Content -LiteralPath (Join-Path $taskOutput 'run.log') -Encoding UTF8 -Tail 35}
exit $taskExit

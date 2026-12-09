<# Capture a prepared hidden 1122 suite, or analyze an existing run without starting Minecraft. #>
[CmdletBinding(DefaultParameterSetName='Capture')]
param(
    [Parameter(Mandatory,ParameterSetName='Capture')][string]$Descriptor,
    [Parameter(Mandatory,ParameterSetName='Analyze')][string]$AnalyzeExisting,
    [string]$Baseline,
    [string]$VtuneExecutable='',
    [ValidateRange(60,3600)][int]$VtuneReportTimeoutSeconds=900,
    [Parameter(ParameterSetName='Capture')][ValidateRange(60,43200)][int]$TimeoutSeconds=900,
    [Parameter(ParameterSetName='Capture')][ValidateRange(0,43200)][int]$AttachTimeoutSeconds=0,
    [Parameter(ParameterSetName='Capture')][switch]$AttachAfterRenderInit,
    [Parameter(ParameterSetName='Capture')][ValidateRange(10,3600)][int]$VtuneFinalizeTimeoutSeconds=240,
    [Parameter(ParameterSetName='Capture')][ValidateRange(1,4096)][int]$NativeSlowFrameLimit=64,
    [Parameter(ParameterSetName='Capture')][ValidateRange(1,1000)][int]$NativeSlowFrameMillis=1,
    [switch]$RequireSteadyDeep
)
$ErrorActionPreference='Stop'
function Stop-CaptureProcess([Diagnostics.Process]$Process){
    if(!$Process -or $Process.HasExited){return}
    try{$Process.Kill($true)}catch [InvalidOperationException]{if(!$Process.HasExited){throw}}
    if(!$Process.WaitForExit(5000)){throw "Process $($Process.Id) did not stop after termination."}
}

$repo=(Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$analysisOnly=$PSCmdlet.ParameterSetName -eq 'Analyze'
if(!$analysisOnly -and !$VtuneExecutable){
    $vtuneCommand=Get-Command vtune.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if(!$vtuneCommand){throw 'Pass -VtuneExecutable or add vtune.exe to PATH.'}
    $VtuneExecutable=$vtuneCommand.Source
}
$python=(Get-Command python.exe -CommandType Application -ErrorAction Stop | Where-Object {$_.Source -notmatch '\\WindowsApps\\'} | Select-Object -First 1).Source
if(!$python){throw 'A real Python installation was not found; WindowsApps aliases are not used for analysis.'}
$jfrExe=(Get-Command jfr.exe -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
if($analysisOnly){
    $suiteDirectory=[IO.Path]::GetFullPath($AnalyzeExisting,$repo)
}else{
    $descriptorPath=[IO.Path]::GetFullPath($Descriptor,$repo)
    $suiteDirectory=Split-Path -Parent $descriptorPath
}
$manifest=Get-Content -LiteralPath (Join-Path $suiteDirectory 'suite.json') -Raw -Encoding UTF8|ConvertFrom-Json
if($manifest.windowVisible){throw 'Performance capture requires a hidden suite.'}
switch($manifest.suite){
    'WaterSweep' {
        $fixture=Get-Content -LiteralPath (Join-Path $suiteDirectory 'water-fixture.json') -Raw -Encoding UTF8|ConvertFrom-Json
        if($fixture.vanillaWater -isnot [bool] -or $fixture.route -ne 'ocean-floor' -or $fixture.vanillaWater -or !$fixture.timingOnly){throw 'WaterSweep capture requires timing-only ocean-floor with effect water.'}
        $windowBegin='WATER_SWEEP_TIMING_WINDOW_BEGIN'
    }
    'HiddenCombinedStress' {
        $fixture=Get-Content -LiteralPath (Join-Path $suiteDirectory 'combined-stress-fixture.json') -Raw -Encoding UTF8|ConvertFrom-Json
        if($fixture.vanillaWater -isnot [bool] -or $fixture.route -ne '1122-combined-stress' -or $fixture.vanillaWater){throw 'Combined stress capture requires the 1122 fixture with effect water.'}
        $windowBegin='COMBINED_STRESS_TIMING_WINDOW_BEGIN'
    }
    default {throw "Unsupported performance capture suite: $($manifest.suite)"}
}
if($manifest.width -ne 2560 -or $manifest.height -ne 1494){throw 'Keep the established 2560x1494 resolution.'}
$captureDirectory=Join-Path $suiteDirectory 'performance-capture'

if(!$analysisOnly){
    if(!(Test-Path -LiteralPath $VtuneExecutable -PathType Leaf)){throw "VTune not found: $VtuneExecutable"}
    $ownerPath=Join-Path $suiteDirectory 'native-launch-owner.json'
    $clientLog=Join-Path $suiteDirectory 'client.log'
    foreach($path in $captureDirectory,$ownerPath,(Join-Path $suiteDirectory 'client.log')){
        if(Test-Path -LiteralPath $path){throw "Already exists: $path. Use -AnalyzeExisting or prepare a fresh suite."}
    }
    $launch=Get-Content -LiteralPath $descriptorPath -Raw -Encoding UTF8|ConvertFrom-Json
    $pwsh=(Get-Command pwsh.exe -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
    $nativeDirectory=Join-Path $captureDirectory 'native'
    New-Item -ItemType Directory -Path $nativeDirectory -Force|Out-Null
    $vtuneDirectory=Join-Path $captureDirectory 'vtune-hotspots'
    $vm=@($launch.vm | Where-Object {
        $_ -notmatch '^-Dmcvulkanrt\.(nativeSlowFrames|nativeSlowFrameDirectory|nativeSlowFrameMillis|nativeSlowFrameLimit|nativeSlowFrameWindowOnly|componentTiming|componentTimingFile|frameTrace|frameTraceFile)(?:=|$)' -and
        $_ -notmatch '^-XX:StartFlightRecording='
    })
    $launch.vm=$vm+@(
        '-Dmcvulkanrt.nativeSlowFrames=true'
        '-Dmcvulkanrt.nativeSlowFrameWindowOnly=true'
        "-Dmcvulkanrt.nativeSlowFrameDirectory=$nativeDirectory"
        "-Dmcvulkanrt.nativeSlowFrameMillis=$NativeSlowFrameMillis"
        "-Dmcvulkanrt.nativeSlowFrameLimit=$NativeSlowFrameLimit"
        '-Dmcvulkanrt.componentTiming=true'
        "-Dmcvulkanrt.componentTimingFile=$captureDirectory\component-timing.csv"
        '-Dmcvulkanrt.frameTrace=true'
        "-Dmcvulkanrt.frameTraceFile=$captureDirectory\frame-trace.csv"
        ('-XX:StartFlightRecording=name=steady,settings=profile,disk=true,dumponexit=true,maxsize=0,filename='+($captureDirectory+'\steady.jfr').Replace('\','/'))
    )
    $descriptorTmp="$descriptorPath.perf.tmp"
    [IO.File]::WriteAllText($descriptorTmp,($launch|ConvertTo-Json -Depth 32)+[Environment]::NewLine,[Text.UTF8Encoding]::new($false))
    [IO.File]::Move($descriptorTmp,$descriptorPath,$true)
    $runnerOut=Join-Path $captureDirectory 'acceptance.stdout.log'
    $runnerErr=Join-Path $captureDirectory 'acceptance.stderr.log'
    $startScript=Join-Path $PSScriptRoot 'Start-AcceptanceSuite.ps1'
    $argsText="-NoProfile -File `"$startScript`" -Descriptor `"$descriptorPath`" -TimeoutSeconds $TimeoutSeconds -MemoryLimitGB 0"
    $state=[ordered]@{
        schema=1; runnerExitCode=$null; runnerTimedOut=$false
        vtuneStatus='pending'; vtuneExitCode=$null; vtuneDataLimit=0
        vtuneAttachRequestedUtc=$null; vtuneAttachTrigger=$null; vtuneTargetPid=$null
        processTreeMemoryLimitGB=0; jfrMaxSizeMiB=0; nativeSlowFrameLimit=$NativeSlowFrameLimit; nativeSlowFrameMillis=$NativeSlowFrameMillis; nativeSlowFrameWindowOnly=$true
        errors=@()
    }
    $runner=$null
    $vtuneProcess=$null
    $dumpProcess=$null
    $target=$null
    $statePath=Join-Path $captureDirectory 'capture-status.json'
    $state | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $statePath -Encoding utf8
    try{
        $runner=Start-Process -FilePath $pwsh -ArgumentList $argsText -WorkingDirectory $repo -WindowStyle Hidden -PassThru -RedirectStandardOutput $runnerOut -RedirectStandardError $runnerErr
        $wait=[Diagnostics.Stopwatch]::StartNew()
        $threadDumpRequested=$false
        $processLookupWarning=$false
        while(!$runner.HasExited){
            if($wait.Elapsed.TotalSeconds -ge ($TimeoutSeconds + 60)){
                $state.runnerTimedOut=$true
                throw "Hidden suite exceeded its outer deadline ($($TimeoutSeconds + 60)s)."
            }
            if($dumpProcess -and !$dumpProcess.HasExited -and $wait.Elapsed.TotalSeconds -ge $dumpDeadline){
                Stop-CaptureProcess $dumpProcess
                Write-Warning 'JVM thread dump timed out after 10s.'
            }
            if($state.vtuneStatus -ne 'pending'){
                Start-Sleep -Milliseconds 200
                continue
            }
            if(!$target -and (Test-Path -LiteralPath $ownerPath)){
                try{$owner=Get-Content -LiteralPath $ownerPath -Raw -Encoding UTF8|ConvertFrom-Json}catch{$owner=$null}
                if($owner){
                    try{
                        $target=Get-CimInstance Win32_Process -OperationTimeoutSec 3 -Filter "ParentProcessId=$([int]$owner.processId)" | Where-Object {$_.ExecutablePath -and $_.ExecutablePath.Equals([string]$launch.host,[StringComparison]::OrdinalIgnoreCase)} | Select-Object -First 1
                    }catch{
                        if(!$processLookupWarning){Write-Warning "Could not query the native host yet: $($_.Exception.Message)"}
                        $processLookupWarning=$true
                    }
                }
            }
            $markers=if(Test-Path -LiteralPath $clientLog){
                Select-String -LiteralPath $clientLog -Pattern ('\[jfr,startup\]\s+Started recording\b|Loading Minecraft .* with Fabric Loader|'+$windowBegin+' utc=') -ErrorAction SilentlyContinue | ForEach-Object Line
            }
            # A slow world startup is still eligible. The formal window is the default attach deadline.
            if($markers -match $windowBegin -or ($AttachTimeoutSeconds -gt 0 -and $wait.Elapsed.TotalSeconds -ge $AttachTimeoutSeconds)){
                $state.vtuneStatus='missed-attach-window'
                Write-Warning 'VTune missed the attach window. JFR and frame collection will continue.'
            }elseif($target -and $markers -and (!$AttachAfterRenderInit -or (Select-String -LiteralPath $clientLog -SimpleMatch 'Backend library:' -Quiet))){
                # Collector initialization can take longer than the WaterSweep warmup.
                # Attach once the JVM is running and trim its startup samples in the report.
                $state.vtuneAttachRequestedUtc=[DateTime]::UtcNow.ToString('o')
                $state.vtuneAttachTrigger=if($AttachAfterRenderInit){'render-initialized'}elseif($markers -match '\[jfr,startup\]'){'jfr-started'}else{'fabric-started'}
                $state.vtuneTargetPid=$target.ProcessId
                Write-Output "PERF_CAPTURE: attaching VTune hotspots to PID $($target.ProcessId) at $($state.vtuneAttachRequestedUtc) ($($state.vtuneAttachTrigger))."
                $vtuneArgs="-collect hotspots -target-pid=$($target.ProcessId) -data-limit=0 -result-dir=`"$vtuneDirectory`""
                try{
                    $vtuneProcess=Start-Process -FilePath $VtuneExecutable -ArgumentList $vtuneArgs -WindowStyle Hidden -PassThru `
                        -RedirectStandardOutput (Join-Path $captureDirectory 'vtune-hotspots.stdout.log') `
                        -RedirectStandardError (Join-Path $captureDirectory 'vtune-hotspots.stderr.log')
                    $state.vtuneStatus='started'
                }catch{
                    Write-Warning "VTune did not start: $_. Continuing to preserve the other measurements."
                    $state.vtuneStatus='launch-failed'
                    $state.errors+=$_.Exception.Message
                }
            }
            if($target -and !$markers -and !$threadDumpRequested -and $wait.Elapsed.TotalSeconds -ge 60){
                $threadDumpRequested=$true
                $jcmd=(Get-Command jcmd.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1).Source
                if($jcmd){
                    try{
                        $dumpProcess=Start-Process -FilePath $jcmd -ArgumentList @($target.ProcessId,'Thread.print','-l') -WindowStyle Hidden -PassThru `
                            -RedirectStandardOutput (Join-Path $captureDirectory 'startup-thread-dump.txt') `
                            -RedirectStandardError (Join-Path $captureDirectory 'startup-thread-dump.stderr.log')
                        $dumpDeadline=$wait.Elapsed.TotalSeconds + 10
                    }catch{Write-Warning "Could not request the startup thread dump: $_"}
                }else{Write-Warning 'No JVM startup marker after 60s and jcmd is unavailable.'}
            }
            Start-Sleep -Milliseconds 200
        }
        $state.runnerExitCode=$runner.ExitCode
        Write-Output "PERF_CLIENT_EXIT: code=$($state.runnerExitCode)"
        if($state.vtuneStatus -eq 'pending'){$state.vtuneStatus='client-exited-before-attach'}
        if($vtuneProcess){
            Write-Output "PERF_VTUNE_FINALIZE: collector PID=$($vtuneProcess.Id)"
            if(!$vtuneProcess.WaitForExit($VtuneFinalizeTimeoutSeconds * 1000)){
                $state.vtuneStatus='finalization-timeout'
                $state.errors+="VTune collector did not finalize within ${VtuneFinalizeTimeoutSeconds}s."
            }else{
                $state.vtuneExitCode=$vtuneProcess.ExitCode
                $state.vtuneStatus=if($state.vtuneExitCode -eq 0){'completed'}else{'failed'}
            }
        }
    }catch{
        $state.errors+=$_.Exception.Message
        Write-Warning $_.Exception.Message
    }finally{
        foreach($process in $dumpProcess,$vtuneProcess,$runner){
            if(!$process){continue}
            try{Stop-CaptureProcess $process}catch{$state.errors+=$_.Exception.Message}finally{$process.Dispose()}
        }
        $state | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath "$statePath.tmp" -Encoding utf8
        [IO.File]::Move("$statePath.tmp",$statePath,$true)
    }
}

$analysisArgs=@((Join-Path $PSScriptRoot 'Report-PerformanceCapture.py'),$suiteDirectory,'--jfr-exe',$jfrExe,'--vtune',$VtuneExecutable,'--vtune-report-timeout-seconds',[string]$VtuneReportTimeoutSeconds)
if($Baseline){$analysisArgs+=@('--baseline',[IO.Path]::GetFullPath($Baseline,$repo))}
$analysisArgs+='--require-complete'
if(!$analysisOnly -or $RequireSteadyDeep){$analysisArgs+='--require-steady-deep'}
Write-Output "PERF_ANALYSIS: exporting steady JFR and VTune data to $captureDirectory"
& $python @analysisArgs
if($LASTEXITCODE -ne 0){throw "Performance evidence is incomplete or invalid; inspect $captureDirectory."}

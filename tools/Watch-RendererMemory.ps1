param(
    [Parameter(Mandatory=$true)][string]$RunDirectory,
    [Parameter(Mandatory=$true)][string]$ProjectRoot,
    [long]$GrowthPrivateBytes=7000000000,
    [switch]$NativeAllocationStacks
)
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
$taskLog=Join-Path $RunDirectory 'run.log'
$taskEnded=Join-Path $RunDirectory 'launcher-ended'
$taskDeadline=[DateTime]::UtcNow.AddMinutes(5)
$taskClient=$null
while(!$taskClient){
    if(Test-Path -LiteralPath $taskEnded){exit 0}
    if([DateTime]::UtcNow -ge $taskDeadline){throw 'Client did not appear; observer will not launch one.'}
    $taskOwnerPath=Join-Path $RunDirectory 'native-launch-owner.json'
    if(Test-Path -LiteralPath $taskOwnerPath){
        $taskOwner=Get-Content -LiteralPath $taskOwnerPath -Raw -Encoding UTF8|ConvertFrom-Json
        $taskMatches=@(Get-CimInstance Win32_Process -Filter "Name='rtrenderer_jvm_host.exe'" | Where-Object {
            $_.ParentProcessId -eq $taskOwner.processId -and $_.ExecutablePath -eq $taskOwner.host
        })
    }else{
        $taskMatches=@(Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object {
            $_.CommandLine -and $_.CommandLine.Contains('net.fabricmc.devlaunchinjector.Main') -and $_.CommandLine.Contains($ProjectRoot)
        })
    }
    if($taskMatches.Count -gt 1){throw 'More than one matching client; refusing ambiguous capture.'}
    if($taskMatches.Count -eq 1){$taskClient=Get-Process -Id $taskMatches[0].ProcessId -ErrorAction SilentlyContinue}
    if(!$taskClient){Start-Sleep -Milliseconds 500}
}
$taskPid=$taskClient.Id
$taskFirstSeen=[DateTime]::UtcNow
$taskCaptured=[System.Collections.Generic.HashSet[string]]::new()
$taskAttempts=[System.Collections.Generic.List[object]]::new()
$taskReadyCapturedAt=$null
function Save-MemoryPhase([string]$phase){
    if(!$taskCaptured.Add($phase)){return}
    $taskStamp=[DateTime]::UtcNow
    try{
        & (Join-Path $PSScriptRoot 'Capture-RendererMemory.ps1') -RunDirectory $RunDirectory -TargetProcessId $taskPid -Immediate -SnapshotTag $phase -NativeDetail | Out-Null
        $taskAttempts.Add(@{phase=$phase;utc=$taskStamp.ToString('o');success=$true})
    }catch{
        $taskAttempts.Add(@{phase=$phase;utc=$taskStamp.ToString('o');success=$false;error=$_.Exception.Message})
    }
}
$taskAllocationTracer=$null
try{
    if($NativeAllocationStacks){
        $taskPython=(Get-Command python -CommandType Application|Select-Object -First 1).Source
        $taskAllocationArgs=@('-u',('"'+(Join-Path $PSScriptRoot 'Trace-RendererAllocations.py')+'"'),'--pid',"$taskPid",'--output',('"'+(Join-Path $RunDirectory 'native-allocations.jsonl')+'"'),'--duration-seconds','600')
        $taskAllocationTracer=Start-Process -FilePath $taskPython -ArgumentList $taskAllocationArgs -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $RunDirectory 'native-allocations.stdout.log') -RedirectStandardError (Join-Path $RunDirectory 'native-allocations.stderr.log')
    }
    while(Get-Process -Id $taskPid -ErrorAction SilentlyContinue){
        $taskCurrent=Get-Process -Id $taskPid -ErrorAction SilentlyContinue
        if(!$taskCurrent){break}
        $taskManual=$null
        if(Test-Path -LiteralPath $taskLog){$taskManual=Get-Content -LiteralPath $taskLog -Tail 80 -Encoding UTF8 | Select-String -SimpleMatch @('MANUAL_PLAY:','BENCHMARK_READY:') | Select-Object -Last 1}
        if($taskManual -and !$taskCaptured.Contains('baseline')){Save-MemoryPhase 'baseline';$taskReadyCapturedAt=[DateTime]::UtcNow}
        if($taskCurrent.PrivateMemorySize64 -ge $GrowthPrivateBytes -and !$taskCaptured.Contains('growth')){Save-MemoryPhase 'growth'}
        if($taskManual -and $taskReadyCapturedAt -and ([DateTime]::UtcNow-$taskReadyCapturedAt) -ge [TimeSpan]::FromSeconds(45) -and !$taskCaptured.Contains('plateau')){Save-MemoryPhase 'plateau'}
        if($taskManual -and $taskManual.Line.Contains('RT=DISABLED') -and $taskCaptured.Contains('baseline') -and !$taskCaptured.Contains('after-rt-release')){Save-MemoryPhase 'after-rt-release'}
        Start-Sleep -Milliseconds 500
    }
}finally{
    if($taskAllocationTracer -and !$taskAllocationTracer.WaitForExit(10000)){$taskAllocationTracer.Kill();Write-Warning 'Allocation tracer did not detach within 10 seconds.'}
    if(Test-Path -LiteralPath $RunDirectory){
        [IO.File]::WriteAllText((Join-Path $RunDirectory 'native-allocation-instrumentation.json'),(@{enabled=[bool]$NativeAllocationStacks;processId=$taskPid;fpsAcceptanceAllowed=!$NativeAllocationStacks;note='Allocation hooks add overhead; this run is attribution, not clean FPS acceptance. Pre-attachment allocations are unknown.'}|ConvertTo-Json),[Text.UTF8Encoding]::new($false))
        $taskSummary=@{processId=$taskPid;firstSeenUtc=$taskFirstSeen.ToString('o');endedUtc=[DateTime]::UtcNow.ToString('o');growthPrivateBytes=$GrowthPrivateBytes;attempts=@($taskAttempts.ToArray());keyboardOrMouseControl=$false;launchedClient=$false;note='VMMap/jcmd snapshots can perturb rendering; correlate snapshot times and exclude them from clean performance comparisons.'}
        [IO.File]::WriteAllText((Join-Path $RunDirectory 'memory-observer.json'),($taskSummary|ConvertTo-Json -Depth 8),[Text.UTF8Encoding]::new($false))
    }
}

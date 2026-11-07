param(
    [string]$RunTag='native-memory-root',
    [Parameter(Mandatory=$true)][string]$RendererVersion,
    [switch]$VirtualAllocationTrace,
    [switch]$NativeAllocationStacks,
    [ValidateSet('deep','manual')][string]$Mode='deep',
    [switch]$VisibleAcceptance,
    [switch]$AllowBusyGpu,
    [string]$ManualWorld='',
    [int]$ManualWidth=1600,
    [int]$ManualHeight=1000
)
$ErrorActionPreference='Stop'
$taskRoot=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$taskDirectory=Join-Path $taskRoot "build/renderer-audit/$RunTag"
if(Test-Path -LiteralPath $taskDirectory){throw "Run exists: $taskDirectory"}
$taskTrace=Join-Path $taskRoot "build/renderer-audit/$RunTag.etl"
# Current memory evidence is external VMMap plus JVM NMT/JFR. The native
# bridge does not expose the retired resource-census environment switches.
$taskObserver=$null
$taskTracing=$false
$taskTraceReceipt=Join-Path $taskRoot "build/renderer-audit/$RunTag-etw.json"
if($VirtualAllocationTrace){
    $taskStatus=(& wpr.exe -status 2>&1 | Out-String)
    if($taskStatus.Contains('WPR is not recording')){
        & wpr.exe -start VirtualAllocation -filemode
        $taskTracing=$LASTEXITCODE -eq 0
    }
    if(!$taskTracing){Write-Host 'VirtualAllocation not started; preserving other sessions and collecting VMMap/NMT/JFR/API evidence.'}
    [IO.File]::WriteAllText($taskTraceReceipt,(@{started=$taskTracing;ownerProcessId=$PID;profile='VirtualAllocation';trace=$taskTrace;startedUtc=[DateTime]::UtcNow.ToString('o')}|ConvertTo-Json),[Text.UTF8Encoding]::new($false))
}
try {
    $taskPowerShell=(Get-Command pwsh -CommandType Application|Select-Object -First 1).Source
    $taskArgs=@('-NoProfile','-File',('"'+(Join-Path $PSScriptRoot 'Invoke-RendererChecks.ps1')+'"'),'-RendererVersion',$RendererVersion,'-Mode',$Mode,'-RunTag',$RunTag,'-NativeMemoryProfile','-NativeMemoryTracking','detail')
    if($AllowBusyGpu){$taskArgs+='-AllowBusyGpu'}
    if($Mode -eq 'manual'){
        if(!$VisibleAcceptance -or !$ManualWorld){throw 'Manual memory run requires explicit visible acceptance and an isolated existing world.'}
        $taskArgs+=@('-VisibleAcceptance','-ManualWorld',('"'+$ManualWorld+'"'),'-ManualDiagnostics','deep','-ManualWidth',"$ManualWidth",'-ManualHeight',"$ManualHeight")
    }else{$taskArgs+=@('-FastFlight','-NormalTerrain','-BenchmarkRenderDistance','16')}
    $taskObserverArgs=@('-NoProfile','-File',('"'+(Join-Path $PSScriptRoot 'Watch-RendererMemory.ps1')+'"'),'-RunDirectory',('"'+$taskDirectory+'"'),'-ProjectRoot',('"'+$taskRoot+'"'))
    if($NativeAllocationStacks){$taskObserverArgs+='-NativeAllocationStacks'}
    $taskObserver=Start-Process -FilePath $taskPowerShell -ArgumentList $taskObserverArgs -WindowStyle Hidden -PassThru
    $taskChild=Start-Process -FilePath $taskPowerShell -ArgumentList $taskArgs -WindowStyle Hidden -Wait -PassThru
    $taskExit=$taskChild.ExitCode
} finally {
    if(Test-Path -LiteralPath $taskDirectory){[IO.File]::WriteAllText((Join-Path $taskDirectory 'launcher-ended'),[DateTime]::UtcNow.ToString('o'),[Text.UTF8Encoding]::new($false))}
    if($taskObserver -and !$taskObserver.WaitForExit(30000)){$taskObserver.Kill();Write-Warning 'Memory observer did not retire within 30 seconds.'}
    if($taskTracing){
        & wpr.exe -stop $taskTrace
        if($LASTEXITCODE -ne 0){Write-Error 'VirtualAllocation trace did not save'}
        $taskReceipt=Get-Content -LiteralPath $taskTraceReceipt -Raw -Encoding UTF8|ConvertFrom-Json
        $taskReceipt|Add-Member -NotePropertyName stoppedUtc -NotePropertyValue ([DateTime]::UtcNow.ToString('o')) -Force
        [IO.File]::WriteAllText($taskTraceReceipt,($taskReceipt|ConvertTo-Json),[Text.UTF8Encoding]::new($false))
    }
}
exit $taskExit

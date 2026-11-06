param([string]$RunTag='native-memory-root',[string]$RendererVersion='7.2.0-rc.9',[switch]$VirtualAllocationTrace)
$ErrorActionPreference='Stop'
$taskRoot=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$taskDirectory=Join-Path $taskRoot "build/renderer-audit/$RunTag"
if(Test-Path -LiteralPath $taskDirectory){throw "Run exists: $taskDirectory"}
$taskTrace=Join-Path $taskRoot "build/renderer-audit/$RunTag.etl"
$env:RTR_RTXPT_MEMORY_DIAGNOSTICS='1'
$env:RTR_RTXPT_MEMORY_LOG=Join-Path $taskRoot "build/renderer-audit/$RunTag-native.log"
$env:JAVA_TOOL_OPTIONS="$env:JAVA_TOOL_OPTIONS -XX:NativeMemoryTracking=detail"
$taskTracing=$false
if($VirtualAllocationTrace){
    & wpr.exe -start VirtualAllocation -filemode
    $taskTracing=$LASTEXITCODE -eq 0
    if(!$taskTracing){Write-Host 'System VirtualAllocation tracing unavailable; collecting in-process allocation and lifecycle evidence.'}
}
try {
    $taskPowerShell=(Get-Command pwsh -CommandType Application).Source
    $taskChild=Start-Process -FilePath $taskPowerShell -ArgumentList @('-NoProfile','-File',"`"$(Join-Path $PSScriptRoot 'Invoke-RendererChecks.ps1')`"",'-RendererVersion',$RendererVersion,'-Mode','deep','-RunTag',$RunTag,'-AllowBusyGpu') -WindowStyle Hidden -Wait -PassThru
    $taskExit=$taskChild.ExitCode
} finally {
    if($taskTracing){
        & wpr.exe -stop $taskTrace
        if($LASTEXITCODE -ne 0){Write-Error 'VirtualAllocation trace did not save'}
    }
}
exit $taskExit

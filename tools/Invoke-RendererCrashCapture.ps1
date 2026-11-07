<# Administrator-only, one-shot reproduction of the current formal runtime. #>
param([switch]$ValidateLauncher)
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
if($PSVersionTable.PSVersion.Major -lt 7){
    $taskNewShell=(Get-Command pwsh -CommandType Application|Select-Object -First 1).Source
    $taskRestart=@('-NoProfile','-ExecutionPolicy','Bypass','-File',$PSCommandPath)
    if($ValidateLauncher){$taskRestart+='-ValidateLauncher'}
    & $taskNewShell @taskRestart
    exit $LASTEXITCODE
}
# Children also resolve the same supported PowerShell, never the legacy host.
$env:Path=$PSHOME+';'+$env:Path
if($ValidateLauncher){
    & (Join-Path $PSScriptRoot 'Invoke-BoundedBuild.ps1') -FilePath (Join-Path $PSHOME 'pwsh.exe') -ArgumentList @('-NoProfile','-Command','exit 0') -WorkingDirectory ([IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))) -MemoryLimitGB 1 -BackgroundDesktop -TimeoutSeconds 15
    if($LASTEXITCODE -ne 0){throw 'Bounded launcher validation failed.'}
    Write-Output ('LAUNCHER_VALIDATED: PowerShell '+$PSVersionTable.PSVersion.ToString()+'; real bounded child exited 0; no recording or game launched.')
    exit 0
}
$taskIdentity=[Security.Principal.WindowsIdentity]::GetCurrent()
$taskPrincipal=[Security.Principal.WindowsPrincipal]::new($taskIdentity)
if(!$taskPrincipal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)){throw 'Run from an administrator PowerShell.'}
$taskRoot=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$taskTag='native-crash-capture-'+(Get-Date -Format 'yyyyMMdd-HHmmss')
$taskCapture=Join-Path $taskRoot ('build/renderer-audit/'+$taskTag+'-trace')
$taskRun=Join-Path $taskRoot ('build/renderer-audit/'+$taskTag)
[IO.Directory]::CreateDirectory($taskCapture)|Out-Null
$taskTrace=Join-Path $taskCapture 'native-allocations.etl'
$taskState=Join-Path $taskCapture 'capture-state.json'
$taskPowerShell=(Get-Command pwsh -CommandType Application|Select-Object -First 1).Source
$taskStatus=(& wpr.exe -status 2>&1|Out-String)
if(!$taskStatus.Contains('WPR is not recording')){throw "Another recording is active; it is preserved. $taskStatus"}
$taskActive=@(Get-CimInstance Win32_Process -Filter "Name='rtrenderer_jvm_host.exe'")
if($taskActive.Count){throw 'An existing renderer host is running; refusing an ambiguous reproduction.'}
$taskRecord=[ordered]@{schema=1;runTag=$taskTag;runDirectory=$taskRun;traceDirectory=$taskCapture;trace=$taskTrace;phase='starting';recordingStartedUtc=$null;recordingStoppedUtc=$null;clientExitCode=$null;traceExitCode=$null;saved=$false;fpsAcceptanceAllowed=$false}
function Save-CaptureState{[IO.File]::WriteAllText($taskState,($taskRecord|ConvertTo-Json),[Text.UTF8Encoding]::new($false))}
Save-CaptureState
& wpr.exe -start VirtualAllocation -filemode
if($LASTEXITCODE -ne 0){throw 'VirtualAllocation did not start; no client was launched.'}
$taskRecord.recordingStartedUtc=[DateTime]::UtcNow.ToString('o')
$taskRecord.phase='recording-before-client-launch'
Save-CaptureState
Write-Host "RECORDING: $taskTag. The hidden client starts only after this point."
$taskOldOptions=$env:JAVA_TOOL_OPTIONS
try{
    $env:JAVA_TOOL_OPTIONS=($taskOldOptions+' -Dfile.encoding=UTF-8 -Dtop.ceroxe.rt.rtxpt.cache=D:/RTRendererCache -Dmcvulkanrt.creativeBenchmark=true -Dmcvulkanrt.movementOnly=true').Trim()
    $taskRecord.phase='client-running';Save-CaptureState
    & (Join-Path $PSScriptRoot 'Invoke-BoundedBuild.ps1') -FilePath $taskPowerShell -ArgumentList @('-NoProfile','-File',(Join-Path $PSScriptRoot 'Invoke-RendererMemoryRoot.ps1'),'-RendererVersion','8.0.0','-RunTag',$taskTag,'-AllowBusyGpu') -WorkingDirectory $taskRoot -MemoryLimitGB 10 -MemoryLogPath (Join-Path $taskCapture 'process-memory.csv') -BackgroundDesktop -TimeoutSeconds 600
    $taskRecord.clientExitCode=$LASTEXITCODE
}finally{
    $env:JAVA_TOOL_OPTIONS=$taskOldOptions
    $taskRecord.phase='saving-trace';Save-CaptureState
    & wpr.exe -stop $taskTrace
    $taskRecord.traceExitCode=$LASTEXITCODE
    $taskRecord.recordingStoppedUtc=[DateTime]::UtcNow.ToString('o')
    $taskRecord.saved=($taskRecord.traceExitCode -eq 0 -and (Test-Path -LiteralPath $taskTrace))
    $taskRecord.phase=if($taskRecord.saved){'saved'}else{'save-failed'}
    Save-CaptureState
    Write-Host ("CAPTURE_RESULT: "+($taskRecord|ConvertTo-Json -Compress))
}
if(!$taskRecord.saved){throw 'Trace did not save successfully; inspect capture-state.json.'}
exit $taskRecord.clientExitCode

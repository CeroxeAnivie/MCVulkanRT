<# Run once from an administrator PowerShell. Never launches a game or changes user settings. #>
param(
    [Parameter(Mandatory=$true)][string]$OutputDirectory,
    [ValidateRange(60,3600)][int]$TimeoutSeconds=1200
)
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
$identity=[Security.Principal.WindowsIdentity]::GetCurrent()
$principal=[Security.Principal.WindowsPrincipal]::new($identity)
if(!$principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)){throw 'Run this script from an administrator PowerShell.'}
$directory=[IO.Path]::GetFullPath($OutputDirectory)
[IO.Directory]::CreateDirectory($directory)|Out-Null
$ready=Join-Path $directory 'trace-ready.json'
$stopped=Join-Path $directory 'trace-stopped.json'
$stop=Join-Path $directory 'stop-requested'
$trace=Join-Path $directory 'native-allocations.etl'
foreach($path in @($ready,$stopped,$stop,$trace)){if(Test-Path -LiteralPath $path){throw "Trace output already exists: $path"}}
$status=(& wpr.exe -status 2>&1|Out-String)
if(!$status.Contains('WPR is not recording')){throw "Another WPR recording may be active; it is preserved. $status"}
& wpr.exe -start VirtualAllocation -filemode
if($LASTEXITCODE -ne 0){throw "VirtualAllocation did not start: $LASTEXITCODE"}
$began=[DateTime]::UtcNow
$owner=@{schema=1;ownerProcessId=$PID;profile='VirtualAllocation';startedUtc=$began.ToString('o');trace=$trace;stopSignal=$stop;timeoutSeconds=$TimeoutSeconds}
$owned=$true
try {
    [IO.File]::WriteAllText($ready,($owner|ConvertTo-Json),[Text.UTF8Encoding]::new($false))
    Write-Host 'READY: native allocation stacks are recording. Leave this administrator window open; the task will stop and save it automatically.'
    while(!(Test-Path -LiteralPath $stop) -and ([DateTime]::UtcNow-$began).TotalSeconds -lt $TimeoutSeconds){Start-Sleep -Milliseconds 500}
}finally{
    if($owned){
        & wpr.exe -stop $trace
        $code=$LASTEXITCODE
        $result=@{schema=1;exitCode=$code;startedUtc=$began.ToString('o');finishedUtc=[DateTime]::UtcNow.ToString('o');trace=$trace;stopRequested=[bool](Test-Path -LiteralPath $stop);saved=($code -eq 0 -and (Test-Path -LiteralPath $trace))}
        [IO.File]::WriteAllText($stopped,($result|ConvertTo-Json),[Text.UTF8Encoding]::new($false))
        if(!$result.saved){throw "Native allocation trace did not save successfully: $code"}
        Write-Host "SAVED: $trace"
    }
}

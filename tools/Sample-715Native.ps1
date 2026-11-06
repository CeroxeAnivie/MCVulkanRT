param([int]$TargetProcessId,[string]$OutputFile,[int]$TargetThreadId=0)
$ErrorActionPreference='Stop'
Add-Type -Path (Join-Path $PSScriptRoot 'NativeStackSampler.cs')
$taskSymbols='<local-root>/code/APIs/RTRendererAPI/build/rtxpt-sdk/bin;<local-root>/code/APIs/RTRendererAPI/build/rtxpt-sdk/External/AgilitySDK/1.619.6/build/native/bin/x64'
if(!$TargetThreadId){
  for($taskAttempt=0;$taskAttempt -lt 40 -and !$TargetThreadId;$taskAttempt++){
    $taskDump = & jcmd $TargetProcessId Thread.print
    $taskLine = $taskDump | Where-Object { $_ -match '^"Render thread".*nid=(\w+)' } | Select-Object -First 1
    if($taskLine -match 'nid=(0x[0-9a-fA-F]+|[0-9]+)'){
        $TargetThreadId=if($Matches[1].StartsWith('0x')){[Convert]::ToInt32($Matches[1].Substring(2),16)}else{[int]$Matches[1]}
    }
    if(!$TargetThreadId){Start-Sleep -Milliseconds 500}
  }
}
if(!$TargetThreadId){throw 'Java render-thread native ID was not found'}
Write-Output "Native sample target PID=$TargetProcessId TID=$TargetThreadId"
[NativeStackSampler]::Run($TargetProcessId,$OutputFile,$taskSymbols,180,$TargetThreadId)

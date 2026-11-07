param(
    [Parameter(Mandatory=$true)][string]$RunDirectory,
    [Parameter(Mandatory=$true)][int]$TargetProcessId,
    [string]$VmmapPath='D:/VMMap/vmmap64.exe',
    [ValidateRange(0,[long]::MaxValue)][long]$TriggerPrivateBytes=0,
    [switch]$Immediate,
    [ValidatePattern('^$|^[a-zA-Z0-9-]+$')][string]$SnapshotTag='',
    [switch]$NativeDetail,
    [switch]$ClassHistogram
)
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
if($Immediate -and $TriggerPrivateBytes -gt 0){throw 'Choose immediate capture or a private-byte threshold.'}
$taskDirectory=[IO.Path]::GetFullPath($RunDirectory)
$taskLog=Join-Path $taskDirectory 'run.log'
$taskDeadline=[DateTime]::UtcNow.AddMinutes(4)
while($true){
    $taskObserved=Get-Process -Id $TargetProcessId -ErrorAction SilentlyContinue
    if(!$taskObserved){throw 'Target client exited before capture.'}
    if($Immediate){break}
    if($TriggerPrivateBytes -gt 0){
        if($taskObserved.PrivateMemorySize64 -ge $TriggerPrivateBytes){break}
    } elseif(Select-String -LiteralPath $taskLog -Pattern 'MOTION_RESULT: rt=true' -Quiet){break}
    if([DateTime]::UtcNow -ge $taskDeadline){throw 'Memory capture trigger did not arrive before the deadline.'}
    Start-Sleep -Milliseconds 250
}
$taskStarted=[DateTime]::UtcNow
$taskClient=Get-Process -Id $TargetProcessId
$taskBefore=$taskClient.PrivateMemorySize64
$taskSuffix=if($SnapshotTag){$SnapshotTag}elseif($Immediate){'baseline'}elseif($TriggerPrivateBytes -gt 0){'private-threshold'}else{'after-motion'}
$taskXml=Join-Path $taskDirectory "vmmap-$taskSuffix.xml"
$taskCapture=Start-Process -FilePath $VmmapPath -ArgumentList @('-accepteula','-p',"$TargetProcessId",('"'+$taskXml+'"')) -WindowStyle Hidden -PassThru
if(!$taskCapture.WaitForExit(20000)){$taskCapture.Kill();throw 'VMMap capture exceeded 20 seconds.'}
if(!(Test-Path -LiteralPath $taskXml)){throw "VMMap did not produce its XML snapshot; exit=$($taskCapture.ExitCode)"}
$taskJcmd='C:/Program Files/Java/graalvm-jdk-25.0.5.0.2+1.1/bin/jcmd.exe'
$taskNmtMode=if($NativeDetail){'detail'}else{'summary'}
& $taskJcmd $TargetProcessId VM.native_memory $taskNmtMode scale=KB *> (Join-Path $taskDirectory "nmt-$taskSuffix.txt")
if($LASTEXITCODE -ne 0){throw 'JVM native-memory summary failed.'}
& $taskJcmd $TargetProcessId GC.heap_info *> (Join-Path $taskDirectory "heap-$taskSuffix.txt")
if($LASTEXITCODE -ne 0){throw 'JVM heap summary failed.'}
if($ClassHistogram){
    & $taskJcmd $TargetProcessId GC.class_histogram *> (Join-Path $taskDirectory "heap-class-histogram-$taskSuffix.txt")
    if($LASTEXITCODE -ne 0){throw 'JVM live class histogram failed.'}
    & $taskJcmd $TargetProcessId GC.heap_info *> (Join-Path $taskDirectory "heap-after-histogram-$taskSuffix.txt")
}
$taskClient.Refresh()
$taskMetadata=@{processId=$TargetProcessId;snapshotTag=$taskSuffix;trigger=$(if($Immediate){'explicit immediate capture; may overlap measured movement'}elseif($TriggerPrivateBytes -gt 0){'private byte threshold; may overlap measured movement'}else{'after MOTION_RESULT, outside measured movement window'});
    triggerPrivateBytes=$TriggerPrivateBytes;
    startedUtc=$taskStarted.ToString('o');finishedUtc=[DateTime]::UtcNow.ToString('o');
    privateBytesBefore=$taskBefore;privateBytesAfter=$taskClient.PrivateMemorySize64;
    workingSetBytesAfter=$taskClient.WorkingSet64;vmmap=$VmmapPath;vmmapExit=$taskCapture.ExitCode;
    snapshot=$taskXml;nativeMemoryTracking=$taskNmtMode;liveClassHistogram=[bool]$ClassHistogram;
    measurementCaveat='VMMap and jcmd sampling can perturb subsequent rendering; class histogram forces GC when requested. Profile-run FPS is observational.'}
$taskMetadataFile=if($SnapshotTag -or $Immediate -or $TriggerPrivateBytes -gt 0){"memory-capture-$taskSuffix.json"}else{'memory-capture.json'}
[IO.File]::WriteAllText((Join-Path $taskDirectory $taskMetadataFile),($taskMetadata|ConvertTo-Json -Depth 4),[Text.UTF8Encoding]::new($false))
$taskMetadata | ConvertTo-Json -Depth 4

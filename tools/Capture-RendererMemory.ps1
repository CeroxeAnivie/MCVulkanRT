param(
    [Parameter(Mandatory=$true)][string]$RunDirectory,
    [Parameter(Mandatory=$true)][int]$TargetProcessId,
    [string]$VmmapPath='D:/VMMap/vmmap64.exe',
    [switch]$NativeDetail,
    [switch]$ClassHistogram
)
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
$taskDirectory=[IO.Path]::GetFullPath($RunDirectory)
$taskLog=Join-Path $taskDirectory 'run.log'
$taskDeadline=[DateTime]::UtcNow.AddMinutes(4)
while(!(Select-String -LiteralPath $taskLog -Pattern 'MOTION_RESULT: rt=true' -Quiet)){
    if([DateTime]::UtcNow -ge $taskDeadline){throw 'Movement window did not finish before the capture deadline.'}
    if(!(Get-Process -Id $TargetProcessId -ErrorAction SilentlyContinue)){throw 'Target client exited before capture.'}
    Start-Sleep -Milliseconds 250
}
$taskStarted=[DateTime]::UtcNow
$taskClient=Get-Process -Id $TargetProcessId
$taskBefore=$taskClient.PrivateMemorySize64
$taskXml=Join-Path $taskDirectory 'vmmap-after-motion.xml'
$taskCapture=Start-Process -FilePath $VmmapPath -ArgumentList @('-accepteula','-p',"$TargetProcessId",('"'+$taskXml+'"')) -WindowStyle Hidden -PassThru
if(!$taskCapture.WaitForExit(20000)){$taskCapture.Kill();throw 'VMMap capture exceeded 20 seconds.'}
if(!(Test-Path -LiteralPath $taskXml)){throw "VMMap did not produce its XML snapshot; exit=$($taskCapture.ExitCode)"}
$taskJcmd='C:/Program Files/Java/graalvm-jdk-25.0.5.0.2+1.1/bin/jcmd.exe'
$taskNmtMode=if($NativeDetail){'detail'}else{'summary'}
& $taskJcmd $TargetProcessId VM.native_memory $taskNmtMode scale=KB *> (Join-Path $taskDirectory 'nmt-after-motion.txt')
if($LASTEXITCODE -ne 0){throw 'JVM native-memory summary failed.'}
& $taskJcmd $TargetProcessId GC.heap_info *> (Join-Path $taskDirectory 'heap-after-motion.txt')
if($LASTEXITCODE -ne 0){throw 'JVM heap summary failed.'}
if($ClassHistogram){
    & $taskJcmd $TargetProcessId GC.class_histogram *> (Join-Path $taskDirectory 'heap-class-histogram.txt')
    if($LASTEXITCODE -ne 0){throw 'JVM live class histogram failed.'}
    & $taskJcmd $TargetProcessId GC.heap_info *> (Join-Path $taskDirectory 'heap-after-histogram.txt')
}
$taskClient.Refresh()
$taskMetadata=@{processId=$TargetProcessId;trigger='after MOTION_RESULT, outside measured movement window';
    startedUtc=$taskStarted.ToString('o');finishedUtc=[DateTime]::UtcNow.ToString('o');
    privateBytesBefore=$taskBefore;privateBytesAfter=$taskClient.PrivateMemorySize64;
    workingSetBytesAfter=$taskClient.WorkingSet64;vmmap=$VmmapPath;vmmapExit=$taskCapture.ExitCode;
    snapshot=$taskXml;nativeMemoryTracking=$taskNmtMode;liveClassHistogram=[bool]$ClassHistogram;
    measurementCaveat='VMMap and jcmd sampling can perturb subsequent rendering; class histogram forces GC when requested. Profile-run FPS is observational.'}
[IO.File]::WriteAllText((Join-Path $taskDirectory 'memory-capture.json'),($taskMetadata|ConvertTo-Json -Depth 4),[Text.UTF8Encoding]::new($false))
$taskMetadata | ConvertTo-Json -Depth 4

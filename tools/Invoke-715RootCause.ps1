param([string]$RunTag=(Get-Date -Format 'yyyyMMdd-HHmmss'))
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
$taskDir=Join-Path $PSScriptRoot "../build/api-715-root-cause-$RunTag"
[IO.Directory]::CreateDirectory($taskDir) | Out-Null
$taskRecording="diagnostics/render-cost/715-root-cause-$RunTag"
[IO.Directory]::CreateDirectory((Join-Path $PSScriptRoot "../run-client/clientGameTest/$taskRecording")) | Out-Null
& (Join-Path $PSScriptRoot 'Measure-GpuBaseline.ps1') -Samples 3 -OutputDirectory $taskDir
$env:MCVULKANRT_GPU_BASELINE=(Get-ChildItem $taskDir -Filter 'gpu-baseline-*.json' | Sort-Object LastWriteTime -Descending | Select-Object -First 1).FullName
$env:RTR_RTXPT_REQUIRE_PRECOMPILED='1'
$env:RTR_RTXPT_DISABLE_SIGNAL_REUSE='1'
$env:JAVA_TOOL_OPTIONS+=" -Dmcvulkanrt.benchmarkWatchdog=true -Dmcvulkanrt.benchmarkOutput=benchmark/api-715-root-cause-$RunTag -Dmcvulkanrt.costDiagnosticDir=$taskRecording"
$taskJava=(Get-Command java -CommandType Application | Select-Object -First 1).Source
$taskGradle='D:/.gradle/wrapper/dists/gradle-9.8.2-bin/8wepis63pzuhrlfaiy04bagwu/gradle-9.8.2/lib/gradle-gradle-cli-main-9.8.2.jar'
$taskArgs=@('-Xmx64m','-Dfile.encoding=UTF-8','-jar',$taskGradle,'runClientGameTest','-PmotionProbe','-PcostLevel=summary','-PbenchmarkWidth=2560','-PbenchmarkHeight=1600',"-PjfrProfile=$taskRecording/external-root",'--no-daemon','--offline','--console=plain','--init-script',(Join-Path $PSScriptRoot 'renderer-repositories.init.gradle'))
$taskBuild=Start-Process -FilePath $taskJava -ArgumentList $taskArgs -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $taskDir 'motion.log') -RedirectStandardError (Join-Path $taskDir 'motion-stderr.log')
$taskSampler=$null
$taskDeadline=[DateTime]::UtcNow.AddSeconds(120)
while(!$taskBuild.HasExited -and [DateTime]::UtcNow -lt $taskDeadline){
    $taskClient=Get-CimInstance Win32_Process -Filter "name = 'java.exe'" | Where-Object {$_.CommandLine -match 'net.fabricmc.devlaunchinjector.Main'} | Select-Object -First 1
    if($taskClient){
        $taskSampler=Start-Process -FilePath (Get-Process -Id $PID).Path -ArgumentList @('-NoProfile','-File',(Join-Path $PSScriptRoot 'Sample-715Native.ps1'),'-TargetProcessId',$taskClient.ProcessId,'-OutputFile',(Join-Path $taskDir 'native-stacks.jsonl')) -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $taskDir 'sampler.log') -RedirectStandardError (Join-Path $taskDir 'sampler-error.log')
        Write-Output "Native sampler attached to own test client PID=$($taskClient.ProcessId)"
        break
    }
    Start-Sleep -Milliseconds 250
}
$taskBuild.WaitForExit();$taskExit=$taskBuild.ExitCode
if($taskSampler){$taskSampler.WaitForExit();if($taskSampler.ExitCode -ne 0){$taskExit=1;Get-Content -LiteralPath (Join-Path $taskDir 'sampler-error.log')}}
else{throw 'No test client found for native stack sampler'}
Get-Content -LiteralPath (Join-Path $taskDir 'motion.log') -Tail 10
exit $taskExit

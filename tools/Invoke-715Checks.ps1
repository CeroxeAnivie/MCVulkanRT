param([ValidateSet('compile','native','deep','deep-performance','summary','off','color','package')][string]$Mode='compile', [switch]$AllowBusyGpu,
    [ValidatePattern('^[a-zA-Z0-9-]*$')][string]$RunTag='')
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
$taskOutput=Join-Path $PSScriptRoot '../build/api-715-audit'
[IO.Directory]::CreateDirectory($taskOutput) | Out-Null
$taskRun=if($RunTag){"$Mode-$RunTag"}else{$Mode}
$taskJava=(Get-Command java -CommandType Application | Select-Object -First 1).Source
$taskGradle='D:/.gradle/wrapper/dists/gradle-9.8.2-bin/8wepis63pzuhrlfaiy04bagwu/gradle-9.8.2/lib/gradle-gradle-cli-main-9.8.2.jar'
$taskArgs=@(switch($Mode){
    'compile' {@('compileJava','compileGametestJava','test','verifyRendererRuntime')}
    'native' {@('nativeLightingSmoke')}
    'deep' {@('runClientGameTest','-PterrainBenchmark','-PvalidateResize','-PnativeLightingAcceptance','-PcostLevel=deep')}
    'deep-performance' {@('runClientGameTest','-PterrainBenchmark','-PcostLevel=deep')}
    'summary' {@('runClientGameTest','-PterrainBenchmark','-PcostLevel=summary')}
    'off' {@('runClientGameTest','-PterrainBenchmark','-PdisableRenderDiagnostics')}
    'color' {@('runClientGameTest','-PcoloredLightTest','-PcostLevel=deep')}
    'package' {@('build','verifyRendererRuntime')}
})
$env:RTR_RTXPT_REQUIRE_PRECOMPILED='1'
$env:RTR_RTXPT_DISABLE_SIGNAL_REUSE='1'
if($Mode -in @('deep','deep-performance','summary','off','native','color')) {
    for($taskAttempt=0;$taskAttempt -lt 16;$taskAttempt++) {
        & (Join-Path $PSScriptRoot 'Measure-GpuBaseline.ps1') -Samples 3 -OutputDirectory (Join-Path $taskOutput $taskRun)
        $env:MCVULKANRT_GPU_BASELINE=(Get-ChildItem (Join-Path $taskOutput $taskRun) -Filter 'gpu-baseline-*.json' | Sort-Object LastWriteTime -Descending | Select-Object -First 1).FullName
        $taskBaseline=Get-Content -Raw -LiteralPath $env:MCVULKANRT_GPU_BASELINE -Encoding UTF8 | ConvertFrom-Json
        if($taskBaseline.absolute_fps_eligible -or $AllowBusyGpu -or $Mode -in @('native','color')){break}
        Write-Output 'GPU baseline above 10%; waiting before launching the performance client.'
        Start-Sleep -Seconds 10
    }
    if(!$taskBaseline.absolute_fps_eligible -and !$AllowBusyGpu -and $Mode -notin @('native','color')){throw 'GPU remained busy; performance client not launched. Baseline attempts retained.'}
}
if($Mode -in @('deep','deep-performance','summary','off','color')) {
    $taskArgs+=@('-PbenchmarkWidth=2560','-PbenchmarkHeight=1600')
    $env:JAVA_TOOL_OPTIONS += " -Dmcvulkanrt.benchmarkOutput=benchmark/api-715-$taskRun -Dmcvulkanrt.benchmarkWatchdog=true"
}
$ErrorActionPreference='Continue'
& $taskJava '-Xmx64m' '-Dfile.encoding=UTF-8' '-jar' $taskGradle @taskArgs '--no-daemon' '--offline' '--console=plain' '--init-script' (Join-Path $PSScriptRoot 'renderer-repositories.init.gradle') *> (Join-Path $taskOutput "$taskRun.log")
$taskExit=$LASTEXITCODE
Get-Content -LiteralPath (Join-Path $taskOutput "$taskRun.log") -Encoding UTF8 -Tail 40
exit $taskExit

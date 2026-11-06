param([ValidateSet('compile','native','terrain','color','package')][string]$Mode='compile')
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
$PSDefaultParameterValues['Out-File:Encoding']='utf8'
$taskOutput=Join-Path $PSScriptRoot '../build/api-714-audit'
[IO.Directory]::CreateDirectory($taskOutput) | Out-Null
$taskJava=(Get-Command java -CommandType Application | Select-Object -First 1).Source
$taskGradle='D:/.gradle/wrapper/dists/gradle-9.8.2-bin/8wepis63pzuhrlfaiy04bagwu/gradle-9.8.2/lib/gradle-gradle-cli-main-9.8.2.jar'
$taskArgs=@(switch($Mode){
    'compile' {@('compileJava','compileGametestJava','test','verifyRendererRuntime')}
    'native' {@('nativeLightingSmoke')}
    'terrain' {@('runClientGameTest','-PterrainBenchmark','-PvalidateResize','-PnativeLightingAcceptance','-PbenchmarkWidth=2560','-PbenchmarkHeight=1600','-PcostLevel=deep')}
    'color' {@('runClientGameTest','-PcoloredLightTest','-PbenchmarkWidth=2560','-PbenchmarkHeight=1600','-PcostLevel=deep')}
    'package' {@('build','verifyRendererRuntime')}
})
$env:RTR_RTXPT_REQUIRE_PRECOMPILED='1'
# Measure fresh lighting work rather than the new unchanged-input signal cache.
$env:RTR_RTXPT_DISABLE_SIGNAL_REUSE='1'
if($Mode -in @('terrain','native','color')) {
    & (Join-Path $PSScriptRoot 'Measure-GpuBaseline.ps1') -Samples 3 -OutputDirectory (Join-Path $taskOutput $Mode)
    $env:MCVULKANRT_GPU_BASELINE=(Get-ChildItem (Join-Path $taskOutput $Mode) -Filter 'gpu-baseline-*.json' | Sort-Object LastWriteTime -Descending | Select-Object -First 1).FullName
}
if($Mode -in @('terrain','color')) {
    $env:JAVA_TOOL_OPTIONS += ' -Dmcvulkanrt.benchmarkOutput=benchmark/api-714 -Dmcvulkanrt.benchmarkWatchdog=true'
}
# Windows PowerShell treats javac stderr notes as errors; the process exit code is authoritative.
$ErrorActionPreference='Continue'
& $taskJava '-Xmx64m' '-Dfile.encoding=UTF-8' '-jar' $taskGradle @taskArgs '--no-daemon' '--offline' '--console=plain' '--init-script' (Join-Path $PSScriptRoot 'renderer-repositories.init.gradle') *> (Join-Path $taskOutput "$Mode.log")
$taskExit=$LASTEXITCODE
$ErrorActionPreference='Stop'
Get-Content -LiteralPath (Join-Path $taskOutput "$Mode.log") -Encoding UTF8 -Tail 45
exit $taskExit

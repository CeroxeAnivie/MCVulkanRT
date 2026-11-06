<# A single bounded runner for the integrated Maven Local renderer version. #>
param(
    [ValidateSet('unit','native','smoke','world','disabled','showcase')][string]$Mode = 'unit',
    [string]$Reconstruction = 'rr',
    [string]$OutputDirectory = 'build/native-lighting-validation',
    [switch]$AllowRuntimeCompilation
)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$taskOutput = [IO.Path]::GetFullPath($OutputDirectory)
[IO.Directory]::CreateDirectory($taskOutput) | Out-Null
if ($AllowRuntimeCompilation) {
    Remove-Item Env:RTR_RTXPT_REQUIRE_PRECOMPILED -ErrorAction SilentlyContinue
    Write-Output 'SHADER_VALIDATION_MODE: diagnostic compiler fallback enabled; this run cannot pass strict release acceptance.'
} else {
    $env:RTR_RTXPT_REQUIRE_PRECOMPILED = '1'
    Write-Output 'SHADER_VALIDATION_MODE: strict packaged shaders; runtime compilation forbidden.'
}
if ($Mode -ne 'unit') {
    & (Join-Path $PSScriptRoot 'Measure-GpuBaseline.ps1') -Samples 5 -OutputDirectory $taskOutput
    $taskBaseline = Get-ChildItem -LiteralPath $taskOutput -Filter 'gpu-baseline-*.json' | Sort-Object LastWriteTime -Descending | Select-Object -First 1
    $env:MCVULKANRT_GPU_BASELINE = $taskBaseline.FullName
}
$taskArguments = switch ($Mode) {
    'unit' { @('test','build','compileGametestJava','verifyRendererRuntime') }
    'native' { @('nativeLightingSmoke') }
    'smoke' { @('runClientGameTest','-PrtxptSmoke','-PcostLevel=deep') }
    'world' { @('runClientGameTest','-PrtxptHistoryProbe=quality','-PcostLevel=deep') }
    'disabled' { @('runClientGameTest','-PrtxptSmoke','-PdisableRenderDiagnostics') }
    'showcase' { @('runClientGameTest','-PrtxptShowcase',"-PrtxptReconstruction=$Reconstruction",'-PcostLevel=deep') }
}
$taskJava = (Get-Command java -CommandType Application | Select-Object -First 1).Source
$taskJavaArgs = @('-Xmx64m','-Dfile.encoding=UTF-8','-classpath','gradle/wrapper/gradle-wrapper.jar','org.gradle.wrapper.GradleWrapperMain') + $taskArguments + @('--no-daemon','--offline','--console=plain')
$taskStarted = [DateTime]::UtcNow
& (Join-Path $PSScriptRoot 'Invoke-BoundedBuild.ps1') -FilePath $taskJava -ArgumentList $taskJavaArgs
$taskExit = $LASTEXITCODE
if ($taskExit -ne 0) { exit $taskExit }
if ($Mode -notin @('unit','native')) {
    $taskLog = Join-Path $PSScriptRoot '../run-client/clientGameTest/logs/latest.log'
    if (!(Test-Path -LiteralPath $taskLog) -or (Get-Item -LiteralPath $taskLog).LastWriteTimeUtc -lt $taskStarted) {
        throw 'Client acceptance did not produce a fresh log.'
    }
    $taskMarkers = switch ($Mode) {
        'smoke' { @('MCVULKANRT_RTXPT_SMOKE_OK:', 'MCVULKANRT_TERRAIN_RELEASE_OK:') }
        'disabled' { @('MCVULKANRT_DIAGNOSTICS_DISABLED_OK:', 'MCVULKANRT_TERRAIN_RELEASE_OK:') }
        'showcase' { @('MCVULKANRT_SHOWCASE_OK:', 'MCVULKANRT_TERRAIN_RELEASE_OK:') }
        'world' { @('MCVULKANRT_HISTORY_PROBE_OK:') }
    }
    $taskLogText = [IO.File]::ReadAllText([IO.Path]::GetFullPath($taskLog))
    foreach ($taskMarker in $taskMarkers) {
        if (!$taskLogText.Contains($taskMarker)) {
            throw "Client acceptance incomplete: missing final marker $taskMarker despite Gradle exit 0."
        }
    }
}
exit 0

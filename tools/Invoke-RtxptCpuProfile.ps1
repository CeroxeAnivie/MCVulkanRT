<# Run this script through Invoke-BoundedBuild.ps1 so the client and profiler share one Job limit. #>
param(
    [ValidateSet('Preflight','Showcase')][string]$Mode = 'Preflight',
    [string]$OutputDirectory = 'build/mc-705-validation',
    [string]$ValidationScript = 'tools/Invoke-RtxptValidation.ps1',
    [string]$SymbolsDirectory = ''
)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$taskOutput = [IO.Path]::GetFullPath($OutputDirectory)
[IO.Directory]::CreateDirectory($taskOutput) | Out-Null
$taskStamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$taskPrefix = Join-Path $taskOutput "native-cpu-$($Mode.ToLowerInvariant())-$taskStamp"
$taskSampler = Join-Path $taskOutput 'RtxptCpuSampler.exe'
$taskSource = Join-Path $PSScriptRoot 'RtxptCpuSampler.cpp'
$taskObject = Join-Path $taskOutput 'RtxptCpuSampler.obj'
$taskPdb = Join-Path $taskOutput 'RtxptCpuSampler.pdb'
$taskCompilerPdb = Join-Path $taskOutput 'RtxptCpuSampler-compiler.pdb'
& cl.exe /nologo /EHsc /std:c++17 /O2 /Zi "/Fd$taskCompilerPdb" "/Fo$taskObject" "/Fe$taskSampler" $taskSource /link /DEBUG "/PDB:$taskPdb"
if ($LASTEXITCODE -ne 0) { throw 'Native sampler compilation failed; client has not been launched.' }
& $taskSampler --self-test "$taskPrefix-selftest"
if ($LASTEXITCODE -ne 0) { throw 'Native sampler preflight failed; client has not been launched.' }
$taskSelfRows = Import-Csv -LiteralPath "$taskPrefix-selftest-stacks.csv"
if (!($taskSelfRows | Where-Object function -Match 'selfWork')) { throw 'Preflight could not resolve the worker stack; client has not been launched.' }
Write-Output 'NATIVE_CPU_PREFLIGHT_OK: sampled stacks and matching native function names verified without elevation.'
if ($Mode -eq 'Preflight') { exit 0 }
if (!$SymbolsDirectory -or !(Test-Path -LiteralPath (Join-Path $SymbolsDirectory 'rtrenderer_rtxpt.pdb'))) {
    throw 'Supply -SymbolsDirectory containing the matching rtrenderer_rtxpt.pdb; client has not been launched.'
}
$env:MCVULKANRT_NATIVE_SAMPLER = $taskSampler
$env:MCVULKANRT_NATIVE_SYMBOLS = [IO.Path]::GetFullPath($SymbolsDirectory)
$env:MCVULKANRT_NATIVE_PROFILE = $taskPrefix
$taskExit = 0
try {
        & (Join-Path $PSScriptRoot 'Measure-GpuBaseline.ps1') -Samples 5 -OutputDirectory $taskOutput
        $taskBaseline = Get-ChildItem -LiteralPath $taskOutput -Filter 'gpu-baseline-*.json' | Sort-Object LastWriteTime -Descending | Select-Object -First 1
        $env:MCVULKANRT_GPU_BASELINE = $taskBaseline.FullName
        $env:RTR_RTXPT_GPU_PROFILE = "$taskPrefix-gpu.csv"
        $env:RTR_RTXPT_GPU_PROFILE_STRIDE = '16'
        $env:RTR_RTXPT_GPU_PROFILE_WARMUP = '240'
        $env:RTR_RTXPT_PRESENTATION_TRACE = '1'
        $env:RTR_RTXPT_REQUIRE_PRECOMPILED = '1'
        $taskValidation = [IO.Path]::GetFullPath($ValidationScript)
        & cmd.exe /d /c ('powershell.exe -NoProfile -ExecutionPolicy Bypass -File "{0}" showcase rr > "{1}-client.log" 2>&1' -f $taskValidation,$taskPrefix)
        $taskExit = $LASTEXITCODE
} finally {
    [pscustomobject]@{ nativePrefix=$taskPrefix; clientLog="$taskPrefix-client.log"; gpu="$taskPrefix-gpu.csv"; validationExit=$taskExit } | ConvertTo-Json | Set-Content -LiteralPath "$taskPrefix.json" -Encoding UTF8
    Write-Output "NATIVE_CPU_CAPTURE_SAVED: $taskPrefix; validation exit=$taskExit"
}
exit $taskExit

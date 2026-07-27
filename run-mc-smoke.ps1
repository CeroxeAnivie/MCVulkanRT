[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$OutputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
[Console]::InputEncoding = [System.Text.UTF8Encoding]::new($false)

$repositoryRoot = $PSScriptRoot
# Windows PowerShell 5.1 decodes a UTF-8 script without a BOM through the active
# ANSI code page. Keep the source ASCII-only so the fixed Unicode game path is
# reconstructed identically under both Windows PowerShell 5.1 and PowerShell 7.
$gameUserDirectory = -join ([char[]](0x9648, 0x51A0, 0x6865, 0x4E13, 0x7528))
$versionDirectory = Join-Path "D:\$gameUserDirectory" 'soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST'
$sourceJar = Join-Path $repositoryRoot 'build\libs\MCVulkanRT-0.1.0.jar'
$deployedJar = Join-Path $versionDirectory 'mods\MCVulkanRT-0.1.0.jar'
$optionsPath = Join-Path $versionDirectory 'options.txt'
$expectedRenderDistance = 32

if (-not (Test-Path -LiteralPath $sourceJar -PathType Leaf)) {
    throw "Remapped jar is missing: $sourceJar. Run .\gradlew.bat remapJar first."
}
if (-not (Test-Path -LiteralPath $optionsPath -PathType Leaf)) {
    throw "Minecraft options file is missing: $optionsPath"
}

$renderDistanceLine = Get-Content -LiteralPath $optionsPath -Encoding UTF8 |
    Where-Object { $_ -match '^renderDistance:' } |
    Select-Object -First 1
if ($renderDistanceLine -ne "renderDistance:$expectedRenderDistance") {
    throw "Smoke requires renderDistance:$expectedRenderDistance, found '$renderDistanceLine'."
}

Copy-Item -LiteralPath $sourceJar -Destination $deployedJar -Force
$sourceHash = (Get-FileHash -LiteralPath $sourceJar -Algorithm SHA256).Hash
$deployedHash = (Get-FileHash -LiteralPath $deployedJar -Algorithm SHA256).Hash
if ($sourceHash -ne $deployedHash) {
    throw "Deployed remapped jar hash mismatch: source=$sourceHash deployed=$deployedHash"
}
Write-Output "deployedRemappedJarSha256=$deployedHash"

$smokeArguments = @(
    (Join-Path $repositoryRoot 'tools\run_mc_smoke.py')
    '--version-dir', $versionDirectory
    '--timeout', '120'
    '--width', '2560'
    '--height', '1440'
    '--max-heap', '5G'
    '--enable-smoke-causality'
    '--memory-audit'
    '--require-runtime-dispatch'
    '--require-world-tlas-dispatch'
    '--require-gpu-shared-presentation'
    '--require-gated-presentation'
    '--smoke-block-mutation'
    '--smoke-dynamic-view'
    '--smoke-residency-traverse'
    '--smoke-residency-traverse-direction-degrees', '0'
    '--smoke-residency-traverse-speed', '32'
    '--smoke-residency-traverse-distance', '1536'
)

& python @smokeArguments
exit $LASTEXITCODE

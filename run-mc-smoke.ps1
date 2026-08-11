[CmdletBinding()]
param(
    [ValidateSet('g0', 'g1', 'g2', 'g3', 'g4', 'g5', 'g6', 'g7')]
    [string]$GateStage = 'g0',
    [ValidateRange(20, 120)]
    [int]$TimeoutSeconds = 40,
    [ValidateRange(320, 7680)]
    [int]$Width = 2560,
    [ValidateRange(240, 4320)]
    [int]$Height = 1440,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
$OutputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
[Console]::InputEncoding = [System.Text.UTF8Encoding]::new($false)

$repositoryRoot = $PSScriptRoot
# Windows PowerShell 5.1 decodes a UTF-8 script without a BOM through the active
# ANSI code page. Keep the source ASCII-only so the fixed Unicode game path is
# reconstructed identically under both Windows PowerShell 5.1 and PowerShell 7.
$gameUserDirectory = -join ([char[]](0x9648, 0x51A0, 0x6865, 0x4E13, 0x7528))
$versionDirectory = Join-Path "D:\$gameUserDirectory" 'soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST'
$gradleProperties = Join-Path $repositoryRoot 'gradle.properties'
if (-not (Test-Path -LiteralPath $gradleProperties -PathType Leaf)) {
    throw "Gradle properties are missing: $gradleProperties"
}
$modVersionLine = Get-Content -LiteralPath $gradleProperties -Encoding UTF8 |
    Where-Object { $_ -match '^\s*mod_version\s*=\s*(\S+)\s*$' } |
    Select-Object -First 1
if ($null -eq $modVersionLine -or $modVersionLine -notmatch '^\s*mod_version\s*=\s*(\S+)\s*$') {
    throw "mod_version is missing or malformed in $gradleProperties"
}
$modVersion = $Matches[1]
$artifactName = "MCVulkanRT-$modVersion.jar"
$sourceJar = Join-Path $repositoryRoot "build\libs\$artifactName"
$deployedJar = Join-Path $versionDirectory "mods\$artifactName"

if (-not $DryRun) {
    # The host gates compile classes but do not imply that the remapped Loom
    # artifact is current. Always materialize the candidate from this source
    # tree before deployment; otherwise a previous build/libs JAR can silently
    # run and invalidate every subsequent smoke observation.
    $gradleWrapper = Join-Path $repositoryRoot 'gradlew.bat'
    if (-not (Test-Path -LiteralPath $gradleWrapper -PathType Leaf)) {
        throw "Gradle wrapper is missing: $gradleWrapper"
    }
    Write-Output "buildingRemappedJar=$sourceJar"
    & $gradleWrapper 'remapJar' '--console=plain'
    if ($LASTEXITCODE -ne 0) {
        throw "remapJar failed with exit code $LASTEXITCODE"
    }
}
if (-not (Test-Path -LiteralPath $sourceJar -PathType Leaf)) {
    throw "Remapped jar is missing after build: $sourceJar"
}
if (-not $DryRun) {
    $modsDirectory = Split-Path -Parent $deployedJar
    if (-not (Test-Path -LiteralPath $modsDirectory -PathType Container)) {
        New-Item -ItemType Directory -Path $modsDirectory -Force | Out-Null
    }
    Copy-Item -LiteralPath $sourceJar -Destination $deployedJar -Force
}
$sourceHash = (Get-FileHash -LiteralPath $sourceJar -Algorithm SHA256).Hash
$deployedHash = if ($DryRun) {
    $sourceHash
} else {
    (Get-FileHash -LiteralPath $deployedJar -Algorithm SHA256).Hash
}
if ($sourceHash -ne $deployedHash) {
    throw "Deployed remapped jar hash mismatch: source=$sourceHash deployed=$deployedHash"
}
Write-Output "deployedRemappedJar=$deployedJar"
Write-Output "deployedRemappedJarSha256=$deployedHash"

$smokeArguments = @(
    (Join-Path $repositoryRoot 'tools\run_mc_smoke.py')
    '--gate-stage', $GateStage
    '--version-dir', $versionDirectory
    '--candidate-jar', $deployedJar
    '--candidate-sha256', $deployedHash
    '--timeout', $TimeoutSeconds.ToString()
    '--width', $Width.ToString()
    '--height', $Height.ToString()
    '--max-heap', '5G'
    '--auto-create-smoke-world'
    '--memory-audit'
)
if ($GateStage -eq 'g6') {
    # Third person makes the real local-player model, shadow and related vanilla world submits
    # deterministic G6 workload. No actor or transient payload is injected by the harness.
    $smokeArguments += '--smoke-third-person'
}

if ($DryRun) {
    Write-Output ('smokeCommand=' + (($smokeArguments | ForEach-Object {
        if ($_ -match '\s') { '"' + $_ + '"' } else { $_ }
    }) -join ' '))
    exit 0
}

& python @smokeArguments
exit $LASTEXITCODE

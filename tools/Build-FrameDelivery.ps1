param(
    [Parameter(Mandatory)][string]$SdkRoot,
    [Parameter(Mandatory)][string]$JavaHome,
    [Parameter(Mandatory)][string]$Output,
    [Parameter(Mandatory)][string]$Interposer
)
$ErrorActionPreference = 'Stop'

$include = Join-Path $SdkRoot 'include'
$versionHeader = Join-Path $include 'sl_version.h'
foreach ($required in @($versionHeader, (Join-Path $SdkRoot 'license.txt'), (Join-Path $JavaHome 'include/jni.h'), $Interposer)) {
    if (!(Test-Path -LiteralPath $required -PathType Leaf)) { throw "Frame generation build input not found: $required" }
}
$header = Get-Content -LiteralPath $versionHeader -Raw
$version = $(foreach ($part in @('MAJOR', 'MINOR', 'PATCH')) {
    $match = [regex]::Match($header, "(?m)^#define SL_VERSION_$part\s+(\d+)")
    if (!$match.Success) { throw "Missing SL_VERSION_$part in $versionHeader" }
    $match.Groups[1].Value
}) -join '.'
$runtime = (Get-Item -LiteralPath $Interposer).VersionInfo
$runtimeVersion = "$($runtime.FileMajorPart).$($runtime.FileMinorPart).$($runtime.FileBuildPart)"
if ($version -ne $runtimeVersion) { throw "Streamline headers $version do not match the packaged runtime $runtimeVersion" }

$vswhere = Join-Path ${env:ProgramFiles(x86)} 'Microsoft Visual Studio/Installer/vswhere.exe'
if (!(Test-Path -LiteralPath $vswhere -PathType Leaf)) { throw 'Install Visual Studio Build Tools with Desktop development with C++ and the Windows SDK.' }
$vs = & $vswhere -latest -products '*' -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
if (!$vs) { throw 'Visual Studio C++ x64 build tools not found.' }
$vcvars = Join-Path $vs 'VC/Auxiliary/Build/vcvars64.bat'

$directory = Split-Path -Parent $Output
$null = New-Item -ItemType Directory -Path $directory -Force
$arguments = "call `"$vcvars`" && cl.exe /nologo /LD /O2 /MT /EHsc /std:c++20 /utf-8 /I`"$include`" /I`"$JavaHome/include`" /I`"$JavaHome/include/win32`" `"$PSScriptRoot/FrameDeliveryProbe.cpp`" /link /OUT:`"$Output`" d3d12.lib dxgi.lib dxguid.lib opengl32.lib user32.lib"
Push-Location -LiteralPath $directory
try {
    & cmd.exe /d /c $arguments
    if ($LASTEXITCODE -ne 0) { throw "FrameDeliveryProbe.dll build failed (exit $LASTEXITCODE)" }
} finally {
    Pop-Location
}

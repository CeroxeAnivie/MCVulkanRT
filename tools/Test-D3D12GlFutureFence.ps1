#Requires -Version 7.0
<# Run from an x64 MSVC developer environment with a Windows SDK. No client, install or network access.
   stdout contains per-frame measurements, deferred pixel validation, summaries and abort results. #>
$ErrorActionPreference = 'Stop'

function Invoke-HiddenProcess([string]$File, [string[]]$Arguments, [string]$Directory, [int]$Seconds) {
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = $File
    $start.WorkingDirectory = $Directory
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    if ([IO.Path]::GetFileName($File) -eq 'cl.exe') {
        $encoding = [Text.Encoding]::GetEncoding((Get-Culture).TextInfo.ANSICodePage)
        $start.StandardOutputEncoding = $encoding
        $start.StandardErrorEncoding = $encoding
    }
    foreach ($arg in $Arguments) { $start.ArgumentList.Add($arg) }
    $process = [Diagnostics.Process]::Start($start)
    try {
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        $timedOut = !$process.WaitForExit($Seconds * 1000)
        if ($timedOut) { $process.Kill($true); $process.WaitForExit() }
        $output = $stdout.GetAwaiter().GetResult()
        if ($output) { $output.TrimEnd() -split '\r?\n' }
        $errors = $stderr.GetAwaiter().GetResult()
        if ($errors) { [Console]::Error.WriteLine($errors.TrimEnd()) }
        if ($timedOut) { throw "Process timed out after $Seconds seconds: $File" }
        if ($process.ExitCode -ne 0) { throw "Process failed ($($process.ExitCode)): $File" }
    } finally { $process.Dispose() }
}

$compiler = (Get-Command cl.exe -CommandType Application -ErrorAction Stop).Source
$sdkUm = $env:INCLUDE -split ';' | Where-Object { $_ -and (Test-Path -LiteralPath (Join-Path $_ 'd3d12.h')) } | Select-Object -First 1
if (!$sdkUm) { throw 'Start in an x64 MSVC developer environment with Windows SDK headers.' }
$sdkWinRt = Join-Path (Split-Path -Parent $sdkUm.TrimEnd('\')) 'winrt'
$source = Join-Path $PSScriptRoot 'D3D12GlFutureFence.cpp'
$tempRoot = (Resolve-Path -LiteralPath ([IO.Path]::GetTempPath())).Path
$name = 'mc-gl-future-fence-' + [Guid]::NewGuid().ToString('N')
$private = (New-Item -ItemType Directory -Path (Join-Path $tempRoot $name)).FullName
try {
    $exe = Join-Path $private 'probe.exe'
    Invoke-HiddenProcess $compiler @('/nologo', '/std:c++20', '/O2', '/EHsc', '/utf-8', '/W4',
        "/I$sdkWinRt", $source, "/Fe:$exe", '/link', '/MACHINE:X64', 'd3d12.lib', 'dxgi.lib', 'opengl32.lib', 'gdi32.lib', 'user32.lib') $private 90
    Invoke-HiddenProcess $exe @() $private 60
} finally {
    $resolved = (Resolve-Path -LiteralPath $private).Path
    if ($resolved -ne [IO.Path]::GetFullPath((Join-Path $tempRoot $name)) -or
        [IO.Path]::GetFileName($resolved) -ne $name) { throw "Unexpected build directory: $resolved" }
    Remove-Item -Recurse -Force -LiteralPath $resolved
}

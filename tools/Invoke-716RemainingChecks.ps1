param([string]$RunTag='idle-retry-20261105')
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
$taskPwsh=Join-Path $PSHOME 'pwsh.exe'
$env:JAVA_TOOL_OPTIONS='-XX:CICompilerCount=2'
foreach($taskMode in @('summary','off','color')) {
    Write-Output "Starting 7.1.6 $taskMode checks."
    & $taskPwsh -NoProfile -File (Join-Path $PSScriptRoot 'Invoke-716Checks.ps1') -Mode $taskMode -RunTag $RunTag
    if($LASTEXITCODE -ne 0){exit $LASTEXITCODE}
}

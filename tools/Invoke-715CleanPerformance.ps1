param([string]$RunTag='clean-20261105')
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
$taskPwsh=(Get-Process -Id $PID).Path
foreach($taskMode in @('deep-performance','summary','off')) {
    & $taskPwsh -NoProfile -File (Join-Path $PSScriptRoot 'Invoke-715Checks.ps1') -Mode $taskMode -RunTag $RunTag
    if($LASTEXITCODE -ne 0){exit $LASTEXITCODE}
}

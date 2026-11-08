param([Parameter(Mandatory=$true)][string]$Executable,[Parameter(Mandatory=$true)][string]$ArgumentsFile)
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
$buildArguments=@(Get-Content -LiteralPath $ArgumentsFile -Raw -Encoding UTF8|ConvertFrom-Json)
& $Executable @buildArguments
exit $LASTEXITCODE

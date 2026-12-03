function Invoke-AcceptancePreparation {
    param(
        [Parameter(Mandatory)][System.Collections.IDictionary]$Plan,
        [Parameter(Mandatory)][string]$Repository,
        [Parameter(Mandatory)][string]$GradleExecutable,
        [Parameter(Mandatory)][double]$MemoryLimitGB,
        [string]$MemoryLogPath
    )

    $output = $Plan.directory
    if (Test-Path -LiteralPath $output) {
        throw 'Use a fresh OutputDirectory; results are never overwritten'
    }
    New-Item -ItemType Directory -Path $output -ErrorAction Stop | Out-Null
    $utf8 = [Text.UTF8Encoding]::new($false)
    [IO.File]::WriteAllText((Join-Path $output 'suite.json'),
        ($Plan | ConvertTo-Json -Depth 8) + [Environment]::NewLine, $utf8)
    $argumentFile = Join-Path $output 'gradle-arguments.json'
    [IO.File]::WriteAllText($argumentFile, (ConvertTo-Json -InputObject $Plan.gradleArguments), $utf8)

    $launcher = (Get-Command pwsh.exe -CommandType Application -ErrorAction Stop).Source
    $childArguments = @('-NoProfile', '-File', (Join-Path $PSScriptRoot 'Invoke-AcceptanceGradle.ps1'),
        '-Executable', $GradleExecutable, '-ArgumentsFile', $argumentFile)
    $build = @{
        FilePath = $launcher
        ArgumentList = $childArguments
        WorkingDirectory = $Repository
        MemoryLimitGB = $MemoryLimitGB
        TimeoutSeconds = 900
    }
    if ($MemoryLogPath) { $build.MemoryLogPath = $MemoryLogPath }
    & (Join-Path $PSScriptRoot 'Invoke-BoundedBuild.ps1') @build
    if ($LASTEXITCODE -ne 0) {
        throw "Could not prepare $($Plan.suite) (Gradle exit $LASTEXITCODE)"
    }
    if (!(Test-Path -LiteralPath $Plan.descriptor -PathType Leaf)) {
        throw "No launch descriptor was produced for $($Plan.suite): $($Plan.descriptor)"
    }
}

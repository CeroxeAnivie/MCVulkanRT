<# Prepare only; use Start-AcceptanceSuite.ps1 after this build has exited. #>
param(
    [string]$OutputDirectory='',
    [string]$TestClasses='',
    [string]$JvmHost='',
    [string]$GradleExecutable='',
    [string]$InitScript='',
    [switch]$PlanOnly
)
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
$repo=(Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$stamp=[DateTime]::UtcNow.ToString('yyyyMMdd-HHmmss-fff')
$output=if($OutputDirectory){[IO.Path]::GetFullPath($OutputDirectory,$repo)}else{Join-Path $repo ('build/acceptance/native-tests-'+$stamp)}
$descriptor=Join-Path $output 'launch.json'
if(!$JvmHost){$JvmHost=$env:RTR_JVM_HOST}
if(!$JvmHost){
    $hostRoot=Join-Path $env:LOCALAPPDATA 'RTRendererAPI/RTXPT'
    $discovered=Get-ChildItem -LiteralPath $hostRoot -Filter rtrenderer_jvm_host.exe -File -Recurse -ErrorAction SilentlyContinue|Sort-Object LastWriteTimeUtc -Descending|Select-Object -First 1
    if($discovered){$JvmHost=$discovered.FullName}
}
if(!$JvmHost -or !(Test-Path -LiteralPath $JvmHost -PathType Leaf)){throw 'Specify -JvmHost or RTR_JVM_HOST for the installed native JVM launcher'}
if(!$GradleExecutable){$GradleExecutable=Join-Path $repo 'gradlew.bat'}
if(!(Test-Path -LiteralPath $GradleExecutable -PathType Leaf)){throw 'Gradle executable is missing'}
$arguments=@('--offline','--no-daemon','--no-parallel','--max-workers=1','--console=plain','prepareNativeTests',
    "-PacceptanceRunDirectory=$repo","-PacceptanceLaunchDescriptor=$descriptor","-PacceptanceJvmHost=$JvmHost",
    "-PnativeTestReports=$(Join-Path $output 'reports')")
if($TestClasses){$arguments+="-PnativeTestClasses=$TestClasses"}
if($InitScript){$arguments+=@('-I',[IO.Path]::GetFullPath($InitScript,$repo))}
$plan=[ordered]@{schema=1;suite='NativeTests';descriptor=$descriptor;directory=$output;runDirectory=$repo;
    windowVisible=$false;clientStarted=$false;gradleArguments=$arguments}
if($PlanOnly){[pscustomobject]$plan;return}
if(Test-Path -LiteralPath $output){throw 'Use a fresh OutputDirectory; results are never overwritten'}
New-Item -ItemType Directory -Path $output|Out-Null
$utf8=[Text.UTF8Encoding]::new($false)
[IO.File]::WriteAllText((Join-Path $output 'suite.json'),($plan|ConvertTo-Json -Depth 8)+[Environment]::NewLine,$utf8)
$argumentFile=Join-Path $output 'gradle-arguments.json'
[IO.File]::WriteAllText($argumentFile,(ConvertTo-Json -InputObject $arguments),$utf8)
$pwsh=(Get-Command pwsh.exe -CommandType Application -ErrorAction Stop).Source
$buildArguments=@('-NoProfile','-File',(Join-Path $PSScriptRoot 'Invoke-AcceptanceGradle.ps1'),'-Executable',$GradleExecutable,'-ArgumentsFile',$argumentFile)
& (Join-Path $PSScriptRoot 'Invoke-BoundedBuild.ps1') -FilePath $pwsh -ArgumentList $buildArguments -WorkingDirectory $repo -MemoryLimitGB 10 -TimeoutSeconds 900
if($LASTEXITCODE -ne 0){throw "Native test preparation failed: exit=$LASTEXITCODE"}
if(!(Test-Path -LiteralPath $descriptor -PathType Leaf)){throw 'No native launch descriptor was produced'}
Write-Output "NATIVE_TESTS_PREPARED gpuStarted=false descriptor=$descriptor"

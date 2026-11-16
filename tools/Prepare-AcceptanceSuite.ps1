<# Prepare a fresh launch. Start-AcceptanceSuite.ps1 starts it after the build exits. #>
param(
    [ValidateSet('HiddenCombinedStress','HiddenFastFlight','WindowedManual','LightingCorrectness')][string]$Suite='HiddenCombinedStress',
    [string]$OutputDirectory='',
    [ValidateRange(640,7680)][int]$Width=2560,
    [ValidateRange(480,4320)][int]$Height=1600,
    [ValidateRange(2,32)][int]$RenderDistance=12,
    [ValidateRange(1,5)][int]$ShadowScale=3,
    [string]$JvmHost='',
    [string]$GradleExecutable='',
    [string]$InitScript='',
    [switch]$PlanOnly
)
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
$repo=(Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$stamp=[DateTime]::UtcNow.ToString('yyyyMMdd-HHmmss-fff')
$output=if($OutputDirectory){[IO.Path]::GetFullPath($OutputDirectory,$repo)}else{Join-Path $repo ('build/acceptance/'+$Suite.ToLowerInvariant()+'-'+$stamp)}
$descriptor=Join-Path $output 'launch.json'
$runDirectory=Join-Path $output 'client'
$reports=Join-Path $output 'benchmark'
$release=Join-Path $output 'inspection-finished'
if(!$JvmHost){$JvmHost=$env:RTR_JVM_HOST}
if(!$JvmHost){
    $hostRoot=Join-Path $env:LOCALAPPDATA 'RTRendererAPI/RTXPT'
    $discovered=Get-ChildItem -LiteralPath $hostRoot -Filter rtrenderer_jvm_host.exe -File -Recurse -ErrorAction SilentlyContinue|Sort-Object LastWriteTimeUtc -Descending|Select-Object -First 1
    if($discovered){$JvmHost=$discovered.FullName}
}
if(!$JvmHost -or !(Test-Path -LiteralPath $JvmHost -PathType Leaf)){throw 'Specify -JvmHost or RTR_JVM_HOST for the installed native JVM launcher'}
if(!$GradleExecutable){$GradleExecutable=Join-Path $repo 'gradlew.bat'}
if(!(Test-Path -LiteralPath $GradleExecutable -PathType Leaf)){throw 'Gradle executable is missing'}
$arguments=@('--offline','--no-daemon','--no-parallel','--max-workers=1','--console=plain','prepareAcceptanceClient',
    '-PacceptanceSuite','-PrtOnly',"-PacceptanceRunDirectory=$runDirectory","-PbenchmarkOutput=$reports",
    "-PacceptanceLaunchDescriptor=$descriptor","-PacceptanceJvmHost=$JvmHost","-PbenchmarkWidth=$Width","-PbenchmarkHeight=$Height",
    "-PbenchmarkRenderDistance=$RenderDistance","-PshadowScale=$ShadowScale")
if($InitScript){$arguments+=@('-I',[IO.Path]::GetFullPath($InitScript,$repo))}
switch($Suite){
    'HiddenCombinedStress' {$arguments+=@('-PcombinedStress','-PfastFlight','-PmovementOnly','-PnormalTerrain','-PcreativeBenchmark')}
    'HiddenFastFlight' {$arguments+=@('-PfastFlight','-PmovementOnly','-PnormalTerrain','-PcreativeBenchmark')}
    'WindowedManual' {$arguments+=@('-PvisibleAcceptance','-PnormalTerrain','-PcreativeBenchmark',"-PacceptanceReleaseFile=$release")}
    'LightingCorrectness' {$arguments+='-PlightBrightnessTest'}
}
$plan=[ordered]@{schema=1;suite=$Suite;descriptor=$descriptor;directory=$output;runDirectory=$runDirectory;
    reports=$reports;releaseFile=$release;width=$Width;height=$Height;renderDistance=$RenderDistance;shadowScale=$ShadowScale;
    windowVisible=$Suite -eq 'WindowedManual';clientStarted=$false;gradleArguments=$arguments}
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
if($LASTEXITCODE -ne 0){throw "Acceptance preparation failed: exit=$LASTEXITCODE"}
if(!(Test-Path -LiteralPath $descriptor -PathType Leaf)){throw 'No native launch descriptor was produced'}
Write-Output "ACCEPTANCE_PREPARED suite=$Suite clientStarted=false descriptor=$descriptor"

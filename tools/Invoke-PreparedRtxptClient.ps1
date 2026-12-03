<# Launch the exact Loom-prepared client only after the build JVMs exit. #>
param(
    [Parameter(Mandatory=$true)][string]$Descriptor,
    [Parameter(Mandatory=$true)][string]$LogPath,
    [switch]$CheckOnly,
    [switch]$UnprofiledManual
)
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
$launch=Get-Content -LiteralPath $Descriptor -Raw -Encoding UTF8 | ConvertFrom-Json
if($launch.schema -ne 1){throw 'Unsupported prepared launch schema'}
foreach($path in @($launch.host,$launch.jvm)){
    if(!(Test-Path -LiteralPath $path -PathType Leaf)){throw 'A prepared native launch input is missing'}
}
if((Get-FileHash -LiteralPath $launch.host -Algorithm SHA256).Hash.ToLowerInvariant() -ne $launch.hostSha256){
    throw 'The prepared native host changed after runtime verification'
}
if(!$launch.main -or !(Test-Path -LiteralPath $launch.directory -PathType Container)){throw 'Incomplete prepared launch'}
if(@($launch.vm).Count -gt 4096 -or @($launch.program).Count -gt 4096 -or @($launch.classpath).Count -eq 0){throw 'Invalid prepared argument count'}
foreach($path in $launch.classpath){if(!(Test-Path -LiteralPath $path)){throw 'A prepared classpath entry is missing'}}
if($launch.main -eq 'net.fabricmc.devlaunchinjector.Main'){
    $modPrefix='-Dfabric.addMods='
    $modFlags=@($launch.vm | Where-Object {$_.StartsWith($modPrefix,[StringComparison]::Ordinal)})
    if($modFlags.Count -ne 1){throw 'Expected exactly one packaged MCVulkanRT candidate; prepare a fresh acceptance suite'}
    $modPath=[IO.Path]::GetFullPath($modFlags[0].Substring($modPrefix.Length),$launch.directory)
    if(!(Test-Path -LiteralPath $modPath -PathType Leaf)){throw "Prepared MCVulkanRT JAR is missing: $modPath. Prepare a fresh acceptance suite."}
    try{
        $archive=[IO.Compression.ZipFile]::OpenRead($modPath)
        try{
            $metadata=$archive.GetEntry('fabric.mod.json')
            if(!$metadata){throw 'Missing fabric.mod.json'}
            $reader=[IO.StreamReader]::new($metadata.Open(),[Text.Encoding]::UTF8)
            try{$mod=$reader.ReadToEnd() | ConvertFrom-Json}finally{$reader.Dispose()}
            if($mod.id -cne 'mcvulkanrt'){throw "Expected mod id mcvulkanrt, found '$($mod.id)'"}
        }finally{$archive.Dispose()}
    }catch{throw "Invalid prepared MCVulkanRT JAR: $modPath. $($_.Exception.Message)"}
    $prefix='-Dfabric.dli.config='
    $config=@($launch.vm | Where-Object { $_.StartsWith($prefix,[StringComparison]::Ordinal) })
    if($config.Count -ne 1){throw 'The prepared client needs exactly one Fabric dev-launch config'}
    $configPath=[IO.Path]::GetFullPath($config[0].Substring($prefix.Length),$launch.directory)
    if(!(Test-Path -LiteralPath $configPath -PathType Leaf) -or !(Get-Content -LiteralPath $configPath -Raw -Encoding UTF8)){
        throw "The prepared Fabric dev-launch config is missing or empty: $configPath"
    }
}
if($UnprofiledManual){
    if($launch.vm -notcontains '-Dmcvulkanrt.visibleAcceptance=true'){throw 'Manual mode requires a visible acceptance descriptor'}
    $diagnosticOption='^(-XX:StartFlightRecording(?:=|$)|-agent(?:path|lib):.*(?:profiler|jprofilerti|vtune)|-Dmcvulkanrt\.(?:manualAcceptanceOnly|nativeSlowFrame\w*|nativeSampleStride|componentTiming\w*|frameTrace\w*|cacheAudit)(?:=|$))'
    $launch.vm=@($launch.vm | Where-Object {$_ -notmatch $diagnosticOption}) + '-Dmcvulkanrt.manualAcceptanceOnly=true'
}
if($CheckOnly){return}
# Inherit the calling shell, applying only explicitly configured task overrides.
foreach($key in @(Get-ChildItem Env: | Where-Object Name -like 'RTR_JVM_*' | Select-Object -ExpandProperty Name)){
    [Environment]::SetEnvironmentVariable($key,$null,'Process')
}
foreach($item in $launch.environmentOverrides.PSObject.Properties){
    [Environment]::SetEnvironmentVariable($item.Name,[string]$item.Value,'Process')
}
if($UnprofiledManual){
    # Clear research-only hooks in this child process, including inherited overrides.
    foreach($name in @('RTR_DIELECTRIC_PROBE','RTR_RTXPT_GPU_TIMING','RTR_RTXPT_GPU_PROFILE')){
        [Environment]::SetEnvironmentVariable($name,$null,'Process')
    }
    foreach($name in @('JAVA_TOOL_OPTIONS','_JAVA_OPTIONS','JDK_JAVA_OPTIONS')){
        if([Environment]::GetEnvironmentVariable($name) -match '(?:^|\s|\x22)(-XX:StartFlightRecording|-agent(?:lib|path):\S*(?:profiler|jprofilerti|vtune)|-Dmcvulkanrt\.(?:componentTiming|frameTrace|nativeSlowFrames|cacheAudit)=true)'){
            throw "Manual acceptance cannot start with a profiler enabled by $name. Remove the profiling option and retry."
        }
    }
}
$env:RTR_JVM_DLL=$launch.jvm
$env:RTR_JVM_CLASSPATH=$launch.classpath -join [IO.Path]::PathSeparator
$env:RTR_JVM_MAIN=$launch.main
$env:RTR_JVM_OPTION_COUNT=(@($launch.vm).Count).ToString()
for($i=0;$i -lt @($launch.vm).Count;$i++){[Environment]::SetEnvironmentVariable('RTR_JVM_OPTION_'+$i,[string]$launch.vm[$i],'Process')}
$env:RTR_JVM_ARG_COUNT=(@($launch.program).Count).ToString()
for($i=0;$i -lt @($launch.program).Count;$i++){[Environment]::SetEnvironmentVariable('RTR_JVM_ARG_'+$i,[string]$launch.program[$i],'Process')}
$ownerPath=Join-Path (Split-Path -Parent $Descriptor) 'native-launch-owner.json'
[IO.File]::WriteAllText(($ownerPath+'.tmp'),
    (@{processId=$PID;host=$launch.host;hostSha256=$launch.hostSha256;startedUtc=[DateTime]::UtcNow.ToString('o')}|ConvertTo-Json),[Text.UTF8Encoding]::new($false))
[IO.File]::Move(($ownerPath+'.tmp'),$ownerPath,$true)
Push-Location -LiteralPath $launch.directory
try{
    $ErrorActionPreference='Continue'
    & $launch.host *> $LogPath
    $clientExit=$LASTEXITCODE
}finally{Pop-Location}
exit $clientExit

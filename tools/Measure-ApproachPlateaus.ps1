param([Parameter(Mandatory)][string]$Descriptor,[Parameter(Mandatory)][string]$Output,
    [Parameter(Mandatory)][string]$Runtime,[Parameter(Mandatory)][string]$Jar,[Parameter(Mandatory)][string]$Pose,
    [int]$TimeOfDay=13568,[ValidateRange(1,60)][int]$Seconds=8,[ValidateRange(.1,32.)][double]$Distance=6,
    [string]$VTune,[switch]$RefinementBreakdown)
$ErrorActionPreference='Stop'
$d=[IO.Path]::GetFullPath($Output);if(Test-Path -LiteralPath $d){throw "Capture already exists: $d"}
$j=Get-Content -Raw -LiteralPath $Descriptor -Encoding utf8|ConvertFrom-Json
foreach($file in $Jar,"$Runtime/rtrenderer_rtxpt.dll","$Runtime/D3D12/D3D12Core.dll","$Runtime/AdapterShaders/app/ProcessingPasses/RtrNativeDielectric.bin"){
    if(!(Test-Path -LiteralPath $file -PathType Leaf)){throw "Capture input missing: $file"}
}
if($VTune){$VTune=(Get-Item -LiteralPath $VTune -ErrorAction Stop).FullName}
$g=Join-Path $d 'game';New-Item -ItemType Directory $g -Force|Out-Null
foreach($part in 'saves','mcvulkanrt/D3D12PipelineCache'){
    & robocopy (Join-Path $j.directory $part) (Join-Path $g $part) /E /XF session.lock /XJ /R:0 /W:0 /NFL /NDL /NJH /NJS /NP|Out-Null
    if($LASTEXITCODE -ge 8){throw "Failed to prepare $part"}
}
Copy-Item -LiteralPath (Join-Path $j.directory 'options.txt') -Destination $g
$j.directory=$g
$j.vm=@($j.vm|Where-Object {$_ -notmatch '^-D(fabric\.addMods|top\.ceroxe\.rt\.rtxpt\.runtime|mcvulkanrt\.(capturePose|corridorSeconds|approach\w+|captureTime|nativeSlowFrameDirectory|frameTraceFile|componentTimingFile))=|^-XX:StartFlightRecording'})+@(
    "-Dfabric.addMods=$Jar","-Dtop.ceroxe.rt.rtxpt.runtime=$Runtime","-Dmcvulkanrt.capturePose=$Pose","-Dmcvulkanrt.captureTime=$TimeOfDay",
    '-Dmcvulkanrt.approachPlateaus=true',"-Dmcvulkanrt.approachBlocks=$Distance","-Dmcvulkanrt.corridorSeconds=$Seconds",
    "-Dmcvulkanrt.nativeSlowFrameDirectory=$d/native","-Dmcvulkanrt.frameTraceFile=$d/frames.csv","-Dmcvulkanrt.componentTimingFile=$d/components.csv",
    "-XX:StartFlightRecording=name=approach,settings=profile,dumponexit=true,filename=$d/approach.jfr")
$j.environmentOverrides=@{RTR_RTXPT_GPU_TIMING='1';RTR_RTXPT_GPU_PROFILE="$d/gpu.csv"}
if($RefinementBreakdown){
    $j.vm=@($j.vm|Where-Object {$_ -notlike '-Dmcvulkanrt.nativeSlowFrameMillis=*'})+'-Dmcvulkanrt.nativeSlowFrameMillis=16'
}
$j|ConvertTo-Json -Depth 10|Set-Content "$d/probe.json" -Encoding utf8
if($VTune){$collector=Start-Job -ArgumentList $d,$VTune,$Seconds -ScriptBlock {
    param($out,$exe,$seconds);$ErrorActionPreference='Stop';$until=[DateTime]::UtcNow.AddSeconds(170)
    do{
        if([DateTime]::UtcNow -ge $until){throw 'Game never reached the RT scene: VTune not attached'}
        Start-Sleep -Milliseconds 250
    }until((Test-Path "$out/client.log") -and (Select-String -LiteralPath "$out/client.log" -SimpleMatch 'RESIDENT_RTXPT_SCENE:' -Quiet))
    $owner=Get-Content -LiteralPath "$out/native-launch-owner.json" -Raw|ConvertFrom-Json
    $game=@(Get-CimInstance Win32_Process -Filter "ParentProcessId=$($owner.processId) AND Name='rtrenderer_jvm_host.exe'"|Where-Object {$_.ExecutablePath -eq $owner.host})
    if($game.Count -ne 1){throw "Cannot identify actual native game process for $out"}
    & $exe -collect hotspots -knob sampling-mode=sw -target-pid $game[0].ProcessId -duration (40+3*$seconds) -data-limit=0 -result-dir "$out/vtune" *> "$out/vtune.log"
    if($LASTEXITCODE){throw "VTune collection failed ($LASTEXITCODE): $out/vtune.log"}
    & $exe -report summary -r "$out/vtune" *> "$out/vtune-summary.txt"
    if($LASTEXITCODE -or !(Select-String -LiteralPath "$out/vtune-summary.txt" -Pattern 'CPU Time:\s*[1-9]|CPU Time:\s*0\.[0-9]*[1-9]' -Quiet)){throw "VTune report has no CPU samples: $out"}
}}
try{
    & "$PSScriptRoot/Invoke-BoundedBuild.ps1" -BackgroundDesktop -TimeoutSeconds (240+3*$Seconds) -FilePath (Get-Command pwsh).Source -ArgumentList @('-NoProfile','-File',"$PSScriptRoot/Invoke-PreparedRtxptClient.ps1",'-Descriptor',"$d/probe.json",'-LogPath',"$d/client.log")
    if($LASTEXITCODE){throw "Approach run failed: $d/client.log"}
    if($collector){if(!(Wait-Job $collector -Timeout 120)){throw "VTune did not finalize: $d"};Receive-Job $collector -ErrorAction Stop}
}finally{if($collector){Remove-Job $collector -Force}}
$windows=Select-String -Path "$d/client.log" -Pattern 'APPROACH_PLATEAU '
if($windows.Count -ne 3 -or !(Test-Path "$d/approach.jfr")){throw "Incomplete timing or profiler evidence: $d"}
$gpu=Get-Content "$d/gpu.csv"|Where-Object {!$_.StartsWith('#')}|ConvertFrom-Csv|Where-Object {$_.status -eq 'complete' -and [double]$_.duration_ms -gt 0}
foreach($window in $windows){
    if($window.Line -notmatch 'beginNs=(\d+) endNs=(\d+)'){throw "No window bounds: $window"}
    $first=[long]$Matches[1];$last=[long]$Matches[2]
    $events=@($gpu|Where-Object {[long]$_.begin_native_ns -ge $first -and [long]$_.begin_native_ns -lt $last})
    $names=@($events|ForEach-Object name)
    if('DielectricRadiance' -notin $names -or 'DielectricRefinement' -notin $names){throw "Missing stable-window GPU samples: $window"}
    if($RefinementBreakdown){
        $expected='DielectricClassify','DielectricQuota','DielectricAllocation','DielectricTraceJobs'
        $parents=@($events|Where-Object name -eq 'DielectricRefinement'|ForEach-Object event)
        $complete=@($events|Where-Object {$_.name -in $expected -and $_.parent -in $parents}|Group-Object parent|Where-Object {
            $_.Count -eq $expected.Count -and @($_.Group.name|Sort-Object -Unique).Count -eq $expected.Count
        })
        if(!$complete.Count){throw "No complete four-stage GPU refinement sample in window: $window"}
    }
}
$windows.Line

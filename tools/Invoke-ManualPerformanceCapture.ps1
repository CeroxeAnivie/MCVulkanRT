<# Launch a prepared visible client equipped with manual-profile.jar and save data on normal exit. #>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Descriptor,
    [string]$VtuneExecutable='',
    [ValidateRange(0,3600)][int]$SecondsAfterTakeover=0
)
$ErrorActionPreference='Stop'
$vtuneCommand=if($VtuneExecutable){$null}else{Get-Command vtune.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1}
if(!$VtuneExecutable){
    if(!$vtuneCommand){throw 'Pass -VtuneExecutable or add vtune.exe to PATH.'}
    $VtuneExecutable=$vtuneCommand.Source
}
$descriptorPath=(Resolve-Path -LiteralPath $Descriptor).Path
$sessionDirectory=Split-Path -Parent $descriptorPath
$launch=Get-Content -LiteralPath $descriptorPath -Raw -Encoding UTF8 | ConvertFrom-Json
$capture=Join-Path $sessionDirectory 'capture'
$request=Join-Path $launch.directory 'mcvulkanrt/manual-profile.request'
$started=Join-Path $launch.directory 'mcvulkanrt/manual-profile.started'
$clientLog=Join-Path $capture 'client.log'
$vtuneResult=Join-Path $capture 'vtune'
$capturePidPath=Join-Path $capture 'game.pid'
$launcher=Join-Path $PSScriptRoot 'Invoke-PreparedRtxptClient.ps1'
$pwsh=(Get-Command pwsh.exe -CommandType Application).Source

if($launch.vm -notcontains '-Dmcvulkanrt.visibleAcceptance=true'){throw 'Use a visible prepared client.'}
if(!(Test-Path -LiteralPath $VtuneExecutable -PathType Leaf)){throw "VTune missing: $VtuneExecutable"}
if(Test-Path -LiteralPath $capture){throw "Capture already exists: $capture"}
if(Test-Path -LiteralPath $request){throw "Manual capture request already exists: $request"}
$candidate=@($launch.vm | Where-Object { $_ -clike '-Dfabric.addMods=*' })
if($candidate.Count -ne 1){throw 'Expected one packaged MCVulkanRT candidate for the manual capture.'}
$candidatePath=[IO.Path]::GetFullPath($candidate[0].Substring('-Dfabric.addMods='.Length),$launch.directory)
$cachePath=Join-Path $launch.directory 'mcvulkanrt'
if(Get-Process -Name rtrenderer_jvm_host -ErrorAction SilentlyContinue | Where-Object { $_.Path -and $_.Path.StartsWith($cachePath+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase) }){
    throw 'Close the running game before preparing its packaged runtime.'
}
$java=Join-Path (Split-Path -Parent (Split-Path -Parent $launch.jvm)) 'java.exe'
$bundle=& $java (Join-Path $PSScriptRoot 'PrepareManualRuntime.java') $candidatePath $cachePath
if($LASTEXITCODE -ne 0 -or $bundle -notmatch '^RTXPT-[\d.]+-[a-f0-9]+$'){throw 'Could not verify the runtime embedded in the manual candidate.'}
$bin=Join-Path $cachePath $bundle 'bin'
if((Get-FileHash -LiteralPath $launch.host -Algorithm SHA256).Hash -ne $launch.hostSha256){throw 'The prepared development JVM host has changed.'}
$launch.vm=@($launch.vm | Where-Object {$_ -cnotlike '-Dtop.ceroxe.rt.rtxpt.runtime=*'}) + "-Dtop.ceroxe.rt.rtxpt.runtime=$bin"
if($launch.environmentOverrides.RTR_RTXPT_GPU_PROFILE){
    # Reusing a launch descriptor must keep GPU queries alongside this run's JFR and VTune recording.
    $launch.environmentOverrides.RTR_RTXPT_GPU_PROFILE=Join-Path $capture 'gpu-stages.csv'
}
$descriptorPath=Join-Path $sessionDirectory 'capture-launch.json'
$launch | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $descriptorPath -Encoding utf8
& $launcher -Descriptor $descriptorPath -LogPath $clientLog -CheckOnly
New-Item -ItemType Directory -Path $capture,(Split-Path -Parent $request) -Force | Out-Null
if(Test-Path -LiteralPath $started){Move-Item -LiteralPath $started -Destination (Join-Path $sessionDirectory 'previous-manual-profile.started')}
[IO.File]::WriteAllText($request,$capture,[Text.UTF8Encoding]::new($false))

$runner=$null
$collector=$null
$logReader=$null
[int]$clientProcId=0
$result=[ordered]@{clientPid=$null; clientExitCode=$null; vtunePid=$null; vtuneExitCode=$null; vtuneReportExitCode=$null; error=$null}
try {
    $clientArgs="-NoProfile -File `"$launcher`" -Descriptor `"$descriptorPath`" -LogPath `"$clientLog`""
    $runner=Start-Process -FilePath $pwsh -ArgumentList $clientArgs -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput (Join-Path $capture 'launcher.stdout.log') `
        -RedirectStandardError (Join-Path $capture 'launcher.stderr.log')
    $startup=[Diagnostics.Stopwatch]::StartNew()
    while(!$runner.HasExited -and $startup.Elapsed.TotalSeconds -lt 120){
        if((Test-Path -LiteralPath $capturePidPath) -and
           [int]::TryParse((Get-Content -LiteralPath $capturePidPath -Raw),[ref]$clientProcId) -and
           $clientProcId -gt 0){break}
        Start-Sleep -Milliseconds 200
    }
    if(!$clientProcId){throw 'The manual-profile mod did not publish the recording PID. Inspect client.log.'}
    $result.clientPid=$clientProcId
    $vtuneArgs="-collect hotspots -target-pid=$clientProcId -data-limit=0 -result-dir=`"$vtuneResult`""
    $collector=Start-Process -FilePath $VtuneExecutable -ArgumentList $vtuneArgs -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput (Join-Path $capture 'vtune.stdout.log') `
        -RedirectStandardError (Join-Path $capture 'vtune.stderr.log')
    $result.vtunePid=$collector.Id
    $result | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $sessionDirectory 'session.json') -Encoding utf8
    Write-Output "MANUAL_CAPTURE_STARTED client=$clientProcId vtune=$($collector.Id) directory=$capture"
    # Finalize VTune while its target is alive whenever a manual stop is requested.
    # The JFR snapshot also survives a native host that stalls after saving its world.
    $stopMarker=Join-Path $sessionDirectory 'stop.request'
    $window=$null
    # Match the selected client default and any explicit developer override.
    $requiresFg=$true
    foreach($arg in $launch.vm){
        if($arg -cmatch '^-Dmcvulkanrt\.frameGeneration(?:=(.*))?$'){$requiresFg=$Matches[1] -ieq 'true'}
    }
    $fgError=$null
    $sceneTime=$null
    $generated=$false
    $windowCompleted=$false
    $partial=''
    while(!$runner.WaitForExit(400)){
        if(!$logReader -and (Test-Path -LiteralPath $clientLog)){
            $stream=[IO.File]::Open($clientLog,'Open','Read','ReadWrite, Delete')
            $logReader=[IO.StreamReader]::new($stream)
        }
        if($logReader){
            $lines=($partial+$logReader.ReadToEnd()) -split "`n"
            $partial=$lines[-1]
            for($i=0;$i -lt $lines.Count-1;$i++){
                $line=$lines[$i]
                if(!$fgError -and $line -match 'RTXPT_STARTUP_FAILED:|RT_WORLD_PRESENTATION_STOPPED:'){$fgError="RT capture failed: $line"}
                if(!$sceneTime -and $line -match '^\[(\d\d:\d\d:\d\d)\].*\bRESIDENT_RTXPT_SCENE:'){$sceneTime=$Matches[1]}
                if($requiresFg){
                    if(!$fgError -and $line.Contains('Could not install bundled frame generation runtime')){$fgError="FG capture failed: $line"}
                    if(!$generated -and $line -match 'SDK_presents=(?:[2-9]|[1-9]\d+) generated_total=[1-9]\d* status=0x0\b'){$generated=$true}
                    if($line.Contains('DXGI frame delivery stopped')){$fgError='DXGI frame delivery failed. See client.log for the native error.'}
                }
            }
        }
        if($requiresFg -and !$fgError -and !$window -and $SecondsAfterTakeover -and $startup.Elapsed.TotalMinutes -ge 4){
            $fgError='Timed out waiting for both RT takeover and confirmed generated frames.'
        }
        if($fgError){[IO.File]::WriteAllText($stopMarker,$fgError)}
        if($SecondsAfterTakeover -and !$window -and !$fgError){
            if($sceneTime -and (!$requiresFg -or $generated)){
                $now=[DateTimeOffset]::Now
                $time=[TimeSpan]::ParseExact($sceneTime,'hh\:mm\:ss',[cultureinfo]::InvariantCulture)
                $takeover=[DateTimeOffset]::new($now.Date.Add($time),$now.Offset)
                if($takeover -gt $now){$takeover=$takeover.AddDays(-1)}
                if($requiresFg){$takeover=$now}
                $window=$takeover.AddSeconds($SecondsAfterTakeover)
                @{takeover=$takeover.ToString('o');end=$window.ToString('o')} | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $sessionDirectory 'manual-window.json') -Encoding utf8
                Write-Output "MANUAL_TAKEOVER end=$($window.ToString('o'))"
            }
        }
        if($window -and [DateTimeOffset]::Now -ge $window -and !(Test-Path -LiteralPath $stopMarker)){
            $windowCompleted=$true
            [IO.File]::WriteAllText($stopMarker,[DateTimeOffset]::Now.ToString('o'))
        }
        if(!(Test-Path -LiteralPath $stopMarker)){continue}
        $jcmd=(Get-Command jcmd.exe -CommandType Application).Source
        $takeSnapshot=Start-Process -FilePath $jcmd -ArgumentList "$clientProcId JFR.dump name=MCVulkanRT-Manual `"filename=$capture\manual-before-close.jfr`"" -WindowStyle Hidden -PassThru `
            -RedirectStandardOutput (Join-Path $capture 'jfr-dump.log') -RedirectStandardError (Join-Path $capture 'jfr-dump.err')
        if(!$takeSnapshot.WaitForExit(10000)){$takeSnapshot.Kill()}
        $takeSnapshot.Dispose()
        if(!$collector.HasExited){
            $stop=Start-Process -FilePath $VtuneExecutable -ArgumentList "-r `"$vtuneResult`" -command stop" -WindowStyle Hidden -PassThru `
                -RedirectStandardOutput (Join-Path $capture 'vtune-stop.log') -RedirectStandardError (Join-Path $capture 'vtune-stop.err')
        }
        $client=Get-Process -Id $clientProcId -ErrorAction SilentlyContinue
        if($client -and $client.Path -eq $launch.host){[void]$client.CloseMainWindow()}
        # VTune finalization can take half a minute. The player window can save
        # and close while VTune processes the recording it already collected.
        if($stop){
            if(!$stop.WaitForExit(15000)){$stop.Kill()}
            $stop.Dispose()
        }
        if(!$runner.WaitForExit(30000) -and $client -and !$client.HasExited){
            $client.Refresh()
            if(!$client.MainWindowHandle -and (Select-String -LiteralPath $clientLog -SimpleMatch 'All dimensions are saved' -Quiet) -and
                (Test-Path -LiteralPath (Join-Path $capture 'manual-before-close.jfr'))){$client.Kill()}
        }
        $runner.WaitForExit()
        break
    }
    $result.clientExitCode=$runner.ExitCode
    if(!$collector.WaitForExit(180000)){
        & $VtuneExecutable -r $vtuneResult -command stop *> (Join-Path $capture 'vtune-stop.log')
        if(!$collector.WaitForExit(60000)){throw 'VTune did not finish after client exit and an explicit stop.'}
    }
    $result.vtuneExitCode=$collector.ExitCode
    if($collector.ExitCode -ne 0){throw 'VTune collection failed. Inspect vtune.stderr.log.'}
    & $VtuneExecutable -report hotspots -result-dir $vtuneResult -format csv -report-output (Join-Path $capture 'vt-hotspots.csv') *> (Join-Path $capture 'vtune-report.log')
    $result.vtuneReportExitCode=$LASTEXITCODE
    if($LASTEXITCODE -ne 0){throw 'VTune report export failed. Inspect vtune-report.log.'}
    if($runner.ExitCode -ne 0){throw "Minecraft exited with code $($runner.ExitCode)."}
    if(!(Test-Path -LiteralPath (Join-Path $capture 'manual.jfr') -PathType Leaf)){throw 'JFR did not save the manual recording.'}
    $java=Join-Path (Split-Path -Parent (Split-Path -Parent $launch.jvm)) 'java.exe'
    & $java -Xmx256m (Join-Path $PSScriptRoot 'Export-ManualProfile.java') (Join-Path $capture 'manual.jfr') (Join-Path $capture 'events.tsv')
    if($LASTEXITCODE -ne 0){throw 'Manual JFR event export failed.'}
    if($fgError){throw $fgError}
    if($requiresFg -and $SecondsAfterTakeover -and !$windowCompleted){throw 'FG acceptance window was interrupted.'}
    Write-Output "MANUAL_CAPTURE_SAVED directory=$capture"
} catch {
    $result.error=$_.Exception.Message
    throw
} finally {
    if($logReader){$logReader.Dispose()}
    if($collector){$collector.Dispose()}
    if($runner){$runner.Dispose()}
    if(Test-Path -LiteralPath $request){
        if((Get-Content -LiteralPath $request -Raw) -eq $capture){Remove-Item -LiteralPath $request}
    }
    $status=Join-Path $sessionDirectory 'session.json'
    $result | ConvertTo-Json | Set-Content -LiteralPath "$status.tmp" -Encoding utf8
    [IO.File]::Move("$status.tmp",$status,$true)
}

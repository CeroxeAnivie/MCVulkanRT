<# Run a prepared receiver capture in a fresh private save, without mutating the original descriptor or its evidence. #>
param([Parameter(Mandatory=$true)][string]$Descriptor,[Parameter(Mandatory=$true)][string]$Output,
      [string]$AppendRoute='', [int]$TimeoutSeconds=700)
$ErrorActionPreference='Stop'
$launch=Get-Content -LiteralPath $Descriptor -Raw -Encoding UTF8|ConvertFrom-Json
$routes=@($launch.vm|Where-Object {$_.StartsWith('-Dmcvulkanrt.captureRoute=')})
if($routes.Count -ne 1 -or '-Dmcvulkanrt.receiverFixture=true' -notin $launch.vm){throw 'Expected one prepared receiver fixture route'}
if(Test-Path -LiteralPath $Output){throw "Capture output already exists: $Output"}
$stops=$routes[0].Substring('-Dmcvulkanrt.captureRoute='.Length)
if($AppendRoute){$stops+=";$AppendRoute"}
$frames=@($stops.Split(';')|ForEach-Object {$n=[int]($_.Split('|')[3]);if($n -lt 1 -or $n -gt 120){throw 'Invalid stop frame count'};$n})
$root=[IO.Path]::GetFullPath($Output);$game=[IO.Directory]::CreateDirectory((Join-Path $root 'game')).FullName
foreach($part in 'saves','mcvulkanrt/D3D12PipelineCache'){
    & robocopy (Join-Path $launch.directory $part) (Join-Path $game $part) /E /XF session.lock /XJ /R:0 /W:0 /NFL /NDL /NJH /NJS /NP | Out-Null
    if($LASTEXITCODE -ge 8){throw "Could not copy $part"}
}
Copy-Item -LiteralPath (Join-Path $launch.directory 'options.txt') -Destination $game
$launch.directory=$game
$launch.vm=@($launch.vm|Where-Object {$_ -ne $routes[0]})+"-Dmcvulkanrt.captureRoute=$stops"
$file=Join-Path $root 'probe.json';$log=Join-Path $root 'client.log'
$launch|ConvertTo-Json -Depth 10|Set-Content -LiteralPath $file -Encoding utf8
& "$PSScriptRoot/Invoke-BoundedBuild.ps1" -BackgroundDesktop -TimeoutSeconds $TimeoutSeconds -FilePath (Get-Command pwsh).Source -ArgumentList @('-NoProfile','-File',"$PSScriptRoot/Invoke-PreparedRtxptClient.ps1",'-Descriptor',$file,'-LogPath',$log)
if($LASTEXITCODE -ne 0){throw "Receiver capture failed: $log"}
for($i=0;$i -lt $frames.Count;$i++){
    for($f=0;$f -lt $frames[$i];$f++){
        $stop=Join-Path $game "world-stages/stop-$i";if($frames[$i] -gt 1){$stop=Join-Path $stop "frame-$f"}
        foreach($name in 'camera.json','13-world-final.png','13-world-final-depth.f32','01a-direct-gain.f32'){
            if(!(Test-Path -LiteralPath (Join-Path $stop $name) -PathType Leaf)){throw "Missing $name in $stop"}
        }
    }
}
Write-Output "Receiver capture complete: $root"

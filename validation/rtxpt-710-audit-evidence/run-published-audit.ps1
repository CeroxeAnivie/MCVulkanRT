$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
$auditRoot=$PSScriptRoot
$apiRoot='<local-root>\code\APIs\RTRendererAPI'
$java='C:\Program Files\Java\graalvm-jdk-25.0.5.0.2+1.1\bin\java.exe'
$export=(Get-Content -LiteralPath (Join-Path $apiRoot 'build/710-opengl-test-classpath.txt') -Raw -Encoding UTF8).Trim().Split(';')
$providers=@('renderer-api','renderer-core','renderer-nvidia','renderer-rtxpt') | ForEach-Object {
    Join-Path '<user-home>\.m2\repository\top\ceroxe\rt' "$_\7.1.0\$_-7.1.0.jar"
}
$testPaths=@((Join-Path $apiRoot 'renderer-rtxpt/build/classes/java/test'),(Join-Path $apiRoot 'renderer-rtxpt/build/resources/test'))
$external=$export | Where-Object { $_.EndsWith('.jar') -and $_ -notmatch '[/\\]renderer-(api|core|nvidia|rtxpt)[/\\]' }
$classpath=($providers+$testPaths+$external)-join ';'
[IO.File]::WriteAllText((Join-Path $auditRoot 'published-classpath.txt'),$classpath,[Text.UTF8Encoding]::new($false))
$env:RTR_RTXPT_BACKGROUND_WINDOW='1'
$env:RTR_RTXPT_REQUIRE_PRECOMPILED='1'
$env:RTR_RTXPT_SHADER_MANIFEST_DIR=''
$env:RTR_RTXPT_ALLOW_RUNTIME_DXC='0'
Set-Location -LiteralPath $auditRoot
$results=[Collections.Generic.List[object]]::new()
$tests=@(
    @{name='mode-usability';main='RtxptModeUsabilitySelfTest';args=@();gpu=$false},
    @{name='style-reference';main='NativeLightingStyleSelfTest';args=@();gpu=$false},
    @{name='native-matrix';main='RtxptNativeLightingMatrixNativeSelfTest';args=@('gi','roles','pose','projection','time');gpu=$true},
    @{name='gl-interoperability';main='RtxptNativeLightingGlSelfTest';args=@();gpu=$true}
)
foreach($test in $tests){
    $baseline=@()
    if($test.gpu){
        for($sample=0;$sample -lt 3;$sample++){
            $reading=& nvidia-smi --query-gpu=utilization.gpu,name,driver_version --format=csv,noheader,nounits
            $baseline+=@{utc=[DateTime]::UtcNow.ToString('o');reading=$reading;exit=$LASTEXITCODE}
            Start-Sleep -Milliseconds 200
        }
    }
    $watch=[Diagnostics.Stopwatch]::StartNew()
    $log=Join-Path $auditRoot ($test.name+'.log')
    $arguments=@('-Xmx512m','-XX:-UseJVMCICompiler','--enable-native-access=ALL-UNNAMED','-Dfile.encoding=UTF-8',
        ('-Dtop.ceroxe.rt.rtxpt.testOutput='+ (Join-Path $auditRoot 'matrix-output')),
        '-cp',$classpath,('top.ceroxe.rt.renderer.rtxpt.'+$test.main))+$test.args
    & $java @arguments *> $log
    $code=$LASTEXITCODE
    $watch.Stop()
    $markers=@(Select-String -LiteralPath $log -Pattern 'PASS|AssertionError|Exception in thread' | ForEach-Object { $_.Line })
    $result=[pscustomobject]@{name=$test.name;exitCode=$code;elapsedSeconds=$watch.Elapsed.TotalSeconds;gpuBaseline=$baseline;log=$log;markers=$markers}
    $results.Add($result)
    $results | ConvertTo-Json -Depth 7 | Set-Content -LiteralPath (Join-Path $auditRoot 'independent-results.json') -Encoding UTF8
    Write-Output ($test.name+' exit='+$code+' seconds='+[Math]::Round($watch.Elapsed.TotalSeconds,2))
    foreach($marker in $markers){Write-Output $marker}
    if($code -ne 0){exit $code}
}
Write-Output 'PUBLISHED_710_TARGETED_AUDIT PASS'

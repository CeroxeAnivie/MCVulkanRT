param([string[]]$Only = @())
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$auditRoot = $PSScriptRoot
$apiRoot = '<local-root>\code\APIs\RTRendererAPI'
$mavenRoot = 'D:\.m2\repository\top\ceroxe\rt'
$javaRoot = 'C:\Program Files\Java\graalvm-jdk-25.0.5.0.2+1.1\bin'
$modules = @('renderer-api','renderer-core','renderer-nvidia','renderer-rtxpt')
$release = Get-Content -Raw -Encoding UTF8 (Join-Path $apiRoot 'build/reports/lighting-republish/result.json') | ConvertFrom-Json
$identities = foreach ($module in $modules) {
    $name = "$module-7.1.1.jar"
    $path = Join-Path $mavenRoot "$module/7.1.1/$name"
    $hash = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
    $expected = ($release.artifacts | Where-Object name -EQ $name).sha256
    if ($hash -ne $expected) { throw "Publication identity mismatch: $name" }
    [pscustomobject]@{module=$module;path=$path;sha256=$hash;expected=$expected}
}
$identities | ConvertTo-Json -Depth 5 | Set-Content -Encoding UTF8 (Join-Path $auditRoot 'artifact-identities.json')
$export = (Get-Content -Raw -Encoding UTF8 (Join-Path $apiRoot 'build/710-opengl-test-classpath.txt')).Trim().Split(';')
$external = @($export | Where-Object { $_.EndsWith('.jar') -and $_ -notmatch '[/\\]renderer-(api|core|nvidia|rtxpt)[/\\]' })
$testPaths = @((Join-Path $apiRoot 'renderer-rtxpt/build/classes/java/test'),(Join-Path $apiRoot 'renderer-rtxpt/build/resources/test'))
$classes = Join-Path $auditRoot 'extra-classes'
New-Item -ItemType Directory -Path $classes -Force | Out-Null
$classpath = (@($identities.path) + @($classes) + $testPaths + $external) -join ';'
[IO.File]::WriteAllText((Join-Path $auditRoot 'published-classpath.txt'),$classpath,[Text.UTF8Encoding]::new($false))
$sources = @((Join-Path $auditRoot 'PublishedIdentityAudit.java'),(Join-Path $auditRoot 'LocalUpdateScanAudit.java'),
    '<local-root>\code\MCVulkanRT\validation\rtxpt-710-audit-evidence\VertexTintAudit.java',
    '<local-root>\code\MCVulkanRT\validation\rtxpt-710-audit-evidence\NativeDiagnosticOffAudit.java',
    (Join-Path $apiRoot 'examples/native-lighting-opengl/GlLightingPacketConsumer.java'),
    (Join-Path $apiRoot 'examples/native-lighting-opengl/GlGuidedLightingComposer.java'),
    (Join-Path $apiRoot 'examples/native-lighting-opengl/GlGuidedLightingComposerSelfTest.java'))
& (Join-Path $javaRoot 'javac.exe') '-J-Xmx256m' '-J-Dfile.encoding=UTF-8' -encoding UTF-8 -proc:none -cp $classpath -d $classes @sources
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
$env:RTR_RTXPT_BACKGROUND_WINDOW = '1'
$env:RTR_RTXPT_REQUIRE_PRECOMPILED = '1'
$env:RTR_RTXPT_SHADER_MANIFEST_DIR = ''
$env:RTR_RTXPT_ALLOW_RUNTIME_DXC = '0'
Remove-Item Env:JAVA_TOOL_OPTIONS -ErrorAction SilentlyContinue
Remove-Item Env:JDK_JAVA_OPTIONS -ErrorAction SilentlyContinue
Set-Location -LiteralPath $auditRoot
$tests = @(
    @{name='identity';main='PublishedIdentityAudit';args=@();gpu=$false},
    @{name='local-scan';main='LocalUpdateScanAudit';args=@();gpu=$false},
    @{name='mode-usability';main='RtxptModeUsabilitySelfTest';args=@();gpu=$false},
    @{name='style-reference';main='NativeLightingStyleSelfTest';args=@();gpu=$false},
    @{name='retained-dependencies';main='RtxptRetainedDependencySelfTest';args=@();gpu=$false},
    @{name='original-vertex-repro';main='VertexTintAudit';args=@();gpu=$true},
    @{name='original-off-repro';main='NativeDiagnosticOffAudit';args=@();gpu=$true},
    @{name='retained-repairs';main='RtxptRetainedLightingRepairNativeSelfTest';args=@();gpu=$true},
    @{name='attributes-and-deep';main='RtxptLightingAttributeNativeSelfTest';args=@('alpha','texture','deep','timings');gpu=$true},
    @{name='resource-matrix';main='RtxptLightingResourceMatrixNativeSelfTest';args=@();gpu=$true},
    @{name='raw-variants';main='RtxptLightingInstrumentationNativeSelfTest';args=@();gpu=$true},
    @{name='rr-gain';main='RtxptNativeLightingReconstructionNativeSelfTest';args=@('gain');gpu=$true},
    @{name='rr-temporal';main='RtxptNativeLightingReconstructionNativeSelfTest';args=@('temporal');gpu=$true},
    @{name='rr-variants';main='RtxptNativeLightingReconstructionNativeSelfTest';args=@('instrumentation');gpu=$true},
    @{name='native-matrix';main='RtxptNativeLightingMatrixNativeSelfTest';args=@('gi','roles','pose','projection','time');gpu=$true},
    @{name='gl-guided';main='GlGuidedLightingComposerSelfTest';args=@();gpu=$true},
    @{name='gl-interoperability';main='RtxptNativeLightingGlSelfTest';args=@();gpu=$true}
)
$results = [Collections.Generic.List[object]]::new()
foreach ($test in $tests) {
    if ($Only.Count -gt 0 -and $test.name -notin $Only) { continue }
    $baseline = @()
    if ($test.gpu) {
        for ($sample=0; $sample -lt 3; $sample++) {
            $reading = & nvidia-smi --query-gpu=utilization.gpu,name,driver_version --format=csv,noheader,nounits
            $baseline += @{utc=[DateTime]::UtcNow.ToString('o');reading=$reading;exit=$LASTEXITCODE}
            Start-Sleep -Milliseconds 200
        }
    }
    $log = Join-Path $auditRoot ($test.name+'.log')
    $output = Join-Path $auditRoot ($test.name+'-output')
    New-Item -ItemType Directory -Path $output -Force | Out-Null
    $arguments = @('-Xmx768m','-XX:-UseJVMCICompiler','--enable-native-access=ALL-UNNAMED','-Dfile.encoding=UTF-8',
        ('-Dtop.ceroxe.rt.rtxpt.testOutput='+$output),'-cp',$classpath,('top.ceroxe.rt.renderer.rtxpt.'+$test.main)) + $test.args
    $watch = [Diagnostics.Stopwatch]::StartNew()
    $escapedArguments = ($arguments | ForEach-Object { '"' + $_.Replace('"','\"') + '"' }) -join ' '
    $errorLog = $log + '.err'
    $process = Start-Process -FilePath (Join-Path $javaRoot 'java.exe') -ArgumentList $escapedArguments -WorkingDirectory $auditRoot -WindowStyle Hidden -RedirectStandardOutput $log -RedirectStandardError $errorLog -PassThru
    while (-not $process.WaitForExit(1000)) { }
    $code = $process.ExitCode
    $watch.Stop()
    $markers = @(Select-String -LiteralPath @($log,$errorLog) -Pattern 'PASS|ACTUAL|AssertionError|Exception in thread|IDENTITY_' | ForEach-Object { $_.Line })
    $result = [pscustomobject]@{name=$test.name;main=$test.main;arguments=$test.args;exitCode=$code;elapsedSeconds=$watch.Elapsed.TotalSeconds;gpuBaseline=$baseline;log=$log;markers=$markers}
    $results.Add($result)
    $resultFile = if ($Only.Count -gt 0) {'supplement-results.json'} else {'independent-results.json'}
    $results | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $auditRoot $resultFile) -Encoding UTF8
    Write-Output ($test.name+' exit='+$code+' seconds='+[Math]::Round($watch.Elapsed.TotalSeconds,2))
    foreach ($marker in $markers) { Write-Output $marker }
}
if (@($results | Where-Object exitCode -NE 0).Count -gt 0) { exit 1 }
Write-Output 'PUBLISHED_711_TARGETED_AUDIT PASS'

$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
$auditRoot=$PSScriptRoot
$java='C:\Program Files\Java\graalvm-jdk-25.0.5.0.2+1.1\bin\java.exe'
$javac='C:\Program Files\Java\graalvm-jdk-25.0.5.0.2+1.1\bin\javac.exe'
$classpath=(Get-Content -LiteralPath (Join-Path $auditRoot 'published-classpath.txt') -Raw -Encoding UTF8).Trim()
$classes=Join-Path $auditRoot 'extra-classes'
New-Item -ItemType Directory -Path $classes -Force | Out-Null
& $javac '-J-Xmx256m' '-J-Dfile.encoding=UTF-8' -encoding UTF-8 -proc:none -cp $classpath -d $classes (Join-Path $auditRoot 'NativeDiagnosticOffAudit.java')
if($LASTEXITCODE -ne 0){exit $LASTEXITCODE}
$env:RTR_RTXPT_BACKGROUND_WINDOW='1'
$env:RTR_RTXPT_REQUIRE_PRECOMPILED='1'
$env:RTR_RTXPT_SHADER_MANIFEST_DIR=''
$env:RTR_RTXPT_ALLOW_RUNTIME_DXC='0'
Set-Location -LiteralPath $auditRoot
& $java '-Xmx512m' '-XX:-UseJVMCICompiler' '--enable-native-access=ALL-UNNAMED' '-Dfile.encoding=UTF-8' -cp ($classes+';'+$classpath) top.ceroxe.rt.renderer.rtxpt.NativeDiagnosticOffAudit *> (Join-Path $auditRoot 'diagnostic-off.log')
$code=$LASTEXITCODE
Select-String -LiteralPath (Join-Path $auditRoot 'diagnostic-off.log') -Pattern 'DIAGNOSTIC_OFF|AssertionError|Exception in thread' | ForEach-Object { $_.Line }
Write-Output ('DIAGNOSTIC_OFF_EXIT='+$code)
exit $code

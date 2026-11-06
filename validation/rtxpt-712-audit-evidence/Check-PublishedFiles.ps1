param(
    [string]$ApiRoot = '<local-root>\code\APIs\RTRendererAPI',
    [string]$ProjectRoot = '<local-root>\code\MCVulkanRT',
    [string]$MavenRoot = 'D:\.m2\repository'
)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
Add-Type -AssemblyName System.IO.Compression.FileSystem
$reportPath = Join-Path $ApiRoot 'build/reports/local-scene-release/result.json'
$release = Get-Content -LiteralPath $reportPath -Raw -Encoding UTF8 | ConvertFrom-Json
$checks = [Collections.Generic.List[object]]::new()
function Check-File([string]$kind, [string]$path, [string]$expected) {
    $exists = Test-Path -LiteralPath $path -PathType Leaf
    $actual = if ($exists) { (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant() } else { $null }
    $checks.Add([pscustomobject]@{kind=$kind; path=$path; expectedSha256=$expected; actualSha256=$actual; passed=$exists -and $actual -eq $expected})
}
foreach ($module in $release.evidence.artifacts) {
    foreach ($file in $module.files) {
        Check-File 'maven-local' (Join-Path $MavenRoot ('top/ceroxe/rt/' + $module.module + '/7.1.2/' + $file.file)) $file.sha256
    }
}
Check-File 'tracked-evidence' (Join-Path $ApiRoot $release.trackedEvidence.path) $release.trackedEvidence.sha256
foreach ($item in @($release.evidence.rawData) + @($release.evidence.logs)) {
    Check-File 'published-evidence' (Join-Path $ApiRoot $item.path) $item.sha256
}

$scratch = Join-Path $ProjectRoot 'build/api-712-audit'
[IO.Directory]::CreateDirectory($scratch) | Out-Null
$runtimeZip = Join-Path $scratch 'rtxpt-runtime.zip'
$jarPath = Join-Path $MavenRoot 'top/ceroxe/rt/renderer-rtxpt/7.1.2/renderer-rtxpt-7.1.2.jar'
$jar = [IO.Compression.ZipFile]::OpenRead($jarPath)
try {
    $entry = $jar.GetEntry('META-INF/native/windows-x86_64/rtxpt-runtime.zip')
    if (!$entry) { throw 'Published runtime ZIP is absent' }
    $inputStream = $entry.Open()
    $outputStream = [IO.File]::Create($runtimeZip)
    try { $inputStream.CopyTo($outputStream, 65536) } finally { $outputStream.Dispose(); $inputStream.Dispose() }
} finally { $jar.Dispose() }
$runtime = [IO.Compression.ZipFile]::OpenRead($runtimeZip)
try {
    $targets = @(
        @{suffix='rtrenderer_rtxpt.dll'; hash=$release.evidence.finalIdentity.nativeSha256},
        @{suffix='RtrNativeLighting.bin'; hash=$release.evidence.finalIdentity.rawShaderSha256},
        @{suffix='native-lighting-sdk.json'; hash=$release.evidence.finalIdentity.sdkManifestSha256}
    )
    foreach ($target in $targets) {
        $entries = @($runtime.Entries | Where-Object { $_.FullName -eq $target.suffix -or $_.FullName.EndsWith('/' + $target.suffix) })
        if ($entries.Count -ne 1) { throw ('Ambiguous or absent runtime entry: ' + $target.suffix + '; matches=' + $entries.Count) }
        $entry = $entries[0]
        $stream = $entry.Open()
        try { $actual = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($stream)).ToLowerInvariant() } finally { $stream.Dispose() }
        $checks.Add([pscustomobject]@{kind='embedded-runtime'; path=$entry.FullName; expectedSha256=$target.hash; actualSha256=$actual; passed=$actual -eq $target.hash})
    }
} finally { $runtime.Dispose(); Remove-Item -LiteralPath $runtimeZip }

$sourceJar = [IO.Compression.ZipFile]::OpenRead((Join-Path $MavenRoot 'top/ceroxe/rt/renderer-rtxpt/7.1.2/renderer-rtxpt-7.1.2-sources.jar'))
try {
    foreach ($name in 'RtxptRenderer','RtxptScene','RtxptDelta','RtxptPersistentMap','RtxptAccess') {
        $relative = 'top/ceroxe/rt/renderer/rtxpt/' + $name + '.java'
        $entry = $sourceJar.GetEntry($relative)
        $reader = [IO.StreamReader]::new($entry.Open(), [Text.Encoding]::UTF8)
        try { $published = $reader.ReadToEnd().Replace("`r`n", "`n") } finally { $reader.Dispose() }
        $sourcePath = Join-Path $ApiRoot ('renderer-rtxpt/src/main/java/' + $relative)
        $source = [IO.File]::ReadAllText($sourcePath).Replace("`r`n", "`n")
        $checks.Add([pscustomobject]@{kind='published-source-text'; path=$relative; passed=$published -ceq $source})
    }
} finally { $sourceJar.Dispose() }

$earlierIdentity = $release.evidence.offCheckoutRuns[0].identity
$earlierArtifact = $earlierIdentity.implementations | Where-Object { $_.class -eq 'top.ceroxe.rt.renderer.rtxpt.RtxptRenderer' }
Check-File 'earlier-tested-artifact' $earlierArtifact.path $earlierArtifact.sha256
$earlierJar = [IO.Compression.ZipFile]::OpenRead($earlierArtifact.path)
$finalJar = [IO.Compression.ZipFile]::OpenRead($jarPath)
try {
    $classEntries = @($finalJar.Entries | Where-Object { $_.FullName.EndsWith('.class') })
    $different = [Collections.Generic.List[string]]::new()
    foreach ($entry in $classEntries) {
        $before = $earlierJar.GetEntry($entry.FullName)
        if (!$before) { $different.Add($entry.FullName); continue }
        $left = $before.Open(); $right = $entry.Open()
        try {
            $a = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($left))
            $b = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($right))
            if ($a -ne $b) { $different.Add($entry.FullName) }
        } finally { $left.Dispose(); $right.Dispose() }
    }
    foreach ($entry in $earlierJar.Entries) {
        if ($entry.FullName.EndsWith('.class') -and !$finalJar.GetEntry($entry.FullName)) { $different.Add($entry.FullName) }
    }
    $checks.Add([pscustomobject]@{kind='earlier-vs-final-java-bytecode'; classCount=$classEntries.Count; differences=$different.ToArray(); passed=$different.Count -eq 0})
} finally { $earlierJar.Dispose(); $finalJar.Dispose() }
foreach ($name in 'RtrNativeLighting','RtrNativeLightingEncode','RtrNativeLightingDeep','RtrNativeLightingReconstruct','RtrNativeLightingResolve') {
    $relative = 'ShaderPrecompiled/Rtxpt/dxil/ProcessingPasses/' + $name + '.bin'
    $before = Join-Path $earlierIdentity.runtime $relative
    $after = Join-Path $release.evidence.finalIdentity.runtime $relative
    $expected = (Get-FileHash -LiteralPath $before -Algorithm SHA256).Hash.ToLowerInvariant()
    Check-File 'earlier-vs-final-lighting-shader' $after $expected
}

$result = [pscustomobject]@{
    version='7.1.2'; createdUtc=[DateTime]::UtcNow.ToString('o')
    scope='Read-only file identity and source-text inspection; no tests, native loading or client execution.'
    apiCommit=(& git -C $ApiRoot rev-parse HEAD).Trim()
    checks=$checks.ToArray(); passed=@($checks | Where-Object { !$_.passed }).Count -eq 0
}
$destination = Join-Path $ProjectRoot 'validation/rtxpt-712-audit-evidence/file-identity.json'
[IO.File]::WriteAllText($destination, ($result | ConvertTo-Json -Depth 12) + "`n", [Text.UTF8Encoding]::new($false))
$result | Select-Object version,apiCommit,passed,@{n='checkCount';e={$_.checks.Count}} | ConvertTo-Json
$checks | Where-Object { !$_.passed } | ConvertTo-Json -Depth 5
if (!$result.passed) { exit 1 }

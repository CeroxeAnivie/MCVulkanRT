param(
    [string]$ApiRoot = '<local-root>\code\APIs\RTRendererAPI',
    [string]$MavenRoot = 'D:\.m2\repository',
    [string]$ProjectRoot = '<local-root>\code\MCVulkanRT'
)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
Add-Type -AssemblyName System.IO.Compression.FileSystem
$releaseDirectory = Join-Path $ApiRoot 'docs/quality/data/dynamic-resources'
$release = Get-Content -LiteralPath (Join-Path $releaseDirectory 'artifact.json') -Raw -Encoding UTF8 | ConvertFrom-Json
if ($release.version -ne '7.1.3') { throw 'Unexpected release identity' }
$checks = [Collections.Generic.List[object]]::new()
foreach ($artifact in $release.artifacts) {
    $path = Join-Path $MavenRoot ('top/ceroxe/rt/{0}/7.1.3/{0}-7.1.3.jar' -f $artifact.module)
    $actual = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
    $checks.Add([pscustomobject]@{kind='maven-local'; path=$path; expected=$artifact.sha256; actual=$actual; passed=$actual -eq $artifact.sha256 -and (Get-Item -LiteralPath $path).Length -eq $artifact.bytes})
}
$scratch = Join-Path $ProjectRoot 'build/api-713-audit'
[IO.Directory]::CreateDirectory($scratch) | Out-Null
$runtimePath = Join-Path $scratch 'identity-runtime.zip'
$jar = [IO.Compression.ZipFile]::OpenRead((Join-Path $MavenRoot 'top/ceroxe/rt/renderer-rtxpt/7.1.3/renderer-rtxpt-7.1.3.jar'))
try {
    $entry = $jar.GetEntry('META-INF/native/windows-x86_64/rtxpt-runtime.zip')
    if (!$entry) { throw 'Missing embedded runtime' }
    $inputStream = $entry.Open(); $outputStream = [IO.File]::Create($runtimePath)
    try { $inputStream.CopyTo($outputStream) } finally { $outputStream.Dispose(); $inputStream.Dispose() }
} finally { $jar.Dispose() }
try {
    $actual = (Get-FileHash -LiteralPath $runtimePath -Algorithm SHA256).Hash.ToLowerInvariant()
    $checks.Add([pscustomobject]@{kind='runtime-zip'; expected=$release.runtimeSha256; actual=$actual; passed=$actual -eq $release.runtimeSha256})
    $runtime = [IO.Compression.ZipFile]::OpenRead($runtimePath)
    try {
        $entries = @($runtime.Entries | Where-Object { $_.FullName -eq 'rtrenderer_rtxpt.dll' -or $_.FullName.EndsWith('/rtrenderer_rtxpt.dll') })
        if ($entries.Count -ne 1) { throw 'Ambiguous or absent embedded DLL' }
        $stream = $entries[0].Open()
        try { $actual = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($stream)).ToLowerInvariant() } finally { $stream.Dispose() }
        $checks.Add([pscustomobject]@{kind='embedded-native'; expected=$release.nativeSha256; actual=$actual; passed=$actual -eq $release.nativeSha256})
    } finally { $runtime.Dispose() }
} finally { Remove-Item -LiteralPath $runtimePath }
$sources = [IO.Compression.ZipFile]::OpenRead((Join-Path $MavenRoot 'top/ceroxe/rt/renderer-rtxpt/7.1.3/renderer-rtxpt-7.1.3-sources.jar'))
try {
    foreach ($name in 'RtxptRenderer','RtxptDelta','RtxptAttributeBatch','RtxptMemoryResources','RtxptAccess') {
        $relative = 'top/ceroxe/rt/renderer/rtxpt/' + $name + '.java'
        $reader = [IO.StreamReader]::new($sources.GetEntry($relative).Open(), [Text.Encoding]::UTF8)
        try { $published = $reader.ReadToEnd().Replace("`r`n", "`n") } finally { $reader.Dispose() }
        $current = [IO.File]::ReadAllText((Join-Path $ApiRoot ('renderer-rtxpt/src/main/java/' + $relative))).Replace("`r`n", "`n")
        $checks.Add([pscustomobject]@{kind='published-source'; path=$relative; passed=$published -ceq $current})
    }
} finally { $sources.Dispose() }
$evidence = foreach ($file in Get-ChildItem -LiteralPath $releaseDirectory -File | Where-Object { $_.Extension -in '.json','.jsonl','.md','.txt' }) {
    [pscustomobject]@{path=$file.FullName; sha256=(Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash.ToLowerInvariant()}
}
$result = [pscustomobject]@{
    version='7.1.3'; createdUtc=[DateTime]::UtcNow.ToString('o'); apiCommit=(& git -C $ApiRoot rev-parse HEAD).Trim()
    scope='Independent read-only artifact, embedded runtime and source identity checks; no API mutation or graphical execution.'
    checks=$checks.ToArray(); evidence=$evidence; passed=@($checks | Where-Object { !$_.passed }).Count -eq 0
}
$destination = Join-Path $ProjectRoot 'validation/rtxpt-713-audit-evidence/file-identity.json'
[IO.File]::WriteAllText($destination, ($result | ConvertTo-Json -Depth 10) + "`n", [Text.UTF8Encoding]::new($false))
$result | Select-Object version,apiCommit,passed,@{n='checkCount';e={$_.checks.Count}} | ConvertTo-Json
if (!$result.passed) { $checks | Where-Object { !$_.passed } | ConvertTo-Json; exit 1 }

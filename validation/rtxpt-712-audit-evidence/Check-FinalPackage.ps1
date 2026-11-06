param([string]$ProjectRoot = '<local-root>\code\MCVulkanRT')
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
Add-Type -AssemblyName System.IO.Compression.FileSystem
$artifact=Join-Path $ProjectRoot 'build/libs/mcvulkanrt-1.0.0.jar'
$scratch=Join-Path $ProjectRoot 'build/api-712-audit'
$identity=Get-Content -LiteralPath (Join-Path $ProjectRoot 'validation/rtxpt-712-audit-evidence/file-identity.json') -Raw -Encoding UTF8 | ConvertFrom-Json
function Entry-Text($entry) {
    $reader=[IO.StreamReader]::new($entry.Open(),[Text.Encoding]::UTF8)
    try { return $reader.ReadToEnd() } finally { $reader.Dispose() }
}
function Entry-Hash($entry) {
    $stream=$entry.Open()
    try { return [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($stream)).ToLowerInvariant() } finally { $stream.Dispose() }
}
$jar=[IO.Compression.ZipFile]::OpenRead($artifact)
try {
    $mod=Entry-Text $jar.GetEntry('fabric.mod.json') | ConvertFrom-Json
    $version=Entry-Text $jar.GetEntry('mcvulkanrt-renderer.properties')
    if ($version.Trim() -ne 'renderer.version=7.1.2') { throw 'Packaged renderer version is incorrect' }
    if (@($mod.jars).Count -ne 4) { throw 'Expected exactly four nested renderer modules' }
    $modules=[Collections.Generic.List[object]]::new()
    foreach($module in 'renderer-api','renderer-core','renderer-nvidia','renderer-rtxpt') {
        $references=@($mod.jars | Where-Object { $_.file.EndsWith('/'+$module+'-7.1.2.jar') })
        if($references.Count -ne 1) { throw ('Missing or duplicate nested module '+$module) }
        $entry=$jar.GetEntry($references[0].file)
        $nestedPath=Join-Path $scratch ($module+'-packaged.jar')
        $inputStream=$entry.Open();$outputStream=[IO.File]::Create($nestedPath)
        try { $inputStream.CopyTo($outputStream,65536) } finally { $inputStream.Dispose();$outputStream.Dispose() }
        $sourceCheck=$identity.checks | Where-Object { $_.kind -eq 'maven-local' -and $_.path.EndsWith('/'+$module+'-7.1.2.jar') }
        if(!$sourceCheck) {
            $sourceCheck=$identity.checks | Where-Object { $_.kind -eq 'maven-local' -and $_.path.EndsWith('\'+$module+'-7.1.2.jar') }
        }
        $nested=[IO.Compression.ZipFile]::OpenRead($nestedPath)
        $source=[IO.Compression.ZipFile]::OpenRead($sourceCheck.path)
        try {
            $checked=0
            foreach($sourceEntry in $source.Entries) {
                if($sourceEntry.FullName.EndsWith('/')) { continue }
                $packagedEntry=$nested.GetEntry($sourceEntry.FullName)
                if(!$packagedEntry -or (Entry-Hash $packagedEntry) -ne (Entry-Hash $sourceEntry)) {
                    throw ('Packaged module content differs: '+$module+'/'+$sourceEntry.FullName)
                }
                $checked++
            }
            $extras=@($nested.Entries | Where-Object { !$_.FullName.EndsWith('/') -and !$source.GetEntry($_.FullName) } | ForEach-Object { $_.FullName })
            if(@($extras | Where-Object { $_ -ne 'fabric.mod.json' }).Count -ne 0) { throw ('Unexpected nested entries: '+($extras -join ',')) }
            $modules.Add([pscustomobject]@{module=$module;version='7.1.2';sourceEntriesMatched=$checked;extraEntries=$extras;passed=$true})
        } finally { $source.Dispose();$nested.Dispose();Remove-Item -LiteralPath $nestedPath }
    }
    foreach($name in 'top/ceroxe/mcvulkanrt/renderer/TerrainRenderer.class','top/ceroxe/mcvulkanrt/diagnostics/NativeDiagnosticWriter.class','assets/mcvulkanrt/shaders/core/native_lighting.fsh') {
        if(!$jar.GetEntry($name)) { throw ('Missing active route asset: '+$name) }
    }
} finally { $jar.Dispose() }
$result=[pscustomobject]@{
    passed=$true;createdUtc=[DateTime]::UtcNow.ToString('o');artifact=$artifact
    bytes=(Get-Item -LiteralPath $artifact).Length
    sha256=(Get-FileHash -LiteralPath $artifact -Algorithm SHA256).Hash.ToLowerInvariant()
    rendererVersion='7.1.2';modules=$modules.ToArray()
    scope='Final Fabric package contents; original module entry bytes must match Maven Local. Only added Fabric library metadata is allowed.'
}
[IO.File]::WriteAllText((Join-Path $ProjectRoot 'validation/rtxpt-712-audit-evidence/final-package.json'),($result|ConvertTo-Json -Depth 8)+"`n",[Text.UTF8Encoding]::new($false))
$result | ConvertTo-Json -Depth 5

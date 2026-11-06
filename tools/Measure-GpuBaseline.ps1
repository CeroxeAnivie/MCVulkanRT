param(
    [ValidateRange(3, 30)][int]$Samples = 5,
    [string]$OutputDirectory = 'build'
)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$targetDirectory = [IO.Path]::GetFullPath($OutputDirectory)
[IO.Directory]::CreateDirectory($targetDirectory) | Out-Null
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$prefix = Join-Path $targetDirectory "gpu-baseline-$stamp"
$smi = Get-Command nvidia-smi -CommandType Application -ErrorAction SilentlyContinue
$rows = [Collections.Generic.List[object]]::new()
$valid = $null -ne $smi
$peak = 0.0
if ($smi) {
    for ($sampleIndex = 0; $sampleIndex -lt $Samples; $sampleIndex++) {
        $lines = & $smi.Source '--query-gpu=index,name,utilization.gpu,memory.used,temperature.gpu,clocks.current.graphics,power.draw' '--format=csv,noheader,nounits'
        if ($LASTEXITCODE -ne 0) { throw 'nvidia-smi baseline query failed' }
        foreach ($line in $lines) {
            $fields = $line -split ',\s*'
            if ($fields.Length -ne 7) { throw "Unexpected nvidia-smi row: $line" }
            $load = 0.0
            $known = [double]::TryParse($fields[2], [Globalization.NumberStyles]::Float, [Globalization.CultureInfo]::InvariantCulture, [ref]$load)
            if (!$known -or $load -gt 10) { $valid = $false }
            if ($known) { $peak = [Math]::Max($peak, $load) }
            $rows.Add([pscustomobject]@{
                utc = [DateTime]::UtcNow.ToString('o'); sample = $sampleIndex; gpu = $fields[0]; name = $fields[1]
                utilization_percent = $fields[2]; memory_mib = $fields[3]; temperature_c = $fields[4]
                graphics_mhz = $fields[5]; power_w = $fields[6]
            })
        }
        if ($sampleIndex + 1 -lt $Samples) { Start-Sleep -Milliseconds 1000 }
    }
}
if ($rows.Count -eq 0) { $valid = $false }
$rows | Export-Csv -LiteralPath "$prefix.csv" -NoTypeInformation -Encoding UTF8
$result = [pscustomobject]@{
    csv = "$prefix.csv"; samples = $Samples; peak_initial_gpu_percent = $peak
    absolute_fps_eligible = $valid
    rule = 'All recorded initial NVIDIA GPU samples must be known and <= 10%; this is necessary, not sufficient, for absolute FPS comparisons.'
}
$json = $result | ConvertTo-Json
[IO.File]::WriteAllText("$prefix.json", $json, [Text.UTF8Encoding]::new($false))
$json

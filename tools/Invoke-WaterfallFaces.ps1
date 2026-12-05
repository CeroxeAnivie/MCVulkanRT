<# Runs the same hidden waterfall fixture in effect and vanilla modes, in separate game directories. #>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$RtxptRuntime,
    [string]$OutputDirectory,
    [ValidateSet('Both','Effect','Vanilla')][string]$Mode='Both',
    [ValidateRange(1,43200)][int]$TimeoutSeconds=900,
    [switch]$PlanOnly
)
$ErrorActionPreference='Stop'
$repository=(Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
if(!$OutputDirectory){$OutputDirectory='build/acceptance/waterfall-faces-'+[DateTime]::UtcNow.ToString('yyyyMMdd-HHmmss-fff')}
$output=[IO.Path]::GetFullPath($OutputDirectory,$repository)
$modes=if($Mode -eq 'Both'){@('Effect','Vanilla')}else{@($Mode)}
$failures=@()
foreach($waterMode in $modes){
    $directory=Join-Path $output $waterMode.ToLowerInvariant()
    $setup=@{Suite='WaterfallFaces'; RtxptRuntime=$RtxptRuntime; OutputDirectory=$directory; Width=960; Height=640;
        VanillaWater=($waterMode -eq 'Vanilla'); PlanOnly=$PlanOnly}
    try{
        & (Join-Path $PSScriptRoot 'Prepare-AcceptanceSuite.ps1') @setup
        if($PlanOnly){continue}
        & (Join-Path $PSScriptRoot 'Start-AcceptanceSuite.ps1') -Descriptor (Join-Path $directory 'launch.json') -TimeoutSeconds $TimeoutSeconds
        if($LASTEXITCODE -ne 0){throw "Client exited with code $LASTEXITCODE"}
    }catch{
        $failures+="${waterMode}: $($_.Exception.Message) ($directory)"
    }
}
if($failures.Count){throw ($failures -join [Environment]::NewLine)}
if(!$PlanOnly){Write-Output "WATERFALL_ACCEPTANCE_PASS mode=$Mode directory=$output"}

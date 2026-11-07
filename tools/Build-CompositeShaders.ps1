param([Parameter(Mandatory=$true)][string]$OutputDirectory,[string]$Compiler='glslangValidator')
$ErrorActionPreference='Stop'
$repo=(Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$tool=(Get-Command $Compiler -CommandType Application -ErrorAction Stop).Source
$output=Join-Path $OutputDirectory 'assets/mcvulkanrt/shaders/precompiled'
New-Item -ItemType Directory -Path $output -Force | Out-Null
foreach($shader in @(@('direct_lighting_vertex','vsh','vert'),@('direct_lighting','fsh','frag'))) {
    $source=Join-Path $repo ('src/main/resources/assets/mcvulkanrt/shaders/core/'+$shader[0]+'.'+$shader[1])
    & $tool -G --target-env opengl -S $shader[2] -o (Join-Path $output ($shader[0]+'.spv')) $source
    if($LASTEXITCODE -ne 0){throw ('Build-time composite shader compilation failed: '+$shader[0])}
}

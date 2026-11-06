param()
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
$taskEvents=@(Get-WinEvent -FilterHashtable @{
    LogName='System'; ProviderName='nvlddmkm'
    StartTime=[datetime]'2026-11-04T14:53:00'
    EndTime=[datetime]'2026-11-04T15:00:30'
} | Sort-Object TimeCreated)
$taskRows=@(foreach($taskEvent in $taskEvents){
    $taskXml=[xml]$taskEvent.ToXml()
    [pscustomobject][ordered]@{
        recordId=$taskEvent.RecordId
        provider=$taskEvent.ProviderName
        eventId=$taskEvent.Id
        timeUtc=$taskEvent.TimeCreated.ToUniversalTime().ToString('o')
        eventData=@($taskXml.Event.EventData.Data | ForEach-Object { [string]$_ })
        xml=$taskEvent.ToXml()
    }
})
$taskResult=[ordered]@{
    scope='Read-only export of pre-existing system events around the 7.1.3 recording; no client launch.'
    events=$taskRows
    interpretation='Two correlated NVIDIA driver errors. Event 153 alone does not establish TDR, device removal, faulting API, process, or a mapping from GPUID to the renderer adapter LUID.'
}
$taskVideoMap=Get-ItemProperty -LiteralPath 'Registry::HKEY_LOCAL_MACHINE\HARDWARE\DEVICEMAP\VIDEO'
$taskVideoTarget=$taskVideoMap.'\Device\Video8'
if($taskVideoTarget){
    $taskVideoPath='Registry::HKEY_LOCAL_MACHINE'+$taskVideoTarget.Substring('\Registry\Machine'.Length)
    $taskVideoInfo=Get-ItemProperty -LiteralPath $taskVideoPath
    $taskResult.currentRegistryMapping=[ordered]@{
        capturedUtc=[datetime]::UtcNow.ToString('o')
        device='\Device\Video8'
        registryPath=$taskVideoTarget
        driverDescription=$taskVideoInfo.DriverDesc
        driverVersion=$taskVideoInfo.DriverVersion
        matchingDeviceId=$taskVideoInfo.MatchingDeviceId
        caveat='Current registry snapshot, not a historical adapter-LUID observation at the fault timestamp.'
    }
}
$taskJson=$taskResult | ConvertTo-Json -Depth 6
[IO.File]::WriteAllText((Join-Path $PSScriptRoot 'system-gpu-events.json'),$taskJson+[Environment]::NewLine,[Text.UTF8Encoding]::new($false))
$taskRows | Select-Object recordId,eventId,timeUtc,eventData | ConvertTo-Json -Depth 3

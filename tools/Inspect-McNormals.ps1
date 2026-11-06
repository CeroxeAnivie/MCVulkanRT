$ErrorActionPreference='Stop'
$taskOutput=Join-Path $PSScriptRoot '../build/mc-side-fix'
[IO.Directory]::CreateDirectory($taskOutput) | Out-Null
$taskClasspath='D:/.gradle/caches/modules-2/files-2.1/net.fabricmc.fabric-api/fabric-renderer-indigo/9.1.4+2b0d8a229e/48cdf540bd670fe9333a74dd1570316180d10ab3/fabric-renderer-indigo-9.1.4+2b0d8a229e.jar'
foreach($taskClass in @('net.fabricmc.fabric.impl.client.indigo.renderer.mesh.QuadViewImpl','net.fabricmc.fabric.impl.client.indigo.renderer.render.AltModelBlockRendererImpl')){
    $taskDump=Start-Process -FilePath 'C:/Program Files/Java/graalvm-jdk-25.0.5.0.2+1.1/bin/javap.exe' -ArgumentList @('-classpath',$taskClasspath,'-c','-p',$taskClass) -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $taskOutput "$taskClass.txt") -RedirectStandardError (Join-Path $taskOutput "$taskClass-error.txt")
    $taskDump.WaitForExit()
    if($taskDump.ExitCode){exit $taskDump.ExitCode}
}

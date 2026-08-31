[CmdletBinding()]
param(
    [ValidateRange(20, 120)]
    [int]$TimeoutSeconds = 40,
    [ValidateRange(12, 90)]
    [int]$WorldObservationSeconds = 24,
    [ValidateRange(320, 7680)]
    [int]$Width = 2560,
    [ValidateRange(240, 4320)]
    [int]$Height = 1440,
    [string]$WorldId = 'mcvulkanrt-smoke-reuse',
    [switch]$PerformanceOnly,
    [switch]$Baseline,
    [switch]$AutoRotate,
    [switch]$FrameObservation,
    [switch]$LowObservation,
    [switch]$FullObservation,
    [switch]$S3,
    [switch]$DisableVsync,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
$OutputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
[Console]::InputEncoding = [System.Text.UTF8Encoding]::new($false)

function Fail([string]$Message) {
    throw $Message
}

function Upsert-Option([string]$Text, [string]$Key, [string]$Value) {
    $lines = [Collections.Generic.List[string]]::new()
    $found = $false
    foreach ($line in ($Text -split "`r?`n")) {
        if ($line -match ('^' + [regex]::Escape($Key) + ':')) {
            if (-not $found) {
                [void]$lines.Add("$Key`:$Value")
                $found = $true
            }
        } elseif ($line.Length -gt 0) {
            [void]$lines.Add($line)
        }
    }
    if (-not $found) { [void]$lines.Add("$Key`:$Value") }
    return ($lines -join "`n") + "`n"
}

if ($AutoRotate) {
    Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;

public static class MCVulkanRTSmokeInput {
    private delegate bool EnumWindowsProc(IntPtr window, IntPtr parameter);

    public struct FocusResult {
        public IntPtr Target;
        public IntPtr ForegroundBefore;
        public IntPtr ForegroundAfter;
        public bool CandidateMatched;
        public bool InputQueuesAttached;
        public bool Activated;
    }

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    public static extern bool SetForegroundWindow(IntPtr window);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool ShowWindowAsync(IntPtr window, int command);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool BringWindowToTop(IntPtr window);

    [DllImport("user32.dll")]
    private static extern IntPtr GetForegroundWindow();

    [DllImport("user32.dll")]
    private static extern uint GetWindowThreadProcessId(IntPtr window, out uint processId);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool EnumWindows(EnumWindowsProc callback, IntPtr parameter);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool IsWindowVisible(IntPtr window);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool AttachThreadInput(uint attachThread, uint attachToThread, bool attach);

    [DllImport("user32.dll")]
    public static extern void mouse_event(uint flags, int dx, int dy, uint data, UIntPtr extraInfo);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern void keybd_event(byte virtualKey, byte scanCode, uint flags, UIntPtr extraInfo);

    private const uint KEYEVENTF_KEYUP = 0x0002;

    public static void KeyDown(byte virtualKey) {
        keybd_event(virtualKey, 0, 0, UIntPtr.Zero);
    }

    public static void KeyUp(byte virtualKey) {
        keybd_event(virtualKey, 0, KEYEVENTF_KEYUP, UIntPtr.Zero);
    }

    public static void TypeAscii(string value) {
        foreach (char character in value) {
            byte virtualKey;
            bool shifted = false;
            if (character >= 'a' && character <= 'z') {
                virtualKey = (byte)char.ToUpperInvariant(character);
            } else if (character >= '0' && character <= '9') {
                virtualKey = (byte)character;
            } else if (character == ' ') {
                virtualKey = 0x20;
            } else if (character == '/') {
                virtualKey = 0xBF;
            } else if (character == '-') {
                virtualKey = 0xBD;
            } else if (character == '@') {
                virtualKey = 0x32;
                shifted = true;
            } else {
                throw new ArgumentException("Unsupported smoke input character: " + character);
            }
            if (shifted) keybd_event(0x10, 0, 0, UIntPtr.Zero);
            keybd_event(virtualKey, 0, 0, UIntPtr.Zero);
            keybd_event(virtualKey, 0, KEYEVENTF_KEYUP, UIntPtr.Zero);
            if (shifted) keybd_event(0x10, 0, KEYEVENTF_KEYUP, UIntPtr.Zero);
        }
    }

    public static void SendTeleportToY150FacingPositiveX() {
        // Minecraft yaw -90 faces +X and the player is placed at Y=150. The command is issued only after the
        // managed world is joined and the game window has been focused.
        KeyDown(0x54); // T
        KeyUp(0x54);
        TypeAscii("/tp @s 0 150 0 -90 0");
        KeyDown(0x0D); // Enter
        KeyUp(0x0D);
    }

    [DllImport("user32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool PostMessage(IntPtr window, uint message, IntPtr wParam, IntPtr lParam);

    [DllImport("user32.dll")]
    private static extern IntPtr SetFocus(IntPtr window);

    private static IntPtr discoveredWindow;
    private static uint discoveryProcessId;

    public static FocusResult FocusProcessWindow(uint processId, IntPtr candidate) {
        FocusResult result = new FocusResult();
        IntPtr target = IsProcessWindow(candidate, processId) ? candidate : FindProcessWindow(processId);
        result.Target = target;
        result.CandidateMatched = target != IntPtr.Zero;
        result.ForegroundBefore = GetForegroundWindow();
        if (target == IntPtr.Zero || !IsWindowVisible(target)) {
            result.ForegroundAfter = GetForegroundWindow();
            return result;
        }
        if (result.ForegroundBefore == target) {
            result.ForegroundAfter = target;
            result.Activated = true;
            return result;
        }
        uint ignoredProcessId;
        uint foregroundThread = GetWindowThreadProcessId(result.ForegroundBefore, out ignoredProcessId);
        uint targetThread = GetWindowThreadProcessId(target, out ignoredProcessId);
        try {
            if (foregroundThread != 0 && targetThread != 0 && foregroundThread != targetThread) {
                result.InputQueuesAttached = AttachThreadInput(foregroundThread, targetThread, true);
            }
            ShowWindowAsync(target, 9);
            BringWindowToTop(target);
            SetFocus(target);
            SetForegroundWindow(target);
            result.ForegroundAfter = GetForegroundWindow();
            result.Activated = result.ForegroundAfter == target;
            return result;
        } finally {
            if (result.InputQueuesAttached) AttachThreadInput(foregroundThread, targetThread, false);
        }
    }

    public static bool CloseProcessWindow(uint processId, IntPtr candidate) {
        IntPtr target = IsProcessWindow(candidate, processId) ? candidate : FindProcessWindow(processId);
        return target != IntPtr.Zero && PostMessage(target, 0x0010, IntPtr.Zero, IntPtr.Zero);
    }

    private static bool IsProcessWindow(IntPtr window, uint processId) {
        if (window == IntPtr.Zero || !IsWindowVisible(window)) return false;
        uint ownerProcessId;
        GetWindowThreadProcessId(window, out ownerProcessId);
        return ownerProcessId == processId;
    }

    private static IntPtr FindProcessWindow(uint processId) {
        discoveryProcessId = processId;
        discoveredWindow = IntPtr.Zero;
        EnumWindows(FindProcessWindowCallback, IntPtr.Zero);
        return discoveredWindow;
    }

    private static bool FindProcessWindowCallback(IntPtr window, IntPtr parameter) {
        if (IsProcessWindow(window, discoveryProcessId)) {
            discoveredWindow = window;
            return false;
        }
        return true;
    }
}
'@
}

function Capture-NativeMemory([string]$Jcmd, [int]$ProcessId, [string]$Target) {
    if (-not (Test-Path -LiteralPath $Jcmd -PathType Leaf)) { return $false }
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = $Jcmd
    $start.Arguments = "$ProcessId VM.native_memory summary"
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $start.UseShellExecute = $false
    $diagnostic = [Diagnostics.Process]::new()
    $diagnostic.StartInfo = $start
    [void]$diagnostic.Start()
    $output = $diagnostic.StandardOutput.ReadToEnd() + $diagnostic.StandardError.ReadToEnd()
    $diagnostic.WaitForExit()
    [IO.File]::WriteAllText($Target, $output, [Text.UTF8Encoding]::new($false))
    return ($diagnostic.ExitCode -eq 0 -and $output -match 'Native Memory Tracking')
}

function Capture-Jfr([string]$Jcmd, [int]$ProcessId, [string]$Target) {
    if (-not (Test-Path -LiteralPath $Jcmd -PathType Leaf)) { return $false }
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = $Jcmd
    $start.Arguments = "$ProcessId JFR.dump name=MCVulkanRTCapture filename=$Target"
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $start.UseShellExecute = $false
    $diagnostic = [Diagnostics.Process]::new()
    $diagnostic.StartInfo = $start
    [void]$diagnostic.Start()
    $output = $diagnostic.StandardOutput.ReadToEnd() + $diagnostic.StandardError.ReadToEnd()
    $diagnostic.WaitForExit()
    return ($diagnostic.ExitCode -eq 0 -and (Test-Path -LiteralPath $Target -PathType Leaf) -and
        (Get-Item -LiteralPath $Target).Length -gt 0)
}

function Stop-PresentationCapture([string]$PresentMon, [string]$SessionName,
    [Diagnostics.Process]$PresentationProcess) {
    if ($null -eq $PresentationProcess) { return $true }
    $PresentationProcess.Refresh()
    if ($PresentationProcess.HasExited) { return $true }
    try {
        $stopArguments = @('--session_name', $SessionName, '--terminate_existing_session')
        $stopProcess = Start-Process -FilePath $PresentMon -ArgumentList $stopArguments -PassThru -WindowStyle Hidden
        $stopProcess.WaitForExit(10000) | Out-Null
        $PresentationProcess.WaitForExit(10000) | Out-Null
        $PresentationProcess.Refresh()
        return $PresentationProcess.HasExited
    } catch {
        return $false
    }
}

function Get-FpsSummary([string]$Java, [string]$Recording) {
    $jfr = Join-Path (Split-Path $Java -Parent) 'jfr.exe'
    if (-not (Test-Path -LiteralPath $jfr -PathType Leaf) -or
        -not (Test-Path -LiteralPath $Recording -PathType Leaf)) { return $null }
    $output = & $jfr print --events minecraft.ClientFps $Recording 2>$null | Out-String
    $samples = @([regex]::Matches($output, '(?m)^\s*fps = (\d+)\s*$') | ForEach-Object {
        [int]$_.Groups[1].Value
    } | Where-Object { $_ -gt 0 })
    # Both arms discard the same first three positive samples so class loading
    # and initial chunk admission do not bias the steady-state comparison.
    if ($samples.Count -gt 3) { $samples = @($samples[3..($samples.Count - 1)]) }
    if ($samples.Count -eq 0) { return $null }
    $sorted = @($samples | Sort-Object)
    $median = $sorted[[Math]::Floor(($sorted.Count - 1) * 0.5)]
    $p95 = $sorted[[Math]::Ceiling(($sorted.Count - 1) * 0.95)]
    return [pscustomobject]@{
        Samples = $samples.Count
        Minimum = $sorted[0]
        Median = $median
        P95 = $p95
        Maximum = $sorted[-1]
    }
}

function Get-LatestPresentedTimestamp([string]$CsvPath) {
    if (-not (Test-Path -LiteralPath $CsvPath -PathType Leaf)) { return $null }
    # PresentMon owns this file until its session is terminated. A lock is a
    # transient sampling condition, not a valid zero-length world interval;
    # the caller retries on the next render-loop probe.
    try {
        $rows = @(Import-Csv -LiteralPath $CsvPath | Where-Object {
            $interval = 0.0
            [double]::TryParse([string]$_.'msBetweenDisplayChange',
                [Globalization.NumberStyles]::Float,
                [Globalization.CultureInfo]::InvariantCulture,
                [ref]$interval) -and $interval -gt 0.0
        })
    } catch {
        return $null
    }
    if ($rows.Count -eq 0) { return $null }
    $timeProperty = @('CPUStartTime', 'TimeInSeconds') | Where-Object {
        $rows[0].PSObject.Properties.Name -contains $_
    } | Select-Object -First 1
    if ([string]::IsNullOrWhiteSpace($timeProperty)) { return $null }
    $timestamps = @($rows | ForEach-Object {
        $time = 0.0
        if ([double]::TryParse([string]$_.$timeProperty,
                [Globalization.NumberStyles]::Float,
                [Globalization.CultureInfo]::InvariantCulture,
                [ref]$time)) { $time }
    })
    if ($timestamps.Count -eq 0) { return $null }
    return [double](($timestamps | Measure-Object -Maximum).Maximum)
}

function Get-PresentedFpsSummary([string]$CsvPath, [double]$StartTime, [double]$EndTime,
    [int]$MinimumSamples = 30) {
    if ([double]::IsNaN($StartTime) -or [double]::IsNaN($EndTime) -or $EndTime -lt $StartTime) {
        return $null
    }
    if (-not (Test-Path -LiteralPath $CsvPath -PathType Leaf)) { return $null }
    $rows = @(Import-Csv -LiteralPath $CsvPath | Where-Object {
        $interval = 0.0
        [double]::TryParse([string]$_.'msBetweenDisplayChange',
            [Globalization.NumberStyles]::Float,
            [Globalization.CultureInfo]::InvariantCulture,
            [ref]$interval) -and $interval -gt 0.0
    })
    if ($rows.Count -eq 0) { return $null }
    # PresentMon 2.x emits TimeInSeconds while older builds expose
    # CPUStartTime. A missing time axis must block the run rather than silently
    # folding loading frames into a value presented as steady-state FPS.
    $timeProperty = @('CPUStartTime', 'TimeInSeconds') | Where-Object {
        $rows[0].PSObject.Properties.Name -contains $_
    } | Select-Object -First 1
    if ([string]::IsNullOrWhiteSpace($timeProperty)) { return $null }
    $timestampedRows = @($rows | Where-Object {
        $time = 0.0
        [double]::TryParse([string]$_.$timeProperty,
            [Globalization.NumberStyles]::Float,
            [Globalization.CultureInfo]::InvariantCulture,
            [ref]$time)
    })
    if ($timestampedRows.Count -eq 0) { return $null }
    # The world window is recorded while the process remains alive. It is
    # therefore the only defensible presentation interval: loader frames and
    # shutdown compositor records are both outside it, while every in-world
    # display change (including a genuine stall) stays in the evidence.
    $worldRows = @($timestampedRows | Where-Object {
        $time = 0.0
        [double]::TryParse([string]$_.$timeProperty,
            [Globalization.NumberStyles]::Float,
            [Globalization.CultureInfo]::InvariantCulture,
            [ref]$time) -and $time -ge $StartTime -and $time -le $EndTime
    })
    if ($MinimumSamples -le 0) { throw 'MinimumSamples must be positive.' }
    if ($worldRows.Count -lt $MinimumSamples) { return $null }
    $fpsSamples = @($worldRows | ForEach-Object {
        1000.0 / [double]$_.'msBetweenDisplayChange'
    } | Sort-Object)
    if ($fpsSamples.Count -eq 0) { return $null }
    $intervals = @($worldRows | ForEach-Object { [double]$_.'msBetweenDisplayChange' })
    $maximumInterval = ($intervals | Measure-Object -Maximum).Maximum
    $frozenIntervals = @($intervals | Where-Object { $_ -gt 100.0 }).Count
    return [pscustomobject]@{
        Samples = $fpsSamples.Count
        StartTime = [Math]::Round($StartTime, 3)
        EndTime = [Math]::Round($EndTime, 3)
        Minimum = [Math]::Round($fpsSamples[0], 2)
        Median = [Math]::Round($fpsSamples[[Math]::Floor(($fpsSamples.Count - 1) * 0.5)], 2)
        P95 = [Math]::Round($fpsSamples[[Math]::Ceiling(($fpsSamples.Count - 1) * 0.95)], 2)
        Maximum = [Math]::Round($fpsSamples[-1], 2)
        MaximumIntervalMs = [Math]::Round($maximumInterval, 2)
        FrozenIntervals = $frozenIntervals
    }
}

function Resolve-Java {
    $candidate = Get-Command java.exe -ErrorAction SilentlyContinue
    if ($null -eq $candidate) { Fail 'Java 25 executable was not found on PATH.' }
    $path = [IO.Path]::GetFullPath($candidate.Source)
    $versionInfo = [Diagnostics.ProcessStartInfo]::new()
    $versionInfo.FileName = $path
    $versionInfo.Arguments = '-version'
    $versionInfo.RedirectStandardOutput = $true
    $versionInfo.RedirectStandardError = $true
    $versionInfo.UseShellExecute = $false
    $versionProcess = [Diagnostics.Process]::new()
    $versionProcess.StartInfo = $versionInfo
    [void]$versionProcess.Start()
    $versionProcess.WaitForExit()
    $version = $versionProcess.StandardOutput.ReadToEnd() + $versionProcess.StandardError.ReadToEnd()
    if ($version -notmatch 'version "25') { Fail "Minecraft 26.2 requires Java 25; resolved $path with $version" }
    return $path
}

function Get-LibraryPath([object]$Library) {
    $artifact = $Library.downloads.artifact
    if ($null -ne $artifact -and $artifact.path) { return [string]$artifact.path }
    $parts = ([string]$Library.name).Split(':')
    if ($parts.Count -lt 3) { return $null }
    $group = $parts[0].Replace('.', [IO.Path]::DirectorySeparatorChar)
    $name = $parts[1]
    $version = $parts[2]
    $classifier = if ($parts.Count -ge 4) { '-' + $parts[3] } else { '' }
    return (Join-Path (Join-Path (Join-Path $group $name) $version) "$name-$version$classifier.jar")
}

function Rule-Allowed([object]$Library) {
    if ($null -eq $Library.rules) { return $true }
    $allowed = $false
    foreach ($rule in $Library.rules) {
        if ($null -ne $rule.os -and $rule.os.name -and $rule.os.name -ne 'windows') { continue }
        if ($null -ne $rule.features -and $rule.features.PSObject.Properties.Count -gt 0) { continue }
        $allowed = ([string]$rule.action -eq 'allow')
    }
    return $allowed
}

function Expand-Value([string]$Value, [hashtable]$Variables) {
    $result = $Value
    foreach ($key in $Variables.Keys) { $result = $result.Replace('${' + $key + '}', [string]$Variables[$key]) }
    return $result
}

function Expand-Arguments([object[]]$Items, [hashtable]$Variables, [hashtable]$Features) {
    $result = [Collections.Generic.List[string]]::new()
    foreach ($item in $Items) {
        if ($item -is [string]) { [void]$result.Add((Expand-Value $item $Variables)); continue }
        if ($null -eq $item -or $null -eq $item.value) { continue }
        $allowed = $true
        if ($null -ne $item.rules) {
            $allowed = $false
            foreach ($rule in $item.rules) {
                if ($null -ne $rule.os -and $rule.os.name -and $rule.os.name -ne 'windows') { continue }
                $matchesFeatures = $true
                if ($null -ne $rule.features) {
                    foreach ($property in $rule.features.PSObject.Properties) {
                        if ([bool]$Features[$property.Name] -ne [bool]$property.Value) {
                            $matchesFeatures = $false
                            break
                        }
                    }
                }
                if (-not $matchesFeatures) { continue }
                $allowed = ([string]$rule.action -eq 'allow')
            }
        }
        if (-not $allowed) { continue }
        if ($item.value -is [array]) { foreach ($part in $item.value) { [void]$result.Add((Expand-Value ([string]$part) $Variables)) } }
        else { [void]$result.Add((Expand-Value ([string]$item.value) $Variables)) }
    }
    return $result.ToArray()
}

if ($Width -ne 2560 -or $Height -ne 1440) { Fail 'Capture smoke resolution is fixed at 2560x1440.' }
if ($TimeoutSeconds -lt $WorldObservationSeconds + 12) {
    Fail 'TimeoutSeconds must leave at least 12 seconds for startup beyond WorldObservationSeconds.'
}
if ($Baseline -and -not $PerformanceOnly) { Fail '-Baseline is valid only with -PerformanceOnly.' }
if ($S3 -and $Baseline) { Fail '-S3 is valid only with the ordinary capture mode.' }
if ($S3 -and $FullObservation) { Fail '-S3 must consume ordinary-mode packages, not high-observation packages.' }
$repositoryRoot = $PSScriptRoot
$gameUserDirectory = -join ([char[]](0x9648, 0x51A0, 0x6865, 0x4E13, 0x7528))
$versionDirectory = Join-Path (Join-Path 'D:\' $gameUserDirectory) 'soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST'
$metadataPath = Join-Path $versionDirectory '26.2-RT-TEST.json'
$minecraftRoot = Split-Path (Split-Path $versionDirectory -Parent) -Parent
$librariesDirectory = Join-Path $minecraftRoot 'libraries'
$assetsDirectory = Join-Path $minecraftRoot 'assets'
$worldDirectory = Join-Path (Join-Path $versionDirectory 'saves') $WorldId
$sourceJar = Join-Path $repositoryRoot 'build\libs\MCVulkanRT-0.1.0.jar'
$deployedJar = Join-Path (Join-Path $versionDirectory 'mods') 'MCVulkanRT-0.1.0.jar'
$reportPath = Join-Path ([IO.Path]::GetTempPath()) ("mcvulkanrt-capture-{0}.json" -f [Guid]::NewGuid().ToString('N'))
$jfrPath = Join-Path ([IO.Path]::GetTempPath()) ("mcvulkanrt-capture-{0}.jfr" -f [Guid]::NewGuid().ToString('N'))
$nmtPath = Join-Path ([IO.Path]::GetTempPath()) ("mcvulkanrt-capture-{0}-nmt.txt" -f [Guid]::NewGuid().ToString('N'))
$launcherLog = Join-Path ([IO.Path]::GetTempPath()) ("mcvulkanrt-capture-{0}-launcher.log" -f [Guid]::NewGuid().ToString('N'))
$launcherErrorLog = Join-Path ([IO.Path]::GetTempPath()) ("mcvulkanrt-capture-{0}-launcher.err.log" -f [Guid]::NewGuid().ToString('N'))
$presentMon = 'D:\PresentMon\PresentMon-2.5.1-x64.exe'
$presentCsv = Join-Path ([IO.Path]::GetTempPath()) ("mcvulkanrt-capture-{0}-present.csv" -f [Guid]::NewGuid().ToString('N'))
$presentStdout = Join-Path ([IO.Path]::GetTempPath()) ("mcvulkanrt-capture-{0}-present.out.log" -f [Guid]::NewGuid().ToString('N'))
$presentStderr = Join-Path ([IO.Path]::GetTempPath()) ("mcvulkanrt-capture-{0}-present.err.log" -f [Guid]::NewGuid().ToString('N'))
$presentSessionName = "MCVulkanRT-{0}" -f [Guid]::NewGuid().ToString('N')
$optionsPath = Join-Path $versionDirectory 'options.txt'
$optionsOriginalExists = Test-Path -LiteralPath $optionsPath -PathType Leaf
$optionsOriginal = if ($optionsOriginalExists) { Get-Content -LiteralPath $optionsPath -Raw -Encoding UTF8 } else { '' }
$optionsChanged = $false

if (-not (Test-Path -LiteralPath $metadataPath -PathType Leaf)) { Fail "Minecraft metadata is missing: $metadataPath" }
if (-not (Test-Path -LiteralPath $presentMon -PathType Leaf)) { Fail "PresentMon is missing: $presentMon" }
if (-not (Test-Path -LiteralPath $worldDirectory -PathType Container)) { Fail "Smoke world is missing: $worldDirectory" }
if (-not (Test-Path -LiteralPath (Join-Path $worldDirectory 'level.dat') -PathType Leaf)) { Fail "Smoke world has no level.dat: $worldDirectory" }

& (Join-Path $repositoryRoot 'gradlew.bat') 'test' 'captureAuditCheck' 'verifyCaptureCandidate' '--no-daemon' '--console=plain'
if ($LASTEXITCODE -ne 0) { Fail "build and verification failed with exit code $LASTEXITCODE" }
if (-not (Test-Path -LiteralPath $sourceJar -PathType Leaf)) { Fail "Candidate JAR is missing: $sourceJar" }
New-Item -ItemType Directory -Force -Path (Split-Path $deployedJar -Parent) | Out-Null
Copy-Item -LiteralPath $sourceJar -Destination $deployedJar -Force
$candidateHash = (Get-FileHash -LiteralPath $sourceJar -Algorithm SHA256).Hash.ToLowerInvariant()
$deployedHash = (Get-FileHash -LiteralPath $deployedJar -Algorithm SHA256).Hash.ToLowerInvariant()
if ($candidateHash -ne $deployedHash) { Fail "Candidate/deployed hash mismatch: $candidateHash / $deployedHash" }

$metadata = Get-Content -LiteralPath $metadataPath -Raw -Encoding UTF8 | ConvertFrom-Json
$classpathEntries = [Collections.Generic.List[string]]::new()
foreach ($library in $metadata.libraries) {
    if (-not (Rule-Allowed $library)) { continue }
    $relative = Get-LibraryPath $library
    if ([string]::IsNullOrWhiteSpace($relative)) { continue }
    $libraryFile = Join-Path $librariesDirectory $relative
    if (-not (Test-Path -LiteralPath $libraryFile -PathType Leaf)) { Fail "Classpath library is missing: $libraryFile" }
    [void]$classpathEntries.Add([IO.Path]::GetFullPath($libraryFile))
}
$minecraftJar = Join-Path $versionDirectory '26.2-RT-TEST.jar'
if (-not (Test-Path -LiteralPath $minecraftJar -PathType Leaf)) { Fail "Minecraft JAR is missing: $minecraftJar" }
[void]$classpathEntries.Add([IO.Path]::GetFullPath($minecraftJar))
$classpath = $classpathEntries -join [IO.Path]::PathSeparator
$java = Resolve-Java
$natives = Join-Path ([IO.Path]::GetTempPath()) 'mcvulkanrt-capture-natives'
foreach ($child in @('java','jna','lwjgl','netty')) { New-Item -ItemType Directory -Force -Path (Join-Path $natives $child) | Out-Null }
$quickPlayDirectory = Join-Path $versionDirectory 'logs\mcvulkanrt-capture'
New-Item -ItemType Directory -Force -Path $quickPlayDirectory | Out-Null
$quickPlayPath = Join-Path $quickPlayDirectory ("quickplay-{0}.json" -f [Guid]::NewGuid().ToString('N'))
$variables = @{
    auth_player_name = 'CodexCapture'
    auth_uuid = ([Guid]::NewGuid().ToString('N'))
    auth_access_token = '0'
    auth_xuid = '0'
    clientid = '0'
    version_name = '26.2-RT-TEST'
    version_type = 'MCVulkanRT capture audit'
    game_directory = $versionDirectory
    assets_root = $assetsDirectory
    assets_index_name = [string]$metadata.assetIndex.id
    natives_directory = $natives
    launcher_name = 'MCVulkanRT-CaptureAudit'
    launcher_version = '1'
    classpath = $classpath
    resolution_width = "$Width"
    resolution_height = "$Height"
    quickPlayPath = $quickPlayPath
    quickPlaySingleplayer = $WorldId
    quickPlayMultiplayer = ''
    quickPlayRealms = ''
}
$features = @{
    has_custom_resolution = $true
    has_quick_plays_support = $true
    is_demo_user = $false
    is_quick_play_singleplayer = $true
    is_quick_play_multiplayer = $false
    is_quick_play_realms = $false
}
$jvm = Expand-Arguments $metadata.arguments.jvm $variables $features
$game = Expand-Arguments $metadata.arguments.game $variables $features
$normalizedGame = [Collections.Generic.List[string]]::new()
for ($index = 0; $index -lt $game.Count; $index++) {
    if ($game[$index] -eq '--graphicsBackend') { $index++; continue }
    [void]$normalizedGame.Add($game[$index])
}
[void]$normalizedGame.Add('--graphicsBackend')
[void]$normalizedGame.Add('opengl')
$normalizedJvm = [Collections.Generic.List[string]]::new()
for ($index = 0; $index -lt $jvm.Count; $index++) {
    if ($jvm[$index] -eq '-cp') { $index++; continue }
    if ($jvm[$index] -match '^-Xm[xs]' -or $jvm[$index] -eq $classpath) { continue }
    [void]$normalizedJvm.Add($jvm[$index])
}
$command = [Collections.Generic.List[string]]::new()
# TimeoutSeconds remains an outer failure guard.  Performance evidence is
# instead time-boxed only after the log proves that the managed player joined
# the world, so baseline and capture cannot be compared over unequal world
# intervals just because one takes longer to start.
[void]$command.Add($java)
foreach ($argument in @(
    '-Xms1G', '-Xmx5G', '-Dfile.encoding=UTF-8', '-XX:NativeMemoryTracking=summary',
    "-XX:StartFlightRecording=name=MCVulkanRTCapture,settings=profile,disk=true,maxsize=256m,stackdepth=64,dumponexit=true,filename=$jfrPath"
)) { [void]$command.Add($argument) }
if (-not $Baseline -and $FullObservation) {
    # High observation reads the same synchronous G1 counters and only enables bounded
    # physical-chain samples. It never creates a second recorder or retains callback data.
    [void]$command.Add('-Dmcvulkanrt.capture.highObservation=true')
    [void]$command.Add('-Dmcvulkanrt.capture.verifyBindingState=true')
}
if (-not $Baseline -and $S3) {
    [void]$command.Add('-Dmcvulkanrt.s3.enabled=true')
    [void]$command.Add('-Dmcvulkanrt.s3.port=8080')
}
foreach ($argument in $normalizedJvm) { [void]$command.Add($argument) }
foreach ($argument in @('-cp', $classpath, [string]$metadata.mainClass)) { [void]$command.Add($argument) }
foreach ($argument in $normalizedGame) { [void]$command.Add($argument) }

Write-Output "candidateSha256=$candidateHash"
Write-Output "mode=$(if ($Baseline) { 'baseline' } elseif ($PerformanceOnly) { 'capture-performance' } else { 'capture-smoke' })"
Write-Output "deployedJar=$deployedJar"
Write-Output "graphicsBackend=opengl"
Write-Output "autoRotate=$AutoRotate"
Write-Output "trajectory=$(if ($AutoRotate) { 'teleport-y150-face-positive-x-hold-forward-rotate' } else { 'none' })"
Write-Output "frameObservation=$FrameObservation"
Write-Output "lowObservation=$LowObservation"
Write-Output "fullObservation=$FullObservation"
Write-Output "s3=$S3"
if ($S3) { Write-Output "s3Url=http://127.0.0.1:8080/" }
Write-Output "worldObservationSeconds=$WorldObservationSeconds"
Write-Output "world=$worldDirectory"
Write-Output "captureReport=$reportPath"
Write-Output "jfr=$jfrPath"
Write-Output "nmt=$nmtPath"
Write-Output "presentMonCsv=$presentCsv"
Write-Output "presentMonStdout=$presentStdout"
Write-Output "presentMonStderr=$presentStderr"
Write-Output "presentMonSession=$presentSessionName"
if ($DryRun) {
    Write-Output ('command=' + (($command | ForEach-Object { if ([string]::IsNullOrWhiteSpace([string]$_)) { '""' } elseif ([string]$_ -match '\s') { '"' + [string]$_ + '"' } else { [string]$_ } }) -join ' '))
    exit 0
}

if ($PerformanceOnly -or $DisableVsync) {
    $updatedOptions = Upsert-Option $optionsOriginal 'enableVsync' 'false'
    $updatedOptions = Upsert-Option $updatedOptions 'maxFps' '240'
    Set-Content -LiteralPath $optionsPath -Value $updatedOptions -Encoding UTF8 -NoNewline
    $optionsChanged = $true
}

$launchArguments = @($command[1..($command.Count - 1)] | ForEach-Object {
    $value = [string]$_
    if ($value -match '[\s"]') { '"' + $value.Replace('"', '\"') + '"' } else { $value }
})
$process = $null
$presentProcess = $null
$disabledJar = $null
$nmtCaptured = $false
$jfrCaptured = $false
$terminatedByHarness = $false
$exitedBeforeDeadline = $false
$presentationStoppedBeforeShutdown = $false
$autoRotationSteps = 0
$autoRotationFocusAttempts = 0
$autoRotationWindowMisses = 0
$autoRotationQueueAttachments = 0
$autoRotationForegroundDenied = 0
$autoRotationLastTarget = 0L
$autoRotationLastForeground = 0L
$autoRotationReady = $false
$autoScenarioInitialized = $false
$worldEnteredAt = $null
$worldObservationDeadline = $null
$worldObservationCompleted = $false
$worldPresentationStart = [double]::NaN
$worldPresentationEnd = [double]::NaN
$nextAutoRotationProbe = Get-Date
try {
    if ($Baseline) {
        $disabledJar = Join-Path ([IO.Path]::GetTempPath()) ("mcvulkanrt-disabled-{0}.jar" -f [Guid]::NewGuid().ToString('N'))
        $resolvedDeployed = [IO.Path]::GetFullPath($deployedJar)
        $resolvedMods = [IO.Path]::GetFullPath((Join-Path $versionDirectory 'mods'))
        if (-not $resolvedDeployed.StartsWith($resolvedMods + [IO.Path]::DirectorySeparatorChar,
                [StringComparison]::OrdinalIgnoreCase)) { Fail "Refusing to disable JAR outside mods: $resolvedDeployed" }
        Move-Item -LiteralPath $resolvedDeployed -Destination $disabledJar
    }
    $process = Start-Process -FilePath $java -ArgumentList $launchArguments -WorkingDirectory $versionDirectory -RedirectStandardOutput $launcherLog -RedirectStandardError $launcherErrorLog -PassThru
    # Start-Process can release its native handle before ExitCode is first read.
    # Pinning the handle while the JVM is alive preserves the real OS exit status.
    $null = $process.Handle
    $presentArguments = @(
        '--process_id', [string]$process.Id,
        '--output_file', $presentCsv,
        '--v1_metrics',
        '--exclude_dropped',
        '--no_track_gpu',
        '--no_track_input',
        '--no_console_stats',
        '--timed', [string]$TimeoutSeconds,
        '--terminate_after_timed',
        '--session_name', $presentSessionName
    )
    $presentProcess = Start-Process -FilePath $presentMon -ArgumentList $presentArguments `
        -RedirectStandardOutput $presentStdout -RedirectStandardError $presentStderr -PassThru -WindowStyle Hidden
    $null = $presentProcess.Handle
    $startedAt = Get-Date
    # TimeoutSeconds is the startup guard. Once the client has joined the
    # managed world, the evidence window owns its own deadline; otherwise a
    # slow class/resource bootstrap can consume the outer timeout and make a
    # complete world observation impossible even though the client is healthy.
    $startupDeadline = $startedAt.AddSeconds($TimeoutSeconds)
    $nmtDeadline = $null
    while (-not $process.HasExited) {
        $now = Get-Date
        if ($null -eq $worldObservationDeadline -and $now -ge $startupDeadline) {
            break
        }
        if ($null -ne $worldObservationDeadline -and $now -ge $worldObservationDeadline) {
            $worldObservationCompleted = $true
            break
        }
        if (-not $nmtCaptured -and $null -ne $nmtDeadline -and ((Get-Date) -ge $nmtDeadline)) {
            $jcmd = Join-Path (Split-Path $java -Parent) 'jcmd.exe'
            $nmtCaptured = Capture-NativeMemory $jcmd $process.Id $nmtPath
        }
        if (($null -eq $worldEnteredAt -or ($AutoRotate -and -not $autoRotationReady)) -and
                (Get-Date) -ge $nextAutoRotationProbe) {
            $nextAutoRotationProbe = (Get-Date).AddMilliseconds(250)
            $liveLogPath = Join-Path $versionDirectory 'logs\latest.log'
            # Minecraft replaces latest.log during startup. Treat an unreadable
            # replacement as "not joined yet" and retry; accepting stale prior
            # run output would make the presentation interval indefensible.
            $joinedWorld = $false
            try {
                $logInfo = Get-Item -LiteralPath $liveLogPath -ErrorAction Stop
                if ($logInfo.LastWriteTime -ge $startedAt) {
                    $joinedWorld = (Get-Content -LiteralPath $liveLogPath -Raw -Encoding UTF8 -ErrorAction Stop) `
                        -match 'CodexCapture joined the game'
                }
            } catch {
                $joinedWorld = $false
            }
            if ($joinedWorld) {
                if ($null -eq $worldEnteredAt) {
                    $worldEnteredAt = Get-Date
                    $worldObservationDeadline = $worldEnteredAt.AddSeconds($WorldObservationSeconds)
                    # NMT must describe the world workload, not startup class
                    # loading.  Leave a final five-second margin before the
                    # controlled shutdown so the capture can finish cleanly.
                    $nmtDelaySeconds = [Math]::Max(5, [Math]::Min(12, $WorldObservationSeconds - 5))
                    $nmtDeadline = $worldEnteredAt.AddSeconds($nmtDelaySeconds)
                }
                if ($AutoRotate) {
                    $process.Refresh()
                    $autoRotationFocusAttempts++
                    $focus = [MCVulkanRTSmokeInput]::FocusProcessWindow([uint32]$process.Id, $process.MainWindowHandle)
                    $autoRotationLastTarget = $focus.Target.ToInt64()
                    $autoRotationLastForeground = $focus.ForegroundAfter.ToInt64()
                    if ($focus.InputQueuesAttached) { $autoRotationQueueAttachments++ }
                    if (-not $focus.CandidateMatched) { $autoRotationWindowMisses++ }
                    if ($focus.Activated) {
                        $autoRotationReady = $true
                    } elseif ($focus.CandidateMatched) {
                        $autoRotationForegroundDenied++
                    }
                }
            }
        }
        if ($null -ne $worldObservationDeadline -and (Get-Date) -ge $worldObservationDeadline) {
            $worldObservationCompleted = $true
            break
        }
        if ($autoRotationReady) {
            if (-not $autoScenarioInitialized) {
                [MCVulkanRTSmokeInput]::SendTeleportToY150FacingPositiveX()
                # W advances along +X after the -90 yaw teleport. Keeping the
                # key held makes the baseline and capture traverse the same
                # changing world workload while mouse motion rotates view.
                [MCVulkanRTSmokeInput]::KeyDown(0x57)
                $autoScenarioInitialized = $true
            }
            [MCVulkanRTSmokeInput]::mouse_event(0x0001, 1, 0, 0, [UIntPtr]::Zero)
            $autoRotationSteps++
        }
        Start-Sleep -Milliseconds 20
    }
    $exitedBeforeDeadline = $process.HasExited
    if (-not $process.HasExited) {
        # Capture the final native-memory snapshot while the owned JVM is still
        # alive. Waiting until after CloseMainWindow can race orderly client
        # shutdown and turn valid NMT evidence into a missing-file failure.
        if (-not $nmtCaptured) {
            $jcmd = Join-Path (Split-Path $java -Parent) 'jcmd.exe'
            $nmtCaptured = Capture-NativeMemory $jcmd $process.Id $nmtPath
        }
        if (-not $jfrCaptured) {
            $jcmd = Join-Path (Split-Path $java -Parent) 'jcmd.exe'
            $jfrCaptured = Capture-Jfr $jcmd $process.Id $jfrPath
        }
        # Stop the recorder while Minecraft is still rendering, so expected
        # window teardown frames cannot be reported as in-world FPS stalls.
        $presentationStoppedBeforeShutdown = Stop-PresentationCapture $presentMon $presentSessionName $presentProcess
        if (-not $presentationStoppedBeforeShutdown) {
            Stop-Process -Id $presentProcess.Id -Force -ErrorAction SilentlyContinue
            $presentProcess.WaitForExit()
            $presentationStoppedBeforeShutdown = $true
        }
        if ($null -ne $worldEnteredAt) {
            # PresentMon's TimeInSeconds begins with the recording started at
            # $startedAt. Using the confirmed world-entry wall time avoids
            # concurrently reading its exclusive CSV handle.
            $worldPresentationStart = [Math]::Max(0.0, ($worldEnteredAt - $startedAt).TotalSeconds)
        }
        $observedPresentationEnd = Get-LatestPresentedTimestamp $presentCsv
        if ($null -ne $observedPresentationEnd) { $worldPresentationEnd = $observedPresentationEnd }
        $process.Refresh()
        $closeRequested = $process.CloseMainWindow()
        if ($closeRequested) {
            try { $process.WaitForExit(15000) | Out-Null } catch {}
        }
        # Java's GLFW window is not always exposed as Process.MainWindowHandle. If the managed
        # close request did not drain the JVM, send WM_CLOSE to the actual process window so JFR,
        # NMT and PresentMon can flush their files before the final force-kill fallback.
        if (-not $process.HasExited -and $AutoRotate) {
            try {
                [void][MCVulkanRTSmokeInput]::CloseProcessWindow([uint32]$process.Id,
                    [IntPtr]$autoRotationLastTarget)
                $process.WaitForExit(10000) | Out-Null
            } catch {}
        }
        if (-not $process.HasExited) {
            Stop-Process -Id $process.Id -Force
            $process.WaitForExit()
            $terminatedByHarness = $true
        }
    }
    if (-not $nmtCaptured) {
        $jcmd = Join-Path (Split-Path $java -Parent) 'jcmd.exe'
        if (-not $process.HasExited) { $nmtCaptured = Capture-NativeMemory $jcmd $process.Id $nmtPath }
    }
} finally {
    if ($autoScenarioInitialized) {
        try { [MCVulkanRTSmokeInput]::KeyUp(0x57) } catch {}
    }
    if ($null -ne $process -and -not $process.HasExited) {
        Stop-Process -Id $process.Id -Force -ErrorAction SilentlyContinue
    }
    if ($null -ne $presentProcess -and -not $presentProcess.HasExited) {
        $stopArguments = @('--session_name', $presentSessionName, '--terminate_existing_session')
        try {
            $stopProcess = Start-Process -FilePath $presentMon -ArgumentList $stopArguments `
                -PassThru -WindowStyle Hidden
            $stopProcess.WaitForExit(10000) | Out-Null
            $presentProcess.WaitForExit(10000) | Out-Null
        } catch {}
    }
    if ($null -ne $presentProcess -and -not $presentProcess.HasExited) {
        Stop-Process -Id $presentProcess.Id -Force -ErrorAction SilentlyContinue
        $presentProcess.WaitForExit()
    }
    if ($null -ne $disabledJar -and (Test-Path -LiteralPath $disabledJar -PathType Leaf)) {
        Move-Item -LiteralPath $disabledJar -Destination $deployedJar -Force
    }
    if ($optionsChanged) {
        if ($optionsOriginalExists) {
            Set-Content -LiteralPath $optionsPath -Value $optionsOriginal -Encoding UTF8 -NoNewline
        } else {
            Remove-Item -LiteralPath $optionsPath -Force -ErrorAction SilentlyContinue
        }
    }
}
$process = if ($null -eq $process) { Fail 'Minecraft process was not started.' } else { $process }
$process.WaitForExit()
$process.Refresh()
$processExitCode = $process.ExitCode
if ($null -ne $presentProcess -and -not $presentProcess.HasExited) {
    try { $presentProcess.WaitForExit(15000) | Out-Null } catch {}
}
if ($null -ne $presentProcess -and -not $presentProcess.HasExited) {
    Stop-Process -Id $presentProcess.Id -Force -ErrorAction SilentlyContinue
    $presentProcess.WaitForExit()
}
$presentExitCode = if ($null -eq $presentProcess) { -1 } else { $presentProcess.Refresh(); $presentProcess.ExitCode }
$presentError = if (Test-Path -LiteralPath $presentStderr -PathType Leaf) {
    Get-Content -LiteralPath $presentStderr -Raw -Encoding UTF8
} else { '' }

$logPath = Join-Path $versionDirectory 'logs\latest.log'
$log = if (Test-Path -LiteralPath $logPath -PathType Leaf) { Get-Content -LiteralPath $logPath -Raw -Encoding UTF8 } else { '' }
$launcher = ''
if (Test-Path -LiteralPath $launcherLog -PathType Leaf) { $launcher += Get-Content -LiteralPath $launcherLog -Raw -Encoding UTF8 }
if (Test-Path -LiteralPath $launcherErrorLog -PathType Leaf) { $launcher += Get-Content -LiteralPath $launcherErrorLog -Raw -Encoding UTF8 }
$reportPresent = Test-Path -LiteralPath $reportPath -PathType Leaf
$report = if ($reportPresent) { Get-Content -LiteralPath $reportPath -Raw -Encoding UTF8 | ConvertFrom-Json } else { $null }
$required = if ($Baseline) {
    @('CodexCapture joined the game')
} else {
    @('G1/G2 terminal capture initialized', 'terminal submission relay active from first mixin hit',
        'terminal capture:', 'CodexCapture joined the game')
}
$missing = @($required | Where-Object { $log -notmatch [regex]::Escape($_) -and $launcher -notmatch [regex]::Escape($_) })
$capturePattern = 'terminal capture: submissions=(\d+), passes=(\d+), draws=(\d+), direct=(\d+), multi=(\d+), indirect=(\d+), resourceCreates=(\d+), resourceWrites=(\d+), binds=(\d+), presents=(\d+), borrowedBytes=(\d+), rejected=(\d+), copied=(\d+), cow=(\d+), deferred=(\d+), background=(\d+), stateChecks=(\d+)'
$captureMatches = @([regex]::Matches($log + "`n" + $launcher, $capturePattern))
$capture = if ($captureMatches.Count -gt 0) { $captureMatches[-1] } else { $null }
$combinedLog = $log + "`n" + $launcher
$semanticPattern = 'G2 semantic package sealed package=(\d+) submit=(\d+) world=(true|false) complete=(true|false) submissions=(\d+) rejections=(\d+) firstRejection=(.*?) events=(\d+) auditValid=(true|false) auditEvents=(\d+) sampledBytes=(\d+)(?: verifiedBytes=\d+)? failure=(.*)'
# latest.log is a persistent Minecraft log and may contain prior smoke runs.
# Package history is a per-process contract, so parse the unique launcher
# evidence first; fall back only when an older launcher/runtime does not emit
# the package marker there.
$semanticSource = if ($launcher -match 'G2 semantic package sealed') { $launcher } else { $combinedLog }
$semanticMatches = @([regex]::Matches($semanticSource, $semanticPattern))
$aggregatePattern = 'G2 semantic aggregate submitted=(\d+) published=(\d+) queued=(\d+) dropped=(\d+) workerFailures=(\d+)(?: auditReplaced=(\d+) auditFailures=(\d+))? latestComplete=(true|false)'
$aggregateMatches = @([regex]::Matches($combinedLog, $aggregatePattern))
$aggregate = if ($aggregateMatches.Count -gt 0) { $aggregateMatches[-1] } else { $null }
# Audit workers run concurrently, so log arrival order is not capture/submit
# order.  History validation must use the terminal submit sequence; otherwise
# a valid warmup failure can be placed after the first steady package and
# incorrectly poison (or pass) the long-window gate.
$worldSemanticMatches = @($semanticMatches |
    Where-Object { $_.Groups[3].Value -eq 'true' } |
    Sort-Object { [long]$_.Groups[2].Value })
$semantic = if ($worldSemanticMatches.Count -gt 0) { $worldSemanticMatches[-1] } else { $null }
$firstCompleteWorldIndex = -1
for ($index = 0; $index -lt $worldSemanticMatches.Count; $index++) {
    $candidate = $worldSemanticMatches[$index]
    if ($candidate.Groups[4].Value -eq 'true' -and [long]$candidate.Groups[6].Value -eq 0L -and
        $candidate.Groups[9].Value -eq 'true' -and [long]$candidate.Groups[10].Value -gt 0L) {
        $firstCompleteWorldIndex = $index
        break
    }
}
$semanticWarmupMatches = if ($firstCompleteWorldIndex -gt 0) {
    @($worldSemanticMatches[0..($firstCompleteWorldIndex - 1)])
} else { @() }
$semanticSteadyMatches = if ($firstCompleteWorldIndex -ge 0) {
    @($worldSemanticMatches[$firstCompleteWorldIndex..($worldSemanticMatches.Count - 1)])
} else { @() }
$surfacePattern = 'terminal capture surfaces=([A-Z0-9_=,]+)'
$surfaceMatches = @([regex]::Matches($log + "`n" + $launcher, $surfacePattern))
$surfaceSummary = if ($surfaceMatches.Count -gt 0) { $surfaceMatches[-1].Groups[1].Value } else { $null }
$surfaceEntries = @{}
if ($null -ne $surfaceSummary) {
    foreach ($entry in $surfaceSummary.Split(',')) {
        $parts = $entry.Split('=', 2)
        if ($parts.Count -ne 2 -or [string]::IsNullOrWhiteSpace($parts[0])) {
            $surfaceEntries = @{}
            break
        }
        try { $surfaceEntries[$parts[0]] = [long]$parts[1] } catch { $surfaceEntries = @{}; break }
    }
}
$stateChecks = if ($null -ne $capture) { [long]$capture.Groups[17].Value } else { 0L }
$physicalObservationCount = [regex]::Matches($combinedLog, 'G1 physical-chain observation=').Count
$semanticAuditValid = $semanticSteadyMatches.Count -gt 0 -and (@($semanticSteadyMatches | Where-Object {
        $_.Groups[4].Value -ne 'true' -or [long]$_.Groups[6].Value -ne 0L -or
        $_.Groups[9].Value -ne 'true' -or [long]$_.Groups[10].Value -le 0L
    }).Count -eq 0)
$semanticAggregateGate = $null -ne $aggregate -and
    [long]$aggregate.Groups[1].Value -gt 0L -and [long]$aggregate.Groups[2].Value -gt 0L -and
    [long]$aggregate.Groups[4].Value -eq 0L -and [long]$aggregate.Groups[5].Value -eq 0L -and
    $aggregate.Groups[8].Value -eq 'true'
$fatalMarkers = @('Game crashed!', 'Crash report saved to:', 'OutOfMemoryError',
    'A fatal error has been detected by the Java Runtime Environment', 'EXCEPTION_ACCESS_VIOLATION')
$fatalMarker = $fatalMarkers | Where-Object { $combinedLog -match [regex]::Escape($_) } | Select-Object -First 1
$fatalLogGate = [string]::IsNullOrWhiteSpace($fatalMarker)
$surfaceSummaryValid = $null -ne $capture -and $surfaceEntries.Count -eq 40 -and
    $surfaceEntries['SUBMIT'] -eq [long]$capture.Groups[1].Value -and
    $surfaceEntries['RENDER_PASS_CREATE'] -eq [long]$capture.Groups[2].Value -and
    $surfaceEntries['DIRECT_DRAW'] -eq [long]$capture.Groups[4].Value -and
    $surfaceEntries['MULTI_DRAW'] -eq [long]$capture.Groups[5].Value -and
    $surfaceEntries['INDIRECT_DRAW'] -eq [long]$capture.Groups[6].Value -and
    $surfaceEntries['PRESENT'] -eq [long]$capture.Groups[10].Value
if ($Baseline) {
    $reportValid = -not $reportPresent -and $log -notmatch 'G1 terminal capture initialized'
} else {
    $reportValid = $null -ne $capture -and
        [long]$capture.Groups[1].Value -gt 0 -and
        [long]$capture.Groups[2].Value -gt 0 -and
        [long]$capture.Groups[3].Value -gt 0 -and
        [long]$capture.Groups[7].Value -gt 0 -and
        [long]$capture.Groups[8].Value -gt 0 -and
        [long]$capture.Groups[9].Value -gt 0 -and
        [long]$capture.Groups[10].Value -gt 0 -and
        [long]$capture.Groups[12].Value -eq 0 -and
        [long]$capture.Groups[13].Value -eq 0 -and
        [long]$capture.Groups[14].Value -eq 0 -and
        [long]$capture.Groups[15].Value -eq 0 -and
        [long]$capture.Groups[16].Value -eq 0 -and
        $surfaceSummaryValid -and ($Baseline -or $semanticAggregateGate) -and $fatalLogGate -and
        (-not $FullObservation -or ($stateChecks -gt 0L -and $physicalObservationCount -gt 0 -and $semanticAuditValid))
}
Write-Output "processExitCode=$processExitCode"
Write-Output "reportPresent=$reportPresent"
Write-Output "reportValid=$reportValid"
Write-Output "jfrPresent=$(Test-Path -LiteralPath $jfrPath -PathType Leaf)"
Write-Output "jfrCaptured=$jfrCaptured"
Write-Output "nmtPresent=$nmtCaptured"
Write-Output "terminatedByHarness=$terminatedByHarness"
Write-Output "exitedBeforeDeadline=$exitedBeforeDeadline"
Write-Output "presentationStoppedBeforeShutdown=$presentationStoppedBeforeShutdown"
Write-Output "worldObservationCompleted=$worldObservationCompleted"
Write-Output "worldEnteredAt=$worldEnteredAt"
Write-Output "worldPresentationStart=$worldPresentationStart"
Write-Output "worldPresentationEnd=$worldPresentationEnd"
Write-Output "autoRotationSteps=$autoRotationSteps"
Write-Output "autoRotationFocusAttempts=$autoRotationFocusAttempts"
Write-Output "autoRotationWindowMisses=$autoRotationWindowMisses"
Write-Output "autoRotationQueueAttachments=$autoRotationQueueAttachments"
Write-Output "autoRotationForegroundDenied=$autoRotationForegroundDenied"
Write-Output "autoRotationLastTarget=$autoRotationLastTarget"
Write-Output "autoRotationLastForeground=$autoRotationLastForeground"
Write-Output "presentMonExitCode=$presentExitCode"
Write-Output "presentMonEventsLost=$($presentError -match 'ETW events were lost')"
Write-Output "captureStateChecks=$stateChecks"
Write-Output "g1PhysicalObservationSamples=$physicalObservationCount"
Write-Output "captureSurfaceSummaryValid=$surfaceSummaryValid"
Write-Output "semanticAuditValid=$semanticAuditValid"
Write-Output "semanticAggregateGate=$semanticAggregateGate"
if ($null -ne $aggregate) {
    Write-Output "semanticAggregateSubmitted=$($aggregate.Groups[1].Value)"
    Write-Output "semanticAggregatePublished=$($aggregate.Groups[2].Value)"
    Write-Output "semanticAggregateQueued=$($aggregate.Groups[3].Value)"
    Write-Output "semanticAggregateDropped=$($aggregate.Groups[4].Value)"
    Write-Output "semanticAggregateWorkerFailures=$($aggregate.Groups[5].Value)"
    if ($aggregate.Groups[6].Success) { Write-Output "semanticAggregateAuditReplaced=$($aggregate.Groups[6].Value)" }
    if ($aggregate.Groups[7].Success) { Write-Output "semanticAggregateAuditFailures=$($aggregate.Groups[7].Value)" }
}
Write-Output "fatalLogGate=$fatalLogGate"
if (-not [string]::IsNullOrWhiteSpace($fatalMarker)) { Write-Output "fatalLogMarker=$fatalMarker" }
if ($null -ne $semantic) {
    Write-Output "semanticPackageId=$($semantic.Groups[1].Value)"
    Write-Output "semanticPackageSubmit=$($semantic.Groups[2].Value)"
    Write-Output "semanticPackageWorld=$($semantic.Groups[3].Value)"
    Write-Output "semanticPackageComplete=$($semantic.Groups[4].Value)"
    Write-Output "semanticPackageSubmissions=$($semantic.Groups[5].Value)"
    Write-Output "semanticPackageRejections=$($semantic.Groups[6].Value)"
    Write-Output "semanticPackageFirstRejection=$($semantic.Groups[7].Value)"
    Write-Output "semanticPackageEvents=$($semantic.Groups[8].Value)"
    Write-Output "semanticAuditValid=$($semantic.Groups[9].Value)"
    Write-Output "semanticAuditEvents=$($semantic.Groups[10].Value)"
    Write-Output "semanticAuditSampledBytes=$($semantic.Groups[11].Value)"
    Write-Output "semanticAuditFailure=$($semantic.Groups[12].Value)"
}
if ($null -ne $surfaceSummary) { Write-Output "captureSurfaceHits=$surfaceSummary" }
$latestSemanticGate = $null -ne $semantic -and
    $semantic.Groups[4].Value -eq 'true' -and [long]$semantic.Groups[6].Value -eq 0L -and
    $semantic.Groups[9].Value -eq 'true' -and [long]$semantic.Groups[10].Value -gt 0L
$semanticHistoryGate = $semanticAuditValid
$captureSummaryGate = $surfaceSummaryValid -and $null -ne $capture
$runtimeEvidenceGate = $processExitCode -eq 0 -and $worldObservationCompleted -and
    $presentExitCode -eq 0 -and $presentError -notmatch 'ETW events were lost' -and
    (-not $exitedBeforeDeadline -and $presentationStoppedBeforeShutdown -or $exitedBeforeDeadline)
$memoryEvidenceGate = $jfrCaptured -and $nmtCaptured
$javaToolOptionsBeforeJfr = $env:JAVA_TOOL_OPTIONS
try {
    # JAVA_TOOL_OPTIONS is useful for the Gradle JVM workaround, but jfr.exe
    # echoes it to stderr. PowerShell then turns that diagnostic into a native
    # command error even when the recording is valid. Keep the evidence parser
    # independent from build-only JVM options.
    Remove-Item Env:JAVA_TOOL_OPTIONS -ErrorAction SilentlyContinue
    $fps = Get-FpsSummary $java $jfrPath
} finally {
    if ($null -eq $javaToolOptionsBeforeJfr) {
        Remove-Item Env:JAVA_TOOL_OPTIONS -ErrorAction SilentlyContinue
    } else {
        $env:JAVA_TOOL_OPTIONS = $javaToolOptionsBeforeJfr
    }
}
if ($null -ne $fps) {
    Write-Output "clientFpsSamples=$($fps.Samples)"
    Write-Output "clientFpsMinimum=$($fps.Minimum)"
    Write-Output "clientFpsMedian=$($fps.Median)"
    Write-Output "clientFpsP95=$($fps.P95)"
    Write-Output "clientFpsMaximum=$($fps.Maximum)"
}
$presentedMinimumSamples = if ($FullObservation) { 5 } else { 30 }
$presentedFps = Get-PresentedFpsSummary $presentCsv $worldPresentationStart $worldPresentationEnd $presentedMinimumSamples
if ($null -ne $presentedFps) {
    Write-Output "presentedFpsSamples=$($presentedFps.Samples)"
    Write-Output "presentedFpsWindowStart=$($presentedFps.StartTime)"
    Write-Output "presentedFpsWindowEnd=$($presentedFps.EndTime)"
    Write-Output "presentedFpsMinimum=$($presentedFps.Minimum)"
    Write-Output "presentedFpsMedian=$($presentedFps.Median)"
    Write-Output "presentedFpsP95=$($presentedFps.P95)"
    Write-Output "presentedFpsMaximum=$($presentedFps.Maximum)"
    Write-Output "presentedFpsMaximumIntervalMs=$($presentedFps.MaximumIntervalMs)"
    Write-Output "presentedFpsFrozenIntervals=$($presentedFps.FrozenIntervals)"
}
$performanceFpsGate = $true
if (-not $Baseline -and -not $FullObservation) {
    $performanceFpsGate = $null -ne $presentedFps -and
        $presentedFps.Median -ge 110.0 -and $presentedFps.FrozenIntervals -le 2
}
Write-Output "semanticPackageGate=$latestSemanticGate"
Write-Output "semanticHistoryGate=$semanticHistoryGate"
Write-Output "semanticWarmupPackages=$($semanticWarmupMatches.Count)"
Write-Output "semanticSteadyPackages=$($semanticSteadyMatches.Count)"
Write-Output "semanticWarmupFailures=$(@($semanticWarmupMatches | Where-Object {
    $_.Groups[4].Value -ne 'true' -or [long]$_.Groups[6].Value -ne 0L -or
    $_.Groups[9].Value -ne 'true'
}).Count)"
Write-Output "captureSummaryGate=$captureSummaryGate"
Write-Output "runtimeEvidenceGate=$runtimeEvidenceGate"
Write-Output "memoryEvidenceGate=$memoryEvidenceGate"
Write-Output "presentedFpsGate=$($null -ne $presentedFps)"
Write-Output "performanceFpsGate=$performanceFpsGate"
Write-Output "reportFileGate=$reportValid"
if ($missing.Count -gt 0) { Write-Output ('missingRuntimeEvidence=' + ($missing -join ',')) }
if ($null -ne $capture) {
    Write-Output "captureSubmissions=$($capture.Groups[1].Value)"
    Write-Output "capturePasses=$($capture.Groups[2].Value)"
    Write-Output "captureDraws=$($capture.Groups[3].Value)"
    Write-Output "captureDirectDraws=$($capture.Groups[4].Value)"
    Write-Output "captureMultiDraws=$($capture.Groups[5].Value)"
    Write-Output "captureIndirectDraws=$($capture.Groups[6].Value)"
    Write-Output "captureResourceCreates=$($capture.Groups[7].Value)"
    Write-Output "captureResourceWrites=$($capture.Groups[8].Value)"
    Write-Output "captureBindings=$($capture.Groups[9].Value)"
    Write-Output "capturePresents=$($capture.Groups[10].Value)"
    Write-Output "captureBorrowedBytes=$($capture.Groups[11].Value)"
    Write-Output "captureRejected=$($capture.Groups[12].Value)"
    Write-Output "captureCopied=$($capture.Groups[13].Value)"
    Write-Output "captureCow=$($capture.Groups[14].Value)"
    Write-Output "captureDeferred=$($capture.Groups[15].Value)"
    Write-Output "captureBackground=$($capture.Groups[16].Value)"
}
if ($terminatedByHarness -or $processExitCode -ne 0 -or $missing.Count -gt 0 -or -not $reportValid -or
    -not $worldObservationCompleted -or
    ($AutoRotate -and $autoRotationSteps -lt 200) -or $presentExitCode -ne 0 -or
    (-not $exitedBeforeDeadline -and -not $presentationStoppedBeforeShutdown) -or
    $presentError -match 'ETW events were lost' -or
    ($FullObservation -and ($stateChecks -le 0L -or $physicalObservationCount -le 0 -or -not $semanticAuditValid)) -or
    -not $jfrCaptured -or -not $nmtCaptured -or $null -eq $fps -or
    [double]::IsNaN($worldPresentationStart) -or [double]::IsNaN($worldPresentationEnd) -or
    $null -eq $presentedFps -or -not $performanceFpsGate) {
    $gateReasons = [Collections.Generic.List[string]]::new()
    if ($terminatedByHarness) { $gateReasons.Add('terminatedByHarness') }
    if ($processExitCode -ne 0) { $gateReasons.Add('processExitCode') }
    if ($missing.Count -gt 0) { $gateReasons.Add('missingRuntimeEvidence') }
    if (-not $latestSemanticGate) { $gateReasons.Add('latestSemanticPackageIncomplete') }
    if ($FullObservation -and -not $semanticHistoryGate) { $gateReasons.Add('semanticHistoryIncomplete') }
    if (-not $captureSummaryGate) { $gateReasons.Add('captureSummaryInvalid') }
    if (-not $runtimeEvidenceGate) { $gateReasons.Add('runtimeEvidenceInvalid') }
    if (-not $Baseline -and -not $semanticAggregateGate) { $gateReasons.Add('semanticAggregateInvalid') }
    if (-not $fatalLogGate) { $gateReasons.Add('fatalLogMarker') }
    if (-not $memoryEvidenceGate) { $gateReasons.Add('memoryEvidenceMissing') }
    if ($null -eq $presentedFps) { $gateReasons.Add('presentedFpsMissing') }
    if (-not $performanceFpsGate) {
        if ($null -eq $presentedFps -or $presentedFps.Median -lt 110.0) { $gateReasons.Add('presentedFpsMedianBelow110') }
        if ($null -ne $presentedFps -and $presentedFps.FrozenIntervals -gt 2) { $gateReasons.Add("frozenIntervals=$($presentedFps.FrozenIntervals):baselineBudget=2") }
    }
    if ($AutoRotate -and $autoRotationSteps -lt 200) { $gateReasons.Add('autoRotationEvidenceInsufficient') }
    if (-not $worldObservationCompleted) { $gateReasons.Add('worldObservationIncomplete') }
    if (-not $jfrCaptured) { $gateReasons.Add('jfrEvidenceMissing') }
    if (-not $nmtCaptured) { $gateReasons.Add('nmtEvidenceMissing') }
    if ($presentExitCode -ne 0) { $gateReasons.Add('presentMonFailed') }
    if ($presentError -match 'ETW events were lost') { $gateReasons.Add('presentMonEventsLost') }
    if (-not $reportValid) { $gateReasons.Add('reportValidationFailed') }
    if ($FullObservation -and ($stateChecks -le 0L -or $physicalObservationCount -le 0)) {
        $gateReasons.Add('highObservationEvidenceMissing')
    }
    $reason = if ($gateReasons.Count -eq 0) { 'unspecifiedGateFailure' } else { $gateReasons -join ',' }
    Write-Output "CAPTURE_SMOKE=BLOCKED reason=$reason"
    exit 1
}
Write-Output 'CAPTURE_SMOKE=PASS'

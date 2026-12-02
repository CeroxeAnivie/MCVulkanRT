<#
.SYNOPSIS
Run a build command with a Windows process-tree memory limit.
.DESCRIPTION
The default working directory is the repository root. Explicit relative working directories resolve
from that root, and relative executable paths resolve from the selected working directory.
Use -CheckPaths to resolve the command without launching it.
Use -ResultLogPath to save the exit code, timeout and job memory diagnostics as JSON.
Use -BackgroundDesktop only for windowed render proofs on a separate desktop.
This never switches the interactive desktop.
#>
param(
    [Parameter(Mandatory = $true)][string]$FilePath,
    [string[]]$ArgumentList = @(),
    [string]$WorkingDirectory = '',
    [ValidateRange(0, 1024)][double]$MemoryLimitGB = 0,
    [string]$MemoryLogPath = '',
    [string]$ResultLogPath = '',
    [switch]$BackgroundDesktop,
    [ValidateRange(0,86400)][int]$TimeoutSeconds = 0,
    [switch]$CheckPaths
)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
if($MemoryLimitGB -gt 0 -and $MemoryLimitGB -lt 1){throw 'MemoryLimitGB must be 0 (unlimited) or at least 1 GB'}
$repo=(Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$buildDirectory=if($WorkingDirectory){[IO.Path]::GetFullPath($(if([IO.Path]::IsPathRooted($WorkingDirectory)){$WorkingDirectory}else{Join-Path $repo $WorkingDirectory}))}else{$repo}
if(!(Test-Path -LiteralPath $buildDirectory -PathType Container)){throw 'The build working directory does not exist'}
$executableName=if([IO.Path]::IsPathRooted($FilePath) -or $FilePath.Contains('/') -or $FilePath.Contains('\')){
    [IO.Path]::GetFullPath($(if([IO.Path]::IsPathRooted($FilePath)){$FilePath}else{Join-Path $buildDirectory $FilePath}))
}else{$FilePath}
$buildExecutable=(Get-Command $executableName -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
$buildMemoryLog=if($MemoryLogPath){[IO.Path]::GetFullPath($(if([IO.Path]::IsPathRooted($MemoryLogPath)){$MemoryLogPath}else{Join-Path $buildDirectory $MemoryLogPath}))}else{''}
$buildResultLog=if($ResultLogPath){[IO.Path]::GetFullPath($ResultLogPath,$buildDirectory)}else{''}
if($CheckPaths){
    [pscustomobject]@{Repository=$repo;Executable=$buildExecutable;WorkingDirectory=$buildDirectory;MemoryLimitGB=$MemoryLimitGB;BackgroundDesktop=[bool]$BackgroundDesktop;TimeoutSeconds=$TimeoutSeconds;MemoryLogPath=$buildMemoryLog;ResultLogPath=$buildResultLog}
    return
}
if($buildMemoryLog -and $buildMemoryLog -eq $buildResultLog){throw 'The memory and process result logs must use different paths'}
foreach($outputPath in @($buildMemoryLog,$buildResultLog)){
    if($outputPath){[IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($outputPath)) | Out-Null}
}


# Leave 0.5 GB for this PowerShell host within the total build budget.
# A Job Object includes descendants and limits native allocations, unlike Java -Xmx.
Add-Type -TypeDefinition @'
using System;
using System.ComponentModel;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
public static class RendererBoundedBuild {
    const uint WaitTimeout = 258;
    const uint JobMemoryLimitMessage = 10;
    const int JobAssociateCompletionPortInformation = 7;
    public sealed class Result {
        public int ExitCode { get; set; }
        public string ExitCodeHex { get; set; }
        public uint RootProcessId { get; set; }
        public bool TimedOut { get; set; }
        public bool JobMemoryLimitNotification { get; set; }
        public ulong JobCommitLimitBytes { get; set; }
        public ulong? PeakJobCommitBytes { get; set; }
        public double ElapsedSeconds { get; set; }
    }
    [StructLayout(LayoutKind.Sequential)] struct BasicLimits {
        public long ProcessTime, JobTime;
        public uint Flags;
        public UIntPtr MinimumWorkingSet, MaximumWorkingSet;
        public uint ActiveProcesses;
        public UIntPtr Affinity;
        public uint PriorityClass, SchedulingClass;
    }
    [StructLayout(LayoutKind.Sequential)] struct IoCounters {
        public ulong ReadOperations, WriteOperations, OtherOperations, ReadBytes, WriteBytes, OtherBytes;
    }
    [StructLayout(LayoutKind.Sequential)] struct ExtendedLimits {
        public BasicLimits Basic;
        public IoCounters Io;
        public UIntPtr ProcessMemory, JobMemory, PeakProcessMemory, PeakJobMemory;
    }
    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)] struct Startup {
        public int Size;
        public string Reserved, Desktop, Title;
        public int X, Y, Width, Height, XChars, YChars, Fill, Flags;
        public short ShowWindow, ReservedBytes;
        public IntPtr ReservedData, Stdin, Stdout, Stderr;
    }
    [StructLayout(LayoutKind.Sequential)] struct ProcessInfo {
        public IntPtr Process, Thread;
        public uint ProcessId, ThreadId;
    }
    [StructLayout(LayoutKind.Sequential)] struct Accounting {
        public long UserTime, KernelTime, PeriodUserTime, PeriodKernelTime;
        public uint PageFaults, TotalProcesses, ActiveProcesses, TerminatedProcesses;
    }
    [StructLayout(LayoutKind.Sequential)] struct JobCompletionPort {
        public IntPtr Key, Port;
    }
    [StructLayout(LayoutKind.Sequential)] struct ProcessMemoryCountersEx2 {
        public uint Size, PageFaults;
        public UIntPtr PeakWorkingSet, WorkingSet, PeakPagedPool, PagedPool, PeakNonpagedPool, NonpagedPool;
        public UIntPtr PagefileUsage, PeakPagefileUsage, PrivateUsage, PrivateWorkingSet, SharedCommit;
    }
    [DllImport("kernel32.dll")] static extern IntPtr OpenProcess(uint access, bool inheritHandle, int id);
    [DllImport("kernel32.dll")] static extern bool K32GetProcessMemoryInfo(IntPtr process, ref ProcessMemoryCountersEx2 counters, uint size);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    static extern IntPtr CreateJobObject(IntPtr attributes, string name);
    [DllImport("kernel32.dll", SetLastError = true)]
    static extern bool SetInformationJobObject(IntPtr job, int info, ref ExtendedLimits limits, uint size);
    [DllImport("kernel32.dll", SetLastError = true)]
    static extern bool SetInformationJobObject(IntPtr job, int info, ref JobCompletionPort port, uint size);
    [DllImport("kernel32.dll", SetLastError = true)]
    static extern IntPtr CreateIoCompletionPort(IntPtr file, IntPtr existingPort, IntPtr key, uint threads);
    [DllImport("kernel32.dll", SetLastError = true)]
    static extern bool GetQueuedCompletionStatus(IntPtr port, out uint message, out IntPtr key, out IntPtr item, uint timeout);
    [DllImport("kernel32.dll", SetLastError = true)]
    static extern bool QueryInformationJobObject(IntPtr job, int info, ref ExtendedLimits limits, uint size, IntPtr length);
    [DllImport("kernel32.dll", SetLastError = true)]
    static extern bool QueryInformationJobObject(IntPtr job, int info, out Accounting accounting, uint size, IntPtr length);
    [DllImport("kernel32.dll", SetLastError = true)]
    static extern bool QueryInformationJobObject(IntPtr job, int info, IntPtr data, uint size, out uint length);
    [DllImport("kernel32.dll", SetLastError = true)]
    static extern bool AssignProcessToJobObject(IntPtr job, IntPtr process);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    static extern bool CreateProcess(string app, StringBuilder command, IntPtr processAttributes,
        IntPtr threadAttributes, bool inherit, uint flags, IntPtr environment, string directory,
        ref Startup startup, out ProcessInfo process);
    [DllImport("kernel32.dll", SetLastError = true)] static extern uint ResumeThread(IntPtr thread);
    [DllImport("kernel32.dll", SetLastError = true)] static extern uint WaitForSingleObject(IntPtr handle, uint milliseconds);
    [DllImport("kernel32.dll", SetLastError = true)] static extern bool GetExitCodeProcess(IntPtr process, out uint code);
    [DllImport("kernel32.dll", SetLastError = true)] static extern bool TerminateJobObject(IntPtr job, uint code);
    [DllImport("kernel32.dll")] static extern bool TerminateProcess(IntPtr process, uint code);
    [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr handle);
    [DllImport("kernel32.dll")] static extern IntPtr GetStdHandle(int kind);
    [DllImport("user32.dll", EntryPoint = "CreateDesktopW", CharSet = CharSet.Unicode, SetLastError = true)]
    static extern IntPtr CreateDesktop(string name, IntPtr device, IntPtr mode, uint flags, uint access, IntPtr attributes);
    [DllImport("user32.dll", SetLastError = true)] static extern bool CloseDesktop(IntPtr desktop);
    static string Quote(string value) {
        var text = new StringBuilder("\"");
        int slashes = 0;
        foreach (char c in value) {
            if (c == '\\') { slashes++; continue; }
            if (c == '"') text.Append('\\', slashes * 2 + 1);
            else text.Append('\\', slashes);
            text.Append(c); slashes = 0;
        }
        return text.Append('\\', slashes * 2).Append('"').ToString();
    }
    static void SampleMemory(IntPtr job, StreamWriter output, double seconds) {
        if (output == null) return;
        const int capacity = 256;
        int bytes = 8 + IntPtr.Size * capacity;
        IntPtr data = Marshal.AllocHGlobal(bytes);
        try {
            uint returned;
            if (!QueryInformationJobObject(job, 3, data, (uint)bytes, out returned)) return;
            int count = Math.Min(capacity, Marshal.ReadInt32(data, 4));
            var limits = new ExtendedLimits();
            QueryInformationJobObject(job, 9, ref limits, (uint)Marshal.SizeOf(typeof(ExtendedLimits)), IntPtr.Zero);
            string utc = DateTime.UtcNow.ToString("o", CultureInfo.InvariantCulture);
            for (int i = 0; i < count; i++) {
                long id = IntPtr.Size == 8 ? Marshal.ReadInt64(data, 8 + i * 8) : Marshal.ReadInt32(data, 8 + i * 4);
                try {
                    using (var process = Process.GetProcessById((int)id)) {
                        process.Refresh();
                        string privateWorkingSet = "";
                        IntPtr handle = OpenProcess(0x1000, false, (int)id); // PROCESS_QUERY_LIMITED_INFORMATION
                        if (handle != IntPtr.Zero) {
                            try {
                                var counters = new ProcessMemoryCountersEx2();
                                counters.Size = (uint)Marshal.SizeOf(typeof(ProcessMemoryCountersEx2));
                                if (K32GetProcessMemoryInfo(handle, ref counters, counters.Size))
                                    privateWorkingSet = counters.PrivateWorkingSet.ToUInt64().ToString(CultureInfo.InvariantCulture);
                            } finally { CloseHandle(handle); }
                        }
                        output.WriteLine(string.Format(CultureInfo.InvariantCulture, "{0},{1:F3},{2},{3},{4},{5},{6},{7}",
                            utc, seconds, id, process.ProcessName, process.PrivateMemorySize64,
                            process.WorkingSet64, limits.PeakJobMemory.ToUInt64(), privateWorkingSet));
                    }
                } catch (Exception failure) when (failure is ArgumentException || failure is InvalidOperationException || failure is Win32Exception) { }
            }
            output.Flush();
        } finally { Marshal.FreeHGlobal(data); }
    }
    static bool ReadJobMemoryNotification(IntPtr port) {
        bool observed = false;
        uint message;
        IntPtr key, item;
        while (GetQueuedCompletionStatus(port, out message, out key, out item, 0))
            observed |= message == JobMemoryLimitMessage;
        int error = Marshal.GetLastWin32Error();
        if (error != WaitTimeout) throw new Win32Exception(error);
        return observed;
    }
    public static Result Run(string executable, string[] arguments, string directory, double memoryLimitGB,
            string memoryLogPath, bool backgroundDesktop, int timeoutSeconds) {
        IntPtr job = CreateJobObject(IntPtr.Zero, null);
        if (job == IntPtr.Zero) throw new Win32Exception();
        var process = new ProcessInfo();
        IntPtr desktop = IntPtr.Zero;
        IntPtr port = IntPtr.Zero;
        StreamWriter memoryLog = null;
        var limits = new ExtendedLimits();
        limits.Basic.Flags = 0x2000; // KILL_ON_JOB_CLOSE
        if (memoryLimitGB > 0) {
            limits.Basic.Flags |= 0x200; // JOB_MEMORY
            limits.JobMemory = new UIntPtr((ulong)((memoryLimitGB - 0.5) * 1e9));
        }
        uint size = (uint)Marshal.SizeOf(typeof(ExtendedLimits));
        try {
            port = CreateIoCompletionPort(new IntPtr(-1), IntPtr.Zero, IntPtr.Zero, 1);
            if (port == IntPtr.Zero) throw new Win32Exception();
            var association = new JobCompletionPort { Key = job, Port = port };
            if (!SetInformationJobObject(job, JobAssociateCompletionPortInformation, ref association,
                    (uint)Marshal.SizeOf(typeof(JobCompletionPort)))) throw new Win32Exception();
            if (!string.IsNullOrEmpty(memoryLogPath)) {
                memoryLog = new StreamWriter(memoryLogPath, false, new UTF8Encoding(false));
                memoryLog.WriteLine("utc,elapsed_seconds,process_id,name,private_bytes,working_set_bytes,job_peak_commit_bytes,private_working_set_bytes");
            }
            if (!SetInformationJobObject(job, 9, ref limits, size)) throw new Win32Exception();
            var command = new StringBuilder(Quote(executable));
            foreach (string arg in arguments) command.Append(' ').Append(Quote(arg));
            var startup = new Startup();
            startup.Size = Marshal.SizeOf(typeof(Startup));
            if (backgroundDesktop) {
                startup.Desktop = "RtrBackground_" + Guid.NewGuid().ToString("N");
                desktop = CreateDesktop(startup.Desktop, IntPtr.Zero, IntPtr.Zero, 0, 0x01ff, IntPtr.Zero);
                if (desktop == IntPtr.Zero) throw new Win32Exception();
                Console.WriteLine("Bounded build background desktop: {0}; no desktop switch", startup.Desktop);
            }
            startup.Flags = 0x100;
            startup.Stdin = GetStdHandle(-10); startup.Stdout = GetStdHandle(-11); startup.Stderr = GetStdHandle(-12);
            if (!CreateProcess(executable, command, IntPtr.Zero, IntPtr.Zero, true, 0x08000004,
                    IntPtr.Zero, directory, ref startup, out process)) throw new Win32Exception();
            if (!AssignProcessToJobObject(job, process.Process)) {
                int error = Marshal.GetLastWin32Error();
                TerminateProcess(process.Process, 1);
                throw new Win32Exception(error);
            }
            if (memoryLimitGB > 0)
                Console.WriteLine("Bounded build: process-tree native/heap commit cap={0:F1} GB; host reserve=0.5 GB", memoryLimitGB - 0.5);
            else
                Console.WriteLine("Process-tree memory cap=none; memory sampling remains active when a log path is supplied.");
            Console.WriteLine("Bounded build root PID={0}", process.ProcessId);
            var timer = Stopwatch.StartNew();
            if (ResumeThread(process.Thread) == uint.MaxValue) throw new Win32Exception();
            var result = new Result { RootProcessId = process.ProcessId, JobCommitLimitBytes = limits.JobMemory.ToUInt64() };
            uint sampleIntervalMs = memoryLog == null ? 1000u : 250u;
            while (true) {
                uint wait = WaitForSingleObject(process.Process, sampleIntervalMs);
                if (wait == 0) break;
                if (wait != WaitTimeout) throw new Win32Exception();
                result.JobMemoryLimitNotification |= ReadJobMemoryNotification(port);
                SampleMemory(job, memoryLog, timer.Elapsed.TotalSeconds);
                if (timeoutSeconds > 0 && timer.Elapsed.TotalSeconds >= timeoutSeconds) {
                    result.TimedOut = true;
                    Console.Error.WriteLine("Process-tree timeout after {0}s; stopping owned processes.", timeoutSeconds);
                    if (!TerminateJobObject(job, 124)) throw new Win32Exception();
                    if (WaitForSingleObject(process.Process, 5000) != 0)
                        throw new InvalidOperationException("Timed-out process did not exit after job termination.");
                    break;
                }
            }
            result.JobMemoryLimitNotification |= ReadJobMemoryNotification(port);
            SampleMemory(job, memoryLog, timer.Elapsed.TotalSeconds);
            timer.Stop();
            uint exit;
            if (!GetExitCodeProcess(process.Process, out exit)) throw new Win32Exception();
            result.ExitCode = unchecked((int)exit);
            result.ExitCodeHex = "0x" + exit.ToString("X8", CultureInfo.InvariantCulture);
            result.ElapsedSeconds = timer.Elapsed.TotalSeconds;
            if (QueryInformationJobObject(job, 9, ref limits, size, IntPtr.Zero)) {
                result.PeakJobCommitBytes = limits.PeakJobMemory.ToUInt64();
                Console.WriteLine("Bounded build peak process-tree commit: {0:F3} GB; exit={1} ({2}); memoryLimitNotification={3}",
                    result.PeakJobCommitBytes.Value / 1e9, result.ExitCode, result.ExitCodeHex, result.JobMemoryLimitNotification);
            }
            Accounting accounting;
            if (QueryInformationJobObject(job, 1, out accounting, (uint)Marshal.SizeOf(typeof(Accounting)), IntPtr.Zero)) {
                double cpuSeconds = (accounting.UserTime + accounting.KernelTime) / 1e7;
                Console.WriteLine("Bounded build timing: wall={0:F3}s; tree CPU={1:F3}s; average busy cores={2:F2}",
                    timer.Elapsed.TotalSeconds, cpuSeconds, cpuSeconds / Math.Max(timer.Elapsed.TotalSeconds, 0.001));
            }
            return result;
        } finally {
            if (memoryLog != null) memoryLog.Dispose();
            if (process.Thread != IntPtr.Zero) CloseHandle(process.Thread);
            if (process.Process != IntPtr.Zero) CloseHandle(process.Process);
            CloseHandle(job);
            if (port != IntPtr.Zero) CloseHandle(port);
            if (desktop != IntPtr.Zero) CloseDesktop(desktop);
        }
    }
}
'@
function Write-ProcessResult($Details){
    if($buildResultLog){
        [IO.File]::WriteAllText($buildResultLog, ($Details | ConvertTo-Json -Depth 3)+[Environment]::NewLine, [Text.UTF8Encoding]::new($false))
    }
}
try {
    $result=[RendererBoundedBuild]::Run($buildExecutable, $ArgumentList, $buildDirectory, $MemoryLimitGB, $buildMemoryLog, [bool]$BackgroundDesktop, $TimeoutSeconds)
} catch {
    Write-ProcessResult ([ordered]@{Schema=1;Status='launcherError';Error=$_.Exception.GetBaseException().Message})
    throw
}
$status=if($result.TimedOut){'timeout'}elseif($result.ExitCode -ne 0){'processFailed'}else{'completed'}
Write-ProcessResult ([ordered]@{Schema=1;Status=$status;Process=$result})
exit $result.ExitCode

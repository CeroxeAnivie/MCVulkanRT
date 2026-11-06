using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using System.Threading;

public static class NativeStackSampler {
    [DllImport("kernel32.dll",SetLastError=true)] static extern IntPtr OpenProcess(uint access,bool inherit,int id);
    [DllImport("kernel32.dll",SetLastError=true)] static extern IntPtr OpenThread(uint access,bool inherit,int id);
    [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr h);
    [DllImport("kernel32.dll")] static extern uint SuspendThread(IntPtr thread);
    [DllImport("kernel32.dll")] static extern uint ResumeThread(IntPtr thread);
    [DllImport("kernel32.dll")] static extern bool GetThreadContext(IntPtr thread,IntPtr context);
    [DllImport("kernel32.dll")] static extern int GetThreadDescription(IntPtr thread,out IntPtr name);
    [DllImport("kernel32.dll")] static extern IntPtr LocalFree(IntPtr value);
    [DllImport("dbghelp.dll",CharSet=CharSet.Ansi,SetLastError=true)] static extern bool SymInitialize(IntPtr p,string path,bool invade);
    [DllImport("dbghelp.dll")] static extern uint SymSetOptions(uint options);
    [DllImport("dbghelp.dll")] static extern bool SymCleanup(IntPtr p);
    [DllImport("dbghelp.dll")] static extern bool SymRefreshModuleList(IntPtr p);
    [DllImport("dbghelp.dll")] static extern IntPtr SymFunctionTableAccess64(IntPtr p,ulong address);
    [DllImport("dbghelp.dll")] static extern ulong SymGetModuleBase64(IntPtr p,ulong address);
    [DllImport("dbghelp.dll",CharSet=CharSet.Ansi)] static extern bool SymFromAddr(IntPtr p,ulong address,out ulong displacement,IntPtr symbol);
    delegate IntPtr FunctionTable(IntPtr p,ulong a);
    delegate ulong ModuleBase(IntPtr p,ulong a);
    [DllImport("dbghelp.dll",SetLastError=true)] static extern bool StackWalk64(uint machine,IntPtr p,IntPtr t,IntPtr frame,IntPtr context,IntPtr read,FunctionTable table,ModuleBase module,IntPtr translate);
    [StructLayout(LayoutKind.Sequential)] struct Line {public uint Size;public IntPtr Key;public uint Number;public IntPtr File;public ulong Address;}
    [DllImport("dbghelp.dll",CharSet=CharSet.Ansi)] static extern bool SymGetLineFromAddr64(IntPtr p,ulong address,out uint displacement,ref Line line);
    static long Ns(){return (long)(Stopwatch.GetTimestamp()*(1e9/Stopwatch.Frequency));}
    static int RenderThread(Process process) {
        process.Refresh();
        foreach(ProcessThread candidate in process.Threads) {
            var t=OpenThread(0x800,false,candidate.Id);if(t==IntPtr.Zero)continue;
            try {IntPtr name;if(GetThreadDescription(t,out name)==0&&name!=IntPtr.Zero){
                string value=Marshal.PtrToStringUni(name);LocalFree(name);if(value=="Render thread")return candidate.Id;
            }} finally {CloseHandle(t);}
        }
        return 0;
    }
    static string Resolve(IntPtr p,ulong address,Dictionary<ulong,string> cache,List<(ulong begin,ulong end,string name)> modules) {
        string result;if(cache.TryGetValue(address,out result))return result;
        string prefix="0x"+address.ToString("x");
        foreach(var m in modules)if(address>=m.begin&&address<m.end){prefix=m.name+"+0x"+(address-m.begin).ToString("x");break;}
        IntPtr info=Marshal.AllocHGlobal(2048);
        try {Marshal.Copy(new byte[2048],0,info,2048);Marshal.WriteInt32(info,88);Marshal.WriteInt32(info,80,1024);
            ulong displacement;if(SymFromAddr(p,address,out displacement,info))prefix+=" "+Marshal.PtrToStringAnsi(IntPtr.Add(info,84),Marshal.ReadInt32(info,76))+"+0x"+displacement.ToString("x");
            var line=new Line{Size=(uint)Marshal.SizeOf<Line>()};uint delta;
            if(SymGetLineFromAddr64(p,address,out delta,ref line))prefix+=" ["+Marshal.PtrToStringAnsi(line.File)+":"+line.Number+"]";
        }finally{Marshal.FreeHGlobal(info);}
        cache[address]=prefix;return prefix;
    }
    public static void Run(int pid,string file,string symbols,int seconds,int explicitTid) {
        using var process=Process.GetProcessById(pid);
        var p=OpenProcess(0x410,false,pid);if(p==IntPtr.Zero)throw new System.ComponentModel.Win32Exception();
        SymSetOptions(0x4|0x2|0x10|0x200|0x80000);
        if(!SymInitialize(p,symbols,true)){CloseHandle(p);throw new System.ComponentModel.Win32Exception();}
        var cache=new Dictionary<ulong,string>();var modules=new List<(ulong,ulong,string)>();
        var addresses=new List<ulong>(40);var symbolsOut=new List<string>(40);
        var contextRaw=Marshal.AllocHGlobal(1232+16);var context=new IntPtr((contextRaw.ToInt64()+15)&~15L);
        var frame=Marshal.AllocHGlobal(1024);var contextZero=new byte[1232];var frameZero=new byte[1024];
        FunctionTable table=SymFunctionTableAccess64;ModuleBase module=SymGetModuleBase64;
        var end=Stopwatch.StartNew();int tid=explicitTid;long refresh=0;
        using var output=new StreamWriter(file,false,new UTF8Encoding(false));
        try {
            while(end.Elapsed.TotalSeconds<seconds&&!process.HasExited) {
                if(end.ElapsedMilliseconds>=refresh){
                    SymRefreshModuleList(p);process.Refresh();modules.Clear();
                    foreach(ProcessModule m in process.Modules)modules.Add(((ulong)m.BaseAddress.ToInt64(),(ulong)m.BaseAddress.ToInt64()+(ulong)m.ModuleMemorySize,m.ModuleName));
                    if(tid==0)tid=RenderThread(process);refresh=end.ElapsedMilliseconds+1000;
                }
                if(tid==0){Thread.Sleep(50);continue;}
                var t=OpenThread(0x4a,false,tid);if(t==IntPtr.Zero)break;
                long observed=Ns(),paused=0;addresses.Clear();
                try {
                    Marshal.Copy(contextZero,0,context,1232);Marshal.WriteInt32(context,48,0x10001f);Marshal.Copy(frameZero,0,frame,1024);
                    var start=Ns();if(SuspendThread(t)==uint.MaxValue)break;
                    try {
                        if(GetThreadContext(t,context)){
                            Marshal.WriteInt64(frame,0,Marshal.ReadInt64(context,248));Marshal.WriteInt32(frame,12,3);
                            Marshal.WriteInt64(frame,32,Marshal.ReadInt64(context,160));Marshal.WriteInt32(frame,44,3);
                            Marshal.WriteInt64(frame,48,Marshal.ReadInt64(context,152));Marshal.WriteInt32(frame,60,3);
                            addresses.Add((ulong)Marshal.ReadInt64(context,248));
                            for(int i=0;i<36&&StackWalk64(0x8664,p,t,frame,context,IntPtr.Zero,table,module,IntPtr.Zero);i++){
                                ulong pc=(ulong)Marshal.ReadInt64(frame);if(pc==0||(addresses.Count>1&&addresses[addresses.Count-1]==pc))break;
                                addresses.Add(pc);if(Ns()-start>2_000_000)break;
                            }
                        }
                    }finally{ResumeThread(t);paused=Ns()-start;}
                }finally{CloseHandle(t);}
                symbolsOut.Clear();foreach(ulong address in addresses)symbolsOut.Add(Resolve(p,address,cache,modules));
                output.WriteLine(JsonSerializer.Serialize(new {pid,tid,observed_native_ns=observed,suspend_ns=paused,frames=symbolsOut}));output.Flush();
                Thread.Sleep(10);
            }
        }finally{Marshal.FreeHGlobal(frame);Marshal.FreeHGlobal(contextRaw);SymCleanup(p);CloseHandle(p);}
    }
}

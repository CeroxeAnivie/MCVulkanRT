param(
    [Parameter(Mandatory=$true)][string]$TraceJson,
    [Parameter(Mandatory=$true)][string]$Image,
    [Parameter(Mandatory=$true)][ulong]$ImageBase,
    [Parameter(Mandatory=$true)][string]$OutputPath
)
$ErrorActionPreference='Stop'
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class LocalNativeSymbols {
    [DllImport("kernel32.dll")] static extern IntPtr GetCurrentProcess();
    [DllImport("dbghelp.dll",CharSet=CharSet.Unicode,SetLastError=true)] static extern bool SymInitializeW(IntPtr p,string path,bool invade);
    [DllImport("dbghelp.dll")] static extern uint SymSetOptions(uint options);
    [DllImport("dbghelp.dll",CharSet=CharSet.Unicode,SetLastError=true)] static extern ulong SymLoadModuleExW(IntPtr p,IntPtr f,string image,string module,ulong address,uint size,IntPtr data,uint flags);
    [DllImport("dbghelp.dll",SetLastError=true)] static extern bool SymFromAddr(IntPtr p,ulong address,out ulong displacement,IntPtr symbol);
    [StructLayout(LayoutKind.Sequential)] struct Line { public uint Size; public IntPtr Key; public uint Number; public IntPtr File; public ulong Address; }
    [DllImport("dbghelp.dll",SetLastError=true)] static extern bool SymGetLineFromAddr64(IntPtr p,ulong address,out uint displacement,ref Line line);
    [DllImport("dbghelp.dll")] static extern bool SymCleanup(IntPtr p);
    static IntPtr process=GetCurrentProcess();
    public static void Open(string image,ulong address) {
        SymSetOptions(0x2|0x10|0x200|0x80000);
        if(!SymInitializeW(process,System.IO.Path.GetDirectoryName(image),false))throw new Exception("SymInitialize "+Marshal.GetLastWin32Error());
        if(SymLoadModuleExW(process,IntPtr.Zero,image,null,address,0,IntPtr.Zero,0)==0)throw new Exception("SymLoadModule "+Marshal.GetLastWin32Error());
    }
    public static string Resolve(ulong address) {
        IntPtr symbol=Marshal.AllocHGlobal(88+2048);
        try {
            for(int i=0;i<88+2048;i++)Marshal.WriteByte(symbol,i,0);
            Marshal.WriteInt32(symbol,0,88);Marshal.WriteInt32(symbol,80,2048);
            ulong displacement;
            if(!SymFromAddr(process,address,out displacement,symbol))return "<unresolved: "+Marshal.GetLastWin32Error()+">";
            string name=Marshal.PtrToStringAnsi(IntPtr.Add(symbol,84));
            var line=new Line{Size=(uint)Marshal.SizeOf(typeof(Line))};uint offset;
            return name+"+0x"+displacement.ToString("x")+(SymGetLineFromAddr64(process,address,out offset,ref line)?" ["+Marshal.PtrToStringAnsi(line.File)+":"+line.Number+"]":"");
        }finally{Marshal.FreeHGlobal(symbol);}
    }
    public static void Close(){SymCleanup(process);}
}
'@
$data=Get-Content -LiteralPath $TraceJson -Raw|ConvertFrom-Json
$addresses=[Collections.Generic.HashSet[string]]::new()
foreach($group in $data.peak_committed_by_stack){foreach($frame in $group.stack){if($frame -match '^rtrenderer_rtxpt!.*@0x([0-9a-f]+)$'){[void]$addresses.Add($Matches[1])}}}
$resolved=[ordered]@{}
[LocalNativeSymbols]::Open([IO.Path]::GetFullPath($Image),$ImageBase)
try{foreach($address in $addresses){$resolved[$address]=[LocalNativeSymbols]::Resolve([Convert]::ToUInt64($address,16))}}finally{[LocalNativeSymbols]::Close()}
[IO.File]::WriteAllText([IO.Path]::GetFullPath($OutputPath),($resolved|ConvertTo-Json -Depth 4),[Text.UTF8Encoding]::new($false))
Write-Output ('LOCAL_SYMBOL_ADDRESSES='+$resolved.Count)

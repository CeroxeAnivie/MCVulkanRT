param(
    [Parameter(Mandatory=$true)][string]$TracePath,
    [Parameter(Mandatory=$true)][int]$TargetProcessId,
    [Parameter(Mandatory=$true)][string]$OutputPath,
    [Parameter(Mandatory=$true)][string]$LibraryDirectory,
    [string]$SymbolPath=''
)
$ErrorActionPreference='Stop'
foreach($dll in @('Microsoft.Diagnostics.FastSerialization.dll','Microsoft.Diagnostics.Tracing.TraceEvent.dll')){
    [Reflection.Assembly]::LoadFrom((Join-Path $LibraryDirectory $dll))|Out-Null
}
$taskDia=Join-Path ([IO.Path]::GetFullPath((Join-Path $LibraryDirectory '../..'))) 'build/native/amd64/msdia140.dll'
if(Test-Path -LiteralPath $taskDia){[Runtime.InteropServices.NativeLibrary]::Load($taskDia)|Out-Null}
Add-Type -ReferencedAssemblies @('System.Runtime.dll','System.Collections.dll','System.Linq.dll','System.Net.Http.dll','netstandard.dll',(Join-Path $LibraryDirectory 'Microsoft.Diagnostics.FastSerialization.dll'),(Join-Path $LibraryDirectory 'Microsoft.Diagnostics.Tracing.TraceEvent.dll')) -TypeDefinition @'
using System;
using System.Linq;
using System.Collections.Generic;
using Microsoft.Diagnostics.Tracing;
using Microsoft.Diagnostics.Tracing.Etlx;
using Microsoft.Diagnostics.Tracing.Parsers.Kernel;
public static class RendererAllocationTrace {
    sealed class Span { public ulong A,B; public int Stack; }
    static object[] Top(Span[] spans, Dictionary<int,string[]> stacks) {
        return spans.GroupBy(s=>s.Stack).Select(g=>(object)new Dictionary<string,object>{
            {"stack_id",g.Key},{"committed_bytes",g.Sum(s=>(long)(s.B-s.A))},
            {"ranges",g.Count()},{"stack",stacks[g.Key]},
            {"addresses",g.OrderByDescending(s=>s.B-s.A).Take(8).Select(s=>new Dictionary<string,object>{{"base","0x"+s.A.ToString("x")},{"bytes",s.B-s.A}}).ToArray()}
        }).OrderByDescending(o=>(long)((Dictionary<string,object>)o)["committed_bytes"]).ToArray();
    }
    public static object Analyze(string path,int pid,string symbolPath) {
        var options=new TraceLogOptions { LocalSymbolsOnly=true,ShouldResolveSymbols=_=>false,KeepAllEvents=true };
        using(var log=TraceLog.OpenOrConvert(path,options)) {
            if(!string.IsNullOrEmpty(symbolPath)) {
                using(var symbols=new Microsoft.Diagnostics.Symbols.SymbolReader(System.IO.TextWriter.Null,symbolPath,null)) {
                    symbols.AuthorizeDownload=_=>false;
                    symbols.AuthorizeSourceServerCommand=_=>false;
                    foreach(var module in log.ModuleFiles)
                        if(module.Name.IndexOf("rtrenderer_rtxpt",StringComparison.OrdinalIgnoreCase)>=0)
                            log.CodeAddresses.LookupSymbolsForModule(symbols,module);
                }
            }
            var spans=new List<Span>();var reserves=new SortedDictionary<ulong,ulong>();
            var stackKeys=new Dictionary<string,int>();var stacks=new Dictionary<int,string[]>();
            stacks[0]=new string[]{"<allocation stack unavailable>"};
            long allocs=0,frees=0,missing=0,invalid=0,unknownRelease=0,cumulative=0,peak=0,current=0;
            double peakTime=0;Span[] peakSpans=new Span[0];
            Action<ulong,ulong> remove=(a,b)=>{
                var replacement=new List<Span>();
                foreach(var s in spans) {
                    if(s.B<=a||s.A>=b){replacement.Add(s);continue;}
                    current-=(long)(Math.Min(b,s.B)-Math.Max(a,s.A));
                    if(s.A<a)replacement.Add(new Span{A=s.A,B=a,Stack=s.Stack});
                    if(s.B>b)replacement.Add(new Span{A=b,B=s.B,Stack=s.Stack});
                }spans=replacement;
            };
            var source=log.Events.GetSource();
            source.Kernel.VirtualMemAlloc+=e=>{
                if(e.ProcessID!=pid)return;allocs++;
                if(e.Length<=0){invalid++;return;}
                ulong a=e.BaseAddr,b=a+(ulong)e.Length;uint flags=(uint)e.Flags;
                if((flags&0x2000)!=0)reserves[a]=b;
                if((flags&0x1000)==0)return;
                cumulative+=e.Length;
                var frames=new List<string>();
                for(var stack=TraceLogExtensions.CallStack(e);stack!=null&&frames.Count<64;stack=stack.Caller){
                    var c=stack.CodeAddress;
                    frames.Add((c.ModuleName??"<unknown>")+"!"+(c.FullMethodName??"")+"@0x"+c.Address.ToString("x"));
                }
                int id=0;
                if(frames.Count==0)missing++;
                else {string key=string.Join(";",frames);if(!stackKeys.TryGetValue(key,out id)){id=stacks.Count;stackKeys[key]=id;stacks[id]=frames.ToArray();}}
                var additions=new List<Span>();ulong cursor=a;
                foreach(var s in spans){
                    if(s.B<=cursor)continue;if(s.A>=b)break;
                    if(s.A>cursor)additions.Add(new Span{A=cursor,B=Math.Min(s.A,b),Stack=id});
                    cursor=Math.Max(cursor,s.B);if(cursor>=b)break;
                }
                if(cursor<b)additions.Add(new Span{A=cursor,B=b,Stack=id});
                current+=additions.Sum(s=>(long)(s.B-s.A));spans.AddRange(additions);spans.Sort((x,y)=>x.A.CompareTo(y.A));
                if(current>peak){peak=current;peakTime=e.TimeStampRelativeMSec;peakSpans=spans.ToArray();}
            };
            source.Kernel.VirtualMemFree+=e=>{
                if(e.ProcessID!=pid)return;frees++;ulong a=e.BaseAddr;ulong b=e.Length>0?a+(ulong)e.Length:a;
                if(((uint)e.Flags&0x8000)!=0){
                    ulong end;if(reserves.TryGetValue(a,out end)){b=end;reserves.Remove(a);}
                    else if(b==a){unknownRelease++;return;}
                }
                if(b>a)remove(a,b);else unknownRelease++;
            };
            source.Process();
            return new Dictionary<string,object>{
                {"pid",pid},{"trace_start_utc",log.SessionStartTime.ToUniversalTime().ToString("o")},
                {"trace_events",log.EventCount},{"trace_events_lost",log.EventsLost},
                {"allocation_events",allocs},{"free_events",frees},{"commit_events_without_stack",missing},
                {"invalid_allocation_lengths",invalid},{"unknown_zero_size_releases",unknownRelease},
                {"cumulative_commit_request_bytes_not_retained",cumulative},
                {"peak_tracked_committed_bytes",peak},{"peak_time_relative_ms",peakTime},
                {"final_tracked_committed_bytes",current},{"peak_committed_by_stack",Top(peakSpans,stacks)},
                {"final_committed_by_stack",Top(spans.ToArray(),stacks)},
                {"limits","Kernel VirtualAlloc/VirtualFree interval union only. Not Task Manager working set, residency, all section mappings or GPU device memory. Cumulative commit requests are not retained memory. Missing stacks/events/releases limit attribution; local symbols are not automatically fetched."}
            };
        }
    }
}
'@
$result=[RendererAllocationTrace]::Analyze([IO.Path]::GetFullPath($TracePath),$TargetProcessId,$SymbolPath)
[IO.File]::WriteAllText([IO.Path]::GetFullPath($OutputPath),($result|ConvertTo-Json -Depth 12),[Text.UTF8Encoding]::new($false))
Write-Output ($result.GetEnumerator()|Where-Object Key -NotIn @('peak_committed_by_stack','final_committed_by_stack')|ForEach-Object {$_.Key.ToString()+'='+$_.Value})

"""Trace this task's renderer JVM VirtualAlloc/VirtualAlloc2/VirtualFree, without heap hooks.

Uses the existing Frida wheel under the sibling API build/native-memory-tools directory.
Output is JSONL: allocation/free events, stack definitions, periodic retained intervals,
and a final retained snapshot. Reserve and commit are separate; commit is an interval
union, never a cumulative allocation total. Allocations predating attachment are unknown.
"""
import argparse
import csv
import ctypes
import datetime as dt
import json
import os
import pathlib
import sys
import threading
import time

AGENT = r"""
const config=CONFIG;
const kernel=Process.getModuleByName('kernel32.dll');
const baseModule=Process.getModuleByName('kernelbase.dll');
const getPid=new NativeFunction(kernel.getExportByName('GetProcessId'),'uint',['pointer']);
const query=new NativeFunction(kernel.getExportByName('VirtualQuery'),'ulong',['pointer','pointer','ulong']);
const queryBuffer=Memory.alloc(48),busy=new Set();
let sequence=0,failures=0;
function number(p){return Number(p.toString());}
function size(p){return Number(p.readU64().toString());}
function own(handle){return handle.isNull()||handle.equals(ptr(-1))||getPid(handle)===Process.id;}
function stack(context){try{return Thread.backtrace(context,Backtracer.ACCURATE).slice(0,config.frames).map(a=>a.toString());}
  catch(e){failures++;return ['<stack unavailable: '+String(e)+'>'];}}
function allocationBase(base){try{return query(base,queryBuffer,48)?queryBuffer.add(8).readPointer().toString():base.toString();}catch(e){return base.toString();}}
function install(name,extended,free){
  const address=baseModule.findExportByName(name);if(!address)return false;
  Interceptor.attach(address,{
    onEnter(args){
      this.skip=true;this.tid=Process.getCurrentThreadId();if(busy.has(this.tid))return;
      busy.add(this.tid);this.guard=true;
      try{
        if(extended&&!own(args[0]))return;
        this.inputBase=args[extended?1:0].toString();this.inputSize=number(args[extended?2:1]);
        this.flags=args[extended?3:2].toUInt32();this.protect=free?0:args[extended?4:3].toUInt32();
        this.free=free;this.name=name;this.large=!free&&this.inputSize>=config.minimum;
        this.trace=this.large?stack(this.context):null;this.skip=false;
      }catch(e){failures++;}
    },
    onLeave(result){
      try{
        if(this.skip||(this.free?result.toInt32()===0:result.isNull()))return;
        const base=this.free?ptr(Math.floor(Number(this.inputBase)/Process.pageSize)*Process.pageSize):result;
        const offset=this.inputBase==='0x0'?0:Number(this.inputBase)-number(base);
        const actualSize=this.free&&this.inputSize===0?0:Math.ceil((this.inputSize+offset)/Process.pageSize)*Process.pageSize;
        if(!this.free&&actualSize>=config.minimum&&!this.large){this.large=true;this.trace=stack(this.context);}
        // Small commits may alter an already tracked large reservation. The host
        // applies them to its interval union but does not retain unrelated events.
        send({type:'event',sequence:++sequence,timeMs:Date.now(),thread:this.tid,operation:this.name,
          base:base.toString(),size:actualSize,inputBase:this.inputBase,inputSize:this.inputSize,
          allocationBase:this.free?null:allocationBase(base),flags:this.flags,protect:this.protect,
          large:this.large,stack:this.trace,failures});
      }catch(e){failures++;}
      finally{if(this.guard)busy.delete(this.tid);}
    }
  });return true;
}
const hooks=[['VirtualAlloc',false,false],['VirtualAlloc2',true,false],['VirtualFree',false,true]]
 .map(v=>({name:v[0],installed:install(...v)}));
send({type:'ready',pid:Process.id,hooks,timeMs:Date.now(),minimumBytes:config.minimum});
let moduleSignature='';
setInterval(()=>{
  const modules=Process.enumerateModules().map(m=>({name:m.name,base:m.base.toString(),size:m.size,path:m.path}));
  const signature=modules.map(m=>m.base+':'+m.size).join(',');
  if(signature!==moduleSignature){moduleSignature=signature;send({type:'modules',timeMs:Date.now(),modules});}
},1000);
"""


def merge_add(ranges, start, end, event):
    """Insert only uncovered bytes, keeping the causal event for existing ranges."""
    missing, cursor = [], start
    for a, b, _ in ranges:
        if b <= cursor:
            continue
        if a >= end:
            break
        if a > cursor:
            missing.append((cursor, min(a, end), event))
        cursor = max(cursor, b)
        if cursor >= end:
            break
    if cursor < end:
        missing.append((cursor, end, event))
    return sorted(ranges + missing)


def subtract(ranges, start, end):
    result = []
    for a, b, event in ranges:
        if b <= start or a >= end:
            result.append((a, b, event))
        else:
            if a < start:
                result.append((a, start, event))
            if b > end:
                result.append((end, b, event))
    return result


def command_line(pid):
    """Read a candidate command line without starting another process or attaching."""
    from ctypes import wintypes
    kernel, nt = ctypes.WinDLL('kernel32', use_last_error=True), ctypes.WinDLL('ntdll')
    kernel.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
    kernel.OpenProcess.restype = wintypes.HANDLE
    kernel.CloseHandle.argtypes = [wintypes.HANDLE]
    nt.NtQueryInformationProcess.argtypes = [wintypes.HANDLE, wintypes.ULONG, ctypes.c_void_p, wintypes.ULONG, ctypes.POINTER(wintypes.ULONG)]
    handle = kernel.OpenProcess(0x1000, False, pid)
    if not handle:
        return ''
    try:
        length = wintypes.ULONG()
        nt.NtQueryInformationProcess(handle, 60, None, 0, ctypes.byref(length))
        if not 0 < length.value < 1024 * 1024:
            return ''
        buffer = ctypes.create_string_buffer(length.value)
        if nt.NtQueryInformationProcess(handle, 60, buffer, length, ctypes.byref(length)) < 0:
            return ''
        count = ctypes.c_ushort.from_buffer(buffer).value
        address = ctypes.c_void_p.from_buffer(buffer, 8).value
        return ctypes.wstring_at(address, count // 2) if address else ''
    finally:
        kernel.CloseHandle(handle)


def client_command(command):
    needles = ('net.fabricmc.devlaunchinjector.Main', 'net.fabricmc.loader.impl.launch.knot.KnotClient', 'net.minecraft.client.main.Main')
    if any(v in command for v in needles):
        return True
    # Java can keep the main class in an argument file.
    import re
    for match in re.finditer(r'@(?:"([^"]+)"|([^\s"]+))', command):
        path = pathlib.Path(match[1] or match[2])
        try:
            if path.is_file() and path.stat().st_size < 1024 * 1024:
                if any(v in path.read_text(encoding='utf-8', errors='replace') for v in needles):
                    return True
        except OSError:
            pass
    return False


def find_client(path, timeout):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        candidates = {}
        try:
            with path.open(encoding='utf-8-sig', newline='') as source:
                for row in csv.DictReader(source):
                    if row.get('name', '').lower().removesuffix('.exe') not in ('java', 'javaw'):
                        continue
                    stamp = dt.datetime.fromisoformat(row['utc'].replace('Z', '+00:00'))
                    # Never attach stale PIDs from an old run, even when a CSV is reused.
                    if (dt.datetime.now(dt.timezone.utc) - stamp).total_seconds() <= 120:
                        candidates[int(row['process_id'])] = int(row.get('private_bytes', 0))
        except (OSError, ValueError, KeyError):
            pass
        for pid in sorted(candidates, key=candidates.get, reverse=True):
            if client_command(command_line(pid)):
                return pid
        time.sleep(.2)
    raise RuntimeError('No live Minecraft client JVM found in this run CSV before timeout')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    target = parser.add_mutually_exclusive_group(required=True)
    target.add_argument('--pid', type=int)
    target.add_argument('--processes-csv', type=pathlib.Path)
    target.add_argument('--synthetic-self-test', action='store_true')
    parser.add_argument('--output', required=True, type=pathlib.Path)
    parser.add_argument('--frida-path', type=pathlib.Path, default=pathlib.Path(__file__).resolve().parents[2] / 'APIs/RTRendererAPI/build/native-memory-tools')
    parser.add_argument('--wait-seconds', type=float, default=180)
    parser.add_argument('--minimum-bytes', type=int, default=1024 * 1024)
    parser.add_argument('--frames', type=int, default=24)
    parser.add_argument('--max-events', type=int, default=100000)
    parser.add_argument('--max-ranges', type=int, default=65536)
    parser.add_argument('--duration-seconds', type=float, default=600)
    args = parser.parse_args()
    sys.path.insert(0, str(args.frida_path))
    import frida
    synthetic = None
    if args.synthetic_self_test:
        import subprocess
        synthetic_source = r'''
import ctypes,time
TRACE_RENDERER_SYNTHETIC=True
k=ctypes.WinDLL('kernel32',use_last_error=True)
k.VirtualAlloc.argtypes=[ctypes.c_void_p,ctypes.c_size_t,ctypes.c_ulong,ctypes.c_ulong];k.VirtualAlloc.restype=ctypes.c_void_p
k.VirtualFree.argtypes=[ctypes.c_void_p,ctypes.c_size_t,ctypes.c_ulong]
k.LoadLibraryW.argtypes=[ctypes.c_wchar_p];k.LoadLibraryW.restype=ctypes.c_void_p
time.sleep(3)
print('SYNTHETIC_ALLOCATIONS_BEGIN',flush=True)
k.LoadLibraryW('urlmon.dll')
p=k.VirtualAlloc(None,64*1024*1024,0x2000,4);assert p
assert k.VirtualAlloc(p,16*1024*1024,0x1000,4)==p
time.sleep(2)
assert k.VirtualAlloc(p,16*1024*1024,0x1000,4)==p
time.sleep(2)
assert k.VirtualFree(p,4*1024*1024,0x4000)
time.sleep(2)
assert k.VirtualFree(p,0,0x8000)
time.sleep(2)
print('SYNTHETIC_ALLOCATIONS_PASS reserve=67108864 commit=16777216 recommit=16777216 decommit=4194304 release=true',flush=True)
'''
        synthetic = subprocess.Popen([sys.executable, '-c', synthetic_source], creationflags=0x08000000,
                                     stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    pid = synthetic.pid if synthetic else args.pid or find_client(args.processes_csv, args.wait_seconds)
    command = command_line(pid)
    if not synthetic and not client_command(command):
        raise RuntimeError(f'PID {pid} is not a verified Minecraft client JVM; no attachment attempted')
    args.output.parent.mkdir(parents=True, exist_ok=True)
    state, stacks, lock, done = {}, {}, threading.RLock(), threading.Event()
    counters = {'received': 0, 'written': 0, 'droppedOutputEvents': 0, 'droppedStateUpdates': 0, 'hookFailures': 0}
    started = dt.datetime.now(dt.timezone.utc).isoformat()
    output = args.output.open('w', encoding='utf-8', buffering=1)

    def write(value):
        output.write(json.dumps(value, ensure_ascii=False, separators=(',', ':')) + '\n')
        output.flush()

    def snapshot(kind):
        with lock:
            reserved = sum(b-a for root in state.values() for a,b,_ in root['reserved'])
            committed = sum(b-a for root in state.values() for a,b,_ in root['committed'])
            write({'type': kind, 'timeMs': int(time.time()*1000), 'pid': pid, 'trackedReservedBytes': reserved,
                   'trackedCommittedBytes': committed, 'rootCount': len(state),
                   'roots': list(state.values()) if kind == 'final-retained' else [], 'counters': dict(counters),
                   'completeSinceAttach': not counters['droppedStateUpdates'] and not counters['hookFailures'],
                   'preAttachAllocations': 'unknown', 'scope': 'large allocations and subsequent changes to their intervals'})
            os.fsync(output.fileno())

    def message(message, data):
        with lock:
            if message.get('type') != 'send':
                write({'type': 'agent-error', 'message': message})
                counters['hookFailures'] += 1
                return
            event = message['payload']
            if event['type'] != 'event':
                write(event)
                if event['type'] == 'ready':
                    print(f'ALLOC_TRACE_READY pid={pid} output={args.output}', flush=True)
                return
            counters['received'] += 1
            counters['hookFailures'] = max(counters['hookFailures'], event.get('failures', 0))
            base, size = int(event['base'], 16), event['size']
            flags, ident = event['flags'], event['sequence']
            free = event['operation'] in ('NtFreeVirtualMemory', 'VirtualFree')
            key = event.get('allocationBase')
            relevant = bool(event.get('large'))
            if not free and key not in state and not relevant:
                return
            # State is bounded independently of output. A bound hit is explicit and
            # prevents claiming complete retained accounting.
            if not free and sum(len(r['reserved'])+len(r['committed']) for r in state.values()) >= args.max_ranges:
                counters['droppedStateUpdates'] += 1
                return
            if free:
                for k, root in list(state.items()):
                    release_all = bool(flags & 0x8000) and size == 0 and int(k, 16) == base
                    if release_all:
                        relevant = True
                        del state[k]
                        continue
                    for category in ('committed', 'reserved') if flags & 0x8000 else ('committed',):
                        before = root[category]
                        after = subtract(before, base, base+size)
                        if after != before:
                            relevant = True
                            root[category] = after
                    if not root['reserved'] and not root['committed']:
                        del state[k]
            else:
                root = state.setdefault(key, {'allocationBase': key, 'reserved': [], 'committed': []})
                if flags & 0x2000:
                    root['reserved'] = merge_add(root['reserved'], base, base+size, ident)
                if flags & 0x1000:
                    root['committed'] = merge_add(root['committed'], base, base+size, ident)
                relevant = True
            if not relevant:
                return
            if counters['written'] >= args.max_events:
                counters['droppedOutputEvents'] += 1
                return
            trace = event.pop('stack', None)
            if trace:
                signature = tuple(trace)
                if signature not in stacks:
                    stacks[signature] = len(stacks)+1
                    write({'type': 'stack', 'stackId': stacks[signature], 'frames': trace})
                event['stackId'] = stacks[signature]
            write(event)
            counters['written'] += 1

    write({'type': 'header', 'pid': pid, 'startedUtc': started, 'commandLine': command,
           'syntheticToolValidationOnly': bool(synthetic),
           'minimumBytes': args.minimum_bytes, 'maxEvents': args.max_events, 'maxRanges': args.max_ranges,
           'warning': 'User-mode instrumentation adds overhead; this run is attribution only, not FPS acceptance. Pre-attach allocations are unknown.'})
    session = frida.get_local_device().attach(pid)
    session.on('detached', lambda *reason: done.set())
    source = AGENT.replace('CONFIG', json.dumps({'minimum': args.minimum_bytes, 'frames': args.frames}), 1)
    script = session.create_script(source)
    script.on('message', message)
    try:
        script.load()
        deadline = time.monotonic()+args.duration_seconds
        while not done.wait(1) and time.monotonic() < deadline:
            snapshot('retained')
    except KeyboardInterrupt:
        pass
    finally:
        try:
            session.detach()
        except Exception as error:
            write({'type': 'detach-note', 'message': str(error)})
        snapshot('final-retained')
        output.close()
        if synthetic:
            synthetic_output, _ = synthetic.communicate(timeout=5)
            print(synthetic_output.decode('utf-8', errors='replace'), flush=True)
            if synthetic.returncode != 0:
                raise RuntimeError(f'Synthetic allocation process failed: exit={synthetic.returncode}')
    print(f'ALLOC_TRACE_FINISHED pid={pid} counters={json.dumps(counters)}', flush=True)


if __name__ == '__main__':
    main()

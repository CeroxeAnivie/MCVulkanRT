"""Run a Windows command in a kill-on-close Job Object and record its outcome."""
import argparse
import csv
import ctypes as C
from ctypes import wintypes as W
import datetime as dt
import json
import os
from pathlib import Path
import subprocess
import sys
import time
from contextlib import ExitStack
import _winapi as win
import msvcrt

K = C.WinDLL('kernel32', use_last_error=True)
U = C.WinDLL('user32', use_last_error=True)
SIZE = C.c_size_t
PTR = C.c_void_p
P = C.POINTER


def bind(lib, name, result, *args):
    f = getattr(lib, name)
    f.restype, f.argtypes = result, args
    return f


class BasicLimits(C.Structure):
    _fields_ = [('process_time', C.c_int64), ('job_time', C.c_int64), ('flags', W.DWORD),
                ('minimum_ws', SIZE), ('maximum_ws', SIZE), ('active', W.DWORD),
                ('affinity', SIZE), ('priority', W.DWORD), ('scheduling', W.DWORD)]


class Limits(C.Structure):
    _fields_ = [('basic', BasicLimits), ('io', C.c_uint64 * 6), ('process_memory', SIZE),
                ('job_memory', SIZE), ('peak_process', SIZE), ('peak_job', SIZE)]


create_job = bind(K,'CreateJobObjectW', W.HANDLE, PTR,W.LPCWSTR)
set_job = bind(K,'SetInformationJobObject', W.BOOL,W.HANDLE,C.c_int,PTR,W.DWORD)
query_job = bind(K,'QueryInformationJobObject', W.BOOL,W.HANDLE,C.c_int,PTR,W.DWORD,P(W.DWORD))
assign = bind(K,'AssignProcessToJobObject',W.BOOL,W.HANDLE,W.HANDLE)
terminate = bind(K,'TerminateJobObject',W.BOOL,W.HANDLE,W.UINT)
resume = bind(K,'ResumeThread',W.DWORD,W.HANDLE)
close = bind(K,'CloseHandle',W.BOOL,W.HANDLE)
create_port = bind(K,'CreateIoCompletionPort',W.HANDLE,W.HANDLE,W.HANDLE,SIZE,W.DWORD)
queue = bind(K,'GetQueuedCompletionStatus',W.BOOL,W.HANDLE,P(W.DWORD),P(SIZE),P(PTR),W.DWORD)


def checked(value):
    if not value:
        raise C.WinError(C.get_last_error())
    return value


def memory_signal(port):
    event, key, data = W.DWORD(), SIZE(), PTR()
    hit = False
    while queue(port,C.byref(event),C.byref(key),C.byref(data),0):
        hit |= event.value == 10  # JOB_OBJECT_MSG_JOB_MEMORY_LIMIT
    if C.get_last_error() != 258:
        raise C.WinError(C.get_last_error())
    return hit


def member_ids(job):
    slots = 32
    while True:
        buf = C.create_string_buffer(8 + slots*C.sizeof(SIZE))
        if query_job(job,3,buf,C.sizeof(buf),None):
            count = W.DWORD.from_buffer(buf,4).value
            return list((SIZE*count).from_buffer(buf,8))
        if C.get_last_error()!=234:
            raise C.WinError(C.get_last_error())
        slots *= 2


def sample(job, writer, elapsed, peak):
    import psutil
    now=dt.datetime.now(dt.timezone.utc).isoformat()
    for pid in member_ids(job):
        try:
            p=psutil.Process(pid); mem=p.memory_full_info()
            writer.writerow((now,round(elapsed,4),pid,p.name(),mem.private,mem.rss,peak,getattr(mem,'uss','')))
        except (psutil.NoSuchProcess, psutil.AccessDenied):
            continue


def write_json(path, doc):
    path=Path(path); path.parent.mkdir(parents=True,exist_ok=True)
    tmp=path.with_name(path.name+'.tmp'); tmp.write_text(json.dumps(doc,ensure_ascii=False,indent=2)+'\n',encoding='utf-8'); tmp.replace(path)


def run(command, *, cwd, env=None, timeout=0, memory_gb=0, memory_log=None, result_log=None, output=None, desktop=False):
    try:
        result=_run(command,Path(cwd),env,timeout,memory_gb,memory_log,output,desktop)
    except Exception as exc:
        if result_log: write_json(result_log,{'Schema':1,'Status':'launcherError','Error':str(exc)})
        raise
    status='timeout' if result['TimedOut'] else ('processFailed' if result['ExitCode'] else 'completed')
    if result_log: write_json(result_log,{'Schema':1,'Status':status,'Process':result})
    return result['ExitCode']


def _run(command,cwd,env,timeout,memory_gb,memory_log,output,desktop):
    if memory_gb and not 1<=memory_gb<=1024: raise ValueError('Memory limit must be zero or 1..1024 GiB')
    if not 0<=timeout<=86400: raise ValueError('Timeout must be 0..86400 seconds')
    with ExitStack() as stack:
        job=checked(create_job(None,None)); stack.callback(close,job)
        port=checked(create_port(W.HANDLE(-1),None,0,1)); stack.callback(close,port)
        limits=Limits(); limits.basic.flags=0x2000  # KILL_ON_JOB_CLOSE
        if memory_gb: limits.basic.flags|=0x200; limits.job_memory=int((memory_gb-.5)*1024**3)
        checked(set_job(job,9,C.byref(limits),C.sizeof(limits)))
        assoc=(W.HANDLE*2)(None,port); checked(set_job(job,7,assoc,C.sizeof(assoc)))
        startup=subprocess.STARTUPINFO(); si=startup
        if desktop:
            # _winapi.CreateProcess does not expose lpDesktop. Use the native entry below.
            raise NotImplementedError('Use native desktop launch for windowed proofs')
        inherit=False
        if output:
            out=stack.enter_context(open(output,'xb',buffering=0)); stdin=stack.enter_context(open(os.devnull,'rb'))
            handles=[msvcrt.get_osfhandle(f.fileno()) for f in (stdin,out)]
            for h in handles: os.set_handle_inheritable(h,True); stack.callback(os.set_handle_inheritable,h,False)
            si.dwFlags|=subprocess.STARTF_USESTDHANDLES; si.hStdInput,si.hStdOutput=handles; si.hStdError=handles[1]
            si.lpAttributeList={'handle_list':handles}; inherit=True
        writer=None
        if memory_log:
            log=stack.enter_context(open(memory_log,'w',newline='',encoding='utf-8')); writer=csv.writer(log)
            writer.writerow('utc elapsed_seconds process_id name private_bytes working_set_bytes job_peak_commit_bytes private_working_set_bytes'.split())
        argv=[str(i) for i in command]
        proc,thread,pid,_=win.CreateProcess(None,subprocess.list2cmdline(argv),None,None,inherit,4|subprocess.CREATE_NO_WINDOW,env,str(cwd),si)
        stack.callback(win.CloseHandle,proc); stack.callback(win.CloseHandle,thread)
        try: checked(assign(job,proc))
        except BaseException: win.TerminateProcess(proc,1); raise
        if resume(thread)==0xffffffff: raise C.WinError(C.get_last_error())
        start=time.monotonic(); timed=False; hit=False
        while True:
            state=win.WaitForSingleObject(proc,250 if writer else 1000); elapsed=time.monotonic()-start
            hit |= memory_signal(port)
            checked(query_job(job,9,C.byref(limits),C.sizeof(limits),None))
            if writer: sample(job,writer,elapsed,limits.peak_job); log.flush()
            if state==0: break
            if state!=258: raise RuntimeError(f'Unexpected process wait: {state}')
            if timeout and elapsed>=timeout:
                timed=True; checked(terminate(job,124)); win.WaitForSingleObject(proc,5000); break
        code=win.GetExitCodeProcess(proc)
        return dict(ExitCode=C.c_int32(code).value,ExitCodeHex=f'0x{code:08X}',RootProcessId=pid,TimedOut=timed,
                    JobMemoryLimitNotification=hit,JobCommitLimitBytes=limits.job_memory,PeakJobCommitBytes=limits.peak_job,ElapsedSeconds=time.monotonic()-start)

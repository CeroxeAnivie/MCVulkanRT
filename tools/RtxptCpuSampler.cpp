#define NOMINMAX
#include <windows.h>
#include <dbghelp.h>
#include <tlhelp32.h>
#include <chrono>
#include <atomic>
#include <cmath>
#include <filesystem>
#include <fstream>
#include <iomanip>
#include <iostream>
#include <string>
#include <thread>
#include <vector>
#pragma comment(lib, "dbghelp.lib")

// Same-user diagnostic sampler. Only context capture/unwinding suspends the render thread;
// symbol lookup, formatting and disk writes happen after it has resumed.
struct Sample {
    unsigned long long utc, cpu, cycles;
    double milliseconds, suspendedMicroseconds;
    std::vector<DWORD64> stack;
};
static DWORD64 rendererBegin=0,rendererEnd=0;
static unsigned long long bits(FILETIME value) {
    return (static_cast<unsigned long long>(value.dwHighDateTime) << 32) | value.dwLowDateTime;
}
static unsigned long long threadCpu(HANDLE thread) {
    FILETIME created, exited, kernel, user;
    if (!GetThreadTimes(thread, &created, &exited, &kernel, &user)) return 0;
    return bits(kernel) + bits(user);
}
static std::string quote(const std::string& text) {
    std::string out="\"";
    for(char c:text) { if(c=='\"')out+='\"';out+=c; }
    return out+'\"';
}
static std::string narrow(const std::wstring& value) {
    if(value.empty())return {};
    int size=WideCharToMultiByte(CP_UTF8,0,value.data(),int(value.size()),nullptr,0,nullptr,nullptr);
    std::string out(size,'\0');
    WideCharToMultiByte(CP_UTF8,0,value.data(),int(value.size()),out.data(),size,nullptr,nullptr);
    return out;
}
static bool moduleReport(HANDLE process, const std::filesystem::path& path, bool requireRenderer) {
    std::ofstream out(path);
    out<<"module,base,image_size,pdb,pdb_age,pdb_unmatched,symbol_type\n";
    bool matched=false;
    HANDLE snapshot=CreateToolhelp32Snapshot(TH32CS_SNAPMODULE|TH32CS_SNAPMODULE32,GetProcessId(process));
    if(snapshot==INVALID_HANDLE_VALUE)return false;
    MODULEENTRY32W entry{};entry.dwSize=sizeof(entry);
    if(Module32FirstW(snapshot,&entry))do {
        const DWORD64 base=reinterpret_cast<DWORD64>(entry.modBaseAddr);
        const bool renderer=_wcsicmp(entry.szModule,L"rtrenderer_rtxpt.dll")==0;
        if(renderer){rendererBegin=base;rendererEnd=base+entry.modBaseSize;}
        // Load the renderer's PDB before suspending anything, requiring exact signature matching.
        if(renderer) {
            char storage[sizeof(SYMBOL_INFO)+MAX_SYM_NAME]{};
            auto info=reinterpret_cast<SYMBOL_INFO*>(storage);info->SizeOfStruct=sizeof(SYMBOL_INFO);info->MaxNameLen=MAX_SYM_NAME;
            DWORD64 displacement=0;SymFromAddr(process,base+0x1000,&displacement,info);
        }
        IMAGEHLP_MODULE64 info{};info.SizeOfStruct=sizeof(info);
        if(SymGetModuleInfo64(process,base,&info)) {
            out<<quote(narrow(entry.szModule))<<','<<base<<','<<info.ImageSize<<','<<quote(info.LoadedPdbName)<<','
               <<info.PdbAge<<','<<info.PdbUnmatched<<','<<int(info.SymType)<<'\n';
            if(renderer)matched=info.SymType==SymPdb&&!info.PdbUnmatched&&info.LoadedPdbName[0];
        }
    }while(Module32NextW(snapshot,&entry));
    CloseHandle(snapshot);
    return !requireRenderer||matched;
}
static int capture(DWORD processId,DWORD threadId,double seconds,const std::filesystem::path& prefix,const std::string& symbols,bool requireRenderer) {
    HANDLE process=OpenProcess(PROCESS_QUERY_INFORMATION|PROCESS_VM_READ,FALSE,processId);
    HANDLE thread=OpenThread(THREAD_SUSPEND_RESUME|THREAD_GET_CONTEXT|THREAD_QUERY_INFORMATION|SYNCHRONIZE,FALSE,threadId);
    if(!process||!thread) { std::cerr<<"Open process/thread failed: "<<GetLastError()<<'\n';return 2; }
    SymSetOptions(SYMOPT_UNDNAME|SYMOPT_LOAD_LINES|SYMOPT_DEFERRED_LOADS|SYMOPT_EXACT_SYMBOLS|SYMOPT_FAIL_CRITICAL_ERRORS|SYMOPT_NO_PROMPTS);
    if(!SymInitialize(process,symbols.c_str(),TRUE)){std::cerr<<"SymInitialize failed: "<<GetLastError()<<'\n';return 3;}
    if(!moduleReport(process,prefix.wstring()+L"-modules.csv",requireRenderer)){
        std::cerr<<"No exactly matched renderer PDB; render sampling has not started.\n";SymCleanup(process);return 4;
    }
    LARGE_INTEGER frequency,begin;QueryPerformanceFrequency(&frequency);QueryPerformanceCounter(&begin);
    std::vector<Sample> samples;samples.reserve(size_t(seconds*250)+1);
    const auto initialCpu=threadCpu(thread);
    unsigned long long initialCycles=0;QueryThreadCycleTime(thread,&initialCycles);
    // The parent waits for this marker, then starts the real-time render window.
    {std::ofstream ready(prefix.wstring()+L".ready");ready<<"pid="<<processId<<",tid="<<threadId<<"\n";}
    unsigned failures=0;
    while(true) {
        LARGE_INTEGER now;QueryPerformanceCounter(&now);
        double elapsed=double(now.QuadPart-begin.QuadPart)*1000/frequency.QuadPart;
        if(elapsed>=seconds*1000||WaitForSingleObject(thread,0)==WAIT_OBJECT_0||std::filesystem::exists(prefix.wstring()+L".stop"))break;
        Sample sample{};sample.milliseconds=elapsed;sample.stack.reserve(48);
        FILETIME utc;GetSystemTimePreciseAsFileTime(&utc);sample.utc=bits(utc);
        sample.cpu=threadCpu(thread);QueryThreadCycleTime(thread,&sample.cycles);
        LARGE_INTEGER pauseBegin,pauseEnd;QueryPerformanceCounter(&pauseBegin);
        if(SuspendThread(thread)==DWORD(-1)){failures++;break;}
        CONTEXT context{};context.ContextFlags=CONTEXT_FULL;
        if(GetThreadContext(thread,&context)) {
            STACKFRAME64 frame{};
            frame.AddrPC={context.Rip,0,AddrModeFlat};frame.AddrStack={context.Rsp,0,AddrModeFlat};frame.AddrFrame={context.Rbp,0,AddrModeFlat};
            sample.stack.push_back(context.Rip);
            bool sawRenderer=context.Rip>=rendererBegin&&context.Rip<rendererEnd;
            for(unsigned depth=1;depth<48;depth++) {
                if(!StackWalk64(IMAGE_FILE_MACHINE_AMD64,process,thread,&frame,&context,nullptr,SymFunctionTableAccess64,SymGetModuleBase64,nullptr)||!frame.AddrPC.Offset)break;
                sample.stack.push_back(frame.AddrPC.Offset);
                bool inRenderer=frame.AddrPC.Offset>=rendererBegin&&frame.AddrPC.Offset<rendererEnd;
                // Native callers have already explained the wait/work. Avoid walking the
                // unregistered JVM JIT frames, which adds cost without useful native evidence.
                if(sawRenderer&&!inRenderer)break;
                sawRenderer|=inRenderer;
                if(!sawRenderer&&depth>=16)break;
            }
        }else failures++;
        // Never resolve names, write output or sleep while the observed thread is suspended.
        if(ResumeThread(thread)==DWORD(-1)){std::cerr<<"ResumeThread failed\n";return 5;}
        QueryPerformanceCounter(&pauseEnd);
        sample.suspendedMicroseconds=double(pauseEnd.QuadPart-pauseBegin.QuadPart)*1e6/frequency.QuadPart;
        samples.push_back(std::move(sample));
        Sleep(4+DWORD(samples.size()%4)); // jitter avoids locking the sample period to the frame period
    }
    const auto finalCpu=threadCpu(thread);unsigned long long finalCycles=0;QueryThreadCycleTime(thread,&finalCycles);
    std::ofstream raw(prefix.wstring()+L"-stacks.csv");
    raw<<"sample,elapsed_ms,utc_filetime_100ns,thread_cpu_100ns,thread_cycles,suspended_us,depth,address,module,function,displacement,source,line\n";
    unsigned namedRenderer=0;double totalPause=0,maximumPause=0;
    for(size_t index=0;index<samples.size();index++) {
        const auto& sample=samples[index];totalPause+=sample.suspendedMicroseconds;maximumPause=std::max(maximumPause,sample.suspendedMicroseconds);
        for(size_t depth=0;depth<sample.stack.size();depth++) {
            DWORD64 address=sample.stack[depth],displacement=0;
            char storage[sizeof(SYMBOL_INFO)+MAX_SYM_NAME]{};
            auto info=reinterpret_cast<SYMBOL_INFO*>(storage);info->SizeOfStruct=sizeof(SYMBOL_INFO);info->MaxNameLen=MAX_SYM_NAME;
            std::string function=SymFromAddr(process,address,&displacement,info)?info->Name:"unresolved";
            IMAGEHLP_MODULE64 module{};module.SizeOfStruct=sizeof(module);SymGetModuleInfo64(process,address,&module);
            IMAGEHLP_LINE64 line{};line.SizeOfStruct=sizeof(line);DWORD lineOffset=0;
            bool source=SymGetLineFromAddr64(process,address,&lineOffset,&line)!=FALSE;
            if(_stricmp(module.ModuleName,"rtrenderer_rtxpt")==0&&function!="unresolved")namedRenderer++;
            raw<<index<<','<<sample.milliseconds<<','<<sample.utc<<','<<sample.cpu<<','<<sample.cycles<<','<<sample.suspendedMicroseconds<<','<<depth<<','
               <<address<<','<<quote(module.ModuleName)<<','<<quote(function)<<','<<displacement<<','<<quote(source?line.FileName:"")<<','<<(source?line.LineNumber:0)<<'\n';
        }
    }
    std::ofstream summary(prefix.wstring()+L"-summary.json");
    summary<<"{\"pid\":"<<processId<<",\"tid\":"<<threadId<<",\"samples\":"<<samples.size()<<",\"capture_failures\":"<<failures
           <<",\"thread_cpu_ms\":"<<double(finalCpu-initialCpu)/10000<<",\"thread_cycles\":"<<finalCycles-initialCycles
           <<",\"total_suspended_ms\":"<<totalPause/1000<<",\"maximum_suspended_ms\":"<<maximumPause/1000
           <<",\"resolved_renderer_frames\":"<<namedRenderer<<",\"requested_seconds\":"<<seconds<<"}\n";
    std::cout<<"Native samples="<<samples.size()<<", target pause="<<totalPause/1000<<"ms, max="<<maximumPause/1000<<"ms, resolved renderer frames="<<namedRenderer<<'\n';
    SymCleanup(process);CloseHandle(thread);CloseHandle(process);
    return samples.empty()||failures?6:requireRenderer&&namedRenderer==0?7:0;
}
static std::atomic<bool> stopSelf{false};
static DWORD WINAPI selfWork(void*) {
    for(int i=0;i<1000&&!stopSelf.load();i++){volatile double work=std::sqrt(double(i+1));(void)work;Sleep(2);}return 0;
}
int wmain(int argc,wchar_t** argv) {
    if(argc==3&&std::wstring(argv[1])==L"--self-test") {
        DWORD id=0;HANDLE worker=CreateThread(nullptr,0,selfWork,nullptr,0,&id);
        int result=capture(GetCurrentProcessId(),id,.5,argv[2],narrow(std::filesystem::absolute(argv[0]).parent_path().wstring()),false);
        stopSelf.store(true);
        WaitForSingleObject(worker,INFINITE);CloseHandle(worker);return result;
    }
    if(argc!=7){std::cerr<<"Usage: sampler pid tid seconds output-prefix symbol-directory require-renderer(0|1)\n";return 1;}
    return capture(std::stoul(argv[1]),std::stoul(argv[2]),std::stod(argv[3]),argv[4],narrow(argv[5]),std::wstring(argv[6])==L"1");
}

// Standalone probe. Build and run with python tools/test_d3d12_gl_future_fence.py.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <d3d12.h>
#include <dxgi1_6.h>
#include <GL/gl.h>
#include <wrl/client.h>
#include <algorithm>
#include <array>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <cwchar>
#include <exception>
#include <memory>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>

extern "C" { __declspec(dllexport) DWORD NvOptimusEnablement = 1; }
namespace {
using Microsoft::WRL::ComPtr;
using Clock = std::chrono::steady_clock;
using Time = Clock::time_point;
using namespace std::chrono_literals;
constexpr int slots = 3, side = 512, pressureCopies = 128, batches = 8;
constexpr DWORD deadlineMs = 2000, missingDeadlineMs = 150, graceMs = 1500;
constexpr GLenum deviceLuid = 0x9599, dedicatedMemory = 0x9581, d3dResource = 0x958A,
    d3dFence = 0x9594, fenceValue = 0x9595, generalLayout = 0x958D;
using Pixel = std::array<GLubyte, 4>;

double ms(Time from, Time to) { return std::chrono::duration<double, std::milli>(to - from).count(); }
void require(bool ok, const char* step) { if (!ok) throw std::runtime_error(step); }
void hr(HRESULT result, const char* step) {
    if (FAILED(result)) {
        char text[200]; std::snprintf(text, sizeof(text), "%s HRESULT=0x%08lx", step, result);
        throw std::runtime_error(text);
    }
}
void checkGl(const char* step) {
    if (auto error = glGetError()) {
        char text[200]; std::snprintf(text, sizeof(text), "%s GL=0x%x", step, error);
        throw std::runtime_error(text);
    }
}
struct Handle {
    HANDLE h;
    explicit Handle(HANDLE value) : h(value) { require(h != nullptr, "Create Win32 handle"); }
    Handle(const Handle&) = delete;
    ~Handle() { CloseHandle(h); }
};
struct Event : Handle {
    Event() : Handle(CreateEventW(nullptr, TRUE, FALSE, nullptr)) {}
    void set() { require(SetEvent(h) != FALSE, "SetEvent"); }
};

struct HiddenContext {
    HINSTANCE instance = GetModuleHandleW(nullptr);
    HWND window{}; HDC dc{}; HGLRC context{};
    void open() {
        WNDCLASSW cls{}; cls.style = CS_OWNDC; cls.lpfnWndProc = DefWindowProcW;
        cls.lpszClassName = L"MC.FutureFence.Probe"; cls.hInstance = instance;
        require(RegisterClassW(&cls) != 0, "Register hidden window");
        window = CreateWindowExW(WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE, cls.lpszClassName, L"",
            WS_POPUP, 0, 0, 1, 1, nullptr, nullptr, instance, nullptr);
        require(window && !IsWindowVisible(window), "Create hidden window");
        dc = GetDC(window);
        PIXELFORMATDESCRIPTOR p{}; p.nSize = sizeof(p); p.nVersion = 1;
        p.dwFlags = PFD_DRAW_TO_WINDOW | PFD_SUPPORT_OPENGL; p.iPixelType = PFD_TYPE_RGBA; p.cColorBits = 32;
        int format = ChoosePixelFormat(dc, &p);
        require(format && SetPixelFormat(dc, format, &p), "Set WGL pixel format");
        context = wglCreateContext(dc); require(context && wglMakeCurrent(dc, context), "Make WGL context current");
    }
    ~HiddenContext() {
        if (context) { wglMakeCurrent(nullptr, nullptr); wglDeleteContext(context); }
        if (dc) ReleaseDC(window, dc);
        if (window) DestroyWindow(window);
        UnregisterClassW(L"MC.FutureFence.Probe", instance);
    }
};
template<class T> T proc(const char* name) {
    auto address = wglGetProcAddress(name);
    require(reinterpret_cast<INT_PTR>(address) > 3, name);
    return reinterpret_cast<T>(address);
}
struct GL {
#define ENTRY(name, ...) using name##Fn = void(APIENTRY*)(__VA_ARGS__); name##Fn name = proc<name##Fn>(#name)
    ENTRY(glGetUnsignedBytevEXT, GLenum, GLubyte*);
    ENTRY(glGenSemaphoresEXT, GLsizei, GLuint*);
    ENTRY(glImportSemaphoreWin32HandleEXT, GLuint, GLenum, void*);
    ENTRY(glSemaphoreParameterui64vEXT, GLuint, GLenum, const UINT64*);
    ENTRY(glWaitSemaphoreEXT, GLuint, GLuint, const GLuint*, GLuint, const GLuint*, const GLenum*);
    ENTRY(glSignalSemaphoreEXT, GLuint, GLuint, const GLuint*, GLuint, const GLuint*, const GLenum*);
    ENTRY(glCreateMemoryObjectsEXT, GLsizei, GLuint*);
    ENTRY(glMemoryObjectParameterivEXT, GLuint, GLenum, const GLint*);
    ENTRY(glImportMemoryWin32HandleEXT, GLuint, UINT64, GLenum, void*);
    ENTRY(glCreateTextures, GLenum, GLsizei, GLuint*);
    ENTRY(glTextureStorageMem2DEXT, GLuint, GLsizei, GLenum, GLsizei, GLsizei, GLuint, UINT64);
    ENTRY(glTextureStorage2D, GLuint, GLsizei, GLenum, GLsizei, GLsizei);
    ENTRY(glCopyImageSubData, GLuint, GLenum, GLint, GLint, GLint, GLint, GLuint, GLenum, GLint, GLint, GLint, GLint, GLsizei, GLsizei, GLsizei);
    ENTRY(glGetTextureImage, GLuint, GLint, GLenum, GLenum, GLsizei, void*);
#undef ENTRY
    GLuint snapshot() const {
        GLuint tex{}; glCreateTextures(GL_TEXTURE_2D, 1, &tex); glTextureStorage2D(tex, 1, GL_RGBA8, side, side);
        checkGl("Allocate private snapshot"); return tex;
    }
    void copy(GLuint source, GLuint dest) const {
        glCopyImageSubData(source, GL_TEXTURE_2D, 0, 0, 0, 0, dest, GL_TEXTURE_2D, 0, 0, 0, 0, side, side, 1);
    }
};

Pixel stamp(unsigned seq, int slot) {
    return {GLubyte(seq), GLubyte(seq >> 8), GLubyte(0x91 + slot), GLubyte(0x5b ^ (seq * 37))};
}
struct Slot {
    ComPtr<ID3D12Resource> image;
    ComPtr<ID3D12Fence> fence;
    ComPtr<ID3D12CommandAllocator> alloc;
    ComPtr<ID3D12GraphicsCommandList> list;
    D3D12_CPU_DESCRIPTOR_HANDLE rtv{};
    GLuint texture{}, semaphore{}, scratch{};
    unsigned lastWrite{};
};
struct Gpu {
    GL gl;
    ComPtr<ID3D12Device> device;
    ComPtr<ID3D12CommandQueue> queue;
    ComPtr<ID3D12DescriptorHeap> rtvs;
    std::array<Slot, slots> ring;

    HANDLE share(ID3D12DeviceChild* object) {
        HANDLE shared{}; hr(device->CreateSharedHandle(object, nullptr, GENERIC_ALL, nullptr, &shared), "CreateSharedHandle");
        return shared;
    }
    void open() {
        LUID luid{}; gl.glGetUnsignedBytevEXT(deviceLuid, reinterpret_cast<GLubyte*>(&luid)); checkGl("GL LUID");
        ComPtr<IDXGIFactory4> factory; ComPtr<IDXGIAdapter1> adapter;
        hr(CreateDXGIFactory1(IID_PPV_ARGS(&factory)), "Create DXGI factory");
        hr(factory->EnumAdapterByLuid(luid, IID_PPV_ARGS(&adapter)), "Find DXGI adapter by GL LUID");
        DXGI_ADAPTER_DESC1 desc{}; hr(adapter->GetDesc1(&desc), "Describe adapter");
        require(desc.VendorId == 0x10de && std::wcsstr(desc.Description, L"RTX"), "GL adapter is not NVIDIA RTX");
        hr(D3D12CreateDevice(adapter.Get(), D3D_FEATURE_LEVEL_11_0, IID_PPV_ARGS(&device)), "Create D3D12 device");
        auto actual = device->GetAdapterLuid(); require(!std::memcmp(&actual, &luid, sizeof(luid)), "D3D12 / GL LUID mismatch");
        std::printf("adapter=%ls gl_luid=%08lx:%08lx d3d_luid=%08lx:%08lx gl=%s\n", desc.Description,
            luid.HighPart, luid.LowPart, actual.HighPart, actual.LowPart, glGetString(GL_VERSION));
        D3D12_COMMAND_QUEUE_DESC q{}; q.Type = D3D12_COMMAND_LIST_TYPE_DIRECT;
        hr(device->CreateCommandQueue(&q, IID_PPV_ARGS(&queue)), "Create graphics queue");
        D3D12_DESCRIPTOR_HEAP_DESC heapDesc{}; heapDesc.Type = D3D12_DESCRIPTOR_HEAP_TYPE_RTV; heapDesc.NumDescriptors = slots;
        hr(device->CreateDescriptorHeap(&heapDesc, IID_PPV_ARGS(&rtvs)), "Create RTV heap");
        auto rtv = rtvs->GetCPUDescriptorHandleForHeapStart();
        for (auto& s : ring) {
            D3D12_RESOURCE_DESC tex{}; tex.Dimension = D3D12_RESOURCE_DIMENSION_TEXTURE2D; tex.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
            tex.Width = tex.Height = side; tex.SampleDesc.Count = tex.DepthOrArraySize = tex.MipLevels = 1;
            tex.Flags = D3D12_RESOURCE_FLAG_ALLOW_RENDER_TARGET | D3D12_RESOURCE_FLAG_ALLOW_SIMULTANEOUS_ACCESS;
            D3D12_HEAP_PROPERTIES heap{}; heap.Type = D3D12_HEAP_TYPE_DEFAULT; heap.CreationNodeMask = heap.VisibleNodeMask = 1;
            hr(device->CreateCommittedResource(&heap, D3D12_HEAP_FLAG_SHARED, &tex, D3D12_RESOURCE_STATE_COMMON,
                nullptr, IID_PPV_ARGS(&s.image)), "Create shared RTV");
            device->CreateRenderTargetView(s.image.Get(), nullptr, rtv); s.rtv = rtv;
            rtv.ptr += device->GetDescriptorHandleIncrementSize(D3D12_DESCRIPTOR_HEAP_TYPE_RTV);
            Handle sharedImage(share(s.image.Get())); GLuint memory{}; GLint dedicated = GL_TRUE;
            gl.glCreateMemoryObjectsEXT(1, &memory); gl.glMemoryObjectParameterivEXT(memory, dedicatedMemory, &dedicated);
            auto bytes = device->GetResourceAllocationInfo(0, 1, &tex).SizeInBytes;
            gl.glImportMemoryWin32HandleEXT(memory, bytes, d3dResource, sharedImage.h);
            gl.glCreateTextures(GL_TEXTURE_2D, 1, &s.texture);
            gl.glTextureStorageMem2DEXT(s.texture, 1, GL_RGBA8, side, side, memory, 0); checkGl("Import RTV");
            s.scratch = gl.snapshot();
            hr(device->CreateFence(0, D3D12_FENCE_FLAG_SHARED, IID_PPV_ARGS(&s.fence)), "Create shared fence");
            Handle sharedFence(share(s.fence.Get())); gl.glGenSemaphoresEXT(1, &s.semaphore);
            gl.glImportSemaphoreWin32HandleEXT(s.semaphore, d3dFence, sharedFence.h); checkGl("Import fence");
            hr(device->CreateCommandAllocator(D3D12_COMMAND_LIST_TYPE_DIRECT, IID_PPV_ARGS(&s.alloc)), "Create allocator");
            hr(device->CreateCommandList(0, D3D12_COMMAND_LIST_TYPE_DIRECT, s.alloc.Get(), nullptr, IID_PPV_ARGS(&s.list)), "Create list");
            hr(s.list->Close(), "Close initial list");
        }
    }
    void record(Slot& s, Pixel pixel) {
        hr(s.alloc->Reset(), "Reset allocator"); hr(s.list->Reset(s.alloc.Get(), nullptr), "Reset list");
        D3D12_RESOURCE_BARRIER b{}; b.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
        b.Transition = {s.image.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES, D3D12_RESOURCE_STATE_COMMON, D3D12_RESOURCE_STATE_RENDER_TARGET};
        s.list->ResourceBarrier(1, &b);
        float color[4]; for (int i = 0; i < 4; ++i) color[i] = pixel[i] / 255.f;
        s.list->ClearRenderTargetView(s.rtv, color, 0, nullptr);
        std::swap(b.Transition.StateBefore, b.Transition.StateAfter); s.list->ResourceBarrier(1, &b);
        hr(s.list->Close(), "Close RTV clear list");
    }
};

enum class Fault { none, missing, rejected };
struct Frame {
    Slot* slot{}; unsigned seq{}, expected{}; int index{};
    GLuint snapshot{}; UINT64 ready{}, release{}, atEntry{}, atReturn{};
    Event requested, readyEvent, retired;
    Time request, start, waited, copied, returned, execute, signal;
};
using Batch = std::vector<std::unique_ptr<Frame>>;
UINT64 completed(Slot& s) {
    auto v = s.fence->GetCompletedValue(); require(v != UINT64_MAX, "Fence reports removed device"); return v;
}
void awaitFence(Slot& s, UINT64 value, Event& event) {
    require(WaitForSingleObject(event.h, deadlineMs + graceMs) == WAIT_OBJECT_0, "GPU fence event timed out");
    require(completed(s) >= value, "Fence event without completion");
}

// Only the producer's start is simulated. Neither this timer nor a CPU fence
// signal can publish a valid frame. The normal path ends in queue->Signal.
void produce(Gpu& gpu, const Batch& frames, Fault fault, Event& cancel) {
    Handle timer(CreateWaitableTimerExW(nullptr, nullptr, CREATE_WAITABLE_TIMER_HIGH_RESOLUTION, TIMER_ALL_ACCESS));
    for (auto& f : frames) {
        HANDLE events[]{cancel.h, f->requested.h};
        auto result = WaitForMultipleObjects(2, events, FALSE, deadlineMs);
        if (result == WAIT_OBJECT_0) return;
        require(result == WAIT_OBJECT_0 + 1, "Producer request timed out");
        auto remaining = (f->request + 5ms) - Clock::now();
        if (remaining > Clock::duration::zero()) {
            LARGE_INTEGER due{}; due.QuadPart = -std::max<LONGLONG>(1, std::chrono::duration_cast<std::chrono::nanoseconds>(remaining).count()/100);
            require(SetWaitableTimer(timer.h, &due, 0, nullptr, nullptr, FALSE) != FALSE, "Arm simulated producer delay");
            events[1] = timer.h; result = WaitForMultipleObjects(2, events, FALSE, deadlineMs);
            if (result == WAIT_OBJECT_0) return;
            require(result == WAIT_OBJECT_0 + 1, "Producer timer timed out");
        }
        if (fault == Fault::missing) return;
        if (fault == Fault::rejected) throw std::runtime_error("injected-before-submit");
        auto& s = *f->slot; gpu.record(s, stamp(f->seq, f->index));
        ID3D12CommandList* lists[]{s.list.Get()}; f->execute = Clock::now();
        gpu.queue->ExecuteCommandLists(1, lists); f->signal = Clock::now();
        hr(gpu.queue->Signal(s.fence.Get(), f->ready), "Queue signal after RTV clear");
    }
}

void consume(Gpu& gpu, Frame& f, bool firstWaitCpu, int extraCopies) {
    auto& s = *f.slot; auto& gl = gpu.gl;
    f.request = Clock::now(); f.requested.set();
    if (firstWaitCpu) awaitFence(s, f.ready, f.readyEvent);
    f.atEntry = completed(s); f.start = Clock::now();
    gl.glSemaphoreParameterui64vEXT(s.semaphore, fenceValue, &f.ready);
    gl.glWaitSemaphoreEXT(s.semaphore, 0, nullptr, 1, &s.texture, &generalLayout); f.waited = Clock::now();
    gl.copy(s.texture, f.snapshot);
    // Dependent copies, with actual submissions throughout the burst. The last
    // copy is the snapshot preserved for verification after this slot is reused.
    for (int i = 0; i < extraCopies; i += 2) {
        gl.copy(f.snapshot, s.scratch); gl.copy(s.scratch, f.snapshot);
        if ((i + 2) % 16 == 0) glFlush();
    }
    f.copied = Clock::now();
    gl.glSemaphoreParameterui64vEXT(s.semaphore, fenceValue, &f.release);
    gl.glSignalSemaphoreEXT(s.semaphore, 0, nullptr, 1, &s.texture, &generalLayout);
    glFlush(); checkGl("Wait / copy / release / flush"); f.returned = Clock::now(); f.atReturn = completed(s);
}

struct Rescue { DWORD reason = WAIT_OBJECT_0 + 1; int woken{}; Time when; };
Rescue runBatch(Gpu& gpu, Batch& frames, bool firstWaitCpu, int pressure, Fault fault) {
    Event failed, drained, cancel;
    Rescue rescue; std::string producerError; std::exception_ptr consumerError;
    // This thread owns no GL context and never waits on the blocked GL thread
    // before rescuing. A rescue invalidates the batch, even if its pixels match.
    std::jthread guard([&] {
        HANDLE events[]{failed.h, drained.h};
        rescue.reason = WaitForMultipleObjects(2, events, FALSE, fault == Fault::missing ? missingDeadlineMs : deadlineMs);
        if (rescue.reason == WAIT_OBJECT_0 + 1) return;
        cancel.set(); rescue.when = Clock::now();
        for (auto& f : frames) {
            auto* fence = f->slot->fence.Get();
            if (fence->GetCompletedValue() < f->ready) {
                auto result = fence->Signal(f->ready); // Abort only; no new pixels.
                if (FAILED(result)) std::fprintf(stderr, "FAIL rescue seq=%u HRESULT=0x%08lx\n", f->seq, result);
                else ++rescue.woken;
            }
        }
        if (WaitForSingleObject(drained.h, graceMs) != WAIT_OBJECT_0) {
            std::fprintf(stderr, "FAIL GL did not retire after rescue; ending isolated probe\n");
            TerminateProcess(GetCurrentProcess(), 3);
        }
    });
    std::jthread producer([&] {
        try { produce(gpu, frames, fault, cancel); }
        catch (const std::exception& e) { producerError = e.what(); failed.set(); }
    });
    try {
        for (auto& f : frames) consume(gpu, *f, firstWaitCpu, pressure);
        for (auto& f : frames) awaitFence(*f->slot, f->release, f->retired);
    } catch (...) { consumerError = std::current_exception(); failed.set(); }
    producer.join(); drained.set(); guard.join();
    if (consumerError) std::rethrow_exception(consumerError);
    if (!producerError.empty() && !(fault == Fault::rejected && producerError == "injected-before-submit"))
        throw std::runtime_error(producerError);
    if (fault == Fault::none) require(rescue.reason == WAIT_OBJECT_0 + 1, "Unexpected rescue: batch invalid");
    else {
        require(rescue.woken == 1 && ((fault == Fault::missing && rescue.reason == WAIT_TIMEOUT)
            || (fault == Fault::rejected && rescue.reason == WAIT_OBJECT_0 && !producerError.empty())), "Expected rescue not observed");
        require(frames[0]->execute == Time{}, "Fault injected after GPU submit");
    }
    return rescue;
}

struct Measurements {
    std::vector<double> glTime, mainTime, producerTime, waitTime, copyTime, flushTime;
    unsigned preExecute{}, preSignal{}, stillPending{}, futureOnEntry{};
    void add(const Frame& f) {
        glTime.push_back(ms(f.start, f.returned)); mainTime.push_back(ms(f.request, f.returned));
        waitTime.push_back(ms(f.start, f.waited)); copyTime.push_back(ms(f.waited, f.copied));
        flushTime.push_back(ms(f.copied, f.returned));
        producerTime.push_back(ms(f.request, f.execute)); preExecute += f.returned < f.execute;
        preSignal += f.returned < f.signal; stillPending += f.atReturn < f.ready; futureOnEntry += f.atEntry < f.ready;
        std::printf("frame seq=%u slot=%d ready=%llu release=%llu fence_entry=%llu fence_return=%llu wait_ms=%.3f copy_ms=%.3f release_flush_ms=%.3f enqueue_ms=%.3f main_ms=%.3f execute_at_ms=%.3f signal_call_at_ms=%.3f\n",
            f.seq, f.index, f.ready, f.release, f.atEntry, f.atReturn, ms(f.start, f.waited), ms(f.waited, f.copied),
            ms(f.copied, f.returned), glTime.back(), mainTime.back(), producerTime.back(), ms(f.request, f.signal));
    }
    void print(const char* mode, int extra) {
        auto stats = [](const char* name, auto& values) {
            std::sort(values.begin(), values.end()); auto n = values.size();
            std::printf(" %s_p50_ms=%.3f %s_p95_ms=%.3f %s_max_ms=%.3f", name, values[(n-1)/2], name, values[(n*95+99)/100-1], name, values.back());
        };
        std::printf("summary mode=%s copies=%d frames=%zu future_on_entry=%u returned_before_execute=%u returned_before_signal_call=%u pending_after_return=%u",
            mode, 1+extra, glTime.size(), futureOnEntry, preExecute, preSignal, stillPending);
        stats("enqueue", glTime); stats("main", mainTime); stats("producer_submit", producerTime);
        stats("wait_call", waitTime); stats("copies_and_flushes", copyTime); stats("release_flush", flushTime); std::puts("");
    }
};

Batch reserve(Gpu& gpu, unsigned& seq, int count) {
    Batch frames;
    for (int i = 0; i < count; ++i) {
        auto f = std::make_unique<Frame>(); f->seq = ++seq; f->index = (seq - 1) % slots;
        auto& s = gpu.ring[f->index]; f->slot = &s; f->expected = seq;
        f->ready = UINT64(seq)*2-1; f->release = f->ready+1;
        require(completed(s) < f->ready, "Not a future reservation");
        hr(s.fence->SetEventOnCompletion(f->ready, f->readyEvent.h), "Arm ready event");
        hr(s.fence->SetEventOnCompletion(f->release, f->retired.h), "Arm GL release event");
        f->snapshot = gpu.gl.snapshot(); frames.push_back(std::move(f));
    }
    return frames;
}
void verify(Gpu& gpu, const Batch& history) {
    std::vector<Pixel> pixels(side*side);
    for (auto& f : history) {
        auto expected = stamp(f->expected, f->index);
        gpu.gl.glGetTextureImage(f->snapshot, 0, GL_RGBA, GL_UNSIGNED_BYTE, GLsizei(pixels.size()*sizeof(Pixel)), pixels.data());
        checkGl("Read private GL snapshot");
        auto mismatch = std::find_if(pixels.begin(), pixels.end(), [&](Pixel p){ return p != expected; });
        auto p = mismatch == pixels.end() ? pixels.front() : *mismatch;
        std::printf("read seq=%u expected=%u pixel_seq=%u rgba=%02x%02x%02x%02x slot=%d matched_prefix=%zu/%zu\n",
            f->seq, f->expected, p[0]+256u*p[1], p[0], p[1], p[2], p[3], f->index, size_t(mismatch-pixels.begin()), pixels.size());
        require(mismatch == pixels.end(), "Snapshot sequence / slot / checksum mismatch");
        glDeleteTextures(1, &f->snapshot);
    }
}
void run() {
    HiddenContext context; context.open(); Gpu gpu; gpu.open(); unsigned seq = 240;
    std::puts("hidden=true producer_delay=simulated_5ms batch_slots=3 texture=512x512_RGBA8 readback=deferred not_1122=true");
    for (int extra : {0, pressureCopies}) {
        for (bool cpuFirst : {true, false}) {
            Measurements times; Batch history; const char* mode = cpuFirst ? "producer-first" : "GL-first";
            for (int b = 0; b < batches; ++b) {
                auto frames = reserve(gpu, seq, slots); runBatch(gpu, frames, cpuFirst, extra, Fault::none);
                for (auto& f : frames) {
                    times.add(*f); f->slot->lastWrite = f->seq; history.push_back(std::move(f));
                }
            }
            verify(gpu, history); times.print(mode, extra);
        }
    }
    for (auto fault : {Fault::missing, Fault::rejected}) {
        auto frames = reserve(gpu, seq, 1); auto& f = *frames[0]; f.expected = f.slot->lastWrite;
        int extra = fault == Fault::missing ? pressureCopies : 0;
        auto rescue = runBatch(gpu, frames, false, extra, fault); verify(gpu, frames);
        std::printf("abort cause=%s copies=%d seq=%u invalid=true retained_seq=%u cpu_rescue_ready=%llu gl_released=%llu rescue_at_ms=%.3f enqueue_ms=%.3f returned_before_rescue=%d\n",
            fault == Fault::missing ? "deadline" : "producer-rejected", 1+extra, f.seq, f.expected, f.ready, completed(*f.slot),
            ms(f.request, rescue.when), ms(f.start, f.returned), f.returned < rescue.when);
    }
    auto recovery = reserve(gpu, seq, slots); runBatch(gpu, recovery, false, 0, Fault::none); verify(gpu, recovery);
    std::puts("PASS pixels, rotation, abort wake and post-abort reuse; see timing counts for CPU overlap");
}
} // namespace
int main() {
    std::setvbuf(stdout, nullptr, _IONBF, 0);
    try { run(); return 0; }
    catch (const std::exception& e) { std::fprintf(stderr, "FAIL %s\n", e.what()); return 1; }
}

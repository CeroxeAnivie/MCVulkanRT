#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <d3d12.h>
#include <d3d12sdklayers.h>
#include <dxgi1_6.h>
#include <GL/gl.h>
#include <jni.h>
#include <wrl/client.h>
#include <array>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <stdexcept>
#include <memory>
#include "FrameDeliveryStreamline.hpp"

namespace {
using Microsoft::WRL::ComPtr;
constexpr GLenum colorAttachment = 0x8CE0, framebuffer = 0x8D40;
constexpr GLenum fenceValue = 0x9595, generalLayout = 0x958D;
constexpr UINT slotCount = 3;

struct DeliveryTiming {
    enum Field { Frame, Mode, Reset, Drain, Options, Constants, Slot, InputFence,
        GlCopy, D3dSubmit, Present, State, FieldCount };
    std::array<jlong, FieldCount> values{};
    std::chrono::steady_clock::time_point previous = std::chrono::steady_clock::now();

    void end(Field field) {
        auto now = std::chrono::steady_clock::now();
        values[field] = std::chrono::duration_cast<std::chrono::nanoseconds>(now - previous).count();
        previous = now;
    }
};

void check(bool ok, const char* step) {
    if (!ok) throw std::runtime_error(step);
}
void check(HRESULT result, const char* step) {
    if (FAILED(result)) std::fprintf(stderr, "Frame delivery: %s HRESULT=0x%08lx\n", step, result);
    check(SUCCEEDED(result), step);
}
template<class T> T loadGl(const char* name) {
    auto proc = wglGetProcAddress(name);
    check(reinterpret_cast<intptr_t>(proc) > 3, name);
    return reinterpret_cast<T>(proc);
}

struct GlApi {
#define LOAD(name, type) using name##Type = type; name##Type name = loadGl<name##Type>(#name)
    LOAD(glCreateFramebuffers, void(APIENTRY*)(GLsizei, GLuint*));
    LOAD(glDeleteFramebuffers, void(APIENTRY*)(GLsizei, const GLuint*));
    LOAD(glNamedFramebufferTexture, void(APIENTRY*)(GLuint, GLenum, GLuint, GLint));
    LOAD(glCheckNamedFramebufferStatus, GLenum(APIENTRY*)(GLuint, GLenum));
    LOAD(glBlitNamedFramebuffer, void(APIENTRY*)(GLuint, GLuint, GLint, GLint, GLint, GLint, GLint, GLint, GLint, GLint, GLbitfield, GLenum));
    LOAD(glCreateTextures, void(APIENTRY*)(GLenum, GLsizei, GLuint*));
    LOAD(glCreateMemoryObjectsEXT, void(APIENTRY*)(GLsizei, GLuint*));
    LOAD(glDeleteMemoryObjectsEXT, void(APIENTRY*)(GLsizei, const GLuint*));
    LOAD(glMemoryObjectParameterivEXT, void(APIENTRY*)(GLuint, GLenum, const GLint*));
    LOAD(glImportMemoryWin32HandleEXT, void(APIENTRY*)(GLuint, UINT64, GLenum, void*));
    LOAD(glTextureStorageMem2DEXT, void(APIENTRY*)(GLuint, GLsizei, GLenum, GLsizei, GLsizei, GLuint, UINT64));
    LOAD(glGetUnsignedBytevEXT, void(APIENTRY*)(GLenum, GLubyte*));
    LOAD(glGenSemaphoresEXT, void(APIENTRY*)(GLsizei, GLuint*));
    LOAD(glDeleteSemaphoresEXT, void(APIENTRY*)(GLsizei, const GLuint*));
    LOAD(glImportSemaphoreWin32HandleEXT, void(APIENTRY*)(GLuint, GLenum, void*));
    LOAD(glSemaphoreParameterui64vEXT, void(APIENTRY*)(GLuint, GLenum, const UINT64*));
    LOAD(glSignalSemaphoreEXT, void(APIENTRY*)(GLuint, GLuint, const GLuint*, GLuint, const GLuint*, const GLenum*));
#undef LOAD
};

struct Handle {
    HANDLE value{};
    ~Handle() { if (value) CloseHandle(value); }
};

LRESULT CALLBACK presentationWindowProc(HWND window, UINT message, WPARAM wparam, LPARAM lparam) {
    if (message == WM_NCHITTEST) return HTTRANSPARENT;
    if (message == WM_MOUSEACTIVATE) return MA_NOACTIVATE;
    if (message == WM_ERASEBKGND) return 1;
    return DefWindowProcW(window, message, wparam, lparam);
}

struct PresentationWindow {
    HWND hwnd{};
    ~PresentationWindow() { if (hwnd) DestroyWindow(hwnd); }
    void open(HWND parent, UINT width, UINT height) {
        const HINSTANCE instance = GetModuleHandleW(nullptr);
        constexpr auto name = L"MCVulkanRT.PresentationProbe";
        WNDCLASSW type{};
        type.lpfnWndProc = presentationWindowProc;
        type.hInstance = instance;
        type.lpszClassName = name;
        check(RegisterClassW(&type) || GetLastError() == ERROR_CLASS_ALREADY_EXISTS, "Register DXGI child class");
        hwnd = CreateWindowExW(WS_EX_NOACTIVATE, name, L"", WS_CHILD, 0, 0,
            width, height, parent, nullptr, instance, nullptr);
        check(hwnd != nullptr, "Create DXGI child");
    }
};

struct SharedImage {
    ComPtr<ID3D12Resource> color;
    GLuint memory{}, texture{}, fbo{};
};

struct Slot {
    std::array<SharedImage, 4> inputs;
    ComPtr<ID3D12CommandAllocator> allocator;
    ComPtr<ID3D12GraphicsCommandList> list;
    ComPtr<ID3D12Resource> proxyBuffer;
    ComPtr<ID3D12Fence> fgFence;
    UINT64 fgValue{};
    UINT64 availableAfter{};
};

struct Bridge {
    GlApi gl;
    std::unique_ptr<Streamline> streamline;
    PresentationWindow window;
    ComPtr<ID3D12Device> device;
    ComPtr<ID3D12CommandQueue> queue;
    ComPtr<IDXGISwapChain3> swap;
    ComPtr<ID3D12Fence> ready, done;
    std::array<Slot, slotCount> slots;
    std::array<ComPtr<ID3D12Resource>, slotCount> backbuffers;
    Handle event;
    std::array<GLuint, 4> sourceFbos{}, sourceTextures{};
    GLuint semaphore{};
    UINT width{}, height{};
    UINT swapChainFlags{};
    UINT64 issued{}, completed{}, fenceCursor{}, cpuWaits{};
    UINT64 generated{};
    bool childVisible{};

    HRESULT createPresentationDevice(IDXGIAdapter* adapter) {
        using GetInterface = HRESULT(WINAPI*)(REFCLSID, REFIID, void**);
        auto getInterface = reinterpret_cast<GetInterface>(GetProcAddress(GetModuleHandleW(L"d3d12.dll"), "D3D12GetInterface"));
        if (!getInterface) return E_NOINTERFACE;
        ComPtr<ID3D12DeviceFactory> factory;
        HRESULT result = getInterface(CLSID_D3D12DeviceFactory, IID_PPV_ARGS(&factory));
        if (FAILED(result)) return result;
        result = factory->SetFlags(D3D12_DEVICE_FACTORY_FLAG_DISALLOW_STORING_NEW_DEVICE_AS_SINGLETON);
        if (FAILED(result)) return result;
        return factory->CreateDevice(adapter, D3D_FEATURE_LEVEL_11_0, IID_PPV_ARGS(&device));
    }

    void init(HWND parent, UINT w, UINT h, const wchar_t* sdk) {
        check(parent && w && h, "Invalid presentation target");
        width = w; height = h;
        LUID luid{};
        gl.glGetUnsignedBytevEXT(0x9599, reinterpret_cast<GLubyte*>(&luid));
        check(glGetError() == GL_NO_ERROR, "OpenGL adapter LUID");
        if (sdk) {
            streamline = std::make_unique<Streamline>();
            streamline->load(sdk);
        }
        ComPtr<IDXGIFactory6> factory;
        check(CreateDXGIFactory2(0, IID_PPV_ARGS(&factory)), "Create DXGI factory");
        if (streamline) {
            // Streamline can add DXGI_PRESENT_ALLOW_TEARING to a windowed Present(0).
            BOOL allowTearing = FALSE;
            if (SUCCEEDED(factory->CheckFeatureSupport(DXGI_FEATURE_PRESENT_ALLOW_TEARING,
                    &allowTearing, sizeof(allowTearing))) && allowTearing) {
                swapChainFlags = DXGI_SWAP_CHAIN_FLAG_ALLOW_TEARING;
            }
        }
        ComPtr<IDXGIAdapter> adapter;
        check(factory->EnumAdapterByLuid(luid, IID_PPV_ARGS(&adapter)), "Match D3D12 adapter to OpenGL");
        const char* isolated = std::getenv("MCVULKANRT_FG_ISOLATE_DEVICE");
        if (streamline && isolated && isolated[0] == '1') {
            check(createPresentationDevice(adapter.Get()), "Create isolated presentation device");
            std::fprintf(stderr, "Frame delivery: isolated D3D12 device\n");
        } else {
            check(D3D12CreateDevice(adapter.Get(), D3D_FEATURE_LEVEL_11_0, IID_PPV_ARGS(&device)), "Create D3D12 device");
        }
        if (streamline) {
            streamline->attach(device.Get(), luid);
            streamline->upgrade(device);
            streamline->upgrade(factory);
        }
        D3D12_COMMAND_QUEUE_DESC queueDesc{};
        check(device->CreateCommandQueue(&queueDesc, IID_PPV_ARGS(&queue)), "Create present queue");
        check(device->CreateFence(0, D3D12_FENCE_FLAG_SHARED, IID_PPV_ARGS(&ready)), "GL ready fence");
        check(device->CreateFence(0, D3D12_FENCE_FLAG_NONE, IID_PPV_ARGS(&done)), "DXGI copy fence");
        event.value = CreateEventW(nullptr, FALSE, FALSE, nullptr);
        check(event.value != nullptr, "Create fence event");

        importFence(ready.Get(), semaphore);
        gl.glCreateFramebuffers(streamline ? 4 : 1, sourceFbos.data());

        DXGI_SWAP_CHAIN_DESC1 desc{};
        desc.Width = width; desc.Height = height; desc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
        desc.SampleDesc.Count = 1; desc.BufferUsage = DXGI_USAGE_RENDER_TARGET_OUTPUT;
        desc.BufferCount = slotCount; desc.SwapEffect = DXGI_SWAP_EFFECT_FLIP_DISCARD;
        desc.Flags = swapChainFlags;
        ComPtr<IDXGISwapChain1> swap1;
        window.open(parent, width, height);
        check(factory->CreateSwapChainForHwnd(queue.Get(), window.hwnd, &desc, nullptr, nullptr, &swap1), "Create child HWND swap chain");
        check(swap1.As(&swap), "Get DXGI swap chain 3");
        check(factory->MakeWindowAssociation(parent, DXGI_MWA_NO_ALT_ENTER), "Leave fullscreen input to GLFW");
        createSlots();
        if (streamline) {
            streamline->bind();
            std::fprintf(stderr, "Frame generation: DLSS-G 2x initialized at %ux%u\n", width, height);
        }
        check(glGetError() == GL_NO_ERROR, "Import GL/D3D12 textures");
    }

    void importFence(ID3D12Fence* fence, GLuint& target) {
        gl.glGenSemaphoresEXT(1, &target);
        Handle handle;
        check(device->CreateSharedHandle(fence, nullptr, GENERIC_ALL, nullptr, &handle.value), "Share presentation fence");
        gl.glImportSemaphoreWin32HandleEXT(target, 0x9594, handle.value);
    }

    void createSlots() {
        for (UINT i = 0; i < slotCount; ++i) {
            ComPtr<ID3D12Resource> buffer;
            check(swap->GetBuffer(i, IID_PPV_ARGS(&buffer)), "Get DXGI buffer");
            createSlot(slots[i], buffer->GetDesc());
            if (!streamline) backbuffers[i] = std::move(buffer);
        }
    }

    void hide() {
        if (childVisible) {
            ShowWindow(window.hwnd, SW_HIDE);
            childVisible = false;
        }
        if (streamline) {
            streamline->cancelFrame();
            if (streamline->hasFrameGenerationResources) {
                drainFrameGenerationInputs();
                if (completed) check(waitFor(done.Get(), completed), "Drain copy work before releasing FG resources");
                for (auto& slot : slots) {
                    slot.fgFence.Reset();
                    slot.fgValue = 0;
                }
                streamline->setActive(false);
                streamline->freeFrameGenerationResources();
            }
        }
    }

    void resize(UINT w, UINT h) {
        if (w == width && h == height) return;
        const auto start = GetTickCount64();
        hide();
        if (completed) check(waitFor(done.Get(), completed), "Drain copy work before resize");
        drainFrameGenerationInputs();
        clearSlots();
        check(!childVisible, "Resize requires visible OpenGL fallback");
        check(swap->ResizeBuffers(0, w, h, DXGI_FORMAT_UNKNOWN, swapChainFlags), "Resize DXGI buffers");
        width = w; height = h;
        check(SetWindowPos(window.hwnd, nullptr, 0, 0, w, h, SWP_NOACTIVATE | SWP_NOZORDER) != FALSE,
            "Resize presentation child");
        createSlots();
        std::fprintf(stderr, "Frame delivery: resized in place to %ux%u in %llu ms\n", w, h,
            (unsigned long long)(GetTickCount64() - start));
    }

    void drainFrameGenerationInputs() const {
        for (const auto& slot : slots) if (slot.fgFence)
            check(waitFor(slot.fgFence.Get(), slot.fgValue), "Drain FG inputs before changing presentation state");
    }

    void clearSlots() {
        for (auto& slot : slots) {
            for (auto& image : slot.inputs) {
                if (image.fbo) gl.glDeleteFramebuffers(1, &image.fbo);
                if (image.texture) glDeleteTextures(1, &image.texture);
                if (image.memory) gl.glDeleteMemoryObjectsEXT(1, &image.memory);
            }
            slot = {};
        }
        for (auto& buffer : backbuffers) buffer.Reset();
        for (GLuint source : sourceFbos) if (source) gl.glNamedFramebufferTexture(source, colorAttachment, 0, 0);
        sourceTextures = {};
    }

    void createSlot(Slot& slot, D3D12_RESOURCE_DESC desc) {
        check(device->CreateCommandAllocator(D3D12_COMMAND_LIST_TYPE_DIRECT, IID_PPV_ARGS(&slot.allocator)), "Create slot allocator");
        check(device->CreateCommandList(0, D3D12_COMMAND_LIST_TYPE_DIRECT, slot.allocator.Get(), nullptr,
            IID_PPV_ARGS(&slot.list)), "Create slot command list");
        check(slot.list->Close(), "Close initial slot command list");
        createImage(slot.inputs[0], desc, GL_RGBA8);
        if (streamline) {
            createImage(slot.inputs[3], desc, GL_RGBA8);
            desc.Format = DXGI_FORMAT_R32_FLOAT;
            createImage(slot.inputs[1], desc, 0x822E); // GL_R32F
            desc.Format = DXGI_FORMAT_R16G16_FLOAT;
            createImage(slot.inputs[2], desc, 0x822F); // GL_RG16F
        }
    }

    void createImage(SharedImage& image, D3D12_RESOURCE_DESC desc, GLenum format) {
        D3D12_HEAP_PROPERTIES heap{};
        heap.Type = D3D12_HEAP_TYPE_DEFAULT;
        desc.Flags = D3D12_RESOURCE_FLAG_ALLOW_RENDER_TARGET | D3D12_RESOURCE_FLAG_ALLOW_SIMULTANEOUS_ACCESS;
        check(device->CreateCommittedResource(&heap, D3D12_HEAP_FLAG_SHARED, &desc, D3D12_RESOURCE_STATE_COMMON,
            nullptr, IID_PPV_ARGS(&image.color)), "Create shared texture");
        Handle sharedHandle;
        check(device->CreateSharedHandle(image.color.Get(), nullptr, GENERIC_ALL, nullptr, &sharedHandle.value), "Share slot texture");
        const GLint dedicated = GL_TRUE;
        gl.glCreateMemoryObjectsEXT(1, &image.memory);
        gl.glMemoryObjectParameterivEXT(image.memory, 0x9581, &dedicated);
        const auto bytes = device->GetResourceAllocationInfo(0, 1, &desc).SizeInBytes;
        gl.glImportMemoryWin32HandleEXT(image.memory, bytes, 0x958A, sharedHandle.value);
        gl.glCreateTextures(GL_TEXTURE_2D, 1, &image.texture);
        gl.glTextureStorageMem2DEXT(image.texture, 1, format, width, height, image.memory, 0);
        gl.glCreateFramebuffers(1, &image.fbo);
        gl.glNamedFramebufferTexture(image.fbo, colorAttachment, image.texture, 0);
        check(gl.glCheckNamedFramebufferStatus(image.fbo, framebuffer) == 0x8CD5, "Shared image framebuffer incomplete");
    }

    void blitInput(UINT i, GLuint texture, GLuint target) {
        if (texture != sourceTextures[i]) {
            gl.glNamedFramebufferTexture(sourceFbos[i], colorAttachment, texture, 0);
            check(gl.glCheckNamedFramebufferStatus(sourceFbos[i], framebuffer) == 0x8CD5,
                "Minecraft frame input framebuffer incomplete");
            sourceTextures[i] = texture;
        }
        gl.glBlitNamedFramebuffer(sourceFbos[i], target, 0, height, width, 0, 0, 0, width, height,
            GL_COLOR_BUFFER_BIT, GL_NEAREST);
    }

    jint present(const std::array<GLuint, 4>& textures, bool vsync, const float* constants, DeliveryTiming* timing = nullptr) {
        const bool focused = GetAncestor(window.hwnd, GA_ROOT) == GetForegroundWindow();
        // Background presents must not build up interpolation history.
        const bool fg = streamline && focused && constants && width >= 100 && height >= 100;
        const bool changed = streamline && streamline->active != fg;
        if (timing) {
            timing->values[DeliveryTiming::Frame] = jlong(issued + 1);
            timing->values[DeliveryTiming::Mode] = changed ? (fg ? 1 : -1) : 0;
            timing->values[DeliveryTiming::Reset] = fg && (changed || constants[79] != 0);
        }
        if (changed && !fg) drainFrameGenerationInputs();
        if (timing) timing->end(DeliveryTiming::Drain);
        if (streamline) {
            streamline->setActive(fg);
            if (timing) timing->end(DeliveryTiming::Options);
            if (changed) {
                std::fprintf(stderr, "Frame generation: %s at delivery frame=%llu (focused=%d)\n",
                    fg ? "starting with reset history" : "paused", (unsigned long long)(issued + 1), focused);
            }
            streamline->prepare(changed, constants, width, height);
        }
        if (timing) timing->end(DeliveryTiming::Constants);
        Slot& slot = slots[issued % slotCount];
        if (done->GetCompletedValue() < slot.availableAfter) {
            ++cpuWaits;
            check(waitFor(done.Get(), slot.availableAfter), "Timed out waiting for a presentation slot");
        }
        if (timing) timing->end(DeliveryTiming::Slot);
        if (slot.fgFence && slot.fgFence->GetCompletedValue() < slot.fgValue) {
            ++cpuWaits;
            check(waitFor(slot.fgFence.Get(), slot.fgValue), "Timed out waiting for FG inputs to retire");
        }
        if (timing) timing->end(DeliveryTiming::InputFence);
        slot.fgFence.Reset();
        slot.fgValue = 0;
        const UINT64 frame = ++issued;
        const UINT64 gpuValue = ++fenceCursor;
        const UINT count = fg ? 4 : 1;
        std::array<GLuint, 4> sharedTextures{};
        const GLenum layouts[] = {generalLayout, generalLayout, generalLayout, generalLayout};
        for (UINT i = 0; i < count; ++i) {
            sharedTextures[i] = slot.inputs[i].texture;
            blitInput(i, textures[i], slot.inputs[i].fbo);
        }
        gl.glSemaphoreParameterui64vEXT(semaphore, fenceValue, &gpuValue);
        gl.glSignalSemaphoreEXT(semaphore, 0, nullptr, count, sharedTextures.data(), layouts);
        glFlush();
        check(glGetError() == GL_NO_ERROR, "Copy Minecraft final color");
        if (timing) timing->end(DeliveryTiming::GlCopy);

        auto index = swap->GetCurrentBackBufferIndex();
        if (streamline) {
            slot.proxyBuffer.Reset();
            check(swap->GetBuffer(index, IID_PPV_ARGS(&slot.proxyBuffer)), "Get proxy back buffer");
        }
        auto* backbuffer = streamline ? slot.proxyBuffer.Get() : backbuffers[index].Get();
        check(slot.allocator->Reset(), "Reset slot allocator");
        check(slot.list->Reset(slot.allocator.Get(), nullptr), "Reset slot command list");
        D3D12_RESOURCE_BARRIER barrier{};
        barrier.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
        barrier.Transition = {backbuffer, D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
            D3D12_RESOURCE_STATE_PRESENT, D3D12_RESOURCE_STATE_COPY_DEST};
        slot.list->ResourceBarrier(1, &barrier);
        slot.list->CopyResource(backbuffer, slot.inputs[0].color.Get());
        barrier.Transition.StateBefore = D3D12_RESOURCE_STATE_COPY_DEST;
        barrier.Transition.StateAfter = D3D12_RESOURCE_STATE_PRESENT;
        slot.list->ResourceBarrier(1, &barrier);
        if (streamline) streamline->tags(slot.list.Get(), slot.inputs[1].color.Get(),
            slot.inputs[2].color.Get(), slot.inputs[3].color.Get(), width, height);
        check(slot.list->Close(), "Close copy command list");
        check(queue->Wait(ready.Get(), gpuValue), "Queue waits for GL color");
        ID3D12CommandList* commands[] = {slot.list.Get()};
        queue->ExecuteCommandLists(1, commands);
        check(queue->Signal(done.Get(), gpuValue), "Mark shared color reusable");
        completed = slot.availableAfter = gpuValue;
        if (streamline) {
            streamline->marker(sl::PCLMarker::eRenderSubmitEnd);
            streamline->marker(sl::PCLMarker::ePresentStart);
        }
        if (timing) timing->end(DeliveryTiming::D3dSubmit);
        check(swap->Present(vsync ? 1 : 0, 0), "DXGI present");
        if (timing) timing->end(DeliveryTiming::Present);
        if (!childVisible) {
            ShowWindow(window.hwnd, SW_SHOWNOACTIVATE);
            childVisible = true;
        }
        if (!streamline) return 1;
        streamline->afterPresent();
        if (timing) timing->end(DeliveryTiming::State);
        auto& stats = streamline->state;
        if (fg && stats.inputsProcessingCompletionFence && stats.lastPresentInputsProcessingCompletionFenceValue) {
            slot.fgFence = static_cast<ID3D12Fence*>(stats.inputsProcessingCompletionFence);
            slot.fgValue = stats.lastPresentInputsProcessingCompletionFenceValue;
        }
        const UINT actual = stats.numFramesActuallyPresented;
        const bool fgValid = fg && streamline->active && stats.status == sl::DLSSGStatus::eOk;
        if (fgValid && actual > 1) generated += actual - 1;
        if ((fgValid && actual > 1 && generated == actual - 1) || (frame % 600 == 0 && streamline->active))
            std::fprintf(stderr, "Frame generation: frame=%llu SDK_presents=%u generated_total=%llu status=0x%x\n",
                (unsigned long long)frame, actual, (unsigned long long)generated, unsigned(stats.status));
        return jint((unsigned(stats.status) << 16) | (fg ? 0x100 : 0)
            | (focused ? 0x400 : 0) | (actual & 0xff));
    }

    bool waitFor(ID3D12Fence* fence, UINT64 value) const {
        return fence->GetCompletedValue() >= value || (SUCCEEDED(fence->SetEventOnCompletion(value, event.value))
            && WaitForSingleObject(event.value, 5000) == WAIT_OBJECT_0);
    }

    ~Bridge() {
        if (completed && !waitFor(done.Get(), completed)) std::fprintf(stderr, "Frame delivery: copy queue drain timed out\n");
        for (auto& slot : slots) if (slot.fgFence) waitFor(slot.fgFence.Get(), slot.fgValue);
        if (wglGetCurrentContext()) {
            clearSlots();
            gl.glDeleteFramebuffers(static_cast<GLsizei>(sourceFbos.size()), sourceFbos.data());
            if (semaphore) gl.glDeleteSemaphoresEXT(1, &semaphore);
        }
        if (issued) std::fprintf(stderr, "Frame delivery: %ux%u frames=%llu slot_cpu_waits=%llu\n", width, height,
            static_cast<unsigned long long>(issued), static_cast<unsigned long long>(cpuWaits));
    }
};

void raise(JNIEnv* env, const std::exception& error) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.what());
}
}

extern "C" JNIEXPORT jlong JNICALL Java_top_ceroxe_mcvulkanrt_bridge_FrameDeliveryProbe_open(
        JNIEnv* env, jclass, jlong hwnd, jint width, jint height, jstring sdkPath) {
    try {
        std::wstring directory;
        if (sdkPath) {
            directory.resize(env->GetStringLength(sdkPath));
            env->GetStringRegion(sdkPath, 0, static_cast<jsize>(directory.size()), reinterpret_cast<jchar*>(directory.data()));
        }
        auto bridge = std::make_unique<Bridge>();
        bridge->init(reinterpret_cast<HWND>(hwnd), width, height, sdkPath ? directory.c_str() : nullptr);
        return reinterpret_cast<jlong>(bridge.release());
    } catch (const std::exception& error) {
        raise(env, error);
        return 0;
    }
}
extern "C" JNIEXPORT void JNICALL Java_top_ceroxe_mcvulkanrt_bridge_FrameDeliveryProbe_beginInput(
        JNIEnv* env, jclass, jlong handle) {
    try {
        reinterpret_cast<Bridge*>(handle)->streamline->beginInput();
    } catch (const std::exception& error) { raise(env, error); }
}
extern "C" JNIEXPORT void JNICALL Java_top_ceroxe_mcvulkanrt_bridge_FrameDeliveryProbe_beginRender(
        JNIEnv* env, jclass, jlong handle) {
    try {
        reinterpret_cast<Bridge*>(handle)->streamline->beginRender();
    } catch (const std::exception& error) { raise(env, error); }
}
extern "C" JNIEXPORT void JNICALL Java_top_ceroxe_mcvulkanrt_bridge_FrameDeliveryProbe_useOpenGl(
        JNIEnv* env, jclass, jlong handle, jint width, jint height) {
    try {
        auto& bridge = *reinterpret_cast<Bridge*>(handle);
        bridge.hide();
        if (width > 0 && height > 0) bridge.resize(width, height);
    } catch (const std::exception& error) { raise(env, error); }
}
extern "C" JNIEXPORT jint JNICALL Java_top_ceroxe_mcvulkanrt_bridge_FrameDeliveryProbe_deliver(
        JNIEnv* env, jclass, jlong handle, jint color, jboolean vsync, jint depth, jint motion, jint hudless, jfloatArray values) {
    try {
        float constants[80];
        if (values) env->GetFloatArrayRegion(values, 0, _countof(constants), constants);
        return reinterpret_cast<Bridge*>(handle)->present({GLuint(color), GLuint(depth), GLuint(motion), GLuint(hudless)},
            vsync, values ? constants : nullptr);
    } catch (const std::exception& error) {
        raise(env, error);
        return 0;
    }
}
extern "C" JNIEXPORT jint JNICALL Java_top_ceroxe_mcvulkanrt_bridge_FrameDeliveryProbe_deliverMeasured(
        JNIEnv* env, jclass, jlong handle, jint color, jboolean vsync, jint depth, jint motion, jint hudless,
        jfloatArray values, jlongArray stages) {
    try {
        float constants[80];
        if (values) env->GetFloatArrayRegion(values, 0, _countof(constants), constants);
        if (env->ExceptionCheck()) return 0;
        DeliveryTiming timing;
        const auto result = reinterpret_cast<Bridge*>(handle)->present({GLuint(color), GLuint(depth), GLuint(motion), GLuint(hudless)},
            vsync, values ? constants : nullptr, &timing);
        env->SetLongArrayRegion(stages, 0, DeliveryTiming::FieldCount, timing.values.data());
        return result;
    } catch (const std::exception& error) {
        raise(env, error);
        return 0;
    }
}
extern "C" JNIEXPORT void JNICALL Java_top_ceroxe_mcvulkanrt_bridge_FrameDeliveryProbe_destroy(
        JNIEnv*, jclass, jlong handle) {
    delete reinterpret_cast<Bridge*>(handle);
}

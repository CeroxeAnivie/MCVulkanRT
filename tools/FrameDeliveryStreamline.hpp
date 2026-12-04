#pragma once

#include <sl.h>
#include <sl_dlss_g.h>
#include <sl_pcl.h>
#include <sl_reflex.h>
#include <sl_security.h>
#include <string>

namespace {
struct Streamline {
    HMODULE module{};
    bool initialized{}, active{}, submitting{}, hasFrameGenerationResources{};
    uint32_t frame{};
    sl::FrameToken* token{};
    sl::ViewportHandle viewport{0};
    sl::DLSSGState state{};
    PFun_slDLSSGSetOptions* setOptions{};
    PFun_slDLSSGGetState* getState{};
    PFun_slPCLSetMarker* mark{};
    PFun_slGetNewFrameToken* getToken{};
    PFun_slSetConstants* setConstants{};
    PFun_slSetTagForFrame* setTags{};

    template<class T> T* api(const char* name) const {
        auto fn = GetProcAddress(module, name);
        check(fn != nullptr, name);
        return reinterpret_cast<T*>(fn);
    }
    template<class T> T* feature(sl::Feature featureId, const char* name) const {
        void* fn{};
        check(api<PFun_slGetFeatureFunction>("slGetFeatureFunction")(featureId, name, fn), name);
        check(fn != nullptr, name);
        return reinterpret_cast<T*>(fn);
    }
    template<class T> void upgrade(Microsoft::WRL::ComPtr<T>& target) const {
        void* raw = target.Detach();
        auto result = api<PFun_slUpgradeInterface>("slUpgradeInterface")(&raw);
        target.Attach(static_cast<T*>(raw));
        check(result, "slUpgradeInterface");
    }
    static void check(sl::Result result, const char* step) {
        if (result != sl::Result::eOk) std::fprintf(stderr, "Frame generation: %s SL=%d\n", step, int(result));
        check(result == sl::Result::eOk, step);
    }
    static void check(bool result, const char* step) {
        if (!result) throw std::runtime_error(step);
    }
    static void log(sl::LogType type, const char* message) {
        if (type == sl::LogType::eError) std::fprintf(stderr, "Frame generation: %s\n", message);
    }
    void load(const wchar_t* directory) {
        const auto dll = std::wstring(directory) + L"\\sl.interposer.dll";
        check(sl::security::verifyEmbeddedSignature(dll.c_str()), "Verify NVIDIA Streamline signature");
        module = LoadLibraryExW(dll.c_str(), nullptr, LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_DEFAULT_DIRS);
        check(module != nullptr, "Load NVIDIA Streamline");
        // DLSS-G validates Reflex at runtime even in fixed 2× mode.
        const sl::Feature features[] = {sl::kFeatureDLSS_G, sl::kFeaturePCL, sl::kFeatureReflex};
        sl::Preferences pref{};
        pref.pathsToPlugins = &directory; pref.numPathsToPlugins = 1;
        pref.featuresToLoad = features; pref.numFeaturesToLoad = _countof(features);
        pref.flags = sl::PreferenceFlags::eUseManualHooking | sl::PreferenceFlags::eUseFrameBasedResourceTagging
            | sl::PreferenceFlags::eDisableCLStateTracking | sl::PreferenceFlags::eDisableDebugText;
        pref.renderAPI = sl::RenderAPI::eD3D12;
        pref.engineVersion = "MCVulkanRT FG probe";
        pref.projectId = "6d3b7b82-7fbc-40fd-a772-f228c1723dc6";
        pref.logMessageCallback = log;
        check(api<PFun_slInit>("slInit")(pref, sl::kSDKVersion), "slInit");
        initialized = true;
    }
    void attach(ID3D12Device* device, LUID luid) const {
        sl::AdapterInfo adapter{};
        adapter.deviceLUID = reinterpret_cast<uint8_t*>(&luid);
        adapter.deviceLUIDSizeInBytes = sizeof(luid);
        for (auto featureId : {sl::kFeatureDLSS_G, sl::kFeaturePCL, sl::kFeatureReflex})
            check(api<PFun_slIsFeatureSupported>("slIsFeatureSupported")(featureId, adapter), "Check adapter support");
        check(api<PFun_slSetD3DDevice>("slSetD3DDevice")(device), "slSetD3DDevice");
    }
    void bind() {
        setOptions = feature<PFun_slDLSSGSetOptions>(sl::kFeatureDLSS_G, "slDLSSGSetOptions");
        getState = feature<PFun_slDLSSGGetState>(sl::kFeatureDLSS_G, "slDLSSGGetState");
        mark = feature<PFun_slPCLSetMarker>(sl::kFeaturePCL, "slPCLSetMarker");
        getToken = api<PFun_slGetNewFrameToken>("slGetNewFrameToken");
        setConstants = api<PFun_slSetConstants>("slSetConstants");
        setTags = api<PFun_slSetTagForFrame>("slSetTagForFrame");
        sl::ReflexOptions reflex{};
        reflex.mode = sl::ReflexMode::eLowLatency;
        reflex.frameLimitUs = 0;
        reflex.useMarkersToOptimize = false;
        check(feature<PFun_slReflexSetOptions>(sl::kFeatureReflex, "slReflexSetOptions")(reflex),
            "Configure the DLSS-G Reflex dependency");
        std::fprintf(stderr, "Frame generation: DLSS-G initialized with Reflex markers, application pacing disabled\n");
    }
    void setActive(bool enable) {
        if (active != enable) {
            sl::DLSSGOptions options{};
            options.mode = enable ? sl::DLSSGMode::eOn : sl::DLSSGMode::eOff;
            options.flags = sl::DLSSGFlags::eRetainResourcesWhenOff;
            options.numFramesToGenerate = 1;
            options.numBackBuffers = 3;
            check(setOptions(viewport, options), "Set Frame Generation mode");
            active = enable;
            if (enable) hasFrameGenerationResources = true;
        }
    }
    void freeFrameGenerationResources() {
        if (!hasFrameGenerationResources) return;
        check(api<PFun_slFreeResources>("slFreeResources")(sl::kFeatureDLSS_G, viewport), "Release frame generation resources");
        hasFrameGenerationResources = false;
    }
    void beginInput() {
        cancelFrame();
        ++frame;
        check(getToken(token, &frame), "Acquire frame token");
        marker(sl::PCLMarker::eSimulationStart);
    }
    void beginRender() {
        if (!token || submitting) return;
        marker(sl::PCLMarker::eSimulationEnd);
        marker(sl::PCLMarker::eRenderSubmitStart);
        submitting = true;
    }
    void cancelFrame() {
        if (!token) return;
        marker(submitting ? sl::PCLMarker::eRenderSubmitEnd : sl::PCLMarker::eSimulationEnd);
        token = nullptr;
        submitting = false;
    }
    void prepare(bool reset, const float* values, UINT width, UINT height) {
        if (!token) {
            // Loading screens can render outside Minecraft's input loop.
            ++frame;
            check(getToken(token, &frame), "Acquire standalone frame token");
            marker(sl::PCLMarker::eSimulationStart);
        }
        beginRender();
        if (active) {
            sl::Constants constants{};
            auto matrix = [&](sl::float4x4& output, unsigned offset) {
                // JOML column-vector storage is Streamline's row-vector matrix in row-major order.
                for (unsigned row = 0; row < 4; ++row) {
                    const float* v = values + offset + row * 4;
                    output[row] = {v[0], v[1], v[2], v[3]};
                }
            };
            matrix(constants.cameraViewToClip, 0); matrix(constants.clipToCameraView, 16);
            matrix(constants.clipToPrevClip, 32); matrix(constants.prevClipToClip, 48);
            constants.clipToLensClip[0] = {1, 0, 0, 0}; constants.clipToLensClip[1] = {0, 1, 0, 0};
            constants.clipToLensClip[2] = {0, 0, 1, 0}; constants.clipToLensClip[3] = {0, 0, 0, 1};
            constants.jitterOffset = constants.cameraPinholeOffset = {0, 0}; constants.mvecScale = {1, 1};
            constants.cameraPos = {values[64], values[65], values[66]};
            constants.cameraRight = {values[67], values[68], values[69]};
            constants.cameraUp = {values[70], values[71], values[72]};
            constants.cameraFwd = {values[73], values[74], values[75]};
            constants.cameraNear = values[76]; constants.cameraFar = values[77]; constants.cameraFOV = values[78];
            constants.cameraAspectRatio = float(width) / float(height);
            constants.depthInverted = constants.cameraMotionIncluded = sl::Boolean::eTrue;
            constants.motionVectors3D = sl::Boolean::eFalse;
            constants.reset = reset || values[79] != 0 ? sl::Boolean::eTrue : sl::Boolean::eFalse;
            check(setConstants(constants, *token, viewport), "Publish frame constants");
        }
    }
    void tags(ID3D12GraphicsCommandList* list, ID3D12Resource* depth, ID3D12Resource* motion,
            ID3D12Resource* hudless, UINT width, UINT height) const {
        constexpr auto common = D3D12_RESOURCE_STATE_COMMON;
        constexpr auto valid = sl::ResourceLifecycle::eValidUntilPresent;
        const sl::Extent extent{0, 0, width, height};
        sl::Resource d{sl::ResourceType::eTex2d, depth, common};
        sl::Resource m{sl::ResourceType::eTex2d, motion, common};
        sl::Resource h{sl::ResourceType::eTex2d, hudless, common};
        const sl::ResourceTag inputs[] = {{active ? &d : nullptr, sl::kBufferTypeDepth, valid, &extent},
            {active ? &m : nullptr, sl::kBufferTypeMotionVectors, valid, &extent},
            {active ? &h : nullptr, sl::kBufferTypeHUDLessColor, valid, &extent}};
        check(setTags(*token, viewport, inputs, _countof(inputs), list), "Tag frame inputs");
    }
    void marker(sl::PCLMarker id) const { check(mark(id, *token), "PCL marker"); }
    void afterPresent() {
        marker(sl::PCLMarker::ePresentEnd);
        token = nullptr;
        submitting = false;
        check(getState(viewport, state, nullptr), "Read real presentation count");
    }
    ~Streamline() {
        if (initialized) api<PFun_slShutdown>("slShutdown")();
        if (module) FreeLibrary(module);
    }
};
}

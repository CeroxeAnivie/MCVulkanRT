#!/usr/bin/env python3
"""Launch a short Minecraft client smoke test from a HMCL/Fabric version JSON.

The tool intentionally stays outside Gradle: Minecraft launch metadata already
contains the authoritative classpath, native extraction hints, and argument
rules. Reusing that metadata avoids a second, subtly different launcher path.
"""

from __future__ import annotations

import argparse
import ctypes
import ctypes.wintypes
import contextlib
import hashlib
import io
import json
import math
import os
import platform
import re
import shutil
import subprocess
import sys
import tempfile
import time
import uuid
import zlib
import zipfile
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable

HOOK_AUDIT_MARKER = "hook signature audit passed:"
CAPABILITY_MARKER = "deferred Vulkan RT capability probe completed: state=VULKAN_RT_CAPABLE"
RENDER_THREAD_CAPABILITY_MARKER = "deferred Vulkan RT capability probe activated on Render thread: state=VULKAN_RT_CAPABLE"
NATIVE_BACKEND_MARKER = "nativeBackend=vulkanDevice"
ALLOCATOR_MARKER = "allocator=0x"
BOOTSTRAP_BUFFER_MARKER = "bootstrapBuffer{"
DEVICE_ADDRESS_MARKER = "deviceAddress=0x"
COMMAND_CONTEXT_MARKER = "commandContext{"
AS_SCRATCH_ALIGNMENT_MARKER = "asScratchAlign="
BOOTSTRAP_BLAS_MARKER = "bootstrapBlas{"
BOOTSTRAP_TLAS_MARKER = "bootstrapTlas{"
SECTION_BLAS_CACHE_MARKER = "sectionBlasCache{"
WORLD_TLAS_CACHE_MARKER = "worldTlasCache{"
RAY_TRACING_PIPELINE_PROPERTIES_MARKER = "rayTracingPipelineProperties{"
RAY_TRACING_PIPELINE_MARKER = "rayTracingPipeline{"
RAY_TRACING_BOOTSTRAP_DISPATCH_MARKER = "bootstrapDispatches=1"
RAY_TRACING_BOOTSTRAP_READBACK_MARKER = "bootstrapReadback{"
RAY_TRACING_RUNTIME_DISPATCH_MARKER = "rt runtime dispatch active:"
RAY_TRACING_WORLD_TLAS_BOUND_MARKER = "rt world TLAS bound for dispatch:"
RAY_TRACING_WORLD_TLAS_DISPATCH_MARKER = "rt world TLAS dispatch active:"
RAY_TRACING_RUNTIME_FRAME_MARKER = "rt frame snapshot ready:"
RT_PRESENTATION_MARKER = "rt presentation frame ready:"
RT_PRESENTATION_SHARED_BLIT_MARKER = "rt gpu shared presentation frame ready:"
RT_PRESENTATION_SAME_DEVICE_COPY_MARKER = "rt same-device presentation copy:"
RT_PRESENTATION_SAME_DEVICE_AGGREGATE_MARKER = "aggregate=minecraftSameDevicePresentation"
RT_RENDER_REPLACEMENT_MARKER = "rt render replacement frame accepted:"
RT_RENDER_REPLACEMENT_PRE_TAKEOVER_MARKER = "rt render replacement pre-takeover deferred:"
RT_RENDER_REPLACEMENT_FAIL_CLOSED_MARKER = "rt render replacement fail-closed:"
RT_RENDER_REPLACEMENT_VANILLA_FALLBACK_MARKER = "rt render replacement vanilla fallback:"
RT_PRESENTATION_GATED_MARKER = "rt presentation gated"
RUNTIME_IDENTITY_MARKER = "mcvulkanrt runtime identity:"
RT_TAKEOVER_TELEMETRY_MARKER = "rt takeover telemetry:"
G6_SEMANTIC_EXPRESSIBILITY_MARKER = "MCVulkanRT G6 semantic expressibility"
G7_HOST_ASSET_COMPILATION_MARKER = "MCVulkanRT G7 host asset compilation"
G7_ASSET_COMPLETION_MARKER = "MCVulkanRT G7 host asset compilation first-completion:"
G8_SCENE_TRANSACTION_MARKER = "MCVulkanRT G8 scene transaction audit"
G9_FRAME_ADMISSION_MARKER = "MCVulkanRT G9 frame admission audit"
G10_VULKAN_PRESENTATION_MARKER = "MCVULKANRT_G10_VULKAN_PRESENTATION"
G10_VULKAN_PRESENTATION_SAMPLE_MARKER = "MCVULKANRT_G10_VULKAN_PRESENTATION sample "
G6_WORLD_COMPOSITION_MARKER = "MCVULKANRT_G6_WORLD_COMPOSITION"
G6_WORLD_COMPOSITION_SAMPLE_MARKER = "MCVULKANRT_G6_WORLD_COMPOSITION sample "
G6_ACTOR_STATE_MARKER = "MCVulkanRT G6 actor state audit"
G6_TRANSIENT_STATE_MARKER = "MCVulkanRT G6 transient state audit"
G0_REFERENCE_MARKER = "MCVulkanRT G0 reference audit installed:"
G0_RUNTIME_ISOLATION_MARKER = (
    "MCVulkanRT capture-first runtime isolation: profile=CAPTURE_ONLY, "
    "legacyOwnersInstalled=false, rendererOwnerInstalled=false"
)
G1_LIFECYCLE_MARKER = ""
G1_RUNTIME_ISOLATION_MARKER = G0_RUNTIME_ISOLATION_MARKER
G11_FRAME_ENVIRONMENT_MARKER = "MCVulkanRT G11 frame environment audit first-published:"
G11_RESOURCE_RELOAD_MARKER = "MCVulkanRT G11 resource reload audit"
G2_AUTHORITY_MARKER = "MCVulkanRT G2 authority audit installed:"
G3_REGISTRY_MARKER = "MCVulkanRT G3 authority registry installed:"
G3_RUNTIME_ISOLATION_MARKER = (
    "MCVulkanRT G3 runtime isolation: profile=REGISTRY_ONLY, "
    "rendererOwnerInstalled=true, authorityObserversInstalled=true, "
    "registryInstalled=true, downstreamOwnersInstalled=false"
)
G4_RUNTIME_ISOLATION_MARKER = (
    "MCVulkanRT G4 runtime isolation: profile=CONTENT_DEPENDENCY_ONLY, "
    "rendererOwnerInstalled=true, authorityObserversInstalled=true, "
    "registryInstalled=true, contentDependencyInstalled=true, "
    "downstreamOwnersInstalled=false"
)
G4_DEPENDENCY_MARKER = "MCVulkanRT G4 content dependency tracker installed:"
G5_SNAPSHOT_MARKER = "MCVulkanRT G5 immutable snapshot factory installed:"
G5_LIVE_CAPTURE_AUDIT_MARKER = "MCVulkanRT G5 live snapshot audit installed:"
G5_RUNTIME_ISOLATION_MARKER = "MCVulkanRT G5 runtime isolation: profile=PROVIDER_ONLY,"
G6_RUNTIME_ISOLATION_MARKER = (
    "MCVulkanRT G6 runtime isolation: profile=WORLD_COMPOSITION, "
    "rendererOwnerInstalled=true, resourceOwnersInstalled=true, "
    "finalGeometryCaptureInstalled=true, legacyDynamicOwnersInstalled=false, "
    "providerOwnerEnabled=true, "
    "presentationOwnerInstalled=true, worldLayerCompositionInstalled=true, "
    "vanillaPostWorldReplay=true, downstreamOwnersInstalled=false"
)
G7_RUNTIME_ISOLATION_MARKER = (
    "MCVulkanRT G7 runtime isolation: profile=ASSET_COMPILATION_ONLY, "
    "rendererOwnerInstalled=true, authorityObserversInstalled=true, "
    "registryInstalled=true, contentDependencyInstalled=true, "
    "snapshotFactoryInstalled=true, semanticGateInstalled=true, "
    "assetCompilationInstalled=true, sceneOwnerInstalled=false, "
    "frameOwnerInstalled=false, downstreamOwnersInstalled=false"
)
CAPTURE_FIRST_FRAME_MARKER = "MCVulkanRT capture-first frame="
CAPTURE_FIRST_IMAGE_MARKER = "MCVulkanRT vanilla world frame written:"
CAPTURE_FIRST_SCENE_READY_MARKER = "MCVulkanRT capture-first scene compiler: state=READY"
CAPTURE_FIRST_DYNAMIC_READY_MARKER = "MCVulkanRT capture-first dynamic scene: state=READY"
CAPTURE_FIRST_API_READY_MARKER = "MCVulkanRT capture-first API translation: state=READY"
CAPTURE_FIRST_PROVIDER_HANDOFF_MARKER = "MCVulkanRT capture-first Provider handoff: state=READY"
CAPTURE_FIRST_PROVIDER_DIAGNOSTICS_MARKER = "MCVulkanRT G5 Provider diagnostics:"
CAPTURE_FIRST_PREPARED_GEOMETRY_MARKER = "MCVulkanRT capture-first prepared geometry:"
SMOKE_SCREENSHOT_MARKER = "mcvulkanrt smoke screenshot saved:"
SMOKE_AUTO_WORLD_MARKER = "mcvulkanrt smoke auto world creating:"
SMOKE_THIRD_PERSON_MARKER = "MCVulkanRT smoke workload: thirdPerson=true"
VANILLA_MODEL_CAPTURE_MARKER = "vanilla model RT capture committed:"
OPENGL_EXTERNAL_MEMORY_INTEROP_MARKER = "opengl external memory interop probe:"
OPENGL_EXTERNAL_SEMAPHORE_INTEROP_MARKER = "opengl external semaphore interop probe:"
MINECRAFT_VULKAN_BACKEND_MARKER = "backendName=Vulkan"
RT_VISUAL_OUTPUT_DISABLED_MARKER = "rtVisualOutputGate{accepted=false, reason=visualOutputExperimentalDisabled"
NVIDIA_DEVICE_MARKER = "device=NVIDIA"
SMOKE_WORLD_ID_PREFIX = "mcvulkanrt-smoke-"
CAPTURE_FIRST_STAGES = frozenset({"g0", "g1", "g2", "g3", "g4", "g5", "g6"})
CAPTURE_FIRST_GRACEFUL_SHUTDOWN_SECONDS = 12.0
CAPTURE_FIRST_MEMORY_AUDIT_HEADROOM_SECONDS = 12.0
CAPTURE_FIRST_REFERENCE_STAGES = frozenset({"g0", "g1", "g2", "g3", "g4"})
ISOLATED_WORLD_WINDOW_STAGES = CAPTURE_FIRST_STAGES
# Startup and resource reload are not part of the requested in-world observation interval. This
# cap prevents a broken auto-entry path from waiting forever while still allowing a full 40 s
# evidence window after the managed player has actually joined.
ISOLATED_WORLD_STARTUP_TIMEOUT_SECONDS = 90.0
REQUIRED_MINECRAFT_SMOKE_WIDTH = 2560
REQUIRED_MINECRAFT_SMOKE_HEIGHT = 1440
PRODUCTION_SUSTAINED_MIN_FPS = 500.0
PRODUCTION_BENCHMARK_MAX_FPS = 600
DEFAULT_REUSABLE_SMOKE_WORLD_ID = SMOKE_WORLD_ID_PREFIX + "reuse"
DEFAULT_SMOKE_WORLD_NAME = "MCVulkanRT Smoke World"
EARLY_FAILURE_MARKERS = (
    "nativeBackendFailure=",
    "rtCoreState=DISABLED_BACKEND_FAILURE",
    "backendName=OpenGL",
)
FORBIDDEN_RENDER_REPLACEMENT_MARKERS = (
    RT_RENDER_REPLACEMENT_VANILLA_FALLBACK_MARKER,
    "lastSharedLag=staleVisualHoldFrame",
    "staleVisualHoldFrame:",
)
FORBIDDEN_RENDER_REPLACEMENT_COUNTERS = (
    "vanillaFallback",
    "visualHeldStaleBlits",
)
SUSTAINED_FORBIDDEN_RENDER_REPLACEMENT_COUNTERS = (
    "failClosed",
    "clearedFailClosed",
    *FORBIDDEN_RENDER_REPLACEMENT_COUNTERS,
)
G10_EXPECTED_MARKERS = (
    G0_REFERENCE_MARKER,
    G2_AUTHORITY_MARKER,
    G3_REGISTRY_MARKER,
    G4_DEPENDENCY_MARKER,
    G5_SNAPSHOT_MARKER,
    G6_SEMANTIC_EXPRESSIBILITY_MARKER,
    G7_HOST_ASSET_COMPILATION_MARKER,
    G8_SCENE_TRANSACTION_MARKER,
    G9_FRAME_ADMISSION_MARKER,
    G10_VULKAN_PRESENTATION_MARKER,
    G10_VULKAN_PRESENTATION_SAMPLE_MARKER,
)
G0_EXPECTED_MARKERS = (G0_REFERENCE_MARKER, G0_RUNTIME_ISOLATION_MARKER)
G1_EXPECTED_MARKERS = (
    G0_REFERENCE_MARKER,
    G1_RUNTIME_ISOLATION_MARKER,
)
G3_EXPECTED_MARKERS = (
    G0_REFERENCE_MARKER,
    G0_RUNTIME_ISOLATION_MARKER,
)
G4_EXPECTED_MARKERS = (
    G0_REFERENCE_MARKER,
    G0_RUNTIME_ISOLATION_MARKER,
)
G5_EXPECTED_MARKERS = (
    G0_REFERENCE_MARKER,
    G5_RUNTIME_ISOLATION_MARKER,
)
G6_EXPECTED_MARKERS = (
    G0_REFERENCE_MARKER,
    G6_RUNTIME_ISOLATION_MARKER,
    G6_WORLD_COMPOSITION_MARKER,
)
G7_EXPECTED_MARKERS = (
    G0_REFERENCE_MARKER,
    G2_AUTHORITY_MARKER,
    G3_REGISTRY_MARKER,
    G4_DEPENDENCY_MARKER,
    G5_SNAPSHOT_MARKER,
    G6_SEMANTIC_EXPRESSIBILITY_MARKER,
    G7_HOST_ASSET_COMPILATION_MARKER,
    G7_RUNTIME_ISOLATION_MARKER,
)
CAPTURE_FIRST_G0_EXPECTED_MARKERS = (
    G0_REFERENCE_MARKER,
    G0_RUNTIME_ISOLATION_MARKER,
    CAPTURE_FIRST_FRAME_MARKER,
)
CAPTURE_FIRST_G1_EXPECTED_MARKERS = (
    *CAPTURE_FIRST_G0_EXPECTED_MARKERS,
    CAPTURE_FIRST_IMAGE_MARKER,
)
CAPTURE_FIRST_G2_EXPECTED_MARKERS = (
    *CAPTURE_FIRST_G1_EXPECTED_MARKERS,
    CAPTURE_FIRST_SCENE_READY_MARKER,
)
CAPTURE_FIRST_G3_EXPECTED_MARKERS = (
    *CAPTURE_FIRST_G2_EXPECTED_MARKERS,
    CAPTURE_FIRST_DYNAMIC_READY_MARKER,
)
CAPTURE_FIRST_G4_EXPECTED_MARKERS = (
    *CAPTURE_FIRST_G3_EXPECTED_MARKERS,
    CAPTURE_FIRST_API_READY_MARKER,
)
CAPTURE_FIRST_G5_EXPECTED_MARKERS = (
    # G5 is the first capture-first stage that switches Minecraft's runtime
    # profile from REFERENCE_ONLY to SNAPSHOT_ONLY. The cumulative functional
    # evidence remains required, but the earlier profile marker must not be
    # required: it would describe a profile that is intentionally no longer
    # active and would make a valid G5 run fail on stale historical evidence.
    G0_REFERENCE_MARKER,
    CAPTURE_FIRST_FRAME_MARKER,
    CAPTURE_FIRST_IMAGE_MARKER,
    CAPTURE_FIRST_SCENE_READY_MARKER,
    CAPTURE_FIRST_DYNAMIC_READY_MARKER,
    CAPTURE_FIRST_API_READY_MARKER,
    G5_RUNTIME_ISOLATION_MARKER,
    CAPTURE_FIRST_PROVIDER_HANDOFF_MARKER,
    CAPTURE_FIRST_PROVIDER_DIAGNOSTICS_MARKER,
)
G0_FORBIDDEN_DOWNSTREAM_MARKERS = (
    G2_AUTHORITY_MARKER,
    G3_REGISTRY_MARKER,
    G4_DEPENDENCY_MARKER,
    G5_SNAPSHOT_MARKER,
    G6_SEMANTIC_EXPRESSIBILITY_MARKER,
    G7_HOST_ASSET_COMPILATION_MARKER,
    G8_SCENE_TRANSACTION_MARKER,
    G9_FRAME_ADMISSION_MARKER,
    G10_VULKAN_PRESENTATION_MARKER,
    G11_FRAME_ENVIRONMENT_MARKER,
    G11_RESOURCE_RELOAD_MARKER,
)
G1_FORBIDDEN_DOWNSTREAM_MARKERS = G0_FORBIDDEN_DOWNSTREAM_MARKERS
G3_FORBIDDEN_DOWNSTREAM_MARKERS = (
    G4_DEPENDENCY_MARKER,
    G5_SNAPSHOT_MARKER,
    G6_SEMANTIC_EXPRESSIBILITY_MARKER,
    G7_HOST_ASSET_COMPILATION_MARKER,
    G8_SCENE_TRANSACTION_MARKER,
    G9_FRAME_ADMISSION_MARKER,
    G10_VULKAN_PRESENTATION_MARKER,
    G11_FRAME_ENVIRONMENT_MARKER,
    G11_RESOURCE_RELOAD_MARKER,
)
G4_FORBIDDEN_DOWNSTREAM_MARKERS = (
    G5_SNAPSHOT_MARKER,
    G6_SEMANTIC_EXPRESSIBILITY_MARKER,
    G7_HOST_ASSET_COMPILATION_MARKER,
    G8_SCENE_TRANSACTION_MARKER,
    G9_FRAME_ADMISSION_MARKER,
    G10_VULKAN_PRESENTATION_MARKER,
    G11_FRAME_ENVIRONMENT_MARKER,
    G11_RESOURCE_RELOAD_MARKER,
)
G5_FORBIDDEN_DOWNSTREAM_MARKERS = (
    G6_SEMANTIC_EXPRESSIBILITY_MARKER,
    G7_HOST_ASSET_COMPILATION_MARKER,
    G8_SCENE_TRANSACTION_MARKER,
    G9_FRAME_ADMISSION_MARKER,
    G10_VULKAN_PRESENTATION_MARKER,
    G11_FRAME_ENVIRONMENT_MARKER,
)
G6_FORBIDDEN_DOWNSTREAM_MARKERS = (
    G7_HOST_ASSET_COMPILATION_MARKER,
    G8_SCENE_TRANSACTION_MARKER,
    G9_FRAME_ADMISSION_MARKER,
    G10_VULKAN_PRESENTATION_MARKER,
    G11_FRAME_ENVIRONMENT_MARKER,
)
G7_FORBIDDEN_DOWNSTREAM_MARKERS = (
    G8_SCENE_TRANSACTION_MARKER,
    G9_FRAME_ADMISSION_MARKER,
    G10_VULKAN_PRESENTATION_MARKER,
    G11_FRAME_ENVIRONMENT_MARKER,
    G11_RESOURCE_RELOAD_MARKER,
)
G11_ENVIRONMENT_EXPECTED_MARKERS = (
    *G10_EXPECTED_MARKERS,
    G11_FRAME_ENVIRONMENT_MARKER,
)
PRODUCTION_EXPECTED_MARKERS = (
    HOOK_AUDIT_MARKER,
    G6_SEMANTIC_EXPRESSIBILITY_MARKER,
    G7_ASSET_COMPLETION_MARKER,
    G8_SCENE_TRANSACTION_MARKER,
    G9_FRAME_ADMISSION_MARKER,
    G10_VULKAN_PRESENTATION_MARKER,
    MINECRAFT_VULKAN_BACKEND_MARKER,
    CAPABILITY_MARKER,
    NATIVE_BACKEND_MARKER,
    ALLOCATOR_MARKER,
    COMMAND_CONTEXT_MARKER,
    BOOTSTRAP_BUFFER_MARKER,
    AS_SCRATCH_ALIGNMENT_MARKER,
    BOOTSTRAP_BLAS_MARKER,
    BOOTSTRAP_TLAS_MARKER,
    SECTION_BLAS_CACHE_MARKER,
    RUNTIME_IDENTITY_MARKER,
    RT_TAKEOVER_TELEMETRY_MARKER,
    WORLD_TLAS_CACHE_MARKER,
    RAY_TRACING_PIPELINE_PROPERTIES_MARKER,
    RAY_TRACING_PIPELINE_MARKER,
    RAY_TRACING_BOOTSTRAP_DISPATCH_MARKER,
    RAY_TRACING_BOOTSTRAP_READBACK_MARKER,
    DEVICE_ADDRESS_MARKER,
)
# Sequential cumulative acceptance restarts at G0. Later stages remain available only when
# explicitly selected; this prevents a default command from skipping the active gate.
DEFAULT_GATE_STAGE = "g0"
DEFAULT_EXPECTED_MARKERS = G0_EXPECTED_MARKERS
AUDITED_RENDERER_API_VERSION = "1.0.2"
G6_EXPECTED_FINGERPRINT = "e0ebac8336879a97"
G6_EXPECTED_FEATURES = 68
G6_EXPECTED_SUPPORTED = 68
G6_EXPECTED_BLOCKED = 0
G0_TIMEOUT_SECONDS = 40.0
RENDERER_RUNTIME_MODULES = ("renderer-api", "renderer-core", "renderer-nvidia")
PUBLIC_BACKEND_SERVICE = "META-INF/services/top.ceroxe.rt.renderer.spi.RayTracingBackendProvider"
WINDOWS_GPU_PREFERENCE_KEY = r"Software\Microsoft\DirectX\UserGpuPreferences"
WINDOWS_HIGH_PERFORMANCE_GPU_PREFERENCE = "GpuPreference=2;"
PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
PROCESS_VM_READ = 0x0010
LIST_MODULES_ALL = 0x03
MAX_PATH_CHARS = 32768
MINECRAFT_OPTIONS_MAX_FRAMERATE = 260
REQUIRED_RT_RENDER_DISTANCE_CHUNKS = 32
G0_RENDER_DISTANCE_CHUNKS = 10
G0_MAX_RETAINED_HEAP_BYTES = 64 * 1024
G1_MAX_RETAINED_HEAP_BYTES = 256 * 1024
CAPTURE_FIRST_REFERENCE_MAX_RETAINED_HEAP_BYTES = G1_MAX_RETAINED_HEAP_BYTES
# G2 deliberately retains one immutable mesh and one instance record per visible
# section.  This is a bounded scene owner, not a staging leak; keep its diagnostic
# budget separate from the G0/G1 capture-only budget so the gate measures the
# contract it actually enables.
G2_MAX_RETAINED_HEAP_BYTES = 512 * 1024
G3_MAX_RETAINED_HEAP_BYTES = 16 * 1024 * 1024
G4_MAX_RETAINED_HEAP_BYTES = 32 * 1024 * 1024
G5_MAX_RETAINED_HEAP_BYTES = 48 * 1024 * 1024
G6_MAX_RETAINED_HEAP_BYTES = 48 * 1024 * 1024
G7_MAX_RETAINED_HEAP_BYTES = 64 * 1024 * 1024
G0_FORBIDDEN_RETAINED_TYPE_FRAGMENTS = (
    "RtRendererLifecycle",
    "McAuthorityObserverHub",
    "RtAssetResourceCatalog",
    "RtResolvedQuad",
    "RtAuthorityRegistry",
    "RtFrameRuntime",
    "RtPresentationRuntime",
)
G1_FORBIDDEN_RETAINED_TYPE_FRAGMENTS = tuple(
    fragment for fragment in G0_FORBIDDEN_RETAINED_TYPE_FRAGMENTS
    if fragment != "RtRendererLifecycle"
)
G3_FORBIDDEN_RETAINED_TYPE_FRAGMENTS = (
    "RtFrameEnvironmentOwner",
    "RtActorAuthorityBridge",
    "RtTransientAuthorityBridge",
    "RtContentDependencyTracker",
    "RtReadySectionQueue",
    "RtSnapshotFactory",
    "RtAssetCompilationPipeline",
    "RtReplacementReadinessGate",
)
G4_FORBIDDEN_RETAINED_TYPE_FRAGMENTS = (
    "RtSnapshotFactory",
    "RtAssetCompilationPipeline",
    "RtReplacementReadinessGate",
    "RtFrameEnvironmentOwner",
    "RtActorAuthorityBridge",
    "RtTransientAuthorityBridge",
)
G5_FORBIDDEN_RETAINED_TYPE_FRAGMENTS = (
    "RtSemanticGate",
    "RtAssetCompilationPipeline",
    "RtReplacementReadinessGate",
    "RtFrameEnvironmentOwner",
    "RtActorAuthorityBridge",
    "RtTransientAuthorityBridge",
)
G6_FORBIDDEN_RETAINED_TYPE_FRAGMENTS = (
    "RtAssetCompilationPipeline",
    "RtReplacementReadinessGate",
)
G7_FORBIDDEN_RETAINED_TYPE_FRAGMENTS = (
    "RtSceneTransactionAssembler",
    "RtSceneRuntime",
    "RtFrameEnvironmentOwner",
    "RtActorAuthorityBridge",
    "RtTransientAuthorityBridge",
    "RtFrameRuntime",
    "RtPresentationRuntime",
    "RtReplacementReadinessGate",
)
FATAL_SMOKE_MARKERS = (
    "Mixin apply failed",
    "Crash report saved to:",
    "OutOfMemoryError",
    "A fatal error has been detected by the Java Runtime Environment",
    "EXCEPTION_ACCESS_VIOLATION",
)
JFR_REQUIRED_PERFORMANCE_EVENTS = (
    "jdk.GCPhasePause",
    "jdk.ObjectAllocationSample",
    "jdk.ExecutionSample",
)
MIN_SMOKE_TIMEOUT_SECONDS = 20.0
MAX_SMOKE_TIMEOUT_SECONDS = 120.0
MANUAL_ACCEPTANCE_TIMEOUT_SECONDS = 120.0
HMODULE = getattr(ctypes.wintypes, "HMODULE", ctypes.c_void_p)
WINDOWS_API_CONFIGURED = False


class PROCESS_MEMORY_COUNTERS_EX(ctypes.Structure):
    _fields_ = [
        ("cb", ctypes.wintypes.DWORD),
        ("PageFaultCount", ctypes.wintypes.DWORD),
        ("PeakWorkingSetSize", ctypes.c_size_t),
        ("WorkingSetSize", ctypes.c_size_t),
        ("QuotaPeakPagedPoolUsage", ctypes.c_size_t),
        ("QuotaPagedPoolUsage", ctypes.c_size_t),
        ("QuotaPeakNonPagedPoolUsage", ctypes.c_size_t),
        ("QuotaNonPagedPoolUsage", ctypes.c_size_t),
        ("PagefileUsage", ctypes.c_size_t),
        ("PeakPagefileUsage", ctypes.c_size_t),
        ("PrivateUsage", ctypes.c_size_t),
    ]


class RuntimeAudit:
    """Read-only smoke-run process audit for catching launch/deploy mismatches."""

    def __init__(
        self,
        *,
        pid: int,
        command: list[str],
        java_exe: Path,
        game_dir: Path,
        interval_seconds: float,
        enabled: bool,
        memory_audit: bool,
        heap_dump_path: Path | None,
    ) -> None:
        self.pid = pid
        self.command = command
        self.java_exe = java_exe
        self.game_dir = game_dir
        self.interval_seconds = max(1.0, interval_seconds)
        self.enabled = enabled
        self.memory_audit = memory_audit
        self.heap_dump_path = heap_dump_path
        self.next_sample_at = 0.0
        self.samples: list[str] = []
        self.static_lines: list[str] = []
        self._final_memory_lines: list[str] | None = None
        self._final_memory_commands: tuple[subprocess.CompletedProcess[str], subprocess.CompletedProcess[str]] | None = None
        self._heap_dump_result: str | None = None
        if enabled:
            self.static_lines = self._static_lines()

    def sample_if_due(self) -> None:
        if not self.enabled:
            return
        now = time.time()
        if now < self.next_sample_at:
            return
        self.sample(force=False)
        self.next_sample_at = now + self.interval_seconds

    def sample(self, *, force: bool) -> None:
        if not self.enabled:
            return
        sample = self._sample_process()
        if sample:
            if force or not self.samples or self.samples[-1] != sample:
                self.samples.append(sample)
                self.samples = self.samples[-8:]

    def summary_lines(self) -> list[str]:
        if not self.enabled:
            return []
        return [*self.static_lines, *self.samples, *self.final_memory_report()]

    def final_memory_report(self) -> list[str]:
        """Takes one explicit live-object snapshot after the bounded observation window."""
        if not self.enabled or not self.memory_audit:
            return []
        if self._final_memory_lines is not None:
            return self._final_memory_lines
        if not process_exists(self.pid):
            self._final_memory_lines = ["memory_audit=unavailable reason=process_exited"]
            return self._final_memory_lines
        jcmd = self.java_exe.with_name("jcmd.exe" if sys.platform == "win32" else "jcmd")
        histogram = run_jcmd([str(jcmd), str(self.pid), "GC.class_histogram"])
        native_memory = run_jcmd([str(jcmd), str(self.pid), "VM.native_memory", "summary"])
        self._final_memory_commands = (histogram, native_memory)
        self._final_memory_lines = [
            "memory_audit_class_histogram=" + compact_jcmd_output(histogram, 48_000),
            "memory_audit_native_summary=" + compact_jcmd_output(native_memory, 16_000),
        ]
        return self._final_memory_lines

    def memory_evidence_reason(self) -> str:
        if not self.enabled:
            return "runtimeAuditDisabled"
        if not self.memory_audit:
            return "memoryAuditDisabled"
        if self._final_memory_commands is None:
            return "finalMemoryEvidenceUnavailable"
        histogram, native_memory = self._final_memory_commands
        if histogram.returncode != 0:
            return f"classHistogramFailed:{histogram.returncode}"
        histogram_output = (histogram.stdout or "") + (histogram.stderr or "")
        if "#instances" not in histogram_output or "#bytes" not in histogram_output:
            return "classHistogramMalformed"
        if native_memory.returncode != 0:
            return f"nativeMemorySummaryFailed:{native_memory.returncode}"
        native_output = (native_memory.stdout or "") + (native_memory.stderr or "")
        if "Native Memory Tracking" not in native_output:
            return "nativeMemorySummaryMissingNmtHeader"
        if re.search(
            r"\bTotal:\s+reserved=[0-9]+(?:KB|MB|GB),\s+committed=[0-9]+(?:KB|MB|GB)",
            native_output,
        ) is None:
            return "nativeMemorySummaryMissingTotalCommitted"
        return ""

    def process_memory_evidence_reason(self) -> str:
        """Require at least one complete Windows process-memory sample for G1."""
        if not self.enabled:
            return "runtimeAuditDisabled"
        pattern = re.compile(
            r"memory\{workingSetMiB=(?P<working>[0-9]+), "
            r"privateMiB=(?P<private>[0-9]+), peakWorkingSetMiB=(?P<peak>[0-9]+)\}"
        )
        samples = [match.groupdict() for sample in self.samples if (match := pattern.search(sample))]
        if not samples:
            return "processMemorySampleUnavailable"
        for fields in samples:
            if int(fields["peak"]) < int(fields["working"]):
                return "processMemorySamplePeakBelowCurrent"
        return ""

    def class_histogram_output(self) -> str | None:
        if self._final_memory_commands is None:
            return None
        histogram, _ = self._final_memory_commands
        if histogram.returncode != 0:
            return None
        return (histogram.stdout or "") + (histogram.stderr or "")

    def write_memory_audit(self, output_path: Path | None) -> Path | None:
        """Persists raw JVM evidence outside the verbose smoke console output.

        The harness can emit thousands of Minecraft log lines, so console output is not a
        reliable evidence store.  This method deliberately records only bounded process
        samples plus the two terminal jcmd responses; it never retains renderer objects.
        """
        if not self.enabled or not self.memory_audit:
            return None
        self.final_memory_report()
        self.capture_heap_dump()
        target = output_path or Path(tempfile.gettempdir()) / f"mcvulkanrt-memory-audit-{self.pid}.txt"
        target = target.expanduser().resolve()
        target.parent.mkdir(parents=True, exist_ok=True)
        lines = [
            "MCVulkanRT memory audit",
            f"capturedUtc={time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())}",
            *self.static_lines,
            *self.samples,
            f"heapDump={self._heap_dump_result or 'not_requested'}",
            "--- GC.class_histogram ---",
        ]
        if self._final_memory_commands is None:
            lines.append("unavailable reason=process_exited_before_final_capture")
        else:
            histogram, native_memory = self._final_memory_commands
            lines.extend(raw_jcmd_output(histogram))
            lines.append("--- VM.native_memory summary ---")
            lines.extend(raw_jcmd_output(native_memory))
        temporary = target.with_name(f".{target.name}.{os.getpid()}.{uuid.uuid4().hex}.tmp")
        try:
            temporary.write_text("\n".join(lines) + "\n", encoding="utf-8", errors="replace")
            os.replace(temporary, target)
        finally:
            if temporary.exists():
                temporary.unlink()
        return target

    def capture_heap_dump(self) -> None:
        """Creates an explicit opt-in HPROF only while the observed JVM is alive.

        Histograms prove retained population but cannot prove a GC-root path. A
        heap dump is intentionally opt-in because it can be several GiB and
        pauses the client; it is reserved for ownership investigations.
        """
        if self.heap_dump_path is None or self._heap_dump_result is not None:
            return
        if not process_exists(self.pid):
            self._heap_dump_result = "unavailable reason=process_exited"
            return
        target = self.heap_dump_path.expanduser().resolve()
        if target.exists():
            self._heap_dump_result = f"failed reason=target_exists path={target}"
            return
        target.parent.mkdir(parents=True, exist_ok=True)
        jcmd = self.java_exe.with_name("jcmd.exe" if sys.platform == "win32" else "jcmd")
        completed = run_jcmd(
                [str(jcmd), str(self.pid), "GC.heap_dump", str(target)], timeout_seconds=180.0
        )
        if completed.returncode == 0 and target.is_file() and target.stat().st_size > 0:
            self._heap_dump_result = f"ready path={target} bytes={target.stat().st_size}"
            return
        self._heap_dump_result = "failed reason=" + compact_jcmd_output(completed, 2_000)

    def _static_lines(self) -> list[str]:
        return [
            f"launch_pid={self.pid}",
            f"launch_java={self.java_exe}",
            f"launch_command_sha256={sha256_text(' '.join(self.command))}",
            self._mod_jar_fingerprint(),
        ]

    def _mod_jar_fingerprint(self) -> str:
        mods_dir = self.game_dir / "mods"
        jars = sorted(mods_dir.glob("*.jar")) if mods_dir.is_dir() else []
        fragments: list[str] = []
        for jar in jars:
            identity = mod_jar_build_identity(jar)
            fragments.append(
                f"{jar.name}:path={jar.resolve()}:size={jar.stat().st_size}:sha256={sha256_file(jar)[:16]}:{identity}"
            )
        if not fragments:
            return "mod_jars=none"
        return "mod_jars=" + ";".join(fragments)

    def _sample_process(self) -> str:
        if sys.platform != "win32":
            return "process_sample=unavailable reason=non_windows"
        handle = open_process(self.pid, PROCESS_QUERY_LIMITED_INFORMATION | PROCESS_VM_READ)
        if not handle:
            return "process_sample=unavailable reason=open_process_failed"
        try:
            fragments = [
                f"pid={self.pid}",
                f"image={query_process_image_name(handle)}",
                memory_fragment(handle),
                modules_fragment(handle),
            ]
            if self.memory_audit:
                jcmd = self.java_exe.with_name("jcmd.exe" if sys.platform == "win32" else "jcmd")
                heap = run_jcmd([str(jcmd), str(self.pid), "GC.heap_info"])
                fragments.append("heap=" + compact_jcmd_output(heap, 2_000))
            return "process_sample{" + ", ".join(
                fragments
            ) + "}"
        finally:
            ctypes.windll.kernel32.CloseHandle(handle)


def mod_jar_build_identity(jar: Path) -> str:
    """Read the renderer build metadata from the same archive Fabric can load."""
    try:
        with zipfile.ZipFile(jar) as archive:
            raw = archive.read("mcvulkanrt-build.properties").decode("utf-8")
    except (KeyError, OSError, UnicodeDecodeError, zipfile.BadZipFile):
        return "buildIdentity=absent"
    values: dict[str, str] = {}
    for line in raw.splitlines():
        key, separator, value = line.partition("=")
        if separator:
            values[key.strip()] = value.strip()
    if not values:
        return "buildIdentity=malformed"
    return "buildIdentity=" + ",".join(
        f"{key}={values.get(key, 'unknown')}"
        for key in ("version", "revision", "epochMillis", "rendererApiVersion")
    )


@dataclass(frozen=True)
class G0CandidateEvidence:
    path: Path
    sha256: str
    mod_version: str
    revision: str
    epoch_millis: str
    renderer_api_version: str
    backend_service_registrations: int


def inspect_g0_candidate_jar(
        candidate: Path,
        expected_sha256: str,
        mods_dir: Path,
) -> G0CandidateEvidence:
    """Verifies the exact outer mod and nested public renderer runtime before launch."""
    candidate = candidate.expanduser().resolve()
    expected = expected_sha256.strip().lower()
    if not re.fullmatch(r"[0-9a-f]{64}", expected):
        fail("G0 candidate SHA-256 must contain exactly 64 hexadecimal characters")
    if not candidate.is_file():
        fail(f"G0 candidate JAR not found: {candidate}")
    if candidate.parent != mods_dir.resolve():
        fail(f"G0 candidate must be the deployed JAR under {mods_dir.resolve()}: {candidate}")
    actual = sha256_file(candidate)
    if actual != expected:
        fail(f"G0 candidate SHA-256 mismatch: expected={expected} actual={actual}")

    matching_mods: list[Path] = []
    for jar in sorted(mods_dir.glob("*.jar")):
        try:
            with zipfile.ZipFile(jar) as archive:
                metadata = json.loads(archive.read("fabric.mod.json").decode("utf-8"))
        except (KeyError, OSError, UnicodeDecodeError, json.JSONDecodeError, zipfile.BadZipFile):
            continue
        if metadata.get("id") == "mcvulkanrt":
            matching_mods.append(jar.resolve())
    if matching_mods != [candidate]:
        fail(f"G0 requires exactly one deployed mcvulkanrt mod JAR: found={matching_mods}")

    try:
        with zipfile.ZipFile(candidate) as archive:
            fabric_metadata = json.loads(archive.read("fabric.mod.json").decode("utf-8"))
            build_values = parse_properties(
                archive.read("mcvulkanrt-build.properties").decode("utf-8")
            )
            nested_names = set(archive.namelist())
            service_registrations: set[str] = set()
            for module in RENDERER_RUNTIME_MODULES:
                nested = f"META-INF/jars/{module}-{AUDITED_RENDERER_API_VERSION}.jar"
                if nested not in nested_names:
                    fail(f"G0 candidate is missing nested renderer artifact: {nested}")
                nested_bytes = archive.read(nested)
                with zipfile.ZipFile(io.BytesIO(nested_bytes)) as nested_archive:
                    try:
                        raw_service = nested_archive.read(PUBLIC_BACKEND_SERVICE).decode("utf-8")
                    except KeyError:
                        continue
                    for line in raw_service.splitlines():
                        provider = line.partition("#")[0].strip()
                        if provider:
                            service_registrations.add(provider)
    except (KeyError, OSError, UnicodeDecodeError, json.JSONDecodeError, zipfile.BadZipFile) as ex:
        fail(f"G0 candidate metadata is unreadable: {type(ex).__name__}:{ex}")

    if fabric_metadata.get("id") != "mcvulkanrt":
        fail("G0 candidate fabric.mod.json does not declare id=mcvulkanrt")
    required_identity = ("version", "revision", "epochMillis", "rendererApiVersion")
    missing = [key for key in required_identity if not build_values.get(key)]
    if missing:
        fail(f"G0 candidate build identity is incomplete: missing={','.join(missing)}")
    if build_values["revision"] == "unknown" or not build_values["epochMillis"].isdigit() \
            or int(build_values["epochMillis"]) <= 0:
        fail("G0 candidate build revision/epoch is invalid")
    if build_values["rendererApiVersion"] != AUDITED_RENDERER_API_VERSION:
        fail(
            "G0 candidate renderer API version mismatch: "
            f"expected={AUDITED_RENDERER_API_VERSION} actual={build_values['rendererApiVersion']}"
        )
    if not service_registrations:
        fail("G0 candidate contains no public RayTracingBackendProvider service registration")
    return G0CandidateEvidence(
        path=candidate,
        sha256=actual,
        mod_version=build_values["version"],
        revision=build_values["revision"],
        epoch_millis=build_values["epochMillis"],
        renderer_api_version=build_values["rendererApiVersion"],
        backend_service_registrations=len(service_registrations),
    )


def parse_properties(raw: str) -> dict[str, str]:
    values: dict[str, str] = {}
    for line in raw.splitlines():
        key, separator, value = line.partition("=")
        if separator:
            values[key.strip()] = value.strip()
    return values


G0_REFERENCE_PATTERN = re.compile(
    re.escape(G0_REFERENCE_MARKER)
    + r" verdict=(?P<verdict>PASS|FAIL), "
      r"build=version:(?P<version>[^/\s,]+)/revision:(?P<revision>[^/\s,]+)/"
      r"epochMillis:(?P<epoch>[0-9]+), apiVersion=(?P<api>[^\s,]+), "
      r"apiProbe=(?P<probe>[A-Z_]+), capabilities=known:(?P<known>[0-9]+)/"
      r"supported:(?P<supported>[0-9]+)/unsupported:(?P<unsupported>[0-9]+)/"
      r"unknown:(?P<unknown>[0-9]+)/supportedMask:0x(?P<supported_mask>[0-9a-f]+)/"
      r"unsupportedMask:0x(?P<unsupported_mask>[0-9a-f]+), "
      r"providerSpi=discovered:(?P<providers>[0-9]+)/"
      r"apiMajorCompatible:(?P<compatible>[0-9]+)/duplicateIds:(?P<duplicates>[0-9]+)/"
      r"invalidDescriptors:(?P<invalid>[0-9]+)/fingerprint:(?P<fingerprint>[0-9a-f]+), "
      r"providerBoundary=(?P<boundary>[A-Z_]+), failure=(?P<failure>[A-Z_]+)"
)


def g0_runtime_reference_reason(log_text: str, expected: G0CandidateEvidence | None) -> str:
    if expected is None:
        return "candidateEvidenceUnavailable"
    matches = list(G0_REFERENCE_PATTERN.finditer(log_text))
    if len(matches) != 1:
        return f"referenceMarkerCount:{len(matches)}"
    fields = matches[0].groupdict()
    if fields["verdict"] != "PASS" or fields["failure"] != "NONE":
        return f"referenceAuditFailed:{fields['failure']}"
    if fields["version"] != expected.mod_version or fields["revision"] != expected.revision \
            or fields["epoch"] != expected.epoch_millis:
        return "loadedBuildIdentityMismatch"
    if fields["api"] != expected.renderer_api_version or fields["probe"] != "PASSED":
        return f"rendererApiProbeMismatch:{fields['api']}:{fields['probe']}"
    known = int(fields["known"])
    supported = int(fields["supported"])
    unsupported = int(fields["unsupported"])
    unknown = int(fields["unknown"])
    if unknown != 0 or known <= 0 or supported + unsupported != known:
        return f"capabilityClassificationOpen:{supported}+{unsupported}+{unknown}/{known}"
    providers = int(fields["providers"])
    compatible = int(fields["compatible"])
    duplicates = int(fields["duplicates"])
    invalid = int(fields["invalid"])
    if providers < compatible or compatible <= 0 or duplicates != 0 or invalid != 0:
        return f"providerSpiInvalid:{providers}/{compatible}/{duplicates}/{invalid}"
    if fields["boundary"] != "PUBLIC_API_SPI_ONLY":
        return f"providerBoundaryInvalid:{fields['boundary']}"
    return ""


def world_entry_smoke_reason(log_text: str, username: str) -> str:
    """Require an actual managed singleplayer world, not merely a live client window.

    The integrated-server line proves that Quick Play selected a world save.  The
    matching login and join lines prove that the managed offline player completed
    the integrated-server handoff. These are vanilla/Fabric launch facts, so G0
    does not need to initialize or trust a G1+ renderer owner to prove world entry.
    """
    if "Starting integrated minecraft server" not in log_text:
        return "noIntegratedServerStart"
    escaped_username = re.escape(username)
    if not re.search(rf"\b{escaped_username}\[[^\r\n]*\] logged in with entity id \d+", log_text):
        return "noManagedPlayerLogin"
    if not re.search(rf"\b{escaped_username} joined the game\b", log_text):
        return "noManagedPlayerJoin"
    return ""


def uses_isolated_world_smoke_window(gate_stage: str, require_world_entry: bool) -> bool:
    """Make the requested duration describe useful in-world evidence, not JVM bootstrap."""
    return require_world_entry and gate_stage in ISOLATED_WORLD_WINDOW_STAGES


def initial_smoke_deadline(
    start_time: float,
    timeout_seconds: float,
    gate_stage: str,
    require_world_entry: bool,
) -> float:
    if uses_isolated_world_smoke_window(gate_stage, require_world_entry):
        return start_time + ISOLATED_WORLD_STARTUP_TIMEOUT_SECONDS
    return start_time + timeout_seconds


def g0_runtime_isolation_reason(log_text: str) -> str:
    if log_text.count(G0_RUNTIME_ISOLATION_MARKER) != 1:
        return "runtimeIsolationMarkerCountInvalid"
    leaked = [marker for marker in G0_FORBIDDEN_DOWNSTREAM_MARKERS if marker in log_text]
    if leaked:
        return "downstreamRuntimeInitialized:" + ",".join(leaked)
    future_leak = re.search(r"MCVulkanRT G([1-9][0-9]*)\b", log_text)
    if future_leak:
        return "downstreamRuntimeInitialized:MCVulkanRT G" + future_leak.group(1)
    return ""


def g1_runtime_isolation_reason(log_text: str) -> str:
    if log_text.count(G1_RUNTIME_ISOLATION_MARKER) != 1:
        return "runtimeIsolationMarkerCountInvalid"
    leaked = [marker for marker in G1_FORBIDDEN_DOWNSTREAM_MARKERS if marker in log_text]
    if leaked:
        return "downstreamRuntimeInitialized:" + ",".join(leaked)
    future_leak = re.search(r"MCVulkanRT G([2-9][0-9]*)\b", log_text)
    if future_leak:
        return "downstreamRuntimeInitialized:MCVulkanRT G" + future_leak.group(1)
    return ""


def g3_registry_smoke_reason(log_text: str) -> str:
    """Validate the terminal G3 registry snapshot, not merely its install marker."""
    lines = [line for line in log_text.splitlines() if "MCVulkanRT G3 authority registry" in line]
    if not lines:
        return "registryMarkerMissing"
    line = lines[-1]
    if "verdict=PASS" not in line:
        return "registryVerdictNotPass"
    required_zero = (
        r"pending=0/0/0",
        r"retiring=0",
        r"tombstones=0",
        r"reclamation=tokens:[0-9]+/records:[0-9]+/debt:0/peak:[0-9]+",
        r"stale=0",
        r"invalid=0",
        r"wrongThread=0",
        r"capacityRejected=0",
        r"reconcileFailures=0",
        r"beOwnerWait=attempts:[0-9]+/recovered:[0-9]+/expired:0/maxDeferrals:[0-9]+",
        r"firstFailure=NONE",
    )
    for pattern in required_zero:
        if re.search(pattern, line) is None:
            return "registryTerminalInvariantMissing:" + pattern
    for field in ("p95ReconcileNanos", "maxReconcileNanos", "secondMaxReconcileNanos"):
        match = re.search(rf"{field}=([0-9]+)", line)
        if match is None:
            return "registryLatencyMissing:" + field
    return ""


def g3_runtime_isolation_reason(log_text: str) -> str:
    if log_text.count(G3_RUNTIME_ISOLATION_MARKER) != 1:
        return "g3RuntimeIsolationMarkerCount:" + str(log_text.count(G3_RUNTIME_ISOLATION_MARKER))
    leaked = [marker for marker in G3_FORBIDDEN_DOWNSTREAM_MARKERS if marker in log_text]
    if leaked:
        return "g3ForbiddenDownstreamMarker:" + leaked[0]
    return ""


def g4_runtime_isolation_reason(log_text: str) -> str:
    if log_text.count(G4_RUNTIME_ISOLATION_MARKER) != 1:
        return "g4RuntimeIsolationMarkerCount:" + str(log_text.count(G4_RUNTIME_ISOLATION_MARKER))
    leaked = [marker for marker in G4_FORBIDDEN_DOWNSTREAM_MARKERS if marker in log_text]
    if leaked:
        return "g4ForbiddenDownstreamMarker:" + leaked[0]
    return ""


def g5_runtime_isolation_reason(log_text: str) -> str:
    if log_text.count(G5_RUNTIME_ISOLATION_MARKER) != 1:
        return "g5RuntimeIsolationMarkerCount:" + str(log_text.count(G5_RUNTIME_ISOLATION_MARKER))
    leaked = [marker for marker in G5_FORBIDDEN_DOWNSTREAM_MARKERS if marker in log_text]
    if leaked:
        return "g5ForbiddenDownstreamMarker:" + leaked[0]
    return ""


def g6_runtime_isolation_reason(log_text: str) -> str:
    if log_text.count(G6_RUNTIME_ISOLATION_MARKER) != 1:
        return "g6RuntimeIsolationMarkerCount:" + str(log_text.count(G6_RUNTIME_ISOLATION_MARKER))
    leaked = [marker for marker in G6_FORBIDDEN_DOWNSTREAM_MARKERS if marker in log_text]
    if leaked:
        return "g6ForbiddenDownstreamMarker:" + leaked[0]
    return ""


def g7_runtime_isolation_reason(log_text: str) -> str:
    if log_text.count(G7_RUNTIME_ISOLATION_MARKER) != 1:
        return "g7RuntimeIsolationMarkerCount:" + str(log_text.count(G7_RUNTIME_ISOLATION_MARKER))
    leaked = [marker for marker in G7_FORBIDDEN_DOWNSTREAM_MARKERS if marker in log_text]
    if leaked:
        return "g7ForbiddenDownstreamMarker:" + leaked[0]
    return ""


G6_SEMANTIC_PATTERN = re.compile(
    re.escape(G6_SEMANTIC_EXPRESSIBILITY_MARKER)
    + r" installed: scopeVerdict=(?P<scope>PASS|FAIL), "
      r"replacementReady=(?P<ready>true|false), apiVersion=(?P<api>[^\s,]+), "
      r"apiProbe=(?P<probe>[A-Z_]+), "
      r"apiCapabilities=supported:0x(?P<api_supported>[0-9a-f]+)/"
      r"unsupported:0x(?P<api_unsupported>[0-9a-f]+)/unknown:0x(?P<api_unknown>[0-9a-f]+), "
      r"snapshotCapabilityMask=(?P<snapshot>[0-9a-f]+), "
      r"features=(?P<features>[0-9]+), classified=(?P<classified>[0-9]+), "
      r"supported=(?P<supported>[0-9]+), blocked=(?P<blocked>[0-9]+), "
      r"unknown=(?P<unknown>[0-9]+), missing=(?P<missing>[0-9]+), "
      r"duplicate=(?P<duplicate>[0-9]+), "
      r"blockedBy=api:(?P<blocked_api>[0-9]+)/input:(?P<blocked_input>[0-9]+)/"
      r"owner:(?P<blocked_owner>[0-9]+), highCostFeatures=(?P<high_cost>[0-9]+), "
      r"debtFeatures=(?P<debt_features>[0-9]+), debtOccurrences=(?P<debt>[0-9]+), "
      r"fingerprint=(?P<fingerprint>[0-9a-f]+)"
)
G6_BLOCKER_PATTERN = re.compile(
    re.escape(G6_SEMANTIC_EXPRESSIBILITY_MARKER)
    + r" blocker: reason=(?P<reason>[A-Z_]+), features=(?P<features>[0-9]+)"
)
G6_DEBT_PATTERN = re.compile(
    re.escape(G6_SEMANTIC_EXPRESSIBILITY_MARKER)
    + r" performanceDebt: debt=(?P<debt>[A-Z_]+), features=(?P<features>[0-9]+)"
)


def g6_semantic_smoke_reason(log_text: str) -> str:
    """Validate the closed G6 table and both aggregate ledgers from the loaded candidate."""
    matches = list(G6_SEMANTIC_PATTERN.finditer(log_text))
    if len(matches) != 1:
        return f"semanticReportCount:{len(matches)}"
    fields = matches[0].groupdict()
    if fields["scope"] != "PASS" or fields["ready"] != "false":
        return f"semanticVerdictInvalid:{fields['scope']}/{fields['ready']}"
    if fields["api"] != AUDITED_RENDERER_API_VERSION or fields["probe"] != "PASSED":
        return f"semanticApiProbeMismatch:{fields['api']}/{fields['probe']}"
    if int(fields["api_unknown"], 16) != 0:
        return "semanticApiCapabilityUnknown"

    counts = {name: int(fields[name]) for name in (
        "features", "classified", "supported", "blocked", "unknown", "missing",
        "duplicate", "blocked_api", "blocked_input", "blocked_owner", "debt_features", "debt",
    )}
    if (counts["features"] != G6_EXPECTED_FEATURES
            or counts["supported"] != G6_EXPECTED_SUPPORTED
            or counts["blocked"] != G6_EXPECTED_BLOCKED):
        return ("semanticAuditedCountsMismatch:"
                f"{counts['features']}/{counts['supported']}/{counts['blocked']}")
    if (counts["classified"] != counts["features"]
            or counts["supported"] + counts["blocked"] != counts["features"]
            or counts["unknown"] != 0 or counts["missing"] != 0 or counts["duplicate"] != 0):
        return "semanticClassificationOpen"
    if (counts["blocked_api"] != 0 or counts["blocked_owner"] != 0
            or counts["blocked_input"] != counts["blocked"]):
        return "semanticBlockerAttributionInvalid"
    if counts["debt_features"] <= 0 or counts["debt"] <= 0:
        return "semanticPerformanceDebtMissing"
    if fields["fingerprint"] != G6_EXPECTED_FINGERPRINT:
        return "semanticFingerprintMismatch:" + fields["fingerprint"]

    blockers = list(G6_BLOCKER_PATTERN.finditer(log_text))
    if any(not match.group("reason").startswith("INPUT_") for match in blockers):
        return "semanticNonInputBlockerReported"
    blocker_features = sum(int(match.group("features")) for match in blockers)
    if blocker_features != counts["blocked"]:
        return f"semanticBlockerAggregateMismatch:{blocker_features}/{counts['blocked']}"

    debts = list(G6_DEBT_PATTERN.finditer(log_text))
    debt_occurrences = sum(int(match.group("features")) for match in debts)
    if debt_occurrences != counts["debt"]:
        return f"semanticDebtAggregateMismatch:{debt_occurrences}/{counts['debt']}"
    return ""


def g7_asset_compilation_smoke_reason(log_text: str) -> str:
    """Require one real G7 host compilation run with every owner debt closed at shutdown."""
    installed = [
        line for line in log_text.splitlines()
        if G7_HOST_ASSET_COMPILATION_MARKER in line and " installed:" in line
    ]
    if len(installed) != 1:
        return f"assetCompilationInstallCount:{len(installed)}"
    samples = [
        line for line in log_text.splitlines()
        if G7_HOST_ASSET_COMPILATION_MARKER in line
        and any(phase in line for phase in (" first-completion:", " periodic:", " client-stopping:"))
    ]
    if not samples:
        return "assetCompilationSampleMissing"
    sample = next((line for line in reversed(samples) if " client-stopping:" in line), samples[-1])
    if "verdict=PASS" not in sample:
        return "assetCompilationVerdictNotPass"

    def require(pattern: str, label: str) -> tuple[int, ...] | None:
        match = re.search(pattern, sample)
        if match is None:
            raise ValueError(label)
        return tuple(int(value) for value in match.groups())

    try:
        captures = require(
            r"captures=attempts:(\d+)/captured:(\d+)/notReady:(\d+)/backpressure:(\d+)/failures:(\d+)",
            "captures",
        )
        submissions = require(
            r"submissions=accepted:(\d+)/coalesced:(\d+)/backpressure:(\d+)",
            "submissions",
        )
        completions = require(r"completions=(\d+), resultsClosed=(\d+)", "completions")
        compiler = require(
            r"compiler=started:(\d+)/built:(\d+)/empty:(\d+)/stale:(\d+)/blocked:(\d+)/backpressure:(\d+)/failures:(\d+)",
            "compiler",
        )
        result_debt = require(
            r"resultDebt=leases:(\d+)/peak:\d+/bytes:(\d+)/peakBytes:\d+/capacity:\d+",
            "resultDebt",
        )
        for name in ("readyDebt", "deferredDebt", "awaitingAuthorityDebt", "blockedDebt"):
            if re.search(rf"{name}=0/", sample) is None:
                return name + "NotClosed"
    except ValueError as error:
        return "malformedAssetCompilationSample:" + str(error)

    if captures[1] <= 0 or submissions[0] <= 0 or completions[0] <= 0 or compiler[0] <= 0:
        return "assetCompilationDidNotProcessWork"
    if captures[4] != 0 or compiler[6] != 0:
        return "assetCompilationFailureCountNonZero"
    if result_debt != (0, 0):
        return "assetCompilationResultDebtNonZero"
    if compiler[0] < compiler[1] + compiler[2] + compiler[3] + compiler[4] + compiler[6]:
        return "assetCompilationWorkerLedgerUnderCounted"
    return ""


def g4_content_dependency_smoke_reason(log_text: str) -> str:
    """Validate the final G4 tracker snapshot, including every ordered-debt owner."""
    lines = [line for line in log_text.splitlines()
             if "MCVulkanRT G4 content dependency tracker" in line]
    if not lines:
        return "contentDependencyMarkerMissing"
    line = lines[-1]
    if "verdict=PASS" not in line:
        return "contentDependencyVerdictNotPass"
    required_zero = (
        r"invalid=0/missingFrontier:0/invalidPacketTicket:0",
        r"membershipRelease=checks:[0-9]+/frontiers:[0-9]+/tickets:[0-9]+/sectionLights:[0-9]+/failures:0",
        r"pendingTotal=0/peak:[0-9]+",
        r"contentQueue=0/peak:[0-9]+",
        r"stagedSectionLights=0/peak:[0-9]+",
        r"frontiers=0/peak:[0-9]+/perChunkPeak:[0-9]+",
        r"tickets=0/peak:[0-9]+",
    )
    for pattern in required_zero:
        if re.search(pattern, line) is None:
            return "contentDependencyTerminalInvariantMissing:" + pattern
    return ""


def g5_snapshot_smoke_reason(log_text: str) -> str:
    """Require a completed real-world G4-ready -> G5-capture -> close transaction."""
    factory_lines = [line for line in log_text.splitlines()
                     if "MCVulkanRT G5 immutable snapshot factory" in line
                     and " target-reached:" in line]
    if not factory_lines:
        return "snapshotFactoryTargetEvidenceMissing"
    # The factory is quiescent after the isolated auditor reaches its target, but a later
    # periodic or client-stopping report may still be emitted. Select the explicit completion
    # edge instead of letting a valid shutdown line overwrite the completed transaction.
    factory = factory_lines[-1]
    if "verdict=PASS" not in factory:
        return "snapshotFactoryVerdictNotPass"
    for pattern in (
        r"attempts=([1-9][0-9]*)",
        r"captured=([1-9][0-9]*)",
        r"notReady=0",
        r"backpressure=0",
        r"stale=0",
        r"invalidSource=0",
        r"sourceFailures=0",
        r"wrongThread=0",
        r"closedAttempts=0",
        r"releaseFailures=0",
        r"leases=0/peak:[1-9][0-9]*",
        r"latencySamples=([1-9][0-9]*)",
        r"p95UpperBoundNanos=[0-9]+",
        r"maxNanos=[0-9]+",
        r"secondMaxNanos=[0-9]+",
    ):
        if re.search(pattern, factory) is None:
            return "snapshotFactoryInvariantMissing:" + pattern

    audit_lines = [line for line in log_text.splitlines()
                   if "MCVulkanRT G5 live snapshot audit" in line
                   and " installed:" not in line]
    if not audit_lines:
        return "liveSnapshotAuditTerminalEvidenceMissing"
    audit = audit_lines[-1]
    if "verdict=PASS" not in audit:
        return "liveSnapshotAuditVerdictNotPass"
    target = re.search(r"target=([0-9]+)/([0-9]+)", audit)
    capture = re.search(
        r"capture=attempts:([0-9]+)/captured:([0-9]+)/notReady:([0-9]+)/"
        r"backpressure:([0-9]+)/stale:([0-9]+)",
        audit,
    )
    if target is None or int(target.group(1)) == 0 or target.group(1) != target.group(2):
        return "liveSnapshotAuditTargetNotReached"
    if (capture is None or capture.group(1) != target.group(1)
            or capture.group(2) != target.group(1)
            or capture.groups()[2:] != ("0", "0", "0")):
        return "liveSnapshotAuditCaptureConservationFailed"
    factory_attempts = re.search(r"attempts=([0-9]+)", factory)
    factory_captured = re.search(r"captured=([0-9]+)", factory)
    factory_released = re.search(r"releases=([0-9]+)", factory)
    factory_latency = re.search(
        r"latencySamples=([0-9]+), p95UpperBoundNanos=([0-9]+), "
        r"maxNanos=([0-9]+), secondMaxNanos=([0-9]+)",
        factory,
    )
    audit_latency = re.search(
        r"factoryLatency=samples:([0-9]+)/p95UpperBoundNanos:([0-9]+)/"
        r"maxNanos:([0-9]+)/secondMaxNanos:([0-9]+)",
        audit,
    )
    if (factory_attempts is None or factory_captured is None or factory_released is None
            or factory_latency is None or audit_latency is None):
        return "snapshotFactoryFinalLatencyEvidenceMissing"
    if (factory_attempts.group(1) != target.group(1)
            or factory_captured.group(1) != target.group(1)
            or factory_released.group(1) != target.group(1)
            or factory_latency.group(1) != target.group(1)
            or factory_latency.groups() != audit_latency.groups()):
        return "snapshotFactoryFinalConservationFailed"
    for pattern in (
        r"failures=invalid:0/source:0/wrongThread:0/closed:0",
        r"leases=active:0/released:([1-9][0-9]*)/releaseFailures:0",
        r"closedCleanly=true",
    ):
        if re.search(pattern, audit) is None:
            return "liveSnapshotAuditInvariantMissing:" + pattern
    return ""


def g3_retained_heap_reason(histogram_output: str | None) -> str:
    if not histogram_output:
        return "classHistogramMissing"
    for fragment in G3_FORBIDDEN_RETAINED_TYPE_FRAGMENTS:
        if fragment in histogram_output:
            return "g3ForbiddenRetainedType:" + fragment
    retained = 0
    for line in histogram_output.splitlines():
        match = re.match(r"\s*\d+:\s+\d+\s+(\d+)\s+(.+)$", line)
        if match and "top.ceroxe.mcvulkanrt" in match.group(2):
            retained += int(match.group(1))
    if retained > G3_MAX_RETAINED_HEAP_BYTES:
        return f"g3RetainedHeapBytes:{retained}>{G3_MAX_RETAINED_HEAP_BYTES}"
    return ""


def g4_retained_heap_reason(histogram_output: str | None) -> str:
    if not histogram_output:
        return "classHistogramMissing"
    for fragment in G4_FORBIDDEN_RETAINED_TYPE_FRAGMENTS:
        if fragment in histogram_output:
            return "g4ForbiddenRetainedType:" + fragment
    retained = 0
    for line in histogram_output.splitlines():
        match = re.match(r"\s*\d+:\s+\d+\s+(\d+)\s+(.+)$", line)
        if match and "top.ceroxe.mcvulkanrt" in match.group(2):
            retained += int(match.group(1))
    if retained > G4_MAX_RETAINED_HEAP_BYTES:
        return f"g4RetainedHeapBytes:{retained}>{G4_MAX_RETAINED_HEAP_BYTES}"
    return ""


def g5_retained_heap_reason(histogram_output: str | None) -> str:
    if not histogram_output:
        return "classHistogramMissing"
    for fragment in G5_FORBIDDEN_RETAINED_TYPE_FRAGMENTS:
        if fragment in histogram_output:
            return "g5ForbiddenRetainedType:" + fragment
    retained = 0
    for line in histogram_output.splitlines():
        match = re.match(r"\s*\d+:\s+\d+\s+(\d+)\s+(.+)$", line)
        if match and "top.ceroxe.mcvulkanrt" in match.group(2):
            retained += int(match.group(1))
    if retained > G5_MAX_RETAINED_HEAP_BYTES:
        return f"g5RetainedHeapBytes:{retained}>{G5_MAX_RETAINED_HEAP_BYTES}"
    return ""


def g6_retained_heap_reason(histogram_output: str | None) -> str:
    if not histogram_output:
        return "classHistogramMissing"
    for fragment in G6_FORBIDDEN_RETAINED_TYPE_FRAGMENTS:
        if fragment in histogram_output:
            return "g6ForbiddenRetainedType:" + fragment
    retained = 0
    for line in histogram_output.splitlines():
        match = re.match(r"\s*\d+:\s+\d+\s+(\d+)\s+(.+)$", line)
        if match and "top.ceroxe.mcvulkanrt" in match.group(2):
            retained += int(match.group(1))
    if retained > G6_MAX_RETAINED_HEAP_BYTES:
        return f"g6RetainedHeapBytes:{retained}>{G6_MAX_RETAINED_HEAP_BYTES}"
    return ""


def g7_retained_heap_reason(histogram_output: str | None) -> str:
    if not histogram_output:
        return "classHistogramMissing"
    for fragment in G7_FORBIDDEN_RETAINED_TYPE_FRAGMENTS:
        if fragment in histogram_output:
            return "g7ForbiddenRetainedType:" + fragment
    retained = 0
    for line in histogram_output.splitlines():
        match = re.match(r"\s*\d+:\s+\d+\s+(\d+)\s+(.+)$", line)
        if match and "top.ceroxe.mcvulkanrt" in match.group(2):
            retained += int(match.group(1))
    if retained > G7_MAX_RETAINED_HEAP_BYTES:
        return f"g7RetainedHeapBytes:{retained}>{G7_MAX_RETAINED_HEAP_BYTES}"
    return ""


def g0_retained_heap_reason(histogram_output: str | None) -> str:
    if histogram_output is None:
        return "classHistogramUnavailable"
    retained_bytes = 0
    for line in histogram_output.splitlines():
        match = re.match(r"^\s*\d+:\s+(\d+)\s+(\d+)\s+(\S+)", line)
        if match is None:
            continue
        class_name = match.group(3)
        if not re.match(r"^\[*L?top\.ceroxe\.mcvulkanrt\.", class_name):
            continue
        forbidden = next(
            (fragment for fragment in G0_FORBIDDEN_RETAINED_TYPE_FRAGMENTS if fragment in class_name),
            "",
        )
        if forbidden:
            return "downstreamRetainedType:" + forbidden
        retained_bytes += int(match.group(2))
    if retained_bytes > G0_MAX_RETAINED_HEAP_BYTES:
        return f"mcvulkanrtRetainedHeapBytes:{retained_bytes}>{G0_MAX_RETAINED_HEAP_BYTES}"
    return ""


def g1_retained_heap_reason(histogram_output: str | None) -> str:
    if histogram_output is None:
        return "classHistogramUnavailable"
    retained_bytes = 0
    for line in histogram_output.splitlines():
        match = re.match(r"^\s*\d+:\s+(\d+)\s+(\d+)\s+(\S+)", line)
        if match is None:
            continue
        class_name = match.group(3)
        if not re.match(r"^\[*L?top\.ceroxe\.mcvulkanrt\.", class_name):
            continue
        forbidden = next(
            (fragment for fragment in G1_FORBIDDEN_RETAINED_TYPE_FRAGMENTS if fragment in class_name),
            "",
        )
        if forbidden:
            return "downstreamRetainedType:" + forbidden
        retained_bytes += int(match.group(2))
    if retained_bytes > G1_MAX_RETAINED_HEAP_BYTES:
        return f"mcvulkanrtRetainedHeapBytes:{retained_bytes}>{G1_MAX_RETAINED_HEAP_BYTES}"
    return ""


def capture_first_reference_retained_heap_reason(
    histogram_output: str | None,
    max_retained_heap_bytes: int = CAPTURE_FIRST_REFERENCE_MAX_RETAINED_HEAP_BYTES,
) -> str:
    """Accepts bounded G0 capture IR while retaining G0's downstream-owner prohibition."""
    if histogram_output is None:
        return "classHistogramUnavailable"
    retained_bytes = 0
    for line in histogram_output.splitlines():
        match = re.match(r"^\s*\d+:\s+(\d+)\s+(\d+)\s+(\S+)", line)
        if match is None:
            continue
        class_name = match.group(3)
        if not re.match(r"^\[*L?top\.ceroxe\.mcvulkanrt\.", class_name):
            continue
        forbidden = next(
            (fragment for fragment in G0_FORBIDDEN_RETAINED_TYPE_FRAGMENTS if fragment in class_name),
            "",
        )
        if forbidden:
            return "downstreamRetainedType:" + forbidden
        retained_bytes += int(match.group(2))
    if retained_bytes > max_retained_heap_bytes:
        return (
            "captureFirstRetainedHeapBytes:"
            f"{retained_bytes}>{max_retained_heap_bytes}"
        )
    return ""


def render_distance_for_stage(stage: str) -> int:
    # Capture-first gates must share one world workload.  Increasing view distance
    # at G3 would measure vanilla lighting/chunk-map expansion instead of the
    # newly enabled owner, making cumulative performance comparisons invalid.
    if stage in CAPTURE_FIRST_REFERENCE_STAGES or stage in {"g5", "g6"}:
        return G0_RENDER_DISTANCE_CHUNKS
    if stage in {"g3", "g4", "g5", "g6", "g7", "g10", "g11-environment", "production"}:
        return REQUIRED_RT_RENDER_DISTANCE_CHUNKS
    raise ValueError(f"unsupported smoke gate stage: {stage}")

def open_process(pid: int, access: int) -> int:
    configure_windows_api()
    return ctypes.windll.kernel32.OpenProcess(access, False, pid)


def query_process_image_name(handle: int) -> str:
    configure_windows_api()
    size = ctypes.wintypes.DWORD(MAX_PATH_CHARS)
    buffer = ctypes.create_unicode_buffer(size.value)
    ok = ctypes.windll.kernel32.QueryFullProcessImageNameW(handle, 0, buffer, ctypes.byref(size))
    if not ok:
        return "unavailable"
    return buffer.value


def memory_fragment(handle: int) -> str:
    configure_windows_api()
    counters = PROCESS_MEMORY_COUNTERS_EX()
    counters.cb = ctypes.sizeof(counters)
    psapi = ctypes.windll.psapi
    ok = psapi.GetProcessMemoryInfo(handle, ctypes.byref(counters), counters.cb)
    if not ok:
        return "memory=unavailable"
    return "memory{workingSetMiB=" + str(mib(counters.WorkingSetSize)) \
            + ", privateMiB=" + str(mib(counters.PrivateUsage)) \
            + ", peakWorkingSetMiB=" + str(mib(counters.PeakWorkingSetSize)) + "}"


def modules_fragment(handle: int) -> str:
    configure_windows_api()
    module_handles = (HMODULE * 2048)()
    needed = ctypes.wintypes.DWORD(0)
    psapi = ctypes.windll.psapi
    ok = psapi.EnumProcessModulesEx(
        handle,
        module_handles,
        ctypes.sizeof(module_handles),
        ctypes.byref(needed),
        LIST_MODULES_ALL,
    )
    if not ok:
        return "modules=unavailable"

    module_count = min(needed.value // ctypes.sizeof(ctypes.c_void_p), len(module_handles))
    names: list[str] = []
    for index in range(module_count):
        module = module_handles[index]
        if not module:
            continue
        path_buffer = ctypes.create_unicode_buffer(MAX_PATH_CHARS)
        length = psapi.GetModuleFileNameExW(handle, module, path_buffer, MAX_PATH_CHARS)
        if length <= 0:
            continue
        name = Path(path_buffer.value).name.lower()
        if interesting_module_name(name):
            names.append(name)

    unique_names = sorted(set(names))
    if len(unique_names) > 24:
        unique_names = unique_names[:24] + [f"...+{len(unique_names) - 24}"]
    return "modules{" + ",".join(unique_names) + "}"


def configure_windows_api() -> None:
    global WINDOWS_API_CONFIGURED
    if WINDOWS_API_CONFIGURED or sys.platform != "win32":
        return

    kernel32 = ctypes.windll.kernel32
    kernel32.OpenProcess.argtypes = [
        ctypes.wintypes.DWORD,
        ctypes.wintypes.BOOL,
        ctypes.wintypes.DWORD,
    ]
    kernel32.OpenProcess.restype = ctypes.wintypes.HANDLE
    kernel32.CloseHandle.argtypes = [ctypes.wintypes.HANDLE]
    kernel32.CloseHandle.restype = ctypes.wintypes.BOOL
    kernel32.QueryFullProcessImageNameW.argtypes = [
        ctypes.wintypes.HANDLE,
        ctypes.wintypes.DWORD,
        ctypes.wintypes.LPWSTR,
        ctypes.POINTER(ctypes.wintypes.DWORD),
    ]
    kernel32.QueryFullProcessImageNameW.restype = ctypes.wintypes.BOOL

    psapi = ctypes.windll.psapi
    psapi.GetProcessMemoryInfo.argtypes = [
        ctypes.wintypes.HANDLE,
        ctypes.POINTER(PROCESS_MEMORY_COUNTERS_EX),
        ctypes.wintypes.DWORD,
    ]
    psapi.GetProcessMemoryInfo.restype = ctypes.wintypes.BOOL
    psapi.EnumProcessModulesEx.argtypes = [
        ctypes.wintypes.HANDLE,
        ctypes.POINTER(HMODULE),
        ctypes.wintypes.DWORD,
        ctypes.POINTER(ctypes.wintypes.DWORD),
        ctypes.wintypes.DWORD,
    ]
    psapi.EnumProcessModulesEx.restype = ctypes.wintypes.BOOL
    psapi.GetModuleFileNameExW.argtypes = [
        ctypes.wintypes.HANDLE,
        HMODULE,
        ctypes.wintypes.LPWSTR,
        ctypes.wintypes.DWORD,
    ]
    psapi.GetModuleFileNameExW.restype = ctypes.wintypes.DWORD
    WINDOWS_API_CONFIGURED = True


def interesting_module_name(name: str) -> bool:
    return (
        name.startswith("java")
        or name.startswith("jvm")
        or name.startswith("lwjgl")
        or name.startswith("vulkan")
        or name.startswith("nv")
        or name in {"opengl32.dll", "glfw.dll"}
    )


def mib(bytes_count: int) -> int:
    return int(bytes_count // (1024 * 1024))


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def sha256_text(value: str) -> str:
    return hashlib.sha256(value.encode("utf-8", errors="replace")).hexdigest()[:16]


def positive_int_argument(value: str, name: str) -> int:
    try:
        parsed = int(value)
    except ValueError as ex:
        fail(f"{name} must be a positive integer: {value}")
        raise AssertionError("unreachable") from ex
    if parsed <= 0:
        fail(f"{name} must be a positive integer: {value}")
    return parsed


def required_high_fps_smoke_limit(
    require_sustained_visual_stability: bool,
    sustained_min_current_fps: float,
) -> int:
    if (not require_sustained_visual_stability
            or sustained_min_current_fps < PRODUCTION_SUSTAINED_MIN_FPS):
        return 0
    return max(PRODUCTION_BENCHMARK_MAX_FPS, math.ceil(sustained_min_current_fps))


def dynamic_view_capture_count(args: argparse.Namespace) -> int:
    # A performance recording must not silently become a multi-frame readback
    # workload merely because the camera moves. One explicit sample still gates
    # the final visual output; callers that test temporal stability can request
    # a larger sequence through --smoke-screenshot-capture-count.
    return args.smoke_screenshot_capture_count


def requires_runtime_dispatch_evidence(args: argparse.Namespace) -> bool:
    """Keep a shared-image acceptance claim tied to an RT dispatch from this run."""
    return (
        args.require_runtime_dispatch
        or args.require_world_tlas_dispatch
        or args.require_gpu_shared_presentation
    )


def requires_opengl_external_interop_evidence(args: argparse.Namespace) -> bool:
    """Only an explicit OpenGL interop request needs GL extension evidence.

    The production Vulkan backend now copies a completed RT image into
    Minecraft's Vulkan command encoder on the same logical device, so it does
    not create or import any OpenGL external-memory handles.
    """
    return args.require_opengl_external_interop


def expected_markers_for_stage(stage: str) -> tuple[str, ...]:
    """Return only the evidence owned by the requested cumulative gate.

    G10 deliberately stops at the public lease/presentation boundary. Native
    BLAS/TLAS/runtime-dispatch and final replacement markers belong to the G12
    production gate and must never be silently imposed on an earlier stage.
    """
    if stage == "g0":
        return CAPTURE_FIRST_G0_EXPECTED_MARKERS
    if stage == "g1":
        return CAPTURE_FIRST_G1_EXPECTED_MARKERS
    if stage == "g2":
        return CAPTURE_FIRST_G2_EXPECTED_MARKERS
    if stage == "g3":
        return CAPTURE_FIRST_G3_EXPECTED_MARKERS
    if stage == "g4":
        return CAPTURE_FIRST_G4_EXPECTED_MARKERS
    if stage == "g5":
        return CAPTURE_FIRST_G5_EXPECTED_MARKERS
    if stage == "g6":
        return G6_EXPECTED_MARKERS
    if stage == "g7":
        return G7_EXPECTED_MARKERS
    if stage == "g10":
        return G10_EXPECTED_MARKERS
    if stage == "g11-environment":
        return G11_ENVIRONMENT_EXPECTED_MARKERS
    if stage == "production":
        return PRODUCTION_EXPECTED_MARKERS
    raise ValueError(f"unsupported smoke gate stage: {stage}")


def requires_takeover_evidence(stage: str) -> bool:
    """Keep final visual cutover evidence owned by the G12 production gate."""
    if stage not in {"g0", "g1", "g2", "g3", "g4", "g5", "g6", "g7", "g10", "g11-environment", "production"}:
        raise ValueError(f"unsupported smoke gate stage: {stage}")
    return stage == "production"


def requires_nvidia_device_evidence(stage: str, override: bool | None) -> bool:
    """Default the Provider device identity gate to production, while preserving explicit overrides."""
    if stage not in {"g0", "g1", "g2", "g3", "g4", "g5", "g6", "g7", "g10", "g11-environment", "production"}:
        raise ValueError(f"unsupported smoke gate stage: {stage}")
    return stage == "production" if override is None else override


def capture_first_runtime_gate_stage(stage: str) -> str | None:
    """Maps public capture-first stages onto the only matching Minecraft owner profile.

    G0-G4 deliberately retain ``REFERENCE_ONLY``. The feature properties below enable capture,
    compilation, and translation without starting the abandoned authority/registry chain. G5 is
    the first stage that needs the historical snapshot owner solely because it owns the Provider
    lifecycle and Vulkan submission lane.
    """
    if stage in CAPTURE_FIRST_REFERENCE_STAGES:
        return "g0"
    if stage in {"g5", "g6"}:
        return stage
    return None


def capture_first_jvm_properties(stage: str) -> tuple[str, ...]:
    """Returns the monotonic feature prefix for one capture-first smoke stage."""
    if stage not in CAPTURE_FIRST_STAGES:
        return ()
    properties: list[str] = []
    if stage in {"g1", "g2", "g3", "g4", "g5", "g6"}:
        properties.append("-Dmcvulkanrt.captureFirst.imageOracle=true")
    if stage in {"g2", "g3", "g4", "g5", "g6"}:
        properties.append("-Dmcvulkanrt.captureFirst.sceneCompiler=true")
    if stage in {"g3", "g4", "g5", "g6"}:
        properties.append("-Dmcvulkanrt.captureFirst.dynamicScene=true")
    if stage in {"g4", "g5", "g6"}:
        properties.append("-Dmcvulkanrt.captureFirst.apiTranslation=true")
    if stage in {"g5", "g6"}:
        properties.append("-Dmcvulkanrt.captureFirst.provider=true")
    return tuple(properties)


def capture_first_smoke_reason(log_text: str, stage: str) -> str:
    """Checks the terminal evidence of the active capture-first prefix.

    Prefix markers alone are insufficient: a hook can be installed while every publication is
    rejected. Each stage therefore checks the latest state-bearing line and fails closed on any
    blocked publication, non-zero rejection counter, or missing completion/lease evidence.
    """
    if stage not in CAPTURE_FIRST_STAGES:
        return ""
    frame_lines = [line for line in log_text.splitlines() if CAPTURE_FIRST_FRAME_MARKER in line]
    if not frame_lines:
        return "captureFirstFrameEvidenceMissing"
    latest_frame = frame_lines[-1]
    if re.search(r"\brejected=([1-9][0-9]*)\b", latest_frame) or re.search(
            r"\bcameraRejected=([1-9][0-9]*)\b", latest_frame):
        return "captureFirstFrameRejected"
    if stage in {"g2", "g3", "g4", "g5", "g6"} and "pendingBytes=0" not in latest_frame:
        return "captureFirstScenePendingBytes"
    # G0 is the capture boundary only. Its JVM prefix deliberately leaves the image
    # oracle disabled, so requiring an imageGate-ready frame here would reject a valid
    # capture-only run. From G1 onward the image oracle is part of the declared prefix
    # and must produce a stable ready frame before the stage can pass.
    if stage != "g0":
        ready_frames = [line for line in frame_lines if "imageGate=" in line and "ready:true" in line]
        if not ready_frames:
            return "captureFirstImageGateNotReady"
    if stage in {"g1", "g2", "g3", "g4", "g5", "g6"} and not marker_present(
            log_text, CAPTURE_FIRST_IMAGE_MARKER):
        return "captureFirstImageArtifactMissing"
    if stage in {"g2", "g3", "g4", "g5", "g6"} and not marker_present(
            log_text, CAPTURE_FIRST_SCENE_READY_MARKER):
        return "captureFirstSceneCompilerReadyMissing"
    if stage in {"g3", "g4", "g5", "g6"} and not marker_present(
            log_text, CAPTURE_FIRST_DYNAMIC_READY_MARKER):
        return "captureFirstDynamicSceneReadyMissing"
    if stage in {"g4", "g5", "g6"} and not marker_present(
            log_text, CAPTURE_FIRST_API_READY_MARKER):
        return "captureFirstApiTranslationReadyMissing"
    if "state=BLOCKED" in log_text and "capture-first" in log_text:
        return "captureFirstBlockedPublication"
    if stage in {"g5", "g6"}:
        handoff_lines = [line for line in log_text.splitlines()
                         if CAPTURE_FIRST_PROVIDER_HANDOFF_MARKER in line]
        if not handoff_lines:
            return "captureFirstProviderCompletionMissing"
        diagnostics_lines = [line for line in log_text.splitlines()
                             if CAPTURE_FIRST_PROVIDER_DIAGNOSTICS_MARKER in line]
        if not diagnostics_lines:
            return "captureFirstProviderDiagnosticsMissing"
        diagnostics = diagnostics_lines[-1]
        if "status=READY" not in diagnostics:
            return "captureFirstProviderNotReady"
        submitted = re.search(r"\bsubmittedFrameSequence=([0-9]+)\b", diagnostics)
        completed = re.search(r"\bcompletedFrameSequence=([0-9]+)\b", diagnostics)
        resident_meshes = re.search(r"\bresidentMeshes=([0-9]+)\b", diagnostics)
        resident_instances = re.search(r"\bresidentInstances=([0-9]+)\b", diagnostics)
        timing = re.search(
            r"gpuTiming=enabled:true/samples:([0-9]+)/dropped:([0-9]+)/failed:([0-9]+)",
            diagnostics,
        )
        if None in (submitted, completed, resident_meshes, resident_instances, timing):
            return "captureFirstProviderGpuTimingEvidenceMissing"
        submitted_sequence = int(submitted.group(1))
        completed_sequence = int(completed.group(1))
        if submitted_sequence <= 0 or completed_sequence <= 0:
            return "captureFirstProviderFrameCompletionMissing"
        if completed_sequence > submitted_sequence or submitted_sequence - completed_sequence > 3:
            return "captureFirstProviderCompletionDebt"
        if int(resident_meshes.group(1)) <= 0 or int(resident_instances.group(1)) <= 0:
            return "captureFirstProviderResidencyMissing"
        if int(timing.group(1)) <= 0 or int(timing.group(2)) != 0 or int(timing.group(3)) != 0:
            return "captureFirstProviderGpuTimingInvalid"
        frame_audit = [line for line in log_text.splitlines()
                       if "MCVulkanRT capture-first Provider frame: state=READY" in line]
        if not frame_audit:
            return "captureFirstProviderFrameEvidenceMissing"
        latest_frame_audit = frame_audit[-1]
        completed_leases = re.search(r"\bcompletedLeases=([0-9]+)\b", latest_frame_audit)
        scheduled_debt = re.search(r"\bscheduledDebt=([0-9]+)\b", latest_frame_audit)
        maximum_debt = re.search(r"\bmaximumScheduledDebt=([0-9]+)\b", latest_frame_audit)
        last_completed = re.search(r"\blastCompletedSequence=([0-9]+)\b", latest_frame_audit)
        if None in (completed_leases, scheduled_debt, maximum_debt, last_completed):
            return "captureFirstProviderFrameAccountingMissing"
        if int(completed_leases.group(1)) <= 0 or int(last_completed.group(1)) <= 0:
            return "captureFirstLeaseCompletionMissing"
        if int(scheduled_debt.group(1)) > 3 or int(maximum_debt.group(1)) > 3:
            return "captureFirstLeaseDebtUnbounded"
    if stage == "g6":
        prepared_lines = [line for line in log_text.splitlines()
                          if CAPTURE_FIRST_PREPARED_GEOMETRY_MARKER in line]
        if not prepared_lines:
            return "captureFirstPreparedGeometryMissing"
        prepared = prepared_lines[-1]
        if "blocked=0" not in prepared or "captureRejected=0" not in prepared:
            return "captureFirstPreparedGeometryRejected"
        if not any(
                ("state=READY" in line or "state=UNCHANGED" in line)
                and "blocked=0" in line
                and "captureRejected=0" in line
                and "failure=none" in line
                for line in prepared_lines):
            return "captureFirstPreparedGeometryNotReady"
        if "failure=none" not in prepared:
            return "captureFirstPreparedGeometryFailed"
    return ""


def g6_world_composition_smoke_reason(log_text: str) -> str:
    """Require real mainRenderTarget composition and vanilla post-world replay evidence."""
    lines = [line for line in log_text.splitlines()
             if G6_WORLD_COMPOSITION_MARKER in line]
    if not lines:
        return "g6WorldCompositionDiagnosticsMissing"
    if not any(" installed" in line for line in lines):
        return "g6WorldCompositionInstallMissing"
    samples = [line for line in lines if " sample " in line]
    if not samples:
        return "g6WorldCompositionSampleMissing"
    active = next((line for line in reversed(samples)
                   if "historyReady=true" in line
                   and "queued=false" in line
                   and "inFlight=0" in line
                   and "pendingCpu=0" in line), "")
    if not active:
        return "g6WorldCompositionNeverQuiescent"
    required = (
        "gpuShared=true",
        "readback=false",
        "readinessRejected=0",
        "targetTransitions=",
        "targetMismatch=0",
        "compositions=",
        "postWorldReplays=",
        "failure=NONE",
    )
    missing = [fragment for fragment in required if fragment not in active]
    if missing:
        return "g6WorldCompositionEvidenceMissing:" + ",".join(missing)
    counters: dict[str, int] = {}
    for name in (
            "accepted", "superseded", "submitted", "releaseExternal", "releaseCpu",
            "closed", "presented", "compositions", "postWorldReplays"
    ):
        match = re.search(rf"\b{name}=([0-9]+)\b", active)
        if match is None:
            return "g6WorldCompositionCounterMissing:" + name
        counters[name] = int(match.group(1))
    if counters["compositions"] <= 0:
        return "g6WorldCompositionNeverAccepted"
    if counters["presented"] != counters["compositions"]:
        return "g6WorldCompositionSurfaceMismatch"
    if counters["postWorldReplays"] != counters["compositions"]:
        return "g6VanillaPostWorldReplayMismatch"
    if counters["closed"] != counters["accepted"]:
        return "g6WorldCompositionAcceptedCloseDebt"
    if counters["submitted"] + counters["superseded"] != counters["accepted"]:
        return "g6WorldCompositionSubmissionConservationFailed"
    if counters["releaseExternal"] + counters["releaseCpu"] != counters["submitted"]:
        return "g6WorldCompositionReleaseConservationFailed"
    fps = re.search(r"\bfps=([0-9]+)\b", active)
    if fps is None or int(fps.group(1)) <= 0:
        return "g6WorldCompositionFpsMissing"
    return ""


def g6_dynamic_content_smoke_reason(log_text: str) -> str:
    """Require one real Minecraft actor model and its transient world payload in G6."""
    actor_lines = [line for line in log_text.splitlines() if G6_ACTOR_STATE_MARKER in line]
    if not actor_lines:
        return "g6ActorEvidenceMissing"
    actor = actor_lines[-1]
    if "verdict=FAIL" in actor or "firstFailure=NONE/" not in actor:
        return "g6ActorGateFailed"
    entity_visible = re.search(r"\bentityVisible:([0-9]+)\b", actor)
    model_total = re.search(r"\bmodel=frame:[0-9]+/[0-9]+/total:([0-9]+)/([0-9]+)", actor)
    actor_payload = re.search(r"\bpayloadBytes:([0-9]+)\b", actor)
    if entity_visible is None or int(entity_visible.group(1)) <= 0:
        return "g6VisibleEntityWorkloadMissing"
    if model_total is None or min(int(model_total.group(1)), int(model_total.group(2))) <= 0:
        return "g6ActorModelPayloadMissing"
    if actor_payload is None or int(actor_payload.group(1)) <= 0:
        return "g6ActorPayloadBytesMissing"

    transient_lines = [line for line in log_text.splitlines()
                       if G6_TRANSIENT_STATE_MARKER in line]
    if not transient_lines:
        return "g6TransientEvidenceMissing"
    transient = transient_lines[-1]
    if "verdict=FAIL" in transient or "firstFailure=NONE/NONE" not in transient:
        return "g6TransientGateFailed"
    recorded = re.search(r"\brecorded=([0-9]+)\b", transient)
    payload_mask = re.search(r"\bpayloadKindMask=0x([0-9a-fA-F]+)\b", transient)
    payload_bytes = re.search(r"\bpayloadBytes=current:[0-9]+/total:([0-9]+)\b", transient)
    if recorded is None or int(recorded.group(1)) <= 0:
        return "g6TransientWorkloadMissing"
    if payload_mask is None or int(payload_mask.group(1), 16) == 0:
        return "g6TransientPayloadKindMissing"
    if payload_bytes is None or int(payload_bytes.group(1)) <= 0:
        return "g6TransientPayloadBytesMissing"
    return ""


def apply_production_smoke_contract(args: argparse.Namespace) -> None:
    """Closes the documented two-switch acceptance command over both main goals."""
    if not (args.require_gpu_shared_presentation and args.require_gated_presentation):
        return
    args.require_sustained_visual_stability = True
    args.sustained_min_current_fps = max(PRODUCTION_SUSTAINED_MIN_FPS, args.sustained_min_current_fps)
    args.sustained_min_low_fps = max(PRODUCTION_SUSTAINED_MIN_FPS, args.sustained_min_low_fps)
    args.sustained_min_presentation_fps = max(PRODUCTION_SUSTAINED_MIN_FPS, args.sustained_min_presentation_fps)
    # A dedicated present queue is optional Vulkan device-create state, not a
    # smoke-level assumption. The normal MC single-queue path remains the
    # visible-frame owner until a driver reports that second queue explicitly.


def validate_smoke_timeout(
        timeout_seconds: float,
        observation_only: bool,
        manual_acceptance: bool = False,
) -> None:
    if not math.isfinite(timeout_seconds) or timeout_seconds <= 0.0:
        fail("smoke --timeout must be finite and positive")
    if manual_acceptance:
        if timeout_seconds != MANUAL_ACCEPTANCE_TIMEOUT_SECONDS:
            fail("--manual-acceptance requires --timeout 120")
        return
    if not observation_only and not MIN_SMOKE_TIMEOUT_SECONDS <= timeout_seconds <= MAX_SMOKE_TIMEOUT_SECONDS:
        fail("smoke --timeout must be within 20..120 seconds")


MAX_SMOKE_HEAP_BYTES = 5 * 1024 * 1024 * 1024


def smoke_heap_bytes(max_heap: str) -> int:
    """Keep every stage smoke inside the repository-wide 5 GiB heap budget."""
    match = re.fullmatch(r"([1-9][0-9]*)([kKmMgG]?)", max_heap)
    if match is None:
        fail("smoke --max-heap must be a positive JVM byte size using an optional K, M, or G suffix")
    multiplier = {
        "": 1,
        "k": 1024,
        "m": 1024 * 1024,
        "g": 1024 * 1024 * 1024,
    }[match.group(2).lower()]
    return int(match.group(1)) * multiplier


def validate_smoke_max_heap(max_heap: str) -> None:
    if smoke_heap_bytes(max_heap) > MAX_SMOKE_HEAP_BYTES:
        fail("smoke --max-heap must not exceed the cumulative G0-G10 ceiling of 5 GiB")


def validate_g0_smoke_contract(args: argparse.Namespace) -> None:
    """Keep G0 independent while requiring the same real-world launch boundary as later gates.

    G0 owns the public API/runtime identity audit, but a menu-only JVM run is not a
    Minecraft smoke.  World rendering is therefore a shared harness precondition,
    not a G1+ rendering assertion: the function does not add any authority, scene,
    frame, presentation, or takeover markers to G0.
    """
    if args.timeout != G0_TIMEOUT_SECONDS:
        fail("G0 smoke requires exactly --timeout 40")
    if smoke_heap_bytes(args.max_heap) != MAX_SMOKE_HEAP_BYTES:
        fail("G0 smoke requires exactly --max-heap 5G")
    if not args.runtime_audit_enabled or not args.memory_audit:
        fail("G0 smoke requires runtime audit plus --memory-audit for JFR/NMT evidence")
    if args.candidate_jar is None or not args.candidate_sha256:
        fail("G0 smoke requires --candidate-jar and --candidate-sha256")
    if args.auto_create_smoke_world is not True:
        fail("G0 smoke requires --auto-create-smoke-world so the harness enters a real world")
    forbidden = {
        "observationOnly": args.observation_only,
        "manualAcceptance": args.manual_acceptance,
        "detachAfterMarkers": args.detach_after_markers,
        "quickPlay": bool(args.quick_play_singleplayer.strip()),
        "freshWorld": args.fresh_smoke_world,
        "blockMutation": args.smoke_block_mutation,
        "dynamicView": args.smoke_dynamic_view,
        "residencyTraverse": args.smoke_residency_traverse,
        "thirdPerson": args.smoke_third_person,
        "worldTlas": args.require_world_tlas_dispatch,
        "presentation": args.require_presentation or args.require_gated_presentation,
        "gpuPresentation": args.enable_gpu_shared_presentation or args.require_gpu_shared_presentation,
        "screenshot": args.require_smoke_screenshot,
        "replacement": args.enable_render_replacement or args.require_render_replacement,
        "visualExperiment": args.enable_visual_output_experiment,
        "sustainedVisual": args.require_sustained_visual_stability,
        "fastWarmup": args.require_fast_rt_warmup,
    }
    enabled = [name for name, value in forbidden.items() if value]
    if enabled:
        fail("G0 smoke forbids G1+ workload/evidence flags: " + ",".join(enabled))


def validate_g3_smoke_contract(args: argparse.Namespace) -> None:
    """Require the same real 40-second candidate-bound smoke for cumulative G3."""
    if args.timeout != G0_TIMEOUT_SECONDS:
        fail("G3 smoke requires exactly --timeout 40")
    if smoke_heap_bytes(args.max_heap) != MAX_SMOKE_HEAP_BYTES:
        fail("G3 smoke requires exactly --max-heap 5G")
    if not args.runtime_audit_enabled or not args.memory_audit:
        fail("G3 smoke requires runtime audit plus --memory-audit for JFR/NMT evidence")
    if args.candidate_jar is None or not args.candidate_sha256:
        fail("G3 smoke requires --candidate-jar and --candidate-sha256")
    if args.auto_create_smoke_world is not True:
        fail("G3 smoke requires --auto-create-smoke-world so the harness enters a real world")
    # G6 owns world-layer composition and therefore must be allowed to request its own
    # presentation/screenshot evidence. Earlier stages remain fail-closed against downstream
    # workload flags; this is a launch-contract boundary, not a rendering verdict shortcut.
    if args.gate_stage not in {"g0", "g1", "g2", "g3", "g4", "g5"}:
        return
    forbidden = {
        "observationOnly": args.observation_only,
        "manualAcceptance": args.manual_acceptance,
        "detachAfterMarkers": args.detach_after_markers,
        "quickPlay": bool(args.quick_play_singleplayer.strip()),
        "freshWorld": args.fresh_smoke_world,
        "blockMutation": args.smoke_block_mutation,
        "dynamicView": args.smoke_dynamic_view,
        "residencyTraverse": args.smoke_residency_traverse,
        "thirdPerson": args.smoke_third_person,
        "worldTlas": args.require_world_tlas_dispatch,
        "presentation": args.require_presentation or args.require_gated_presentation,
        "gpuPresentation": args.enable_gpu_shared_presentation or args.require_gpu_shared_presentation,
        "screenshot": args.require_smoke_screenshot,
        "replacement": args.enable_render_replacement or args.require_render_replacement,
        "visualExperiment": args.enable_visual_output_experiment,
        "sustainedVisual": args.require_sustained_visual_stability,
        "fastWarmup": args.require_fast_rt_warmup,
    }
    enabled = [name for name, value in forbidden.items() if value]
    if enabled:
        fail("G3 smoke forbids G4+ workload/evidence flags: " + ",".join(enabled))


def validate_g1_smoke_contract(args: argparse.Namespace) -> None:
    """Keep G1 on the same bounded world/JFR contract while enabling its image capture hook."""
    validate_g0_smoke_contract(args)


def validate_g2_smoke_contract(args: argparse.Namespace) -> None:
    """Keep G2 on the same complete G0/G1 world and memory contract."""
    validate_g0_smoke_contract(args)


def validate_g4_smoke_contract(args: argparse.Namespace) -> None:
    """Use the same real-world 40-second contract while allowing only G4-owned evidence."""
    validate_g3_smoke_contract(args)


def validate_g5_smoke_contract(args: argparse.Namespace) -> None:
    """Run G5 on the same isolated real-world contract without enabling G6+ workloads."""
    validate_g4_smoke_contract(args)


def validate_g6_smoke_contract(args: argparse.Namespace) -> None:
    """Add only the G6 cold classifier to the complete isolated G5 world contract."""
    validate_g5_smoke_contract(args)


def validate_g7_smoke_contract(args: argparse.Namespace) -> None:
    """Add only the G7 host compiler to the cumulative isolated G6 world contract."""
    validate_g6_smoke_contract(args)


def main() -> int:
    force_utf8_stdio()
    args = parse_args()
    # Camera motion is always explicit. It is a workload generator, not visual evidence by
    # itself, and therefore must not silently add a screenshot contract. Screenshot capture has
    # its own explicit flag and may be implemented by a separate diagnostic mod; coupling the two
    # made every moving-camera smoke wait until timeout when no capture producer was installed.
    apply_production_smoke_contract(args)
    validate_smoke_timeout(args.timeout, args.observation_only, args.manual_acceptance)
    validate_smoke_max_heap(args.max_heap)
    if args.gate_stage == "g0":
        validate_g0_smoke_contract(args)
    elif args.gate_stage == "g1":
        validate_g1_smoke_contract(args)
    elif args.gate_stage == "g2":
        validate_g2_smoke_contract(args)
    elif args.gate_stage == "g3":
        validate_g3_smoke_contract(args)
    elif args.gate_stage == "g4":
        validate_g4_smoke_contract(args)
    elif args.gate_stage == "g5":
        validate_g5_smoke_contract(args)
    elif args.gate_stage == "g6":
        validate_g6_smoke_contract(args)
    elif args.gate_stage == "g7":
        validate_g7_smoke_contract(args)
    if args.disable_render_replacement and args.enable_render_replacement:
        fail("--disable-render-replacement and --enable-render-replacement are mutually exclusive")
    if args.disable_render_replacement and args.require_render_replacement:
        fail("--disable-render-replacement and --require-render-replacement are mutually exclusive")
    if args.memory_audit_heap_dump is not None and not args.memory_audit:
        fail("--memory-audit-heap-dump requires --memory-audit")
    if args.observation_only and args.require_sustained_visual_stability:
        fail("--observation-only cannot prove --require-sustained-visual-stability")
    if args.observation_only and args.detach_after_markers:
        fail("--observation-only and --detach-after-markers are mutually exclusive")
    if args.manual_acceptance and args.observation_only:
        fail("--manual-acceptance requires the complete smoke gate, not --observation-only")
    if args.manual_acceptance and args.terminate_launched_client:
        fail("--manual-acceptance requires --leave-launched-client-running")
    if args.detach_after_markers and args.require_sustained_visual_stability:
        fail("--detach-after-markers cannot prove --require-sustained-visual-stability")
    if args.rt_frame_resource_ring_size != 0 and not 2 <= args.rt_frame_resource_ring_size <= 24:
        fail("--rt-frame-resource-ring-size must be 0 or within the engine-supported 2..24 range")
    if args.smoke_max_fps < 0:
        fail("--smoke-max-fps must be non-negative")
    if args.smoke_dynamic_view:
        if args.smoke_fullscreen:
            fail("--smoke-dynamic-view is a windowed-only diagnostic; --smoke-fullscreen is forbidden")
        if not math.isfinite(args.smoke_flight_altitude):
            fail("--smoke-flight-altitude must be finite")
        if (
            not math.isfinite(args.smoke_camera_yaw_degrees_per_second)
            or args.smoke_camera_yaw_degrees_per_second <= 0.0
        ):
            fail("--smoke-camera-yaw-degrees-per-second must be finite and positive")
        if (
            not math.isfinite(args.smoke_flight_ascent_blocks_per_second)
            or args.smoke_flight_ascent_blocks_per_second <= 0.0
        ):
            fail("--smoke-flight-ascent-blocks-per-second must be finite and positive")
    if args.smoke_residency_traverse:
        if args.smoke_fullscreen:
            fail("--smoke-residency-traverse is a windowed-only diagnostic; --smoke-fullscreen is forbidden")
        if not math.isfinite(args.smoke_residency_traverse_direction_degrees):
            fail("--smoke-residency-traverse-direction-degrees must be finite")
        if (
            not math.isfinite(args.smoke_residency_traverse_speed)
            or args.smoke_residency_traverse_speed <= 0.0
        ):
            fail("--smoke-residency-traverse-speed must be finite and positive")
        if (
            not math.isfinite(args.smoke_residency_traverse_distance)
            or args.smoke_residency_traverse_distance <= 0.0
        ):
            fail("--smoke-residency-traverse-distance must be finite and positive")
    if args.smoke_screenshot_capture_count <= 0:
        fail("--smoke-screenshot-capture-count must be positive")
    if args.smoke_screenshot_capture_interval_millis <= 0:
        fail("--smoke-screenshot-capture-interval-millis must be positive")
    required_smoke_max_fps = required_high_fps_smoke_limit(
        args.require_sustained_visual_stability,
        max(args.sustained_min_current_fps, args.sustained_min_low_fps),
    )
    if 0 < args.smoke_max_fps < required_smoke_max_fps:
        fail(
            "--smoke-max-fps must be at least "
            f"{required_smoke_max_fps} when --require-sustained-visual-stability requires "
            f"{args.sustained_min_current_fps:g} FPS"
        )
    effective_smoke_max_fps = max(args.smoke_max_fps, required_smoke_max_fps)
    if args.warmup_frame_time_min_world_frames < 0:
        fail("--warmup-frame-time-min-world-frames must be non-negative")
    smoke_override_width = positive_int_argument(args.width, "--width")
    smoke_override_height = positive_int_argument(args.height, "--height")
    if (
        smoke_override_width != REQUIRED_MINECRAFT_SMOKE_WIDTH
        or smoke_override_height != REQUIRED_MINECRAFT_SMOKE_HEIGHT
    ):
        fail(
            "Minecraft smoke resolution is fixed at "
            f"{REQUIRED_MINECRAFT_SMOKE_WIDTH}x{REQUIRED_MINECRAFT_SMOKE_HEIGHT}"
        )
    version_dir = args.version_dir.resolve()
    metadata_path = version_dir / f"{version_dir.name}.json"
    if not metadata_path.is_file():
        fail(f"version json not found: {metadata_path}")

    g0_candidate_evidence = (
        inspect_g0_candidate_jar(
            args.candidate_jar,
            args.candidate_sha256,
            version_dir / "mods",
        )
        if args.gate_stage in {"g0", "g1", "g2", "g3", "g4", "g5", "g6", "g7"} else None
    )

    with metadata_path.open("r", encoding="utf-8") as handle:
        metadata = json.load(handle)

    minecraft_root = version_dir.parent.parent
    libraries_dir = minecraft_root / "libraries"
    assets_dir = minecraft_root / "assets"
    managed_smoke_world = should_auto_create_smoke_world(args)
    if managed_smoke_world and args.quick_play_singleplayer.strip():
        fail("--auto-create-smoke-world and --quick-play-singleplayer are mutually exclusive")
    smoke_world_name = smoke_world_display_name(args.smoke_world_name)
    smoke_world_seed = validate_java_long(args.smoke_world_seed, "--smoke-world-seed")
    smoke_world_id = ""
    smoke_world_dir: Path | None = None
    auto_create_smoke_world = False
    cleanup_smoke_world = False
    smoke_world_mode = "external"
    if managed_smoke_world:
        smoke_world_mode = "fresh" if args.fresh_smoke_world else "reuse"
        smoke_world_id = new_smoke_world_id() if args.fresh_smoke_world else managed_smoke_world_id(args.smoke_world_id)
        smoke_world_dir = version_dir / "saves" / smoke_world_id
        validate_auto_smoke_world_slot(
            version_dir,
            smoke_world_dir,
            create_parent=not args.dry_run,
            allow_existing=not args.fresh_smoke_world,
        )
        auto_create_smoke_world = not smoke_world_dir.is_dir()
        if auto_create_smoke_world and not args.dry_run:
            # The client has no public hook that creates a save from a JVM property.
            # Seed a dedicated managed slot from the already validated reusable smoke
            # world, then enter it through vanilla Quick Play.  This keeps world
            # creation outside the renderer and makes the launch path deterministic.
            seed_world_dir = version_dir / "saves" / DEFAULT_REUSABLE_SMOKE_WORLD_ID
            if seed_world_dir.resolve() == smoke_world_dir.resolve() or not seed_world_dir.is_dir():
                fail(
                    "managed smoke world is missing and no reusable seed world exists: "
                    f"{seed_world_dir}"
                )
            seed_level = seed_world_dir / "level.dat"
            if not seed_level.is_file():
                fail(f"reusable smoke seed is missing level.dat: {seed_world_dir}")
            shutil.copytree(
                seed_world_dir,
                smoke_world_dir,
                ignore=shutil.ignore_patterns("session.lock"),
            )
            (smoke_world_dir / "session.lock").unlink(missing_ok=True)
            print(f"smoke_world_prepared=seeded:{seed_world_dir} target:{smoke_world_dir}")
            auto_create_smoke_world = False
        cleanup_smoke_world = args.fresh_smoke_world and not args.keep_smoke_world
        quick_play_singleplayer = smoke_world_id
    else:
        quick_play_singleplayer = validate_quick_play_singleplayer(version_dir, args.quick_play_singleplayer)
    java_exe = resolve_java(args.java)
    natives_dir = Path(tempfile.gettempdir()) / "mcvulkanrt-smoke-natives" / version_dir.name
    prepare_native_dirs(natives_dir)

    classpath = build_classpath(metadata, version_dir, libraries_dir)
    if not classpath:
        fail("resolved classpath is empty")

    quick_play_path = resolve_quick_play_path(version_dir, args.quick_play_path, quick_play_singleplayer)
    variables = build_variables(
        metadata=metadata,
        version_dir=version_dir,
        assets_dir=assets_dir,
        natives_dir=natives_dir,
        classpath=classpath,
        username=args.username,
        width=args.width,
        height=args.height,
        quick_play_path=quick_play_path,
        quick_play_singleplayer=quick_play_singleplayer,
    )
    features = {
        "has_custom_resolution": True,
        "has_quick_plays_support": bool(args.quick_play_path or quick_play_singleplayer),
        "is_demo_user": False,
        "is_quick_play_singleplayer": bool(quick_play_singleplayer),
        "is_quick_play_multiplayer": False,
        "is_quick_play_realms": False,
    }

    java_major = detect_java_major_version(java_exe)
    jvm_args = filter_jvm_args_for_java(
        expand_argument_list(metadata.get("arguments", {}).get("jvm", []), variables, features),
        java_major,
    )
    game_args = force_graphics_backend(
        expand_argument_list(metadata.get("arguments", {}).get("game", []), variables, features),
        "vulkan",
    )
    if args.smoke_fullscreen:
        game_args.extend(
            [
                "--fullscreen",
                "--fullscreenWidth",
                str(smoke_override_width),
                "--fullscreenHeight",
                str(smoke_override_height),
            ]
        )
    smoke_screenshot_name = screenshot_filename(args.smoke_screenshot_name)
    smoke_screenshot_path = (
        version_dir / "screenshots" / smoke_screenshot_name
        if args.require_smoke_screenshot
        else None
    )
    render_replacement_requested = (
        not args.disable_render_replacement
        and (
            args.enable_render_replacement
            or args.require_render_replacement
            or args.require_gpu_shared_presentation
        )
    )
    presentation_requested = (
        args.enable_presentation
        or args.require_presentation
        or args.require_gated_presentation
        or render_replacement_requested
        or args.enable_gpu_shared_presentation
        or args.require_gpu_shared_presentation
    )
    visual_output_experiment_requested = (
        args.enable_visual_output_experiment
        or args.require_presentation
        or args.require_render_replacement
        or args.require_gpu_shared_presentation
    )
    strict_frame_diagnostics_requested = (
        args.observation_only
        or
        args.require_sustained_visual_stability
        or args.require_fast_rt_warmup
        or args.enable_smoke_causality
    )
    capture_first_gate_stage = capture_first_runtime_gate_stage(args.gate_stage)
    capture_first_properties = list(capture_first_jvm_properties(args.gate_stage))
    if args.gate_stage in {"g1", "g2", "g3", "g4", "g5", "g6"}:
        capture_first_output_root = (
            Path(tempfile.gettempdir()) / f"mcvulkanrt-capture-first-{uuid.uuid4().hex}"
        )
        capture_first_properties.extend((
            f"-Dmcvulkanrt.captureFirst.vanillaFrame={capture_first_output_root / 'vanilla.png'}",
            f"-Dmcvulkanrt.captureFirst.irDump={capture_first_output_root / 'frame.mcri'}",
        ))
    runtime_gate_stage = capture_first_gate_stage or (
        args.gate_stage
        if args.gate_stage in {"g0", "g1", "g2", "g3", "g4", "g5", "g6", "g7"}
        else None
    )
    command = [
        str(java_exe),
        "-Dfile.encoding=UTF-8",
        "-Dmcvulkanrt.disableVulkanRtCapabilityProbe=false",
        *(
            [f"-Dmcvulkanrt.smoke.gateStage={runtime_gate_stage}"]
            if runtime_gate_stage is not None
            else []
        ),
        *capture_first_properties,
        *(
            [
                "-Dmcvulkanrt.smoke.gracefulStopAfterWorldSeconds="
                f"{args.timeout + CAPTURE_FIRST_MEMORY_AUDIT_HEADROOM_SECONDS:g}"
            ]
            if args.gate_stage in {"g5", "g6"}
            and args.terminate_launched_client
            and not args.detach_after_markers
            and not args.observation_only
            else []
        ),
        *(["-XX:NativeMemoryTracking=summary"] if args.memory_audit else []),
        *(
            [
                "-Dmcvulkanrt.telemetry.pipelineStatusSlowFrameInterval=1000",
                "-Dmcvulkanrt.telemetry.slowFrameLogInterval=1000",
                "-Dmcvulkanrt.mcFrameTiming.sampleInterval=1",
                "-Dmcvulkanrt.takeoverFlightRecorder.enabled=true",
            ]
            if strict_frame_diagnostics_requested
            else []
        ),
        *(
            ["-Dmcvulkanrt.presentation.enabled=true"]
            if presentation_requested
            else []
        ),
        *(
            ["-Dmcvulkanrt.presentation.gpuShared.enabled=true"]
            if args.enable_gpu_shared_presentation or args.require_gpu_shared_presentation
            else []
        ),
        *(
            ["-Dmcvulkanrt.framePacing.asyncVulkanPresent=true"]
            if args.enable_async_vulkan_present
            else []
        ),
        *(
            ["-Dmcvulkanrt.visualOutput.experimental.enabled=true"]
            if visual_output_experiment_requested
            else []
        ),
        *(
            ["-Dmcvulkanrt.rt.output.readback.enabled=true"]
            if args.require_runtime_frame
            else []
        ),
        *(
            [f"-Dmcvulkanrt.smoke.frameLimitOverride={effective_smoke_max_fps}"]
            if effective_smoke_max_fps > 0
            else []
        ),
        *(
            [f"-Dmcvulkanrt.rt.output.frameResourceRingSize={args.rt_frame_resource_ring_size}"]
            if args.rt_frame_resource_ring_size != 0
            else []
        ),
        *(
            ["-Dmcvulkanrt.renderReplacement.enabled=false"]
            if args.disable_render_replacement
            else []
        ),
        *(
            ["-Dmcvulkanrt.renderReplacement.enabled=true"]
            if render_replacement_requested
            else []
        ),
        *(
            ["-Dmcvulkanrt.renderReplacement.failClosed.enabled=true"]
            if render_replacement_requested or args.enable_render_replacement_fail_closed
            else []
        ),
        *(
            [
                "-Dmcvulkanrt.smokeScreenshot.enabled=true",
                f"-Dmcvulkanrt.smokeScreenshot.filename={smoke_screenshot_name}",
                f"-Dmcvulkanrt.smokeScreenshot.minWorldFrames={args.smoke_screenshot_min_world_frames}",
                f"-Dmcvulkanrt.smokeScreenshot.maxWaitWorldFrames={args.smoke_screenshot_max_wait_world_frames}",
                f"-Dmcvulkanrt.smokeScreenshot.captureCount={dynamic_view_capture_count(args)}",
                f"-Dmcvulkanrt.smokeScreenshot.captureIntervalMillis={args.smoke_screenshot_capture_interval_millis}",
                "-Dmcvulkanrt.smokeScreenshot.requireCameraBlockHit=true",
                "-Dmcvulkanrt.smokeCameraRaycast.enabled=true",
                "-Dmcvulkanrt.smokeCameraRaycast.interval=120",
            ]
            if args.require_smoke_screenshot
            else []
        ),
        *(["-Dmcvulkanrt.smokeMutation.enabled=true"] if args.smoke_block_mutation else []),
        *(
            [
                "-Dmcvulkanrt.smokeAutoWorld.enabled=true",
                f"-Dmcvulkanrt.smokeAutoWorld.worldId={smoke_world_id}",
                f"-Dmcvulkanrt.smokeAutoWorld.worldName={smoke_world_name}",
                f"-Dmcvulkanrt.smokeAutoWorld.seed={smoke_world_seed}",
            ]
            if auto_create_smoke_world
            else []
        ),
        *(
            [
                "-Dmcvulkanrt.smokeCameraPose.enabled=true",
                *(
                    [f"-Dmcvulkanrt.smokeCameraPose.pitch={args.smoke_camera_pitch}"]
                    if args.smoke_camera_pitch is not None
                    else []
                ),
                *(
                    [f"-Dmcvulkanrt.smokeCameraPose.yaw={args.smoke_camera_yaw}"]
                    if args.smoke_camera_yaw is not None
                    else []
                ),
                *(
                    [
                        "-Dmcvulkanrt.smokeCameraPose.rotate=true",
                        f"-Dmcvulkanrt.smokeCameraPose.yawDegreesPerSecond={args.smoke_camera_yaw_degrees_per_second}",
                        f"-Dmcvulkanrt.smokeCameraPose.flightAltitude={args.smoke_flight_altitude}",
                        f"-Dmcvulkanrt.smokeCameraPose.flightAscentBlocksPerSecond={args.smoke_flight_ascent_blocks_per_second}",
                        "-Dmcvulkanrt.smokeCameraPose.releaseAfterScreenshot=false",
                    ]
                    if args.smoke_dynamic_view
                    else []
                ),
                *(
                    [
                        "-Dmcvulkanrt.smokeCameraPose.residencyTraverse=true",
                        f"-Dmcvulkanrt.smokeCameraPose.traverseDirectionDegrees={args.smoke_residency_traverse_direction_degrees}",
                        f"-Dmcvulkanrt.smokeCameraPose.traverseSpeedBlocksPerSecond={args.smoke_residency_traverse_speed}",
                        f"-Dmcvulkanrt.smokeCameraPose.traverseDistanceBlocks={args.smoke_residency_traverse_distance}",
                        "-Dmcvulkanrt.smokeCameraPose.releaseAfterScreenshot=false",
                    ]
                    if args.smoke_residency_traverse
                    else []
                ),
                *(["-Dmcvulkanrt.smokeCameraPose.thirdPerson=true"] if args.smoke_third_person else []),
            ]
            if args.smoke_dynamic_view
            or args.smoke_residency_traverse
            or args.smoke_camera_pitch is not None
            or args.smoke_camera_yaw is not None
            or args.smoke_third_person
            else []
        ),
        f"-Xmx{args.max_heap}",
        *([] if args.use_jvmci_compiler else ["-XX:+UnlockExperimentalVMOptions", "-XX:-UseJVMCICompiler"]),
        *jvm_args,
        metadata["mainClass"],
        *game_args,
    ]

    if args.dry_run:
        print(" ".join(quote_for_display(part) for part in command))
        return 0

    expected_markers = expected_markers_for_stage(args.gate_stage)
    if requires_nvidia_device_evidence(args.gate_stage, args.require_nvidia_device):
        expected_markers = (*expected_markers, NVIDIA_DEVICE_MARKER)
    if requires_runtime_dispatch_evidence(args):
        expected_markers = (*expected_markers, RAY_TRACING_RUNTIME_DISPATCH_MARKER)
    if args.require_world_tlas_dispatch:
        expected_markers = (
            *expected_markers,
            RAY_TRACING_WORLD_TLAS_BOUND_MARKER,
            RAY_TRACING_WORLD_TLAS_DISPATCH_MARKER,
        )
    if args.require_runtime_frame or args.require_presentation:
        expected_markers = (*expected_markers, RAY_TRACING_RUNTIME_FRAME_MARKER)
    if requires_opengl_external_interop_evidence(args):
        expected_markers = (
            *expected_markers,
            OPENGL_EXTERNAL_MEMORY_INTEROP_MARKER,
            OPENGL_EXTERNAL_SEMAPHORE_INTEROP_MARKER,
        )
    if args.require_presentation:
        expected_markers = (*expected_markers, RT_PRESENTATION_MARKER)
    if args.require_gpu_shared_presentation:
        expected_markers = (
            *expected_markers,
            RT_PRESENTATION_SAME_DEVICE_COPY_MARKER,
            RT_RENDER_REPLACEMENT_MARKER,
        )
    if args.require_gated_presentation:
        expected_markers = (*expected_markers, RT_PRESENTATION_GATED_MARKER)
        if not visual_output_experiment_requested:
            expected_markers = (*expected_markers, RT_VISUAL_OUTPUT_DISABLED_MARKER)
    if args.require_smoke_screenshot:
        expected_markers = (*expected_markers, SMOKE_SCREENSHOT_MARKER)
    # World entry is validated separately from stage-owned runtime markers.  The
    # marker below is retained only for backwards-compatible callers that still
    # provide a renderer-side world creator.
    if auto_create_smoke_world:
        expected_markers = (*expected_markers, SMOKE_AUTO_WORLD_MARKER)
    if args.require_render_replacement:
        expected_markers = (*expected_markers, RT_PRESENTATION_MARKER, RT_RENDER_REPLACEMENT_MARKER)
    if args.require_vanilla_model_capture:
        expected_markers = (*expected_markers, VANILLA_MODEL_CAPTURE_MARKER)
    if args.smoke_third_person:
        expected_markers = (*expected_markers, SMOKE_THIRD_PERSON_MARKER)
    expected_markers = unique_markers(expected_markers)

    with temporary_smoke_options(
        version_dir,
        max_fps=effective_smoke_max_fps,
        disable_vsync=args.smoke_disable_vsync or effective_smoke_max_fps >= 1000,
        override_width=smoke_override_width,
        override_height=smoke_override_height,
        fullscreen=args.smoke_fullscreen,
        render_distance=render_distance_for_stage(args.gate_stage),
    ):
        return run_and_watch(
            command=command,
            java_exe=java_exe,
            game_dir=version_dir,
            timeout_seconds=args.timeout,
            expected_markers=expected_markers,
            keep_natives=args.keep_natives,
            natives_dir=natives_dir,
            prefer_high_performance_gpu=args.prefer_high_performance_gpu,
            detach_after_markers=args.detach_after_markers,
            observation_only=args.observation_only,
            terminate_launched_client=args.terminate_launched_client,
            runtime_audit_enabled=args.runtime_audit_enabled,
            runtime_audit_interval=args.runtime_audit_interval,
            memory_audit=args.memory_audit,
            memory_audit_output=args.memory_audit_output,
            memory_audit_heap_dump=args.memory_audit_heap_dump,
            smoke_screenshot_path=smoke_screenshot_path,
            expected_screenshot_width=smoke_override_width,
            expected_screenshot_height=smoke_override_height,
            smoke_world_dir=smoke_world_dir,
            smoke_world_mode=smoke_world_mode,
            cleanup_smoke_world=cleanup_smoke_world,
            auto_create_smoke_world=auto_create_smoke_world,
            require_sustained_visual_stability=args.require_sustained_visual_stability,
            sustained_min_current_fps=args.sustained_min_current_fps,
            sustained_min_low_fps=args.sustained_min_low_fps,
            sustained_min_presentation_fps=args.sustained_min_presentation_fps,
            sustained_max_current_frame_millis=args.sustained_max_current_frame_millis,
            sustained_max_observed_frame_millis=args.sustained_max_observed_frame_millis,
            sustained_max_frame_readbacks=args.sustained_max_frame_readbacks,
            require_fast_rt_warmup=args.require_fast_rt_warmup or args.require_sustained_visual_stability,
            warmup_max_seconds=args.warmup_max_seconds,
            warmup_min_current_fps=args.warmup_min_current_fps,
            warmup_max_current_frame_millis=args.warmup_max_current_frame_millis,
            warmup_frame_time_min_world_frames=args.warmup_frame_time_min_world_frames,
            gate_stage=args.gate_stage,
            g0_candidate_evidence=g0_candidate_evidence,
            require_world_entry=not args.observation_only,
            world_username=args.username,
        )


def force_utf8_stdio() -> None:
    for stream in (sys.stdout, sys.stderr):
        reconfigure = getattr(stream, "reconfigure", None)
        if reconfigure is not None:
            reconfigure(encoding="utf-8", errors="replace")


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Run a bounded Minecraft client smoke test.")
    parser.add_argument("--version-dir", type=Path, required=True, help="HMCL/Fabric version directory.")
    parser.add_argument(
        "--gate-stage",
        choices=("g0", "g1", "g2", "g3", "g4", "g5", "g6", "g7", "g10", "g11-environment", "production"),
        default=DEFAULT_GATE_STAGE,
        help=(
            "Select the cumulative evidence contract. g0 requires packaged build/API/SPI identity only; "
            "g4 requires G0-G3 plus the isolated content/light/dependency owner; "
            "g5 additionally requires bounded real Minecraft immutable captures with zero lease debt; "
            "g6 additionally requires the closed semantic classification and aggregate ledgers; "
            "g7 additionally requires the isolated host asset compilation worker/result/ID ledger; "
            "g10 requires G0 plus G2-G10 host/presentation evidence; "
            "g11-environment additionally requires an in-world atomic environment publication; "
            "production additionally requires the native runtime/BLAS/TLAS identity markers reserved for G12."
        ),
    )
    parser.add_argument(
        "--candidate-jar",
        type=Path,
        default=None,
        help="Exact deployed MCVulkanRT candidate JAR; mandatory for the G0 identity gate.",
    )
    parser.add_argument(
        "--candidate-sha256",
        default="",
        help="Full expected SHA-256 of --candidate-jar; mandatory for the G0 identity gate.",
    )
    parser.add_argument("--java", type=Path, default=None, help="Path to java.exe. Defaults to JAVA_HOME or PATH.")
    parser.add_argument(
        "--timeout",
        type=float,
        default=30.0,
        help="Total client lifetime from launch through JFR dump in seconds; routine runs are restricted to 20..120.",
    )
    parser.add_argument("--username", default="CodexSmoke", help="Offline smoke-test username.")
    parser.add_argument(
        "--width",
        default=str(REQUIRED_MINECRAFT_SMOKE_WIDTH),
        help="Required Minecraft smoke window width (fixed at 2560).",
    )
    parser.add_argument(
        "--height",
        default=str(REQUIRED_MINECRAFT_SMOKE_HEIGHT),
        help="Required Minecraft smoke window height (fixed at 1440).",
    )
    parser.add_argument(
        "--smoke-fullscreen",
        action="store_true",
        help=(
            "Launch through Minecraft's native fullscreenWidth/fullscreenHeight path and temporarily enable "
            "exclusive fullscreen in options.txt."
        ),
    )
    parser.add_argument("--max-heap", default="2G", help="Maximum Java heap for the smoke client.")
    parser.add_argument(
        "--smoke-max-fps",
        type=int,
        default=0,
        help=(
            "Temporarily override this isolated version's options.txt maxFps for the smoke process; "
            "the original file is restored after the client exits. Use 0 to leave it unchanged unless "
            "a sustained 500+ FPS gate requires the automatic 600 FPS benchmark override."
        ),
    )
    parser.add_argument(
        "--smoke-disable-vsync",
        action="store_true",
        help="Temporarily force enableVsync:false in this isolated version's options.txt during smoke.",
    )
    parser.add_argument(
        "--quick-play-singleplayer",
        default="",
        help="Singleplayer save folder to enter through Minecraft Quick Play.",
    )
    auto_world_group = parser.add_mutually_exclusive_group()
    auto_world_group.add_argument(
        "--auto-create-smoke-world",
        dest="auto_create_smoke_world",
        action="store_true",
        default=None,
        help=(
            "Create or enter a managed Minecraft smoke world before world-dependent smoke assertions. "
            "By default this reuses a dedicated save after the first run."
        ),
    )
    auto_world_group.add_argument(
        "--no-auto-create-smoke-world",
        dest="auto_create_smoke_world",
        action="store_false",
        help="Disable inferred managed-world entry; use this when another launcher path enters a world.",
    )
    parser.add_argument(
        "--smoke-world-id",
        default=DEFAULT_REUSABLE_SMOKE_WORLD_ID,
        help=(
            "Reusable managed smoke save folder under the version's saves directory. "
            "Unsafe characters are normalized and the mcvulkanrt-smoke- prefix is enforced."
        ),
    )
    parser.add_argument(
        "--smoke-world-name",
        default=DEFAULT_SMOKE_WORLD_NAME,
        help="Display name for a managed smoke world when it has to be created.",
    )
    parser.add_argument(
        "--smoke-world-seed",
        type=int,
        default=1,
        help="Seed for a managed smoke world when it has to be created.",
    )
    parser.add_argument(
        "--fresh-smoke-world",
        action="store_true",
        help="Create a new disposable smoke world for this run instead of reusing the managed smoke save.",
    )
    parser.add_argument(
        "--keep-smoke-world",
        action="store_true",
        help="Keep a --fresh-smoke-world save after the launched client exits; reusable smoke worlds are always kept.",
    )
    parser.add_argument(
        "--quick-play-path",
        default="",
        help="Optional Minecraft Quick Play log path; omitted unless a quick-play mode is requested.",
    )
    parser.add_argument(
        "--use-jvmci-compiler",
        action="store_true",
        help="Keep GraalVM JVMCI compiler enabled. It is disabled by default for smoke-run stability.",
    )
    parser.add_argument("--keep-natives", action="store_true", help="Keep temporary native extraction directory.")
    parser.add_argument("--dry-run", action="store_true", help="Print the resolved launch command and exit.")
    parser.add_argument(
        "--enable-smoke-causality",
        action="store_true",
        help=(
            "Enable bounded once-per-second RT admission and native-stage causality aggregates. "
            "Use for performance diagnosis; it is disabled by default for ordinary smoke runs."
        ),
    )
    parser.add_argument(
        "--enable-presentation",
        action="store_true",
        help=(
            "Enable RT presentation and visual-output gate evaluation. CPU readback is only enabled by "
            "--require-runtime-frame or explicit mcvulkanrt.* readback properties."
        ),
    )
    parser.add_argument(
        "--require-runtime-frame",
        action="store_true",
        help="Require a real RT frame snapshot after the renderer starts submitting frame state.",
    )
    parser.add_argument(
        "--require-runtime-dispatch",
        action="store_true",
        help=(
            "Require a runtime vkCmdTraceRays dispatch marker without forcing the expensive CPU frame readback path."
        ),
    )
    parser.add_argument(
        "--require-world-tlas-dispatch",
        action="store_true",
        help=(
            "Require a real world TLAS descriptor bind plus a runtime dispatch marker. "
            "This distinguishes world-scene RT work from bootstrap RT initialization."
        ),
    )
    parser.add_argument(
        "--require-presentation",
        action="store_true",
        help="Require both a real RT frame snapshot and the guarded presentation bridge marker.",
    )
    parser.add_argument(
        "--enable-gpu-shared-presentation",
        action="store_true",
        help="Enable the guarded Vulkan/OpenGL shared-image presentation path; stale or fallback output is a failure.",
    )
    parser.add_argument(
        "--require-gpu-shared-presentation",
        action="store_true",
        help=(
            "Require guarded shared-image presentation plus a real RT dispatch and both Vulkan/OpenGL "
            "external-interop probes. This already enables presentation, shared presentation, experimental "
            "output, and render replacement; do not add their --enable-* switches."
        ),
    )
    parser.add_argument(
        "--require-gated-presentation",
        action="store_true",
        help=(
            "Require an RT frame plus a scene-readiness gate skip. Together with "
            "--require-gpu-shared-presentation this is the production contract and automatically requires "
            "sustained current, low, and presentation FPS of at least 500."
        ),
    )
    parser.add_argument(
        "--require-opengl-external-interop",
        action="store_true",
        help="Require both OpenGL external memory and external semaphore interop probe markers.",
    )
    parser.add_argument(
        "--require-smoke-screenshot",
        action="store_true",
        help="Require a Minecraft-internal PNG screenshot after the quick-play world has rendered.",
    )
    parser.add_argument(
        "--smoke-screenshot-name",
        default="",
        help="PNG filename under the Minecraft screenshots directory for --require-smoke-screenshot.",
    )
    parser.add_argument(
        "--smoke-screenshot-min-world-frames",
        type=int,
        default=90,
        help="Minimum rendered world frames before the smoke screenshot may be captured.",
    )
    parser.add_argument(
        "--smoke-screenshot-max-wait-world-frames",
        type=int,
        default=600,
        help="Maximum rendered world frames to wait for all sections before capturing anyway.",
    )
    parser.add_argument(
        "--smoke-screenshot-capture-count",
        type=int,
        default=1,
        help="Number of in-game framebuffer samples; defaults to one even for moving-camera smoke.",
    )
    parser.add_argument(
        "--smoke-screenshot-capture-interval-millis",
        type=int,
        default=1000,
        help="Minimum wall-clock spacing between moving-camera framebuffer samples.",
    )
    parser.add_argument(
        "--smoke-block-mutation",
        action="store_true",
        help="Perform one managed remove/restore ClientLevel block mutation for lifecycle smoke evidence.",
    )
    parser.add_argument(
        "--smoke-dynamic-view",
        action=argparse.BooleanOptionalAction,
        default=False,
        help=(
            "Creative-flight trajectory that enters altitude and continuously rotates the real player view. "
            "Disabled by default so ordinary and manual-acceptance smoke runs never take over player input; "
            "enable it explicitly for automated dynamic-view coverage."
        ),
    )
    parser.add_argument(
        "--smoke-residency-traverse",
        action=argparse.BooleanOptionalAction,
        default=False,
        help=(
            "Explicit bounded horizontal creative-flight traversal for resident-window validation. "
            "Disabled by default and independent from rotating dynamic-view smoke."
        ),
    )
    parser.add_argument(
        "--smoke-residency-traverse-direction-degrees",
        type=float,
        default=0.0,
        help="Horizontal traversal direction where 0 is +X and 90 is +Z.",
    )
    parser.add_argument(
        "--smoke-residency-traverse-speed",
        type=float,
        default=12.0,
        help="Horizontal traversal speed in blocks per second.",
    )
    parser.add_argument(
        "--smoke-residency-traverse-distance",
        type=float,
        default=96.0,
        help="Bounded horizontal traversal distance in blocks.",
    )
    parser.add_argument(
        "--smoke-flight-altitude",
        type=float,
        default=192.0,
        help="Target Y coordinate reached through real creative-flight motion during dynamic-view smoke.",
    )
    parser.add_argument(
        "--smoke-flight-ascent-blocks-per-second",
        type=float,
        default=20.0,
        help="Creative-flight ascent speed used before high-altitude screenshot sampling begins.",
    )
    parser.add_argument(
        "--smoke-camera-yaw-degrees-per-second",
        type=float,
        default=90.0,
        help="Continuous dynamic-view yaw speed, independent of render FPS.",
    )
    parser.add_argument(
        "--smoke-camera-pitch",
        type=float,
        default=None,
        help="Optional smoke-only fixed camera pitch for reproducible screenshot comparison.",
    )
    parser.add_argument(
        "--smoke-camera-yaw",
        type=float,
        default=None,
        help="Optional smoke-only fixed camera yaw for reproducible screenshot comparison.",
    )
    parser.add_argument(
        "--smoke-third-person",
        action="store_true",
        help="Force third-person-back camera during smoke so the local player entity model enters the RT scene.",
    )
    parser.add_argument(
        "--require-vanilla-model-capture",
        action="store_true",
        help="Require a committed vanilla ModelPart capture batch in the RT dynamic scene.",
    )
    parser.add_argument(
        "--disable-render-replacement",
        action="store_true",
        help="Force vanilla world rendering for baseline screenshots while keeping the mod loaded.",
    )
    parser.add_argument(
        "--enable-render-replacement",
        action="store_true",
        help=(
            "Exercise the guarded LevelRenderer replacement path. Before RT owns the target, fail-closed "
            "clears are allowed because vanilla/OpenGL fallback is forbidden; after RT owns the target, "
            "transient rejects must hold the committed RT front buffer."
        ),
    )
    parser.add_argument(
        "--enable-render-replacement-fail-closed",
        action="store_true",
        help=(
            "Legacy compatibility flag. Render replacement is fail-closed by default and this option cannot "
            "re-enable fallback."
        ),
    )
    parser.add_argument(
        "--require-render-replacement",
        action="store_true",
        help=(
            "Require the experimental visual LevelRenderer replacement to present a frame and cancel "
            "vanilla world rendering."
        ),
    )
    parser.add_argument(
        "--enable-visual-output-experiment",
        action="store_true",
        help=(
            "Allow experimental RT frames to touch the main render target. Use only for bounded visual tests."
        ),
    )
    parser.add_argument(
        "--enable-async-vulkan-present",
        action="store_true",
        help=(
            "Experimental WSI smoke: request a dedicated same-family present queue before Vulkan device "
            "creation and record acquire/blit/present token lifecycle in JFR. Disabled by default."
        ),
    )
    parser.add_argument(
        "--rt-frame-resource-ring-size",
        type=int,
        default=0,
        help=(
            "RT output frame-slot ring passed to the client smoke run. The GPU-shared engine "
            "default is 6; use 0 (the harness default) to follow the engine policy."
        ),
    )
    parser.add_argument(
        "--no-high-performance-gpu-preference",
        dest="prefer_high_performance_gpu",
        action="store_false",
        help="Do not temporarily request Windows high-performance GPU preference for the launched java.exe.",
    )
    nvidia_device_group = parser.add_mutually_exclusive_group()
    nvidia_device_group.add_argument(
        "--require-nvidia-device",
        dest="require_nvidia_device",
        action="store_true",
        help="Require the RTCore summary to report an NVIDIA Vulkan device.",
    )
    nvidia_device_group.add_argument(
        "--no-require-nvidia-device",
        dest="require_nvidia_device",
        action="store_false",
        help="Do not require the RTCore summary to report an NVIDIA Vulkan device, including in production mode.",
    )
    parser.add_argument(
        "--detach-after-markers",
        action="store_true",
        help="Leave Minecraft running and exit this harness after all expected markers are observed.",
    )
    parser.add_argument(
        "--observation-only",
        action="store_true",
        help=(
            "Diagnostic-only: observe until --timeout, then leave Minecraft running without sending a "
            "terminate or kill signal. This cannot prove acceptance gates."
        ),
    )
    parser.add_argument(
        "--leave-launched-client-running",
        dest="terminate_launched_client",
        action="store_false",
        help=(
            "Diagnostic-only: leave the launched client running after the complete observation window. "
            "By default the harness closes only its own Popen process at the deadline."
        ),
    )
    parser.add_argument(
        "--manual-acceptance",
        action="store_true",
        help=(
            "Run exactly 120 seconds for one human acceptance pass and leave only the harness-owned client "
            "running at the deadline."
        ),
    )
    parser.add_argument(
        "--disable-runtime-audit",
        dest="runtime_audit_enabled",
        action="store_false",
        help="Disable the read-only process/JVM audit printed by the smoke harness.",
    )
    parser.add_argument(
        "--runtime-audit-interval",
        type=float,
        default=5.0,
        help="Seconds between read-only runtime audit samples while the smoke client is alive.",
    )
    parser.add_argument(
        "--memory-audit",
        action="store_true",
        help=(
            "Diagnostic-only: enable JVM native-memory tracking, sample GC.heap_info during the run, and "
            "capture one final live-object/native-memory report before the harness closes its client."
        ),
    )
    parser.add_argument(
        "--memory-audit-output",
        type=Path,
        default=None,
        help=(
            "Optional UTF-8 report path for the raw memory audit. The harness writes atomically before "
            "terminating its client, so terminal truncation cannot discard the decisive evidence."
        ),
    )
    parser.add_argument(
        "--memory-audit-heap-dump",
        type=Path,
        default=None,
        help=(
            "Explicit diagnostic-only HPROF destination. Use only for GC-root analysis: the dump may be "
            "several GiB and pauses the client before the harness terminates it."
        ),
    )
    parser.add_argument(
        "--require-sustained-visual-stability",
        action="store_true",
        help=(
            "After all markers are observed, keep the client alive until --timeout and fail on post-takeover "
            "fail-closed clears, stale visual holds, excessive readbacks, or low sustained presentation FPS."
        ),
    )
    parser.add_argument(
        "--sustained-min-current-fps",
        type=float,
        default=90.0,
        help="Minimum latest in-game FPS sample after RT replacement has been accepted; use 0 to disable.",
    )
    parser.add_argument(
        "--sustained-min-low-fps",
        type=float,
        default=10.01,
        help=(
            "Minimum periodic current-FPS sample observed after RT replacement acceptance; "
            "loading-time samples are excluded. The default enforces the project hard floor of greater than "
            "10 FPS; use 0 only for explicit diagnostics, never acceptance."
        ),
    )
    parser.add_argument(
        "--sustained-min-presentation-fps",
        type=float,
        default=90.0,
        help="Minimum RT presentation bridge FPS after RT replacement has been accepted; use 0 to disable.",
    )
    parser.add_argument(
        "--sustained-max-current-frame-millis",
        type=float,
        default=50.0,
        help="Maximum latest in-game frame time sample after RT replacement acceptance; use 0 to disable.",
    )
    parser.add_argument(
        "--sustained-max-observed-frame-millis",
        type=float,
        default=250.0,
        help=(
            "Maximum observed in-game frame-time spike after RT replacement acceptance; use 0 to disable. "
            "This checks slow-frame/status samples instead of only the final latest sample."
        ),
    )
    parser.add_argument(
        "--sustained-max-frame-readbacks",
        type=int,
        default=4,
        help="Maximum RT CPU frame readbacks allowed during GPU-shared sustained visual smoke.",
    )
    parser.add_argument(
        "--require-fast-rt-warmup",
        action="store_true",
        help=(
            "Fail if render replacement stays in RT WARMUP too long before the first accepted/shared RT frame. "
            "This is implied by --require-sustained-visual-stability."
        ),
    )
    parser.add_argument(
        "--warmup-max-seconds",
        type=float,
        default=5.0,
        help="Maximum seconds from first render-replacement warmup deferral to first accepted/shared RT frame.",
    )
    parser.add_argument(
        "--warmup-min-current-fps",
        type=float,
        default=10.0,
        help="Minimum latest in-game FPS sample while RT render replacement is warming up; use 0 to disable.",
    )
    parser.add_argument(
        "--warmup-max-current-frame-millis",
        type=float,
        default=250.0,
        help="Maximum in-game frame time sample while RT render replacement is warming up; use 0 to disable.",
    )
    parser.add_argument(
        "--warmup-frame-time-min-world-frames",
        type=int,
        default=8,
        help=(
            "Ignore Minecraft's first N world frames for warmup frame-time spike checks while still enforcing "
            "--warmup-max-seconds from world entry. This keeps chunk-load entry spikes separate from RT warmup."
        ),
    )
    parser.set_defaults(
        prefer_high_performance_gpu=True,
        require_nvidia_device=None,
        terminate_launched_client=True,
    )
    return parser.parse_args()


def resolve_java(explicit: Path | None) -> Path:
    if explicit is not None:
        candidate = explicit
        if candidate.is_dir():
            candidate = candidate / "bin" / "java.exe"
        if candidate.is_file():
            return candidate.resolve()
        fail(f"java executable not found: {candidate}")

    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        candidate = Path(java_home) / "bin" / "java.exe"
        if candidate.is_file():
            return candidate.resolve()

    path_java = shutil.which("java")
    if path_java:
        return Path(path_java).resolve()

    fail("java executable not found; pass --java or set JAVA_HOME")


def detect_java_major_version(java_exe: Path) -> int:
    try:
        completed = subprocess.run(
            [str(java_exe), "-version"],
            capture_output=True,
            text=True,
            timeout=5.0,
            check=False,
        )
    except (OSError, subprocess.SubprocessError):
        return 0
    version_text = f"{completed.stdout}\n{completed.stderr}"
    match = re.search(r'version "([^"]+)"', version_text)
    if not match:
        match = re.search(r"\b(?:openjdk|java)\s+([0-9][^\s]*)", version_text, re.IGNORECASE)
    if not match:
        return 0
    version = match.group(1)
    if version.startswith("1."):
        legacy = re.match(r"1\.([0-9]+)", version)
        return int(legacy.group(1)) if legacy else 0
    modern = re.match(r"([0-9]+)", version)
    return int(modern.group(1)) if modern else 0


def filter_jvm_args_for_java(jvm_args: list[str], java_major: int) -> list[str]:
    filtered: list[str] = []
    for arg in jvm_args:
        if arg == "--sun-misc-unsafe-memory-access=allow" and 0 < java_major < 24:
            print(f"filtered_jvm_arg={{arg={arg}, javaMajor={java_major}, reason=requiresJava24Plus}}")
            continue
        filtered.append(arg)
    return filtered


def force_graphics_backend(game_args: list[str], backend: str) -> list[str]:
    """Return one authoritative MC 26.2 graphics-backend launch option.

    Minecraft falls back from a requested Vulkan backend to OpenGL when Vulkan
    creation fails. The smoke therefore both forces this launch option and
    separately requires the runtime interop probe's ``backendName=Vulkan``
    evidence. Normalizing an existing option here prevents duplicate launcher
    metadata from making the command-line ownership ambiguous.
    """
    if backend != "vulkan":
        raise ValueError(f"unsupported MCVulkanRT smoke graphics backend: {backend}")
    normalized: list[str] = []
    index = 0
    while index < len(game_args):
        argument = game_args[index]
        if argument == "--graphicsBackend":
            if index + 1 >= len(game_args):
                raise ValueError("--graphicsBackend is missing its value")
            index += 2
            continue
        normalized.append(argument)
        index += 1
    normalized.extend(("--graphicsBackend", backend))
    return normalized


def prepare_native_dirs(natives_dir: Path) -> None:
    for child in ("java", "jna", "lwjgl", "netty"):
        (natives_dir / child).mkdir(parents=True, exist_ok=True)


def build_classpath(metadata: dict, version_dir: Path, libraries_dir: Path) -> str:
    entries: list[Path] = []
    for library in metadata.get("libraries", []):
        if not item_allowed(library, features={}):
            continue
        relative_path = library_artifact_path(library)
        if relative_path:
            entries.append(libraries_dir / relative_path)

    jar_name = metadata.get("jar") or metadata.get("id") or version_dir.name
    entries.append(version_dir / f"{jar_name}.jar")

    deduped: list[str] = []
    seen: set[str] = set()
    missing: list[str] = []
    for entry in entries:
        resolved = str(entry.resolve())
        if resolved in seen:
            continue
        seen.add(resolved)
        if not entry.is_file():
            missing.append(resolved)
            continue
        deduped.append(resolved)

    if missing:
        print("missing classpath entries:", file=sys.stderr)
        for entry in missing[:16]:
            print(f"  {entry}", file=sys.stderr)
        if len(missing) > 16:
            print(f"  ... {len(missing) - 16} more", file=sys.stderr)
        fail("cannot launch with missing classpath entries")

    return os.pathsep.join(deduped)


def library_artifact_path(library: dict) -> str:
    artifact = library.get("downloads", {}).get("artifact")
    if artifact and artifact.get("path"):
        return artifact["path"]

    name = library.get("name")
    if not name:
        return ""

    parts = name.split(":")
    if len(parts) < 3:
        return ""
    group, artifact_id, version = parts[:3]
    classifier = parts[3] if len(parts) >= 4 else ""
    filename = f"{artifact_id}-{version}{('-' + classifier) if classifier else ''}.jar"
    return str(Path(*group.split("."), artifact_id, version, filename))


def build_variables(
    *,
    metadata: dict,
    version_dir: Path,
    assets_dir: Path,
    natives_dir: Path,
    classpath: str,
    username: str,
    width: str,
    height: str,
    quick_play_path: str,
    quick_play_singleplayer: str,
) -> dict[str, str]:
    version_name = metadata.get("id") or version_dir.name
    asset_index = metadata.get("assetIndex", {}).get("id") or metadata.get("assets") or ""
    auth_uuid = uuid.uuid5(uuid.NAMESPACE_DNS, f"mcvulkanrt:{username}").hex
    return {
        "auth_player_name": username,
        "auth_uuid": auth_uuid,
        "auth_access_token": "0",
        "auth_xuid": "0",
        "clientid": "0",
        "version_name": version_name,
        "version_type": "MCVulkanRT smoke",
        "game_directory": str(version_dir),
        "assets_root": str(assets_dir),
        "assets_index_name": asset_index,
        "natives_directory": str(natives_dir),
        "launcher_name": "MCVulkanRT-CodexSmoke",
        "launcher_version": "1",
        "classpath": classpath,
        "resolution_width": width,
        "resolution_height": height,
        "quickPlayPath": quick_play_path,
        "quickPlaySingleplayer": quick_play_singleplayer,
        "quickPlayMultiplayer": "",
        "quickPlayRealms": "",
    }


def validate_quick_play_singleplayer(version_dir: Path, value: str) -> str:
    world_name = value.strip()
    if not world_name:
        return ""
    if any(separator in world_name for separator in ("/", "\\")) or world_name in {".", ".."}:
        fail(f"quick-play singleplayer value must be a save folder name, not a path: {value}")
    world_dir = version_dir / "saves" / world_name
    if not world_dir.is_dir():
        fail(f"quick-play singleplayer save not found: {world_dir}")
    return world_name


def should_auto_create_smoke_world(args: argparse.Namespace) -> bool:
    if args.auto_create_smoke_world is not None:
        return args.auto_create_smoke_world
    if args.quick_play_singleplayer.strip():
        return False
    return (
        args.gate_stage in {"g0", "g1", "g2", "g3", "g4", "g5", "g6", "g7", "g10", "g11-environment", "production"}
        or args.smoke_dynamic_view
        or args.smoke_residency_traverse
        or args.smoke_block_mutation
        or args.require_world_tlas_dispatch
        or args.require_presentation
        or args.require_gated_presentation
        or args.enable_gpu_shared_presentation
        or args.require_gpu_shared_presentation
        or args.require_smoke_screenshot
        or args.enable_render_replacement
        or args.require_render_replacement
    )


def new_smoke_world_id() -> str:
    return f"{SMOKE_WORLD_ID_PREFIX}{int(time.time())}-{uuid.uuid4().hex[:8]}"


def managed_smoke_world_id(value: str) -> str:
    trimmed = (value or DEFAULT_REUSABLE_SMOKE_WORLD_ID).strip()
    if not trimmed:
        trimmed = DEFAULT_REUSABLE_SMOKE_WORLD_ID
    sanitized = "".join(character if is_safe_world_id_character(character) else "_" for character in trimmed)
    while sanitized.startswith(".") or sanitized.startswith("_"):
        sanitized = sanitized[1:]
    if not sanitized:
        sanitized = DEFAULT_REUSABLE_SMOKE_WORLD_ID
    if not sanitized.lower().startswith(SMOKE_WORLD_ID_PREFIX):
        sanitized = SMOKE_WORLD_ID_PREFIX + sanitized
    return sanitized


def is_safe_world_id_character(character: str) -> bool:
    return (
        ("a" <= character <= "z")
        or ("A" <= character <= "Z")
        or ("0" <= character <= "9")
        or character in {"-", "_", "."}
    )


def smoke_world_display_name(value: str) -> str:
    normalized = " ".join((value or DEFAULT_SMOKE_WORLD_NAME).split())
    return normalized[:64] if normalized else DEFAULT_SMOKE_WORLD_NAME


def validate_java_long(value: int, option_name: str) -> int:
    if value < -9223372036854775808 or value > 9223372036854775807:
        fail(f"{option_name} must fit in a signed Java long")
    return value


def validate_auto_smoke_world_slot(
    version_dir: Path,
    smoke_world_dir: Path,
    *,
    create_parent: bool,
    allow_existing: bool,
) -> None:
    saves_dir = (version_dir / "saves").resolve()
    target = smoke_world_dir.resolve()
    if target.parent != saves_dir:
        fail(f"auto smoke world must stay under the version saves directory: {target}")
    if not target.name.startswith(SMOKE_WORLD_ID_PREFIX):
        fail(f"auto smoke world id must start with {SMOKE_WORLD_ID_PREFIX}: {target.name}")
    if target.exists() and not target.is_dir():
        fail(f"auto smoke world target exists but is not a directory: {target}")
    if target.exists() and not allow_existing:
        fail(f"auto smoke world already exists; refusing to reuse or overwrite it: {target}")
    if create_parent:
        saves_dir.mkdir(parents=True, exist_ok=True)


def resolve_quick_play_path(version_dir: Path, explicit: str, quick_play_singleplayer: str) -> str:
    path = explicit.strip()
    if path:
        return str(Path(path).resolve())
    if not quick_play_singleplayer:
        return ""
    quick_play_dir = version_dir / "logs" / "mcvulkanrt-smoke"
    quick_play_dir.mkdir(parents=True, exist_ok=True)
    return str(quick_play_dir / f"quickplay-{int(time.time())}-{uuid.uuid4().hex}.json")


def expand_argument_list(items: Iterable[object], variables: dict[str, str], features: dict[str, bool]) -> list[str]:
    expanded: list[str] = []
    for item in items:
        if isinstance(item, str):
            expanded.append(substitute(item, variables))
            continue
        if not isinstance(item, dict) or not item_allowed(item, features):
            continue
        value = item.get("value", [])
        if isinstance(value, str):
            expanded.append(substitute(value, variables))
        else:
            expanded.extend(substitute(str(part), variables) for part in value)
    return expanded


def substitute(value: str, variables: dict[str, str]) -> str:
    result = value
    for key, replacement in variables.items():
        result = result.replace("${" + key + "}", replacement)
    return result


def item_allowed(item: dict, features: dict[str, bool]) -> bool:
    rules = item.get("rules")
    if not rules:
        return True

    allowed = False
    for rule in rules:
        if rule_matches(rule, features):
            allowed = rule.get("action") == "allow"
    return allowed


def rule_matches(rule: dict, features: dict[str, bool]) -> bool:
    os_rule = rule.get("os")
    if os_rule and not os_matches(os_rule):
        return False

    feature_rule = rule.get("features")
    if feature_rule:
        for name, expected in feature_rule.items():
            if bool(features.get(name, False)) != bool(expected):
                return False

    return True


def os_matches(os_rule: dict) -> bool:
    expected_name = os_rule.get("name")
    if expected_name and expected_name not in {"universal", current_minecraft_os_name()}:
        return False

    expected_arch = os_rule.get("arch")
    if expected_arch:
        machine = platform.machine().lower()
        is_x86 = machine in {"i386", "i686", "x86"}
        if expected_arch == "x86" and not is_x86:
            return False

    return True


def current_minecraft_os_name() -> str:
    if sys.platform.startswith("win"):
        return "windows"
    if sys.platform == "darwin":
        return "osx"
    return "linux"


def run_and_watch(
    *,
    command: list[str],
    java_exe: Path,
    game_dir: Path,
    timeout_seconds: float,
    expected_markers: tuple[str, ...],
    keep_natives: bool,
    natives_dir: Path,
    prefer_high_performance_gpu: bool,
    detach_after_markers: bool,
    observation_only: bool,
    terminate_launched_client: bool,
    runtime_audit_enabled: bool,
    runtime_audit_interval: float,
    memory_audit: bool,
    memory_audit_output: Path | None,
    memory_audit_heap_dump: Path | None,
    smoke_screenshot_path: Path | None,
    expected_screenshot_width: int,
    expected_screenshot_height: int,
    smoke_world_dir: Path | None,
    smoke_world_mode: str,
    cleanup_smoke_world: bool,
    auto_create_smoke_world: bool,
    require_sustained_visual_stability: bool,
    sustained_min_current_fps: float,
    sustained_min_low_fps: float,
    sustained_min_presentation_fps: float,
    sustained_max_current_frame_millis: float,
    sustained_max_observed_frame_millis: float,
    sustained_max_frame_readbacks: int,
    require_fast_rt_warmup: bool,
    warmup_max_seconds: float,
    warmup_min_current_fps: float,
    warmup_max_current_frame_millis: float,
    warmup_frame_time_min_world_frames: int,
    gate_stage: str,
    g0_candidate_evidence: G0CandidateEvidence | None,
    require_world_entry: bool,
    world_username: str,
) -> int:
    log_path = game_dir / "logs" / "latest.log"
    start_time = time.time()
    output_path = Path(tempfile.gettempdir()) / f"mcvulkanrt-smoke-{int(start_time)}.log"
    jfr_name = f"MCVulkanRTSmoke_{int(start_time)}"
    jfr_path = Path(tempfile.gettempdir()) / f"mcvulkanrt-smoke-{int(start_time)}.jfr"
    command = with_startup_jfr_recording(command, jfr_name, jfr_path)
    if smoke_world_dir is not None:
        print(
            "managed_smoke_world{"
            + ", ".join(
                [
                    f"path={smoke_world_dir}",
                    f"mode={smoke_world_mode}",
                    f"create={str(auto_create_smoke_world).lower()}",
                    f"cleanup={str(cleanup_smoke_world).lower()}",
                ]
            )
            + "}"
        )
    assert_no_existing_minecraft_client(java_exe, game_dir)
    with temporary_windows_gpu_preference(java_exe, prefer_high_performance_gpu):
        with output_path.open("w", encoding="utf-8", errors="replace") as output_handle:
            process = subprocess.Popen(
                command,
                cwd=str(game_dir),
                stdin=subprocess.DEVNULL,
                stdout=output_handle,
                stderr=subprocess.STDOUT,
                creationflags=getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0),
            )
        print(f"launched pid={process.pid}")
        return watch_process(
            process=process,
            command=command,
            java_exe=java_exe,
            log_path=log_path,
            start_time=start_time,
            timeout_seconds=timeout_seconds,
            expected_markers=expected_markers,
            output_path=output_path,
            keep_natives=keep_natives,
            natives_dir=natives_dir,
            detach_after_markers=detach_after_markers,
            observation_only=observation_only,
            terminate_launched_client=terminate_launched_client,
            runtime_audit_enabled=runtime_audit_enabled,
            runtime_audit_interval=runtime_audit_interval,
            memory_audit=memory_audit,
            memory_audit_output=memory_audit_output,
            memory_audit_heap_dump=memory_audit_heap_dump,
            smoke_screenshot_path=smoke_screenshot_path,
            expected_screenshot_width=expected_screenshot_width,
            expected_screenshot_height=expected_screenshot_height,
            smoke_world_dir=smoke_world_dir,
            cleanup_smoke_world=cleanup_smoke_world,
            require_sustained_visual_stability=require_sustained_visual_stability,
            sustained_min_current_fps=sustained_min_current_fps,
            sustained_min_low_fps=sustained_min_low_fps,
            sustained_min_presentation_fps=sustained_min_presentation_fps,
            sustained_max_current_frame_millis=sustained_max_current_frame_millis,
            sustained_max_observed_frame_millis=sustained_max_observed_frame_millis,
            sustained_max_frame_readbacks=sustained_max_frame_readbacks,
            require_fast_rt_warmup=require_fast_rt_warmup,
            warmup_max_seconds=warmup_max_seconds,
            warmup_min_current_fps=warmup_min_current_fps,
            warmup_max_current_frame_millis=warmup_max_current_frame_millis,
            warmup_frame_time_min_world_frames=warmup_frame_time_min_world_frames,
            gate_stage=gate_stage,
            g0_candidate_evidence=g0_candidate_evidence,
            require_world_entry=require_world_entry,
            world_username=world_username,
            jfr_name=jfr_name,
            jfr_path=jfr_path,
        )


def watch_process(
    *,
    process: subprocess.Popen[str],
    command: list[str],
    java_exe: Path,
    log_path: Path,
    start_time: float,
    timeout_seconds: float,
    expected_markers: tuple[str, ...],
    output_path: Path,
    keep_natives: bool,
    natives_dir: Path,
    detach_after_markers: bool,
    observation_only: bool,
    terminate_launched_client: bool,
    runtime_audit_enabled: bool,
    runtime_audit_interval: float,
    memory_audit: bool,
    memory_audit_output: Path | None,
    memory_audit_heap_dump: Path | None,
    smoke_screenshot_path: Path | None,
    expected_screenshot_width: int,
    expected_screenshot_height: int,
    smoke_world_dir: Path | None,
    cleanup_smoke_world: bool,
    require_sustained_visual_stability: bool,
    sustained_min_current_fps: float,
    sustained_min_low_fps: float,
    sustained_min_presentation_fps: float,
    sustained_max_current_frame_millis: float,
    sustained_max_observed_frame_millis: float,
    sustained_max_frame_readbacks: int,
    require_fast_rt_warmup: bool,
    warmup_max_seconds: float,
    warmup_min_current_fps: float,
    warmup_max_current_frame_millis: float,
    warmup_frame_time_min_world_frames: int,
    gate_stage: str,
    g0_candidate_evidence: G0CandidateEvidence | None,
    require_world_entry: bool,
    world_username: str,
    jfr_name: str,
    jfr_path: Path,
) -> int:
    found: set[str] = set()
    markers_reported = False
    # The requested duration is the useful in-world evidence window for isolated Gates. JVM
    # bootstrap has a separate hard cap, so slow resource reload cannot silently reduce a 40 s
    # Gate to ten seconds while a failed auto-entry still remains bounded.
    active_window_started_at: float | None = None
    isolated_world_window = uses_isolated_world_smoke_window(gate_stage, require_world_entry)
    deadline = initial_smoke_deadline(
        start_time, timeout_seconds, gate_stage, require_world_entry
    )
    runtime_audit = RuntimeAudit(
        pid=process.pid,
        command=command,
        java_exe=java_exe,
        game_dir=log_path.parent.parent,
        interval_seconds=runtime_audit_interval,
        enabled=runtime_audit_enabled,
        memory_audit=memory_audit,
        heap_dump_path=memory_audit_heap_dump,
    )
    # The recording starts during JVM bootstrap, before Minecraft loads mods
    # or initializes the renderer. Attaching after launch loses precisely the
    # startup and RT-warmup evidence a smoke failure needs.
    jfr_started = True
    jfr_error = ""
    memory_audit_artifact: Path | None = None
    print("jfr_start_mode=vmStartup")
    print(f"jfr_recording_name={jfr_name}")
    print(f"jfr_path={jfr_path}")

    def smoke_failure_reasons(log_text: str) -> list[tuple[str, str]]:
        reasons: list[tuple[str, str]] = []
        if not jfr_started:
            reasons.append(("jfr_smoke_log", jfr_error or "requiredJfrDidNotStart"))
        if gate_stage in {"g0", "g1", "g2", "g3", "g4", "g5", "g6", "g7"}:
            reference_reason = g0_runtime_reference_reason(log_text, g0_candidate_evidence)
            if reference_reason:
                reasons.append((f"{gate_stage}_reference_smoke_log", reference_reason))
            if gate_stage in CAPTURE_FIRST_STAGES:
                isolation_reason = (
                    g5_runtime_isolation_reason(log_text)
                    if gate_stage == "g5" else
                    g6_runtime_isolation_reason(log_text)
                    if gate_stage == "g6" else
                    g0_runtime_isolation_reason(log_text)
                )
            elif gate_stage == "g0":
                isolation_reason = g0_runtime_isolation_reason(log_text)
            elif gate_stage == "g1":
                isolation_reason = g1_runtime_isolation_reason(log_text)
            elif gate_stage == "g3":
                isolation_reason = g3_runtime_isolation_reason(log_text)
            elif gate_stage == "g4":
                isolation_reason = g4_runtime_isolation_reason(log_text)
            elif gate_stage == "g5":
                isolation_reason = g5_runtime_isolation_reason(log_text)
            elif gate_stage == "g6":
                isolation_reason = g6_runtime_isolation_reason(log_text)
            else:
                isolation_reason = g7_runtime_isolation_reason(log_text)
            if isolation_reason:
                reasons.append((f"{gate_stage}_runtime_isolation", isolation_reason))
            memory_reason = runtime_audit.memory_evidence_reason()
            if memory_reason:
                reasons.append((f"{gate_stage}_memory_evidence", memory_reason))
            if gate_stage in {"g2", "g3", "g4", "g5", "g6", "g7"}:
                process_memory_reason = runtime_audit.process_memory_evidence_reason()
                if process_memory_reason:
                    reasons.append(("g3_process_memory_evidence", process_memory_reason))
            if gate_stage in {"g0", "g1"}:
                retained_heap_reason = capture_first_reference_retained_heap_reason(
                    runtime_audit.class_histogram_output()
                )
            elif gate_stage == "g2":
                retained_heap_reason = capture_first_reference_retained_heap_reason(
                    runtime_audit.class_histogram_output(), G2_MAX_RETAINED_HEAP_BYTES
                )
            elif gate_stage == "g3":
                retained_heap_reason = g3_retained_heap_reason(runtime_audit.class_histogram_output())
            elif gate_stage == "g4":
                retained_heap_reason = g4_retained_heap_reason(runtime_audit.class_histogram_output())
            elif gate_stage == "g5":
                retained_heap_reason = g5_retained_heap_reason(runtime_audit.class_histogram_output())
            elif gate_stage == "g6":
                retained_heap_reason = g6_retained_heap_reason(runtime_audit.class_histogram_output())
            else:
                retained_heap_reason = g7_retained_heap_reason(runtime_audit.class_histogram_output())
            if retained_heap_reason:
                reasons.append((f"{gate_stage}_retained_heap", retained_heap_reason))
            if memory_audit_artifact is None:
                reasons.append((f"{gate_stage}_memory_artifact", "missing"))
            capture_reason = capture_first_smoke_reason(log_text, gate_stage)
            if capture_reason:
                reasons.append((f"{gate_stage}_capture_first", capture_reason))
        if gate_stage not in CAPTURE_FIRST_STAGES and gate_stage == "g3":
            registry_reason = g3_registry_smoke_reason(log_text)
            if registry_reason:
                reasons.append(("g3_registry_smoke_log", registry_reason))
        if gate_stage not in CAPTURE_FIRST_STAGES and gate_stage == "g4":
            registry_reason = g3_registry_smoke_reason(log_text)
            if registry_reason:
                reasons.append(("g4_registry_smoke_log", registry_reason))
            content_reason = g4_content_dependency_smoke_reason(log_text)
            if content_reason:
                reasons.append(("g4_content_dependency_smoke_log", content_reason))
        if gate_stage not in CAPTURE_FIRST_STAGES and gate_stage in {"g5", "g6"}:
            registry_reason = g3_registry_smoke_reason(log_text)
            if registry_reason:
                reasons.append((f"{gate_stage}_registry_smoke_log", registry_reason))
            content_reason = g4_content_dependency_smoke_reason(log_text)
            if content_reason:
                reasons.append((f"{gate_stage}_content_dependency_smoke_log", content_reason))
            snapshot_reason = g5_snapshot_smoke_reason(log_text)
            if snapshot_reason:
                reasons.append((f"{gate_stage}_snapshot_smoke_log", snapshot_reason))
        if gate_stage == "g7":
            semantic_reason = g6_semantic_smoke_reason(log_text)
            if semantic_reason:
                reasons.append((f"{gate_stage}_semantic_smoke_log", semantic_reason))
        if gate_stage == "g6":
            composition_reason = g6_world_composition_smoke_reason(log_text)
            if composition_reason:
                reasons.append(("g6_world_composition_smoke_log", composition_reason))
        if gate_stage == "g7":
            asset_reason = g7_asset_compilation_smoke_reason(log_text)
            if asset_reason:
                reasons.append(("g7_asset_compilation_smoke_log", asset_reason))
        if require_world_entry:
            world_reason = world_entry_smoke_reason(log_text, world_username)
            if world_reason:
                reasons.append(("world_entry_smoke_log", world_reason))
        if SMOKE_SCREENSHOT_MARKER in found:
            screenshot_reason = required_screenshot_smoke_reason(
                smoke_screenshot_path,
                start_time,
                expected_screenshot_width,
                expected_screenshot_height,
            )
            if screenshot_reason:
                reasons.append(("screenshot_smoke_log", screenshot_reason))
        if gate_stage != "g0":
            early_failure = next((marker for marker in EARLY_FAILURE_MARKERS if marker in log_text), "")
            if early_failure:
                reasons.append(("early_failure_smoke_log", early_failure))
            forbidden_reason = forbidden_smoke_reason(log_text)
            if forbidden_reason:
                reasons.append(("forbidden_smoke_log", forbidden_reason))
        g10_reason = (
            g10_stage_smoke_reason(log_text)
            if gate_stage in {"g10", "g11-environment"}
            else ""
        )
        if g10_reason:
            reasons.append(("g10_stage_smoke_log", g10_reason))
        if gate_stage == "g11-environment":
            residency_reason = g11_section_residency_smoke_reason(log_text)
            if residency_reason:
                reasons.append(("g11_residency_smoke_log", residency_reason))
        warmup_reason = fast_rt_warmup_smoke_reason(
            log_text,
            warmup_max_seconds,
            warmup_min_current_fps,
            warmup_max_current_frame_millis,
            warmup_frame_time_min_world_frames,
        ) if require_fast_rt_warmup else ""
        if warmup_reason:
            reasons.append(("fast_rt_warmup_smoke_log", warmup_reason))
        # G10 owns lease import, GPU copy/present and exact retirement.  It may
        # legitimately remain fail-closed behind an upstream semantic blocker,
        # so requiring final cutover telemetry here would conflate G10 with the
        # G12 release gate.  Production is the only stage allowed to require a
        # fully active replacement front and its stable-frame trace.
        if requires_takeover_evidence(gate_stage):
            takeover_reason = rt_takeover_handoff_smoke_reason(log_text)
            if takeover_reason:
                reasons.append(("rt_takeover_handoff_smoke_log", takeover_reason))
            stable_fps_reason = rt_takeover_stable_fps_smoke_reason(log_text)
            if stable_fps_reason:
                reasons.append(("rt_takeover_stable_fps_smoke_log", stable_fps_reason))
            frame_trace_reason = rt_takeover_frame_trace_smoke_reason(log_text) if not stable_fps_reason else ""
            if frame_trace_reason:
                reasons.append(("rt_takeover_frame_trace_smoke_log", frame_trace_reason))
        sustained_reason = sustained_visual_smoke_reason(
            log_text,
            sustained_min_current_fps,
            sustained_min_low_fps,
            sustained_min_presentation_fps,
            sustained_max_current_frame_millis,
            sustained_max_observed_frame_millis,
            sustained_max_frame_readbacks,
        ) if require_sustained_visual_stability else ""
        if sustained_reason:
            reasons.append(("sustained_visual_smoke_log", sustained_reason))
        return reasons

    def print_smoke_failures(reasons: list[tuple[str, str]]) -> None:
        for label, reason in reasons:
            print(f"{label}={reason}")

    def persist_memory_audit() -> None:
        nonlocal memory_audit_artifact
        if memory_audit_artifact is not None:
            return
        try:
            artifact = runtime_audit.write_memory_audit(memory_audit_output)
        except OSError as ex:
            print(f"memory_audit_artifact=failed reason={type(ex).__name__}:{ex}", file=sys.stderr)
            return
        if artifact is not None:
            memory_audit_artifact = artifact
            print(f"memory_audit_artifact={artifact}")

    try:
        while time.time() < deadline:
            runtime_audit.sample_if_due()
            log_text = read_fresh_log(log_path, start_time)
            found.update(markers_in_log(log_text, expected_markers))
            world_entry_complete = (
                isolated_world_window
                and world_entry_smoke_reason(log_text, world_username) == ""
            )
            active_edge_observed = world_entry_complete or (
                not isolated_world_window and RT_RENDER_REPLACEMENT_MARKER in log_text
            )
            if active_window_started_at is None and active_edge_observed:
                active_window_started_at = time.time()
                if isolated_world_window:
                    deadline = active_window_started_at + timeout_seconds
                print(
                    "active_smoke_window_started="
                    f"elapsedSeconds={active_window_started_at - start_time:.1f}, "
                    f"remainingSeconds={max(0.0, deadline - active_window_started_at):.1f}, "
                    f"edge={'worldEntry' if isolated_world_window else 'rtReplacement'}"
                )
            if observation_only:
                if process.poll() is not None:
                    runtime_audit.sample(force=True)
                    print("observation_only_process_exited_before_timeout")
                    print_result(
                        found,
                        expected_markers,
                        process.returncode,
                        log_text,
                        read_output_tail(output_path),
                        runtime_audit.summary_lines(),
                        screenshot_summary(smoke_screenshot_path, start_time),
                    )
                    return 0
                time.sleep(0.5)
                continue
            return_code = process.poll()
            if return_code is not None:
                runtime_audit.sample(force=True)
                failure_reasons = smoke_failure_reasons(log_text)
                if gate_stage in ISOLATED_WORLD_WINDOW_STAGES:
                    failure_reasons.append((f"{gate_stage}_full_window", "processExitedBefore40Seconds"))
                print_smoke_failures(failure_reasons)
                print_result(
                    found,
                    expected_markers,
                    return_code,
                    log_text,
                    read_output_tail(output_path),
                    runtime_audit.summary_lines(),
                    screenshot_summary(smoke_screenshot_path, start_time),
                )
                return 0 if (
                    len(found) == len(expected_markers)
                    and return_code == 0
                    and not failure_reasons
                ) else 1
            takeover_hidden_observed = rt_takeover_loading_hidden_observed(log_text)
            stable_fps_reason = rt_takeover_stable_fps_smoke_reason(log_text) if takeover_hidden_observed else ""
            frame_trace_reason = (
                rt_takeover_frame_trace_smoke_reason(log_text)
                if takeover_hidden_observed and not stable_fps_reason
                else ""
            )
            stable_fps_observed = takeover_hidden_observed and not stable_fps_reason and not frame_trace_reason
            if len(found) == len(expected_markers) and takeover_hidden_observed and not stable_fps_observed:
                # The marker can appear at TRACE. Keep the real client alive
                # until vanilla's own loading-close edge and post-active FPS
                # window make the handoff contract measurable.
                if not markers_reported:
                    print("all expected markers observed; waiting for RT handoff and stable FPS telemetry")
                    markers_reported = True
                time.sleep(0.5)
                continue
            if len(found) == len(expected_markers):
                runtime_audit.sample(force=True)
                if detach_after_markers:
                    failure_reasons = smoke_failure_reasons(log_text)
                    print_smoke_failures(failure_reasons)
                    print("all expected markers observed; leaving process running")
                    print_result(
                        found,
                        expected_markers,
                        process.poll(),
                        log_text,
                        read_output_tail(output_path),
                        runtime_audit.summary_lines(),
                        screenshot_summary(smoke_screenshot_path, start_time),
                        detached_by_harness=True,
                    )
                    return 0 if not failure_reasons else 1
                if not markers_reported:
                    print("all expected markers observed; collecting the complete smoke window")
                    markers_reported = True
                time.sleep(0.5)
                continue
            time.sleep(0.5)

        log_text = read_fresh_log(log_path, start_time)
        found.update(markers_in_log(log_text, expected_markers))
        runtime_audit.sample(force=True)
        if active_window_started_at is None:
            print(f"smoke_total_timeout_seconds={timeout_seconds:g}")
        if observation_only:
            print(f"observation_only_elapsed_seconds={timeout_seconds:g}; leaving process running")
            print_result(
                found,
                expected_markers,
                process.poll(),
                log_text,
                read_output_tail(output_path),
                runtime_audit.summary_lines(),
                screenshot_summary(smoke_screenshot_path, start_time),
                detached_by_harness=True,
            )
            return 0
        if jfr_started:
            dump_jfr_recording(java_exe, process.pid, jfr_name, jfr_path)
        # The histogram must run while the harness still owns a live JVM. Calling it from
        # print_result after finish_launched_process() silently converts the most valuable
        # diagnostic into "process_exited" on every successful bounded smoke.
        runtime_audit.final_memory_report()
        persist_memory_audit()
        return_code, terminated_by_harness = finish_launched_process(
            process,
            terminate_launched_client,
            graceful_timeout_seconds=(
                CAPTURE_FIRST_MEMORY_AUDIT_HEADROOM_SECONDS
                + CAPTURE_FIRST_GRACEFUL_SHUTDOWN_SECONDS
                if gate_stage in {"g5", "g6"}
                else 0.0
            ),
        )
        # A graceful Minecraft stop emits the Provider close snapshot after the evidence window.
        # Re-read the authoritative log before classifying the run; otherwise the harness would
        # discard the very retirement proof it asked the client to produce.
        log_text = read_fresh_log(log_path, start_time)
        found.update(markers_in_log(log_text, expected_markers))
        failure_reasons = smoke_failure_reasons(log_text)
        print_smoke_failures(failure_reasons)
        harness_success = len(found) == len(expected_markers) and not failure_reasons
        client_alive = process.poll() is None
        print_result(
            found,
            expected_markers,
            return_code,
            log_text,
            read_output_tail(output_path),
            runtime_audit.summary_lines(),
            screenshot_summary(smoke_screenshot_path, start_time),
            terminated_by_harness=terminated_by_harness,
            detached_by_harness=client_alive,
            harness_success=harness_success,
        )
        return 0 if harness_success else 1
    finally:
        # Early exits (failed startup, detach, or observation-only) still need the same
        # durable report while their JVM is alive. The normal deadline path has already
        # persisted it above, so this is intentionally idempotent.
        persist_memory_audit()
        if jfr_started:
            if process.poll() is None:
                dump_jfr_recording(java_exe, process.pid, jfr_name, jfr_path)
                stop_jfr_recording(java_exe, process.pid, jfr_name)
            elif not jfr_path.is_file():
                print(f"jfr_dump_missing={jfr_path}", file=sys.stderr)
        if should_cleanup_owned_process(
            terminate_launched_client=terminate_launched_client,
            observation_only=observation_only,
            detach_after_markers=detach_after_markers,
        ) and process.poll() is None:
            cleanup_return_code, cleanup_terminated = finish_launched_process(process, True)
            print(
                "smoke_finally_cleanup="
                f"terminated:{str(cleanup_terminated).lower()},returnCode:{cleanup_return_code}"
            )
        jfr_artifact_ready = jfr_path.is_file() and jfr_path.stat().st_size > 0
        print(f"jfr_artifact={jfr_path if jfr_artifact_ready else 'missing'}")
        client_alive = process.poll() is None
        if client_alive:
            print(f"launcher_output_path={output_path}")
        else:
            remove_launcher_output_if_released(output_path)
        if not keep_natives and not client_alive:
            shutil.rmtree(natives_dir, ignore_errors=True)
        if not client_alive and cleanup_smoke_world:
            cleanup_auto_smoke_world(log_path.parent.parent, smoke_world_dir)
        if jfr_started and not jfr_artifact_ready:
            raise RuntimeError(f"required smoke JFR artifact was not produced: {jfr_path}")


def remove_launcher_output_if_released(output_path: Path) -> bool:
    """Removes a closed launcher log without masking the primary smoke result."""
    try:
        output_path.unlink(missing_ok=True)
        return True
    except PermissionError:
        # A just-exited Windows child can retain its inherited stdout handle briefly. The raw
        # launcher log is useful failure evidence; preserving it is safer than replacing the
        # actual client failure with a cleanup exception.
        print(f"launcher_output_cleanup_deferred={output_path}", file=sys.stderr)
        return False


@contextlib.contextmanager
def temporary_windows_gpu_preference(java_exe: Path, enabled: bool):
    if not enabled or sys.platform != "win32":
        yield
        return

    try:
        import winreg
    except ImportError:
        yield
        return

    executable = str(java_exe.resolve())
    missing = object()
    key = None
    previous_value = missing
    previous_type = winreg.REG_SZ
    try:
        key = winreg.CreateKeyEx(
            winreg.HKEY_CURRENT_USER,
            WINDOWS_GPU_PREFERENCE_KEY,
            0,
            winreg.KEY_QUERY_VALUE | winreg.KEY_SET_VALUE,
        )
        try:
            previous_value, previous_type = winreg.QueryValueEx(key, executable)
        except FileNotFoundError:
            previous_value = missing
        winreg.SetValueEx(key, executable, 0, winreg.REG_SZ, WINDOWS_HIGH_PERFORMANCE_GPU_PREFERENCE)
        print(f"temporary_high_performance_gpu_preference=enabled executable={executable}")
    except OSError as ex:
        print(f"temporary_high_performance_gpu_preference=unavailable reason={ex}", file=sys.stderr)
    try:
        yield
    finally:
        if key is not None:
            try:
                if previous_value is missing:
                    try:
                        winreg.DeleteValue(key, executable)
                    except FileNotFoundError:
                        pass
                else:
                    winreg.SetValueEx(key, executable, 0, previous_type, previous_value)
            finally:
                winreg.CloseKey(key)


def read_fresh_log(log_path: Path, start_time: float) -> str:
    if not log_path.is_file():
        return ""
    if log_path.stat().st_mtime + 2.0 < start_time:
        return ""
    return log_path.read_text(encoding="utf-8", errors="replace")


def markers_in_log(log_text: str, expected_markers: tuple[str, ...]) -> set[str]:
    return {marker for marker in expected_markers if marker_present(log_text, marker)}


def g10_stage_smoke_reason(log_text: str) -> str:
    """Validate the latest bounded G10 lease/presentation accounting sample.

    A G10 smoke may legitimately exercise either a presented GPU-shared frame
    or semantic-readiness fail-closed behavior. Both paths must prove bounded
    ownership, zero CPU readback, and an explicit non-failure result.
    """
    sample_line = ""
    for line in log_text.splitlines():
        if G10_VULKAN_PRESENTATION_SAMPLE_MARKER in line:
            sample_line = line.split(G10_VULKAN_PRESENTATION_SAMPLE_MARKER, 1)[1]
    if not sample_line:
        return "missingPresentationAccountingSample"

    fields = dict(re.findall(r"([A-Za-z][A-Za-z0-9]*)=([^\s]+)", sample_line))
    required_integer_fields = (
        "accepted",
        "readinessRejected",
        "superseded",
        "queuedRetired",
        "submitted",
        "releaseExternal",
        "releaseCpu",
        "closed",
        "presented",
        "retired",
        "inFlight",
        "pendingCpu",
        "readinessSkips",
        "compositions",
        "repeated",
        "postWorldReplays",
    )
    try:
        values = {name: int(fields[name]) for name in required_integer_fields}
    except (KeyError, ValueError) as ex:
        return f"malformedPresentationAccounting:{type(ex).__name__}"
    if any(value < 0 for value in values.values()):
        return "negativePresentationAccounting"
    if fields.get("failure") != "NONE":
        return f"presentationFailure:{fields.get('failure', 'missing')}"
    if fields.get("readback") != "false":
        return f"cpuReadbackEnabled:{fields.get('readback', 'missing')}"
    if fields.get("queued") not in {"true", "false"}:
        return "malformedQueuedState"
    if fields.get("awaitingSurface") not in {"true", "false"}:
        return "malformedAwaitingSurfaceState"
    if fields.get("historyReady") not in {"true", "false"}:
        return "malformedHistoryReadyState"
    if values["inFlight"] > 4:
        return f"presentationContextDebtExceeded:{values['inFlight']}"
    if values["pendingCpu"] > values["inFlight"]:
        return "pendingCpuLeaseExceedsContextDebt"
    if values["submitted"] > values["accepted"]:
        return "submittedExceedsAccepted"
    released = values["releaseExternal"] + values["releaseCpu"]
    if values["submitted"] != released + values["pendingCpu"]:
        return "submittedCompletionDebtMismatch"
    if values["closed"] != released + values["queuedRetired"]:
        return "closeOwnershipMismatch"

    queued_debt = 1 if fields["queued"] == "true" else 0
    if values["accepted"] != values["submitted"] + values["queuedRetired"] + queued_debt:
        return "acceptedOwnershipMismatch"
    if values["superseded"] > values["queuedRetired"]:
        return "supersededExceedsQueuedRetirements"
    awaiting_surface_debt = 1 if fields["awaitingSurface"] == "true" else 0
    # Surface outcomes belong to each world composition, including repeated history
    # compositions that intentionally reuse the last completed Provider image.  Provider
    # submissions have a separate lease/completion ledger above and are not the surface
    # denominator once repeated compositions are present.
    if values["compositions"] != values["presented"] + values["retired"] + awaiting_surface_debt:
        return "compositionSurfaceOutcomeMismatch"
    if values["readinessSkips"] <= 0:
        return "missingReadinessEvaluation"
    if values["repeated"] > values["compositions"]:
        return "repeatedCompositionExceedsCompositions"
    if values["postWorldReplays"] != values["compositions"]:
        return "postWorldPresentationReplayMismatch"
    return ""


def g11_section_residency_smoke_reason(log_text: str) -> str:
    """Validate the declared and observed G7/G8 direct-memory working-set contract."""
    installed = ""
    latest_g7 = ""
    latest_g8 = ""
    for line in log_text.splitlines():
        if G7_HOST_ASSET_COMPILATION_MARKER in line:
            if " installed:" in line:
                installed = line
            if " residency=count:" in line:
                latest_g7 = line
        if G8_SCENE_TRANSACTION_MARKER in line and " sectionMeshResidency=count:" in line:
            latest_g8 = line
    if not installed:
        return "missingResidencyLimitDeclaration"
    limits = re.search(
        r"residencySoftMeshes=([0-9]+), residencyHardMeshes=([0-9]+), "
        r"residencySoftBytes=([0-9]+), residencyHardBytes=([0-9]+), "
        r"residencyConcurrentEvictions=([0-9]+), "
        r"residencyRetirementPollsPerMaintenance=([0-9]+)",
        installed,
    )
    if limits is None:
        return "malformedResidencyLimitDeclaration"
    soft_meshes, hard_meshes, soft_bytes, hard_bytes, concurrent, polls = (
        int(value) for value in limits.groups()
    )
    if not (0 < soft_meshes < hard_meshes and 0 < soft_bytes < hard_bytes):
        return "invalidResidencySoftHardOrdering"
    if concurrent <= 0 or concurrent > hard_meshes or polls <= 0 or polls > concurrent:
        return "invalidResidencyEvictionBounds"
    if not latest_g7:
        return "missingG7ResidencySample"

    ownership = re.search(
        r"residency=count:([0-9]+)/peak:([0-9]+)/bytes:([0-9]+)/peakBytes:([0-9]+)",
        latest_g7,
    )
    lifecycle = re.search(
        r"/evictions:([0-9]+)/completed:([0-9]+)/capacity:([0-9]+)/distance:([0-9]+)",
        latest_g7,
    )
    cancellations = re.search(
        r"/held:([0-9]+)/staleHeld:([0-9]+)/resetCancelled:([0-9]+)/([0-9]+)"
        r"/closeDiscarded:([0-9]+)/([0-9]+)",
        latest_g7,
    )
    debt = re.search(
        r"/permits:general:(?P<general>[0-9]+)/held:(?P<held>[0-9]+)"
        r"/pendingDebt:(?P<pending_debt>[0-9]+)/heldDebt:(?P<held_debt>[0-9]+)"
        r"/cameraReady:(?P<camera_ready>true|false)"
        # G7 gained the camera-region evidence between cameraReady and the
        # bounded debt flags. Keep this parser compatible with both the old
        # smoke artifacts and the current diagnostic contract.
        r"(?:/cameraRegion=ready:[0-9]+/required:[0-9]+/resident:[0-9]+"
        r"/acceptedEmpty:[0-9]+/missing:[0-9]+/stale:[0-9]+/firstStale:-?[0-9]+)?"
        r"/saturated:(?P<saturated>true|false)/pending:(?P<pending>true|false)"
        r"/candidateHeld:(?P<candidate_held>true|false)"
        r"/gateFailed:(?P<gate_failed>true|false)",
        latest_g7,
    )
    if ownership is None or lifecycle is None or cancellations is None or debt is None:
        return "malformedG7ResidencySample"
    resident, peak_resident, retained, peak_retained = (
        int(value) for value in ownership.groups()
    )
    requests, completions, capacity_evictions, distance_swaps = (
        int(value) for value in lifecycle.groups()
    )
    held_total, stale_held, reset_evictions, reset_held, close_evictions, close_held = (
        int(value) for value in cancellations.groups()
    )
    general_permits = int(debt.group("general"))
    held_permits = int(debt.group("held"))
    pending = int(debt.group("pending_debt"))
    held_debt = int(debt.group("held_debt"))
    camera_ready = debt.group("camera_ready")
    pending_flag = debt.group("pending")
    held_flag = debt.group("candidate_held")
    gate_failed = debt.group("gate_failed")
    if resident > hard_meshes or peak_resident > hard_meshes:
        return f"residentMeshBoundExceeded={resident}/{peak_resident}>{hard_meshes}"
    if retained > hard_bytes or peak_retained > hard_bytes:
        return f"residentByteBoundExceeded={retained}/{peak_retained}>{hard_bytes}"
    if completions > requests or capacity_evictions + distance_swaps != requests:
        return "residencyEvictionLifecycleMismatch"
    if requests != completions + reset_evictions + close_evictions + pending:
        return "residencyEvictionDebtMismatch"
    held_admissions = re.search(r"/heldAdmitted:([0-9]+)", latest_g7)
    if held_admissions is None or held_total != (
            stale_held + reset_held + close_held + held_debt
            + int(held_admissions.group(1))
    ):
        return "residencyHeldCandidateDebtMismatch"
    if (pending > concurrent or held_debt > concurrent
            or general_permits + held_permits > hard_meshes):
        return "residencyBoundedDebtExceeded"
    if held_debt > pending + held_permits:
        return "residencyHeldCandidateHasNoRetirementOrVacancy"
    if (pending != 0) != (pending_flag == "true"):
        return "residencyPendingFlagMismatch"
    if (held_debt != 0) != (held_flag == "true"):
        return "residencyHeldFlagMismatch"
    if camera_ready != "true":
        return "residencyCameraAuthorityMissing"
    if gate_failed == "true":
        return "residencyGateFailed"

    if not latest_g8:
        return "missingG8ResidencySample"
    accepted = re.search(
        r"sectionMeshResidency=count:([0-9]+)/peak:([0-9]+)/bytes:([0-9]+)/peakBytes:([0-9]+)",
        latest_g8,
    )
    if accepted is None:
        return "malformedG8ResidencySample"
    g8_resident, g8_peak, g8_retained, g8_peak_retained = (
        int(value) for value in accepted.groups()
    )
    if g8_resident > hard_meshes or g8_peak > hard_meshes:
        return f"g8ResidentMeshBoundExceeded={g8_resident}/{g8_peak}>{hard_meshes}"
    if g8_retained > hard_bytes or g8_peak_retained > hard_bytes:
        return f"g8ResidentByteBoundExceeded={g8_retained}/{g8_peak_retained}>{hard_bytes}"
    return ""


def marker_present(log_text: str, marker: str) -> bool:
    if marker in log_text:
        return True
    if marker == CAPABILITY_MARKER:
        # The backend must be opened by Minecraft's Render thread because it
        # borrows that thread's VkQueue. Accept the older completion wording
        # and the newer render-thread activation wording, but never accept the
        # background probe's merely-published capability result.
        return RENDER_THREAD_CAPABILITY_MARKER in log_text
    if marker == OPENGL_EXTERNAL_MEMORY_INTEROP_MARKER:
        return structured_probe_ready(log_text, "externalMemoryProbe")
    if marker == OPENGL_EXTERNAL_SEMAPHORE_INTEROP_MARKER:
        return structured_probe_ready(log_text, "externalSemaphoreProbe")
    return False


def structured_probe_ready(log_text: str, probe_name: str) -> bool:
    return re.search(
        rf"{re.escape(probe_name)}\{{[^}}\n]*successful=true[^}}\n]*reason=ready",
        log_text,
    ) is not None


def forbidden_smoke_reason(log_text: str) -> str:
    for marker in FORBIDDEN_RENDER_REPLACEMENT_MARKERS:
        if marker in log_text:
            return marker
    for counter in FORBIDDEN_RENDER_REPLACEMENT_COUNTERS:
        if positive_log_counter(log_text, counter):
            return f"{counter}>0"
    return ""


@contextlib.contextmanager
def temporary_smoke_options(
    version_dir: Path,
    *,
    max_fps: int,
    disable_vsync: bool,
    override_width: int,
    override_height: int,
    fullscreen: bool,
    render_distance: int,
):
    updates: dict[str, str] = {}
    if disable_vsync:
        updates["enableVsync"] = "false"
    if max_fps > 0:
        # Minecraft 26.2 validates options.txt maxFps in [10, 260]. The smoke
        # can still request a higher runtime cap through the MCVulkanRT mixin;
        # keeping the file value legal prevents option-parse errors from hiding
        # the actual FPS gate result.
        updates["maxFps"] = str(min(max_fps, MINECRAFT_OPTIONS_MAX_FRAMERATE))
    if override_width > 0 and override_height > 0:
        updates["fullscreen"] = str(fullscreen).lower()
        updates["exclusiveFullscreen"] = str(fullscreen).lower()
        updates["overrideWidth"] = str(override_width)
        updates["overrideHeight"] = str(override_height)
    if render_distance > 0:
        updates["renderDistance"] = str(render_distance)
    if not updates:
        yield
        return

    options_path = version_dir / "options.txt"
    original_exists = options_path.exists()
    original_text = options_path.read_text(encoding="utf-8", errors="replace") if original_exists else ""
    updated_text = upsert_minecraft_options(original_text, updates)

    if updated_text != original_text or not original_exists:
        options_path.parent.mkdir(parents=True, exist_ok=True)
        options_path.write_text(updated_text, encoding="utf-8", errors="replace", newline="")
    print(
        "temporary_smoke_options={"
        + ", ".join([f"path={options_path}", *(f"{key}={value}" for key, value in updates.items())])
        + "}"
    )
    try:
        yield
    finally:
        if original_exists:
            options_path.write_text(original_text, encoding="utf-8", errors="replace", newline="")
        elif options_path.exists():
            options_path.unlink()
        print(f"temporary_smoke_options_restored={{path={options_path}}}")


def upsert_minecraft_options(text: str, updates: dict[str, str]) -> str:
    lines = text.splitlines()
    ends_with_newline = text.endswith(("\n", "\r"))
    seen: set[str] = set()
    rewritten: list[str] = []

    for line in lines:
        key, separator, _ = line.partition(":")
        if separator and key in updates:
            if key not in seen:
                rewritten.append(f"{key}:{updates[key]}")
                seen.add(key)
            continue
        rewritten.append(line)

    for key, value in updates.items():
        if key not in seen:
            rewritten.append(f"{key}:{value}")

    result = "\n".join(rewritten)
    if result and ends_with_newline:
        result += "\n"
    return result


def sustained_visual_smoke_reason(
    log_text: str,
    min_current_fps: float,
    min_low_fps: float,
    min_presentation_fps: float,
    max_current_frame_millis: float,
    max_observed_frame_millis: float,
    max_frame_readbacks: int,
) -> str:
    accepted_index = log_text.find(RT_RENDER_REPLACEMENT_MARKER)
    if accepted_index < 0:
        return "renderReplacementNotAccepted"
    accepted_log = log_text[accepted_index:]
    if RT_RENDER_REPLACEMENT_FAIL_CLOSED_MARKER in accepted_log:
        return "failClosedAfterRenderReplacementAccepted"
    accepted_line_end = log_text.find("\n", accepted_index)
    if accepted_line_end < 0:
        accepted_line_end = len(log_text)
    accepted_line = log_text[accepted_index:accepted_line_end]
    post_accepted_log = log_text[accepted_line_end:]
    for counter in SUSTAINED_FORBIDDEN_RENDER_REPLACEMENT_COUNTERS:
        if log_counter_increased_after_baseline(accepted_line, post_accepted_log, counter):
            return f"{counter}>0AfterRenderReplacementAccepted"

    geometry_cached_sections = latest_int(log_text, r"\bgeometryCachedSections=([0-9]+)\b")
    if geometry_cached_sections is None:
        return "noGeometryRetentionSampleAfterRenderReplacementAccepted"
    if geometry_cached_sections != 0:
        return f"productionGeometryCachedSections={geometry_cached_sections}>0"

    heap_samples = re.findall(
        r"\bheapMiB=([0-9]+)/([0-9]+)/([0-9]+)\b",
        accepted_log,
    )
    if not heap_samples:
        return "noHeapPressureSampleAfterRenderReplacementAccepted"
    max_heap_pressure = max(
        int(used_mib) / int(max_mib)
        for used_mib, _committed_mib, max_mib in heap_samples
        if int(max_mib) > 0
    )
    if max_heap_pressure >= 0.90:
        return f"postActiveHeapPressure={max_heap_pressure:.3f}>=max=0.900"

    frame_readbacks = latest_int(
        accepted_log,
        r"rtRuntimeActivity\{frameDispatches=[0-9]+, frameReadbacks=([0-9]+)\b",
    )
    if max_frame_readbacks >= 0 and frame_readbacks is not None and frame_readbacks > max_frame_readbacks:
        return f"frameReadbacks={frame_readbacks}>max={max_frame_readbacks}"

    current_fps = latest_float(accepted_log, r"frameRate\{currentFps=([0-9]+(?:\.[0-9]+)?)")
    if current_fps is None:
        # High-FPS smoke intentionally rate-limits the verbose pipeline status
        # line. The outer-frame aggregate is emitted once per second and is
        # the authoritative fallback for the actual render-loop rate.
        current_fps = latest_float(
            accepted_log,
            r"aggregate=minecraftFrameStages[^\n]*\bfps=([0-9]+(?:\.[0-9]+)?)",
        )
    if current_fps is None:
        # Renderer lifecycle telemetry is always emitted at bounded frame
        # intervals, including runs where both verbose rate sources are gated.
        current_fps = latest_float(
            accepted_log,
            r"frame lifecycle end count=[0-9]+, fpsCurrent=([0-9]+(?:\.[0-9]+)?)",
        )
    if current_fps is None:
        return "noFrameRateSampleAfterRenderReplacementAccepted"
    if min_current_fps > 0.0 and current_fps < min_current_fps:
        return fps_gate_reason(
            f"currentFps={current_fps}<min={min_current_fps}",
            accepted_log,
        )

    low_fps = min_float(accepted_log, r"frameRate\{currentFps=([0-9]+(?:\.[0-9]+)?)")
    if low_fps is None:
        low_fps = min_float(
            accepted_log,
            r"aggregate=minecraftFrameStages[^\n]*\blow250Fps=([0-9]+(?:\.[0-9]+)?)",
        )
    if low_fps is None:
        low_fps = min_float(
            accepted_log,
            r"frame lifecycle end count=[0-9]+, fpsCurrent=([0-9]+(?:\.[0-9]+)?)",
        )
    if min_low_fps > 0.0:
        if low_fps is None:
            return "noPeriodicFpsSampleAfterRenderReplacementAccepted"
        if low_fps < min_low_fps:
            return fps_gate_reason(
                f"postActiveLowFps={low_fps}<min={min_low_fps}",
                accepted_log,
            )

    current_frame_millis = latest_float(
        accepted_log,
        r"frameRate\{[^}\n]*currentFrameMillis=([0-9]+(?:\.[0-9]+)?)",
    )
    if current_frame_millis is None and current_fps is not None and current_fps > 0.0:
        current_frame_millis = 1000.0 / current_fps
    if current_frame_millis is None:
        return "noCurrentFrameMillisSampleAfterRenderReplacementAccepted"
    if max_current_frame_millis > 0.0 and current_frame_millis > max_current_frame_millis:
        return fps_gate_reason(
            f"currentFrameMillis={current_frame_millis}>max={max_current_frame_millis}",
            accepted_log,
        )

    observed_frame_millis = max_float(
        accepted_log,
        r"frameRate\{[^}\n]*currentFrameMillis=([0-9]+(?:\.[0-9]+)?)",
    )
    if (
            max_observed_frame_millis > 0.0
            and observed_frame_millis is not None
            and observed_frame_millis > max_observed_frame_millis
    ):
        return fps_gate_reason(
            f"observedCurrentFrameMillis={observed_frame_millis}>max={max_observed_frame_millis}",
            accepted_log,
        )

    baseline_max_frame_millis = latest_float(
        log_text[:accepted_index],
        r"frameRate\{[^}\n]*maxFrameMillis=([0-9]+(?:\.[0-9]+)?)",
    )
    observed_max_frame_millis = max_float(
        accepted_log,
        r"frameRate\{[^}\n]*maxFrameMillis=([0-9]+(?:\.[0-9]+)?)",
    )
    baseline = 0.0 if baseline_max_frame_millis is None else baseline_max_frame_millis
    if (
            max_observed_frame_millis > 0.0
            and observed_max_frame_millis is not None
            and observed_max_frame_millis > max_observed_frame_millis
            and observed_max_frame_millis > baseline
    ):
        return fps_gate_reason(
            f"observedMaxFrameMillis={observed_max_frame_millis}>max={max_observed_frame_millis}"
            f",baseline={baseline}",
            accepted_log,
        )

    presentation_fps = latest_float(
        accepted_log,
        r"aggregate=minecraftSameDevicePresentation[^\n]*\bfps=([0-9]+(?:\.[0-9]+)?)",
    )
    if presentation_fps is None:
        presentation_fps = latest_float(
            accepted_log,
            r"rtPresentation\{[^}\n]*fps=([0-9]+(?:\.[0-9]+)?)",
        )
    if presentation_fps is None:
        return "noRtPresentationFpsAfterRenderReplacementAccepted"
    if min_presentation_fps > 0.0 and presentation_fps < min_presentation_fps:
        return fps_gate_reason(
            f"presentationFps={presentation_fps}<min={min_presentation_fps}",
            accepted_log,
        )
    return ""


def fps_gate_reason(base_reason: str, log_text: str) -> str:
    diagnostics = latest_frame_pacing_diagnostics(log_text)
    return base_reason if not diagnostics else f"{base_reason}; {diagnostics}"


def latest_frame_pacing_diagnostics(log_text: str) -> str:
    timing = latest_braced_fragment(log_text, "mcFrameTiming")
    pacing = latest_braced_fragment(log_text, "mcFramePacing")
    fragments: list[str] = []
    if timing:
        fragments.append(timing)
    if pacing:
        fragments.append(pacing)
    return "; ".join(fragments)


def fast_rt_warmup_smoke_reason(
    log_text: str,
    max_seconds: float,
    min_current_fps: float,
    max_current_frame_millis: float,
    frame_time_min_world_frames: int = 8,
) -> str:
    raw_start_index = log_text.find(RT_RENDER_REPLACEMENT_PRE_TAKEOVER_MARKER)
    if raw_start_index < 0:
        return ""

    world_index = first_world_render_index(log_text, raw_start_index)
    if world_index < 0:
        return ""
    marker_after_world = log_text.find(RT_RENDER_REPLACEMENT_PRE_TAKEOVER_MARKER, world_index)
    start_index = marker_after_world if marker_after_world >= 0 else world_index

    ready_index = first_marker_after(
        log_text,
        start_index,
        (RT_RENDER_REPLACEMENT_MARKER, RT_PRESENTATION_SHARED_BLIT_MARKER),
    )
    window_end = ready_index if ready_index >= 0 else len(log_text)
    warmup_log = log_text[start_index:window_end]
    frame_time_log = log_after_min_world_frames(warmup_log, frame_time_min_world_frames)

    if max_seconds > 0.0:
        start_seconds = log_timestamp_seconds_at_or_before(log_text, start_index)
        end_seconds = log_timestamp_seconds_at_or_before(
            log_text,
            ready_index if ready_index >= 0 else max(0, len(log_text) - 1),
        )
        if start_seconds is not None and end_seconds is not None:
            elapsed = elapsed_log_seconds(start_seconds, end_seconds)
            if ready_index < 0 and elapsed > max_seconds:
                return f"rtWarmupNoReadyFrame elapsedSeconds={elapsed:.1f}>max={max_seconds:.1f}"
            if ready_index >= 0 and elapsed > max_seconds:
                return f"rtWarmupSeconds={elapsed:.1f}>max={max_seconds:.1f}"

    warmup_frame_millis = max_float(
        frame_time_log,
        r"frameRate\{[^}\n]*currentFrameMillis=([0-9]+(?:\.[0-9]+)?)",
    )
    if (
            max_current_frame_millis > 0.0
            and warmup_frame_millis is not None
            and warmup_frame_millis > max_current_frame_millis
    ):
        return f"rtWarmupCurrentFrameMillis={warmup_frame_millis}>max={max_current_frame_millis}"

    warmup_fps = latest_float(frame_time_log, r"frameRate\{currentFps=([0-9]+(?:\.[0-9]+)?)")
    if min_current_fps > 0.0 and warmup_fps is not None and warmup_fps < min_current_fps:
        return f"rtWarmupCurrentFps={warmup_fps}<min={min_current_fps}"

    return ""


def rt_takeover_handoff_smoke_reason(log_text: str) -> str:
    """Reject a handoff whose complete RT front was not ready before vanilla hides loading."""
    telemetry_lines = [
        line for line in log_text.splitlines()
        if RT_TAKEOVER_TELEMETRY_MARKER in line
    ]
    if not telemetry_lines:
        return "missingRtTakeoverTelemetry"
    telemetry = telemetry_lines[-1]
    fields: dict[str, int] = {}
    for key in (
        "T_loading_hidden",
        "T_rt_trace",
        "T_first_present",
        "T_first_complete_rt_frame",
        "T_rt_active",
    ):
        match = re.search(rf"\b{re.escape(key)}=(-?[0-9]+)\b", telemetry)
        if match is None:
            return f"missingTakeoverField={key}"
        fields[key] = int(match.group(1))
    for key, value in fields.items():
        if value < 0:
            return f"unsetTakeoverField={key}"
    if fields["T_rt_trace"] > fields["T_first_complete_rt_frame"]:
        return "rtTraceAfterFirstCompleteRtFrame"
    if fields["T_first_complete_rt_frame"] > fields["T_first_present"]:
        return "firstCompleteRtFrameAfterFirstPresent"
    loading_hidden = fields["T_loading_hidden"]
    for key in ("T_first_present", "T_first_complete_rt_frame", "T_rt_active"):
        if fields[key] > loading_hidden:
            return f"{key}AfterLoadingHidden={fields[key] - loading_hidden}ms"
    return ""


def rt_takeover_handoff_telemetry_complete(log_text: str) -> bool:
    """Return true only after the incremental handoff log contains every terminal timestamp."""
    telemetry_lines = [
        line for line in log_text.splitlines()
        if RT_TAKEOVER_TELEMETRY_MARKER in line
    ]
    if not telemetry_lines:
        return False
    telemetry = telemetry_lines[-1]
    for key in (
        "T_loading_hidden",
        "T_rt_trace",
        "T_first_present",
        "T_first_complete_rt_frame",
        "T_rt_active",
    ):
        match = re.search(rf"\b{re.escape(key)}=(-?[0-9]+)\b", telemetry)
        if match is None or int(match.group(1)) < 0:
            return False
    return True


def rt_takeover_loading_hidden_observed(log_text: str) -> bool:
    return any(
        re.search(r"\bT_loading_hidden=[0-9]+\b", line) is not None
        for line in log_text.splitlines()
        if RT_TAKEOVER_TELEMETRY_MARKER in line
    )


def rt_takeover_stable_fps_smoke_reason(log_text: str) -> str:
    telemetry_lines = [
        line for line in log_text.splitlines()
        if RT_TAKEOVER_TELEMETRY_MARKER in line
    ]
    if not telemetry_lines:
        return "missingRtTakeoverTelemetry"
    telemetry = telemetry_lines[-1]
    sample_match = re.search(r"\bT_stable_low_fps_sample=(-?[0-9]+)\b", telemetry)
    fps_match = re.search(r"\bstableLowFps=([0-9]+(?:\.[0-9]+)?|NaN)\b", telemetry)
    window_match = re.search(r"\bstableLowFpsWindowFrames=([0-9]+)\b", telemetry)
    active_match = re.search(r"\bT_rt_active=(-?[0-9]+)\b", telemetry)
    samples_match = re.search(r"\bstableActiveFrameSamples=\[([^\]]*)\]", telemetry)
    if sample_match is None or fps_match is None or window_match is None or active_match is None or samples_match is None:
        return "missingStableLowFpsFields"
    sample_millis = int(sample_match.group(1))
    if sample_millis < 0 or fps_match.group(1) == "NaN":
        return "missingStableLowFpsSample"
    active_millis = int(active_match.group(1))
    if active_millis < 0 or sample_millis < active_millis:
        return "stableLowFpsBeforeRtActive"
    window_frames = int(window_match.group(1))
    if window_frames < 8:
        return f"stableLowFpsWindowFrames={window_frames}<8"
    active_samples = [sample.strip() for sample in samples_match.group(1).split(",") if sample.strip()]
    if len(active_samples) != window_frames:
        return f"stableActiveFrameSamples={len(active_samples)}!=windowFrames={window_frames}"
    if any(re.fullmatch(r"[0-9]+(?:\.[0-9]+)?fps/[1-9][0-9]*ms", sample) is None for sample in active_samples):
        return "invalidStableActiveFrameSamples"
    stable_low_fps = float(fps_match.group(1))
    if stable_low_fps <= 10.0:
        return f"stableLowFps={stable_low_fps:.1f}<=10.0"
    return ""


def rt_takeover_stable_fps_sample_observed(log_text: str) -> bool:
    reason = rt_takeover_stable_fps_smoke_reason(log_text)
    return reason not in {"missingRtTakeoverTelemetry", "missingStableLowFpsFields", "missingStableLowFpsSample"}


def rt_takeover_frame_trace_smoke_reason(log_text: str) -> str:
    """Require same-outer-frame MC, bridge, native and presentation evidence for every ACTIVE sample."""
    telemetry_lines = [
        line for line in log_text.splitlines()
        if RT_TAKEOVER_TELEMETRY_MARKER in line
    ]
    if not telemetry_lines:
        return "missingRtTakeoverTelemetry"
    telemetry = telemetry_lines[-1]
    window_match = re.search(r"\bstableLowFpsWindowFrames=([0-9]+)\b", telemetry)
    if window_match is None:
        return "missingStableLowFpsWindow"
    window_frames = int(window_match.group(1))
    if window_frames < 8:
        return f"stableLowFpsWindowFrames={window_frames}<8"

    traces: dict[int, str] = {}
    for line in log_text.splitlines():
        if "rt takeover frame trace:" not in line:
            continue
        sample_match = re.search(r"\bactiveSample=([1-9][0-9]*)\b", line)
        if sample_match is not None:
            traces[int(sample_match.group(1))] = line

    for sample in range(1, window_frames + 1):
        trace = traces.get(sample)
        if trace is None:
            return f"missingTakeoverFrameTraceSample={sample}"
        mc_match = re.search(r"\bmc\{seq=([1-9][0-9]*)\b", trace)
        bridge_match = re.search(r"\bbridge\{seq=([1-9][0-9]*)\b", trace)
        if mc_match is None or bridge_match is None:
            return f"missingTakeoverFrameCorrelationSample={sample}"
        if mc_match.group(1) != bridge_match.group(1):
            return f"takeoverFrameSequenceMismatchSample={sample}:mc={mc_match.group(1)}!=bridge={bridge_match.group(1)}"
        for required_fragment, name in (
                ("native{", "native"),
                ("rtRuntimeActivity{", "runtime"),
                ("dynamicGeneration{", "dynamicGeneration"),
                ("presentation{", "presentation"),
        ):
            if required_fragment not in trace:
                return f"missingTakeoverFrame{name.title()}Sample={sample}"
        generation = re.search(
            r"dynamicGeneration\{observedScene=(-?[0-9]+), activeBlas=(-?[0-9]+), "
            r"activeTopology=(-?[0-9]+), activeGeometry=(-?[0-9]+), "
            r"residency=\{pending=([0-9]+), queued=([0-9]+), inactiveSlots=([0-9]+), replacementSlots=([0-9]+)\}, "
            r"boundTlas=(-?[0-9]+), boundTopology=(-?[0-9]+), boundGeometry=(-?[0-9]+), "
            r"descriptor=(-?[0-9]+), pipelineScene=(-?[0-9]+), dispatchedScene=(-?[0-9]+), "
            r"completedScene=(-?[0-9]+)\}",
            trace,
        )
        if generation is None:
            return f"invalidTakeoverFrameDynamicGenerationSample={sample}"
    return ""


def log_after_min_world_frames(log_text: str, min_world_frames: int) -> str:
    if min_world_frames <= 0:
        return log_text
    selected: list[str] = []
    for line in log_text.splitlines():
        match = re.search(r"gameLevelRender=([0-9]+)/", line)
        if match is None:
            continue
        try:
            if int(match.group(1)) >= min_world_frames:
                selected.append(line)
        except ValueError:
            continue
    return "\n".join(selected)


def first_world_render_index(log_text: str, start_index: int = 0) -> int:
    world_sample = re.search(
        r"gameLevelRender=[1-9][0-9]*/[0-9]+",
        log_text[start_index:],
    )
    if world_sample is None:
        return -1
    match_index = start_index + world_sample.start()
    return log_text.rfind("\n", 0, match_index) + 1


def first_marker_after(log_text: str, start_index: int, markers: tuple[str, ...]) -> int:
    found = [index for marker in markers if (index := log_text.find(marker, start_index)) >= 0]
    return min(found) if found else -1


def log_timestamp_seconds_at_or_before(log_text: str, index: int) -> int | None:
    timestamp = None
    for match in re.finditer(r"\[(\d{2}):(\d{2}):(\d{2})\]", log_text[:index + 128]):
        timestamp = int(match.group(1)) * 3600 + int(match.group(2)) * 60 + int(match.group(3))
    return timestamp


def elapsed_log_seconds(start_seconds: int, end_seconds: int) -> int:
    if end_seconds < start_seconds:
        end_seconds += 24 * 3600
    return end_seconds - start_seconds


def log_counter_increased_after_baseline(
    baseline_log: str,
    observed_log: str,
    counter: str,
) -> bool:
    pattern = rf"\b{re.escape(counter)}=([0-9]+)\b"
    baseline = latest_int(baseline_log, pattern)
    baseline_value = 0 if baseline is None else baseline
    return any(int(value) > baseline_value for value in re.findall(pattern, observed_log))


def positive_log_counter(log_text: str, counter: str) -> bool:
    """Returns whether a non-baselined lifetime counter ever became positive."""
    return re.search(rf"\b{re.escape(counter)}=([1-9][0-9]*)\b", log_text) is not None


def latest_float(log_text: str, pattern: str) -> float | None:
    matches = re.findall(pattern, log_text)
    if not matches:
        return None
    try:
        return float(matches[-1])
    except ValueError:
        return None


def max_float(log_text: str, pattern: str) -> float | None:
    values: list[float] = []
    for match in re.findall(pattern, log_text):
        try:
            values.append(float(match))
        except ValueError:
            continue
    return max(values) if values else None


def min_float(log_text: str, pattern: str) -> float | None:
    values: list[float] = []
    for match in re.findall(pattern, log_text):
        try:
            values.append(float(match))
        except ValueError:
            continue
    return min(values) if values else None


def latest_int(log_text: str, pattern: str) -> int | None:
    matches = re.findall(pattern, log_text)
    if not matches:
        return None
    try:
        return int(matches[-1])
    except ValueError:
        return None


def latest_braced_fragment(log_text: str, marker: str) -> str:
    start = log_text.rfind(marker + "{")
    if start < 0:
        return ""
    depth = 0
    for index in range(start + len(marker), len(log_text)):
        char = log_text[index]
        if char == "{":
            depth += 1
        elif char == "}":
            depth -= 1
            if depth == 0:
                return log_text[start:index + 1]
        elif char == "\n" and depth <= 0:
            break
    return ""


def unique_markers(markers: tuple[str, ...]) -> tuple[str, ...]:
    return tuple(dict.fromkeys(markers))


def screenshot_filename(explicit: str) -> str:
    value = explicit.strip() or f"mcvulkanrt-smoke-{int(time.time())}-{uuid.uuid4().hex[:8]}.png"
    sanitized = value.replace("/", "_").replace("\\", "_")
    return sanitized if sanitized.lower().endswith(".png") else sanitized + ".png"


def screenshot_summary(path: Path | None, start_time: float) -> list[str]:
    if path is None:
        return []
    if not path.is_file():
        return [f"smoke_screenshot{{path={path}, exists=false}}"]
    stat = path.stat()
    inspection = inspect_png(path)
    fields = [
        f"path={path}",
        "exists=true",
        f"fresh={str(stat.st_mtime + 1.0 >= start_time).lower()}",
        f"bytes={stat.st_size}",
        f"width={inspection['width']}",
        f"height={inspection['height']}",
        f"pngStatus={inspection['status']}",
    ]
    if inspection["status"] == "ok":
        fields.extend(
            [
                f"avgLuma={inspection['avg_luma']}",
                f"darkRatio={inspection['dark_ratio']}",
                f"brightRatio={inspection['bright_ratio']}",
                f"opaqueRatio={inspection['opaque_ratio']}",
                f"uniqueSampledColors={inspection['unique_sampled_colors']}",
                f"dominantSampledColor={inspection['dominant_sampled_color']}",
                f"centerRgba={inspection['center_rgba']}",
            ]
        )
    elif inspection.get("error"):
        fields.append(f"error={inspection['error']}")
    return [
        "smoke_screenshot{"
        + ", ".join(fields)
        + "}"
    ]


def required_screenshot_smoke_reason(
    path: Path | None,
    start_time: float,
    expected_width: int,
    expected_height: int,
) -> str:
    if expected_width <= 0 or expected_height <= 0:
        return ""
    if path is None or not path.is_file():
        return "requiredScreenshotMissing"
    stat = path.stat()
    if stat.st_mtime + 1.0 < start_time:
        return "requiredScreenshotStale"
    inspection = inspect_png(path)
    status = str(inspection["status"])
    if status != "ok":
        return f"requiredScreenshotPngStatus={status}"
    return screenshot_dimension_reason(
        int(inspection["width"]),
        int(inspection["height"]),
        expected_width,
        expected_height,
    )


def screenshot_dimension_reason(
    width: int,
    height: int,
    expected_width: int,
    expected_height: int,
) -> str:
    if width == expected_width and height == expected_height:
        return ""
    return (
        f"requiredScreenshotSize={width}x{height}"
        f"!=expected={expected_width}x{expected_height}"
    )


def inspect_png(path: Path) -> dict[str, object]:
    try:
        data = path.read_bytes()
    except OSError as ex:
        return png_error("unreadable", str(ex))

    try:
        return inspect_png_bytes(data)
    except (IndexError, ValueError, zlib.error) as ex:
        return png_error("decode_failed", str(ex))


def inspect_png_bytes(data: bytes) -> dict[str, object]:
    if len(data) < 8 or data[:8] != b"\x89PNG\r\n\x1a\n":
        return png_error("invalid", "bad_signature")

    position = 8
    width = 0
    height = 0
    bit_depth = 0
    color_type = 0
    compression_method = 0
    filter_method = 0
    interlace_method = 0
    idat_chunks: list[bytes] = []
    while position + 8 <= len(data):
        length = int.from_bytes(data[position:position + 4], "big")
        chunk_type = data[position + 4:position + 8]
        chunk_start = position + 8
        chunk_end = chunk_start + length
        if chunk_end + 4 > len(data):
            return png_error("invalid", "truncated_chunk")
        chunk_data = data[chunk_start:chunk_end]
        position = chunk_end + 4
        if chunk_type == b"IHDR":
            if length != 13:
                return png_error("invalid", "bad_ihdr")
            width = int.from_bytes(chunk_data[0:4], "big")
            height = int.from_bytes(chunk_data[4:8], "big")
            bit_depth = chunk_data[8]
            color_type = chunk_data[9]
            compression_method = chunk_data[10]
            filter_method = chunk_data[11]
            interlace_method = chunk_data[12]
        elif chunk_type == b"IDAT":
            idat_chunks.append(chunk_data)
        elif chunk_type == b"IEND":
            break

    base = {
        "width": width,
        "height": height,
    }
    if width <= 0 or height <= 0:
        return {**png_error("invalid", "missing_dimensions"), **base}
    if bit_depth != 8 or compression_method != 0 or filter_method != 0 or interlace_method != 0:
        return {
            **base,
            **png_error(
                "unsupported",
                f"bitDepth={bit_depth};compression={compression_method};filter={filter_method};interlace={interlace_method}",
            ),
        }
    bytes_per_pixel = png_bytes_per_pixel(color_type)
    if bytes_per_pixel <= 0:
        return {**png_error("unsupported", f"colorType={color_type}"), **base}
    if not idat_chunks:
        return {**png_error("invalid", "missing_idat"), **base}

    raw = zlib.decompress(b"".join(idat_chunks))
    row_size = width * bytes_per_pixel
    expected_size = (row_size + 1) * height
    if len(raw) < expected_size:
        return {**png_error("invalid", "truncated_image_data"), **base}

    return {
        **base,
        **png_pixel_stats(raw, width, height, color_type, bytes_per_pixel),
    }


def png_bytes_per_pixel(color_type: int) -> int:
    if color_type == 0:
        return 1
    if color_type == 2:
        return 3
    if color_type == 4:
        return 2
    if color_type == 6:
        return 4
    return 0


def png_pixel_stats(
    raw: bytes,
    width: int,
    height: int,
    color_type: int,
    bytes_per_pixel: int,
) -> dict[str, object]:
    row_size = width * bytes_per_pixel
    previous = bytearray(row_size)
    offset = 0
    total_pixels = width * height
    sample_step = max(1, total_pixels // 4096)
    sampled_colors: set[tuple[int, int, int, int]] = set()
    sampled_bins: dict[tuple[int, int, int, int], int] = {}
    center_rgba = (0, 0, 0, 0)
    center_x = width // 2
    center_y = height // 2
    luma_sum = 0.0
    dark_pixels = 0
    bright_pixels = 0
    opaque_pixels = 0
    pixel_index = 0

    for y in range(height):
        filter_type = raw[offset]
        offset += 1
        row = bytearray(raw[offset:offset + row_size])
        offset += row_size
        unfilter_png_row(row, previous, bytes_per_pixel, filter_type)

        for x in range(width):
            rgba = png_pixel_rgba(row, x * bytes_per_pixel, color_type)
            red, green, blue, alpha = rgba
            if x == center_x and y == center_y:
                center_rgba = rgba
            luma = red * 0.2126 + green * 0.7152 + blue * 0.0722
            luma_sum += luma
            if luma < 32:
                dark_pixels += 1
            if luma > 224:
                bright_pixels += 1
            if alpha >= 250:
                opaque_pixels += 1
            if pixel_index % sample_step == 0:
                sampled_colors.add(rgba)
                quantized = (
                    (red // 32) * 32,
                    (green // 32) * 32,
                    (blue // 32) * 32,
                    (alpha // 32) * 32,
                )
                sampled_bins[quantized] = sampled_bins.get(quantized, 0) + 1
            pixel_index += 1

        previous = row

    dominant = max(sampled_bins.items(), key=lambda item: item[1])[0] if sampled_bins else (0, 0, 0, 0)
    return {
        "status": "ok",
        "avg_luma": round(luma_sum / total_pixels, 1),
        "dark_ratio": png_ratio(dark_pixels, total_pixels),
        "bright_ratio": png_ratio(bright_pixels, total_pixels),
        "opaque_ratio": png_ratio(opaque_pixels, total_pixels),
        "unique_sampled_colors": len(sampled_colors),
        "dominant_sampled_color": rgba_hex(dominant),
        "center_rgba": rgba_hex(center_rgba),
    }


def unfilter_png_row(row: bytearray, previous: bytearray, bytes_per_pixel: int, filter_type: int) -> None:
    if filter_type == 0:
        return
    if filter_type == 1:
        for index in range(len(row)):
            left = row[index - bytes_per_pixel] if index >= bytes_per_pixel else 0
            row[index] = (row[index] + left) & 0xFF
        return
    if filter_type == 2:
        for index in range(len(row)):
            row[index] = (row[index] + previous[index]) & 0xFF
        return
    if filter_type == 3:
        for index in range(len(row)):
            left = row[index - bytes_per_pixel] if index >= bytes_per_pixel else 0
            up = previous[index]
            row[index] = (row[index] + ((left + up) >> 1)) & 0xFF
        return
    if filter_type == 4:
        for index in range(len(row)):
            left = row[index - bytes_per_pixel] if index >= bytes_per_pixel else 0
            up = previous[index]
            upper_left = previous[index - bytes_per_pixel] if index >= bytes_per_pixel else 0
            row[index] = (row[index] + paeth_predictor(left, up, upper_left)) & 0xFF
        return
    raise ValueError(f"unsupported_filter={filter_type}")


def png_pixel_rgba(row: bytearray, offset: int, color_type: int) -> tuple[int, int, int, int]:
    if color_type == 0:
        value = row[offset]
        return value, value, value, 255
    if color_type == 2:
        return row[offset], row[offset + 1], row[offset + 2], 255
    if color_type == 4:
        value = row[offset]
        return value, value, value, row[offset + 1]
    return row[offset], row[offset + 1], row[offset + 2], row[offset + 3]


def paeth_predictor(left: int, up: int, upper_left: int) -> int:
    estimate = left + up - upper_left
    distance_left = abs(estimate - left)
    distance_up = abs(estimate - up)
    distance_upper_left = abs(estimate - upper_left)
    if distance_left <= distance_up and distance_left <= distance_upper_left:
        return left
    if distance_up <= distance_upper_left:
        return up
    return upper_left


def png_ratio(count: int, total: int) -> str:
    return f"{count / total:.3f}" if total else "0.000"


def rgba_hex(rgba: tuple[int, int, int, int]) -> str:
    red, green, blue, alpha = rgba
    return f"#{red:02x}{green:02x}{blue:02x}{alpha:02x}"


def png_error(status: str, error: str) -> dict[str, object]:
    return {
        "width": 0,
        "height": 0,
        "status": status,
        "error": error.replace(",", ";"),
    }


def cleanup_auto_smoke_world(game_dir: Path, smoke_world_dir: Path | None) -> None:
    if smoke_world_dir is None:
        return
    saves_dir = (game_dir / "saves").resolve()
    target = smoke_world_dir.resolve()
    if target.parent != saves_dir or not target.name.startswith(SMOKE_WORLD_ID_PREFIX):
        print(f"auto_smoke_world_cleanup=skipped reason=unsafe_target path={target}")
        return
    if not target.exists():
        print(f"auto_smoke_world_cleanup=skipped reason=not_created path={target}")
        return
    try:
        shutil.rmtree(target)
        print(f"auto_smoke_world_cleanup=deleted path={target}")
    except OSError as ex:
        print(f"auto_smoke_world_cleanup=failed path={target} reason={ex}", file=sys.stderr)


def with_startup_jfr_recording(command: list[str], recording_name: str, output_path: Path) -> list[str]:
    """Starts bounded smoke recording before application code can discard causal evidence."""
    if any(argument.startswith("-XX:StartFlightRecording") for argument in command):
        raise ValueError("smoke command already contains a StartFlightRecording option")
    startup_option = (
        "-XX:StartFlightRecording="
        f"name={recording_name},settings=profile,disk=true,maxsize=256m,stackdepth=64,"
        f"dumponexit=true,filename={output_path}"
    )
    return [command[0], startup_option, *command[1:]]


def dump_jfr_recording(
    java_exe: Path,
    pid: int,
    recording_name: str,
    output_path: Path,
) -> bool:
    if not process_exists(pid):
        return output_path.is_file() and output_path.stat().st_size > 0
    jcmd = java_exe.with_name("jcmd.exe" if sys.platform == "win32" else "jcmd")
    completed = run_jcmd([
        str(jcmd),
        str(pid),
        "JFR.dump",
        f"name={recording_name}",
        f"filename={output_path}",
    ])
    artifact_ready = output_path.is_file() and output_path.stat().st_size > 0
    if completed.returncode == 0 and artifact_ready:
        print(f"jfr_dumped=path:{output_path},bytes:{output_path.stat().st_size}")
        return True
    print(
        f"jfr_dump_failed=pid:{pid},recording:{recording_name},reason:{jcmd_output(completed)}",
        file=sys.stderr,
    )
    return False


def stop_jfr_recording(java_exe: Path, pid: int, recording_name: str) -> None:
    if not process_exists(pid):
        return
    jcmd = java_exe.with_name("jcmd.exe" if sys.platform == "win32" else "jcmd")
    completed = run_jcmd([str(jcmd), str(pid), "JFR.stop", f"name={recording_name}"])
    if completed.returncode != 0:
        print(
            f"jfr_stop_failed=pid:{pid},recording:{recording_name},reason:{jcmd_output(completed)}",
            file=sys.stderr,
        )


def run_jcmd(command: list[str], *, timeout_seconds: float = 15.0) -> subprocess.CompletedProcess[str]:
    if not math.isfinite(timeout_seconds) or timeout_seconds <= 0.0:
        raise ValueError("jcmd timeout must be finite and positive")
    try:
        return subprocess.run(
            command,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout_seconds,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
    except (OSError, subprocess.SubprocessError) as ex:
        return subprocess.CompletedProcess(command, 1, "", f"{type(ex).__name__}:{ex}")


def assert_no_existing_minecraft_client(java_exe: Path, game_dir: Path) -> None:
    """Prevents a second client from contaminating the shared latest.log evidence."""
    jcmd = java_exe.with_name("jcmd.exe" if sys.platform == "win32" else "jcmd")
    if not jcmd.is_file():
        fail(f"cannot audit existing Minecraft JVMs because jcmd is missing: {jcmd}")
    completed = run_jcmd([str(jcmd), "-l"])
    if completed.returncode != 0:
        fail(f"cannot audit existing Minecraft JVMs: {jcmd_output(completed)}")
    existing_pids = minecraft_process_ids_from_jcmd(completed.stdout, game_dir)
    if existing_pids:
        fail(
            "refusing to launch a second Minecraft client for the same game directory; "
            f"existingPids={','.join(str(pid) for pid in existing_pids)}, gameDir={game_dir.resolve()}"
        )
    print(f"existing_minecraft_client_audit=clear gameDir={game_dir.resolve()}")


def minecraft_process_ids_from_jcmd(output: str, game_dir: Path) -> tuple[int, ...]:
    normalized_game_dir = str(game_dir.resolve()).replace("\\", "/").casefold()
    result: list[int] = []
    for raw_line in output.splitlines():
        line = raw_line.strip()
        match = re.match(r"^(\d+)\s+(.+)$", line)
        if match is None:
            continue
        command = match.group(2).replace("\\", "/").casefold()
        if "net.minecraft.client.main.main" not in command or normalized_game_dir not in command:
            continue
        result.append(int(match.group(1)))
    return tuple(sorted(set(result)))


def jcmd_output(completed: subprocess.CompletedProcess[str]) -> str:
    return " ".join(
        part.strip().replace("\r", " ").replace("\n", " ")
        for part in (completed.stdout, completed.stderr)
        if part and part.strip()
    )


def raw_jcmd_output(completed: subprocess.CompletedProcess[str]) -> list[str]:
    """Keeps the artifact machine-readable without discarding the command's full evidence."""
    lines = [f"exitCode={completed.returncode}"]
    if completed.stdout:
        lines.append("stdout:")
        lines.extend(completed.stdout.rstrip("\r\n").splitlines() or ["<empty>"])
    else:
        lines.append("stdout:<empty>")
    if completed.stderr:
        lines.append("stderr:")
        lines.extend(completed.stderr.rstrip("\r\n").splitlines() or ["<empty>"])
    return lines


def compact_jcmd_output(completed: subprocess.CompletedProcess[str], limit: int) -> str:
    """Keeps diagnostics bounded even when a histogram has thousands of rows."""
    if limit <= 0:
        raise ValueError("jcmd output limit must be positive")
    output = jcmd_output(completed)
    if not output:
        output = f"exit={completed.returncode},empty"
    if len(output) <= limit:
        return output
    return output[:limit] + f" ...truncated={len(output) - limit}"


def process_exists(pid: int) -> bool:
    if pid <= 0:
        return False
    if sys.platform == "win32":
        handle = open_process(pid, PROCESS_QUERY_LIMITED_INFORMATION)
        if not handle:
            return False
        ctypes.windll.kernel32.CloseHandle(handle)
        return True
    try:
        os.kill(pid, 0)
        return True
    except OSError:
        return False


def finish_launched_process(
        process: subprocess.Popen[str],
        terminate_launched_client: bool,
        graceful_timeout_seconds: float = 0.0,
) -> tuple[int | None, bool]:
    """Applies the explicit lifecycle policy only to the Popen instance we own.

    A capture-first Provider smoke may request Minecraft's normal stop path. Waiting briefly here
    is an evidence-preserving lifecycle step; timeout still falls back to the original hard stop.
    """
    if process.poll() is not None or not terminate_launched_client:
        return process.returncode, False
    if graceful_timeout_seconds > 0.0:
        try:
            return process.wait(timeout=graceful_timeout_seconds), False
        except subprocess.TimeoutExpired:
            pass
    return terminate_process(process), True


def should_cleanup_owned_process(
    *,
    terminate_launched_client: bool,
    observation_only: bool,
    detach_after_markers: bool,
) -> bool:
    """Makes exceptional-exit cleanup obey the same explicit lifecycle policy as the deadline path."""
    return terminate_launched_client and not observation_only and not detach_after_markers


def terminate_process(process: subprocess.Popen[str]) -> int | None:
    if process.poll() is not None:
        return process.returncode
    process.terminate()
    try:
        return process.wait(timeout=8.0)
    except subprocess.TimeoutExpired:
        process.kill()
        return process.wait(timeout=8.0)


def read_output_tail(output_path: Path) -> list[str]:
    if not output_path.is_file():
        return []
    lines = output_path.read_text(encoding="utf-8", errors="replace").splitlines()
    return [line for line in lines if line.strip()][-80:]


def print_result(
    found: set[str],
    expected_markers: tuple[str, ...],
    return_code: int | None,
    log_text: str,
    launcher_output: list[str],
    runtime_audit_output: list[str],
    screenshot_output: list[str],
    terminated_by_harness: bool = False,
    detached_by_harness: bool = False,
    harness_success: bool = False,
) -> None:
    suffix = ""
    if harness_success and terminated_by_harness:
        suffix = " (terminated by smoke harness after success)"
    elif terminated_by_harness and return_code is not None:
        suffix = " (terminated by smoke harness)"
    elif detached_by_harness:
        suffix = " (left running by smoke harness)"
    print(f"process_return_code={return_code}{suffix}")
    # The child return code is diagnostic only when the harness owns termination.  Keep an
    # explicit harness result beside it so a Windows termination code (commonly 1) cannot be
    # mistaken for the evidence gate's verdict.
    if terminated_by_harness or harness_success:
        print(f"smoke_harness_result={'PASS' if harness_success else 'FAIL'}")
    for marker in expected_markers:
        print(f"marker[{marker}]={'yes' if marker in found else 'no'}")
    for interesting in interesting_log_lines(log_text):
        print(interesting)
    if runtime_audit_output:
        print("runtime_audit:")
        for line in runtime_audit_output:
            print(line)
    if screenshot_output:
        print("smoke_screenshot:")
        for line in screenshot_output:
            print(line)
    if launcher_output:
        print("launcher_output_tail:")
        for line in launcher_output:
            print(line)


def interesting_log_lines(log_text: str) -> list[str]:
    needles = (
        "MCVulkanRT",
        "mcvulkanrt runtime identity:",
        "hook signature audit",
        "vulkan rt capability probe scheduled",
        "deferred Vulkan RT capability probe",
        "vulkanRtCapability",
        "renderer update batch",
        "rtcore frame update accepted",
        "bootstrapTlas",
        "sectionBlasCache",
        "worldTlas",
        "rayTracingPipelineProperties",
        "rayTracingPipeline",
        "rt runtime dispatch active",
        "rt world TLAS bound for dispatch",
        "rt world TLAS dispatch active",
        "rt frame snapshot ready",
        "rt presentation frame ready",
        "externalMemoryProbe",
        "externalSemaphoreProbe",
        "rt pipeline status",
        "rt render replacement frame accepted",
        "rt render replacement pre-takeover deferred",
        "rt render replacement front-buffer held",
        "rt render replacement fail-closed",
        "rt render replacement vanilla fallback",
        "rt presentation gated",
        "rt scene causality evidence:",
        "rt scene causality coverage:",
        "rt smoke aggregate:",
        "rtPresentation",
        "mcvulkanrt smoke auto world",
        "mcvulkanrt smoke screenshot",
        "observation hook failed",
        "Mixin apply failed",
        "Crash report",
    )
    lines: list[str] = []
    for line in log_text.splitlines():
        if any(needle in line for needle in needles):
            lines.append(line)
    return lines[-80:]


def quote_for_display(part: str) -> str:
    if not part or any(char.isspace() for char in part):
        return '"' + part.replace('"', '\\"') + '"'
    return part


def fail(message: str) -> None:
    raise SystemExit(message)


if __name__ == "__main__":
    raise SystemExit(main())

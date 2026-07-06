#!/usr/bin/env python3
"""Launch a short Minecraft client smoke test from a HMCL/Fabric version JSON.

The tool intentionally stays outside Gradle: Minecraft launch metadata already
contains the authoritative classpath, native extraction hints, and argument
rules. Reusing that metadata avoids a second, subtly different launcher path.
"""

from __future__ import annotations

import argparse
import contextlib
import json
import os
import platform
import shutil
import subprocess
import sys
import tempfile
import time
import uuid
from pathlib import Path
from typing import Iterable

HOOK_AUDIT_MARKER = "hook signature audit passed: present=8/8"
CAPABILITY_MARKER = "deferred Vulkan RT capability probe completed: state=VULKAN_RT_CAPABLE"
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
RAY_TRACING_RUNTIME_FRAME_MARKER = "rt frame snapshot ready:"
RT_PRESENTATION_MARKER = "rt presentation frame ready:"
RT_RENDER_REPLACEMENT_MARKER = "rt render replacement frame accepted:"
NVIDIA_DEVICE_MARKER = "device=NVIDIA"
EARLY_FAILURE_MARKERS = (
    "nativeBackendFailure=",
    "rtCoreState=DISABLED_BACKEND_FAILURE",
)
DEFAULT_EXPECTED_MARKERS = (
    HOOK_AUDIT_MARKER,
    CAPABILITY_MARKER,
    NATIVE_BACKEND_MARKER,
    ALLOCATOR_MARKER,
    COMMAND_CONTEXT_MARKER,
    BOOTSTRAP_BUFFER_MARKER,
    AS_SCRATCH_ALIGNMENT_MARKER,
    BOOTSTRAP_BLAS_MARKER,
    BOOTSTRAP_TLAS_MARKER,
    SECTION_BLAS_CACHE_MARKER,
    WORLD_TLAS_CACHE_MARKER,
    RAY_TRACING_PIPELINE_PROPERTIES_MARKER,
    RAY_TRACING_PIPELINE_MARKER,
    RAY_TRACING_BOOTSTRAP_DISPATCH_MARKER,
    RAY_TRACING_BOOTSTRAP_READBACK_MARKER,
    DEVICE_ADDRESS_MARKER,
)
WINDOWS_GPU_PREFERENCE_KEY = r"Software\Microsoft\DirectX\UserGpuPreferences"
WINDOWS_HIGH_PERFORMANCE_GPU_PREFERENCE = "GpuPreference=2;"


def main() -> int:
    force_utf8_stdio()
    args = parse_args()
    version_dir = args.version_dir.resolve()
    metadata_path = version_dir / f"{version_dir.name}.json"
    if not metadata_path.is_file():
        fail(f"version json not found: {metadata_path}")

    with metadata_path.open("r", encoding="utf-8") as handle:
        metadata = json.load(handle)

    minecraft_root = version_dir.parent.parent
    libraries_dir = minecraft_root / "libraries"
    assets_dir = minecraft_root / "assets"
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

    jvm_args = expand_argument_list(metadata.get("arguments", {}).get("jvm", []), variables, features)
    game_args = expand_argument_list(metadata.get("arguments", {}).get("game", []), variables, features)
    command = [
        str(java_exe),
        "-Dfile.encoding=UTF-8",
        "-Dmcvulkanrt.disableVulkanRtCapabilityProbe=false",
        *(
            ["-Dmcvulkanrt.presentation.enabled=true"]
            if args.enable_presentation or args.require_presentation or args.require_render_replacement
            else []
        ),
        *(
            ["-Dmcvulkanrt.rt.output.readback.enabled=true"]
            if args.require_runtime_frame or args.require_presentation or args.require_render_replacement
            else []
        ),
        *(
            ["-Dmcvulkanrt.renderReplacement.enabled=true"]
            if args.enable_render_replacement or args.require_render_replacement
            else []
        ),
        f"-Xmx{args.max_heap}",
        *([] if args.use_jvmci_compiler else ["-XX:-UseJVMCICompiler"]),
        *jvm_args,
        metadata["mainClass"],
        *game_args,
    ]

    if args.dry_run:
        print(" ".join(quote_for_display(part) for part in command))
        return 0

    expected_markers = DEFAULT_EXPECTED_MARKERS
    if args.require_nvidia_device:
        expected_markers = (*expected_markers, NVIDIA_DEVICE_MARKER)
    if args.require_runtime_frame or args.require_presentation:
        expected_markers = (*expected_markers, RAY_TRACING_RUNTIME_FRAME_MARKER)
    if args.require_presentation:
        expected_markers = (*expected_markers, RT_PRESENTATION_MARKER)
    if args.require_render_replacement:
        expected_markers = (*expected_markers, RT_PRESENTATION_MARKER, RT_RENDER_REPLACEMENT_MARKER)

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
        hold_after_markers=args.hold_after_markers,
    )


def force_utf8_stdio() -> None:
    for stream in (sys.stdout, sys.stderr):
        reconfigure = getattr(stream, "reconfigure", None)
        if reconfigure is not None:
            reconfigure(encoding="utf-8", errors="replace")


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Run a bounded Minecraft client smoke test.")
    parser.add_argument("--version-dir", type=Path, required=True, help="HMCL/Fabric version directory.")
    parser.add_argument("--java", type=Path, default=None, help="Path to java.exe. Defaults to JAVA_HOME or PATH.")
    parser.add_argument("--timeout", type=float, default=90.0, help="Maximum seconds to wait before terminating.")
    parser.add_argument("--username", default="CodexSmoke", help="Offline smoke-test username.")
    parser.add_argument("--width", default="854", help="Minecraft window width for custom resolution.")
    parser.add_argument("--height", default="480", help="Minecraft window height for custom resolution.")
    parser.add_argument("--max-heap", default="2G", help="Maximum Java heap for the smoke client.")
    parser.add_argument(
        "--quick-play-singleplayer",
        default="",
        help="Singleplayer save folder to enter through Minecraft Quick Play.",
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
        "--enable-presentation",
        action="store_true",
        help="Enable the guarded runtime RT presentation bridge for this smoke launch.",
    )
    parser.add_argument(
        "--require-runtime-frame",
        action="store_true",
        help="Require a real RT frame snapshot after the renderer starts submitting frame state.",
    )
    parser.add_argument(
        "--require-presentation",
        action="store_true",
        help="Require both a real RT frame snapshot and the guarded presentation bridge marker.",
    )
    parser.add_argument(
        "--enable-render-replacement",
        action="store_true",
        help="Enable the guarded LevelRenderer replacement gate without requiring it to produce a frame.",
    )
    parser.add_argument(
        "--require-render-replacement",
        action="store_true",
        help="Require guarded LevelRenderer replacement to present a frame and cancel vanilla world rendering.",
    )
    parser.add_argument(
        "--no-high-performance-gpu-preference",
        dest="prefer_high_performance_gpu",
        action="store_false",
        help="Do not temporarily request Windows high-performance GPU preference for the launched java.exe.",
    )
    parser.add_argument(
        "--no-require-nvidia-device",
        dest="require_nvidia_device",
        action="store_false",
        help="Do not require the RTCore summary to report an NVIDIA Vulkan device.",
    )
    parser.add_argument(
        "--detach-after-markers",
        action="store_true",
        help="Leave Minecraft running and exit this harness after all expected markers are observed.",
    )
    parser.add_argument(
        "--hold-after-markers",
        action="store_true",
        help="Keep Minecraft running after all expected markers until --timeout, then terminate it.",
    )
    parser.set_defaults(prefer_high_performance_gpu=True, require_nvidia_device=True)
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
    hold_after_markers: bool,
) -> int:
    log_path = game_dir / "logs" / "latest.log"
    start_time = time.time()
    output_path = Path(tempfile.gettempdir()) / f"mcvulkanrt-smoke-{int(start_time)}.log"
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
            log_path=log_path,
            start_time=start_time,
            timeout_seconds=timeout_seconds,
            expected_markers=expected_markers,
            output_path=output_path,
            keep_natives=keep_natives,
            natives_dir=natives_dir,
            detach_after_markers=detach_after_markers,
            hold_after_markers=hold_after_markers,
        )


def watch_process(
    *,
    process: subprocess.Popen[str],
    log_path: Path,
    start_time: float,
    timeout_seconds: float,
    expected_markers: tuple[str, ...],
    output_path: Path,
    keep_natives: bool,
    natives_dir: Path,
    detach_after_markers: bool,
    hold_after_markers: bool,
) -> int:
    found: set[str] = set()
    markers_reported = False
    deadline = start_time + timeout_seconds
    try:
        while time.time() < deadline:
            log_text = read_fresh_log(log_path, start_time)
            found.update(markers_in_log(log_text, expected_markers))
            if len(found) == len(expected_markers):
                if detach_after_markers:
                    print("all expected markers observed; leaving process running")
                    print_result(
                        found,
                        expected_markers,
                        process.poll(),
                        log_text,
                        read_output_tail(output_path),
                        detached_by_harness=True,
                    )
                    return 0
                if hold_after_markers:
                    if not markers_reported:
                        print("all expected markers observed; holding process until timeout")
                        markers_reported = True
                    return_code = process.poll()
                    if return_code is not None:
                        print_result(found, expected_markers, return_code, log_text, read_output_tail(output_path))
                        return 0 if return_code == 0 else 1
                    time.sleep(0.5)
                    continue
                print("all expected markers observed")
                return_code = terminate_process(process)
                print_result(
                    found,
                    expected_markers,
                    return_code,
                    log_text,
                    read_output_tail(output_path),
                    terminated_by_harness=True,
                )
                return 0
            if any(marker in log_text for marker in EARLY_FAILURE_MARKERS):
                return_code = terminate_process(process)
                print_result(
                    found,
                    expected_markers,
                    return_code,
                    log_text,
                    read_output_tail(output_path),
                    terminated_by_harness=True,
                )
                return 1

            return_code = process.poll()
            if return_code is not None:
                print_result(found, expected_markers, return_code, log_text, read_output_tail(output_path))
                return 0 if len(found) == len(expected_markers) and return_code == 0 else 1

            time.sleep(0.5)

        log_text = read_fresh_log(log_path, start_time)
        found.update(markers_in_log(log_text, expected_markers))
        terminate_process(process)
        print_result(
            found,
            expected_markers,
            process.returncode,
            log_text,
            read_output_tail(output_path),
            terminated_by_harness=True,
        )
        return 1
    finally:
        if detach_after_markers:
            print(f"launcher_output_path={output_path}")
        else:
            output_path.unlink(missing_ok=True)
        if not keep_natives and not detach_after_markers:
            shutil.rmtree(natives_dir, ignore_errors=True)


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
    return {marker for marker in expected_markers if marker in log_text}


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
    terminated_by_harness: bool = False,
    detached_by_harness: bool = False,
) -> None:
    suffix = ""
    if terminated_by_harness and return_code is not None:
        suffix = " (terminated by smoke harness)"
    elif detached_by_harness:
        suffix = " (left running by smoke harness)"
    print(f"process_return_code={return_code}{suffix}")
    for marker in expected_markers:
        print(f"marker[{marker}]={'yes' if marker in found else 'no'}")
    for interesting in interesting_log_lines(log_text):
        print(interesting)
    if launcher_output:
        print("launcher_output_tail:")
        for line in launcher_output:
            print(line)


def interesting_log_lines(log_text: str) -> list[str]:
    needles = (
        "MCVulkanRT",
        "hook signature audit",
        "deferred Vulkan RT capability probe",
        "vulkanRtCapability",
        "renderer update batch",
        "rtcore frame update accepted",
        "bootstrapTlas",
        "sectionBlasCache",
        "worldTlas",
        "rayTracingPipelineProperties",
        "rayTracingPipeline",
        "rt frame snapshot ready",
        "rt presentation frame ready",
        "rtPresentation",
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

#!/usr/bin/env python3
"""Launch a short Minecraft client smoke test from a HMCL/Fabric version JSON.

The tool intentionally stays outside Gradle: Minecraft launch metadata already
contains the authoritative classpath, native extraction hints, and argument
rules. Reusing that metadata avoids a second, subtly different launcher path.
"""

from __future__ import annotations

import argparse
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
SECTION_BLAS_CACHE_MARKER = "sectionBlasCache{"
DEFAULT_EXPECTED_MARKERS = (
    HOOK_AUDIT_MARKER,
    CAPABILITY_MARKER,
    NATIVE_BACKEND_MARKER,
    ALLOCATOR_MARKER,
    COMMAND_CONTEXT_MARKER,
    BOOTSTRAP_BUFFER_MARKER,
    AS_SCRATCH_ALIGNMENT_MARKER,
    BOOTSTRAP_BLAS_MARKER,
    SECTION_BLAS_CACHE_MARKER,
    DEVICE_ADDRESS_MARKER,
)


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
    java_exe = resolve_java(args.java)
    natives_dir = Path(tempfile.gettempdir()) / "mcvulkanrt-smoke-natives" / version_dir.name
    prepare_native_dirs(natives_dir)

    classpath = build_classpath(metadata, version_dir, libraries_dir)
    if not classpath:
        fail("resolved classpath is empty")

    variables = build_variables(
        metadata=metadata,
        version_dir=version_dir,
        assets_dir=assets_dir,
        natives_dir=natives_dir,
        classpath=classpath,
        username=args.username,
        width=args.width,
        height=args.height,
    )
    features = {
        "has_custom_resolution": True,
        "has_quick_plays_support": False,
        "is_demo_user": False,
        "is_quick_play_singleplayer": False,
        "is_quick_play_multiplayer": False,
        "is_quick_play_realms": False,
    }

    jvm_args = expand_argument_list(metadata.get("arguments", {}).get("jvm", []), variables, features)
    game_args = expand_argument_list(metadata.get("arguments", {}).get("game", []), variables, features)
    command = [
        str(java_exe),
        "-Dfile.encoding=UTF-8",
        "-Dmcvulkanrt.disableVulkanRtCapabilityProbe=false",
        f"-Xmx{args.max_heap}",
        *([] if args.use_jvmci_compiler else ["-XX:-UseJVMCICompiler"]),
        *jvm_args,
        metadata["mainClass"],
        *game_args,
    ]

    if args.dry_run:
        print(" ".join(quote_for_display(part) for part in command))
        return 0

    return run_and_watch(
        command=command,
        game_dir=version_dir,
        timeout_seconds=args.timeout,
        expected_markers=DEFAULT_EXPECTED_MARKERS,
        keep_natives=args.keep_natives,
        natives_dir=natives_dir,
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
        "--use-jvmci-compiler",
        action="store_true",
        help="Keep GraalVM JVMCI compiler enabled. It is disabled by default for smoke-run stability.",
    )
    parser.add_argument("--keep-natives", action="store_true", help="Keep temporary native extraction directory.")
    parser.add_argument("--dry-run", action="store_true", help="Print the resolved launch command and exit.")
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
        "quickPlayPath": "",
        "quickPlaySingleplayer": "",
        "quickPlayMultiplayer": "",
        "quickPlayRealms": "",
    }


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
    game_dir: Path,
    timeout_seconds: float,
    expected_markers: tuple[str, ...],
    keep_natives: bool,
    natives_dir: Path,
) -> int:
    log_path = game_dir / "logs" / "latest.log"
    start_time = time.time()
    output_path = Path(tempfile.gettempdir()) / f"mcvulkanrt-smoke-{int(start_time)}.log"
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

    found: set[str] = set()
    deadline = start_time + timeout_seconds
    try:
        while time.time() < deadline:
            log_text = read_fresh_log(log_path, start_time)
            found.update(markers_in_log(log_text, expected_markers))
            if len(found) == len(expected_markers):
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
        output_path.unlink(missing_ok=True)
        if not keep_natives:
            shutil.rmtree(natives_dir, ignore_errors=True)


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
) -> None:
    suffix = " (terminated by smoke harness)" if terminated_by_harness and return_code is not None else ""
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

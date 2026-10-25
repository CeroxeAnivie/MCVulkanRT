#!/usr/bin/env python3
"""Run one bounded, evidence-driven Minecraft capture-first smoke test.

The harness has exactly three public gates. They map to ownership boundaries,
not a historical feature ladder:

* g1: synchronous terminal OpenGL submission relay;
* g2: lossless, platform-independent semantic convergence;
* g3: RTRendererAPI execution and host-visible RT composition.

Every run enters a managed single-player world, starts JFR before bootstrap,
and persists NMT plus a class histogram while the owned JVM is alive. A normal
failure is reported once; it is never retried or converted into a pass.
"""

from __future__ import annotations

import argparse
import contextlib
import hashlib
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
import zipfile
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable, Sequence


GATES = ("g1", "g2", "g3")
# G3 remains an explicit takeover gate while its runtime is isolated.  A
# zero-argument smoke therefore validates the active G2 contract by default.
DEFAULT_GATE_STAGE = "g2"
DEFAULT_TIMEOUT_SECONDS = 40.0
DEFAULT_MAX_HEAP = "5G"
MAX_SMOKE_HEAP_BYTES = 5 * 1024 * 1024 * 1024
DEFAULT_WIDTH = 2560
DEFAULT_HEIGHT = 1440
WORLD_STARTUP_TIMEOUT_SECONDS = 90.0
SMOKE_WORLD_ID_PREFIX = "mcvulkanrt-smoke-"
DEFAULT_SMOKE_WORLD_ID = SMOKE_WORLD_ID_PREFIX + "reuse"
DEFAULT_CANDIDATE_NAME = "MCVulkanRT-0.1.0.jar"


def default_version_directory() -> Path:
    """Return the canonical local test version without requiring CLI state."""
    override = os.environ.get("MCVULKANRT_VERSION_DIR", "").strip()
    if override:
        return Path(override)
    user_segment = "".join(chr(code_point) for code_point in (0x9648, 0x51A0, 0x6865, 0x4E13, 0x7528))
    return Path("D:/") / user_segment / "soft/games/mc/HMCL/.minecraft/versions/26.2-RT-TEST"

TERMINAL_RELAY_MARKER = "terminal submission relay active from first mixin hit"
TERMINAL_CAPTURE_MARKER = "terminal capture:"
SEMANTIC_STREAM_MARKER = "semantic stream:"
SEMANTIC_PAGES_MARKER = "semantic owned pages:"
SEMANTIC_PACKAGE_MARKER = "G2 semantic package sealed"
SEMANTIC_AGGREGATE_MARKER = "G2 semantic aggregate"
SEMANTIC_COVERAGE_MARKER = "SEMANTIC_CHAIN coverage"
RUNTIME_ACTIVE_MARKER = "RendererAPI runtime active"
RT_ACCEPTED_MARKER = "RendererAPI RT frame accepted"
RT_VISIBLE_MARKER = "RendererAPI RT frame visible"
GRAPHICS_ACCEPTED_MARKER = "RendererAPI graphics frame accepted"
GRAPHICS_VISIBLE_MARKER = "RendererAPI graphics frame visible"
RT_NOT_PRESENTED_MARKER = "RendererAPI RT frame not presented:"
RUNTIME_UNAVAILABLE_MARKER = "RendererAPI runtime unavailable"

FATAL_LOG_MARKERS = (
    "Mixin apply failed",
    "Crash report saved to:",
    "OutOfMemoryError",
    "A fatal error has been detected by the Java Runtime Environment",
    "EXCEPTION_ACCESS_VIOLATION",
)


@dataclass(frozen=True)
class CandidateJar:
    path: Path
    sha256: str
    version: str
    minecraft_version: str
    build_revision: str


@dataclass(frozen=True)
class ManagedWorld:
    identifier: str
    directory: Path
    cleanup: bool


class RuntimeAudit:
    """Bounded, read-only JFR/NMT companion for the JVM this harness owns."""

    def __init__(self, pid: int, java: Path, game_dir: Path, interval: float) -> None:
        self.pid = pid
        self.java = java
        self.game_dir = game_dir
        self.interval = max(1.0, interval)
        self.next_sample = 0.0
        self.samples: list[str] = []
        self.histogram: subprocess.CompletedProcess[str] | None = None
        self.nmt: subprocess.CompletedProcess[str] | None = None

    def sample_if_due(self) -> None:
        now = time.monotonic()
        if now < self.next_sample:
            return
        self.next_sample = now + self.interval
        if not process_exists(self.pid):
            return
        sample = run_powershell_process_sample(self.pid)
        if sample:
            self.samples.append(sample)
            self.samples = self.samples[-8:]

    def capture_final_memory(self) -> None:
        if self.histogram is not None or not process_exists(self.pid):
            return
        jcmd = self.java.with_name("jcmd.exe" if os.name == "nt" else "jcmd")
        self.histogram = run_jcmd([str(jcmd), str(self.pid), "GC.class_histogram"])
        self.nmt = run_jcmd([str(jcmd), str(self.pid), "VM.native_memory", "summary"])

    def evidence_reason(self) -> str:
        if self.histogram is None or self.nmt is None:
            return "finalMemoryEvidenceUnavailable"
        histogram = command_output(self.histogram)
        nmt = command_output(self.nmt)
        if self.histogram.returncode != 0 or "#instances" not in histogram or "#bytes" not in histogram:
            return "classHistogramUnavailable"
        if self.nmt.returncode != 0 or "Native Memory Tracking" not in nmt:
            return "nativeMemorySummaryUnavailable"
        if re.search(r"\bTotal:\s+reserved=[0-9]+(?:KB|MB|GB),\s+committed=[0-9]+(?:KB|MB|GB)", nmt) is None:
            return "nativeMemorySummaryMissingTotal"
        return ""

    def write(self, output: Path | None) -> Path:
        self.capture_final_memory()
        target = output or Path(tempfile.gettempdir()) / f"mcvulkanrt-memory-audit-{self.pid}.txt"
        target = target.expanduser().resolve()
        target.parent.mkdir(parents=True, exist_ok=True)
        lines = [
            "MCVulkanRT capture-first memory audit",
            f"capturedUtc={time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())}",
            f"pid={self.pid}",
            f"gameDir={self.game_dir}",
            *self.samples,
            "--- GC.class_histogram ---",
            *raw_command_output(self.histogram),
            "--- VM.native_memory summary ---",
            *raw_command_output(self.nmt),
        ]
        temporary = target.with_name(f".{target.name}.{os.getpid()}.{uuid.uuid4().hex}.tmp")
        try:
            temporary.write_text("\n".join(lines) + "\n", encoding="utf-8")
            os.replace(temporary, target)
        finally:
            temporary.unlink(missing_ok=True)
        return target


def main(arguments: Sequence[str] | None = None) -> int:
    force_utf8_stdio()
    args = parse_args(arguments)
    validate_arguments(args)
    version_dir = (args.version_dir or default_version_directory()).expanduser().resolve()
    metadata_path = version_dir / f"{version_dir.name}.json"
    if not metadata_path.is_file():
        fail(f"version json not found: {metadata_path}")
    with metadata_path.open("r", encoding="utf-8") as handle:
        metadata = json.load(handle)

    java = resolve_java(args.java)
    assert_no_existing_minecraft_client(java, version_dir)
    if args.build_and_deploy:
        deploy_candidate_from_remap(Path(__file__).resolve().parents[1], version_dir, args.dry_run)
    candidate = inspect_candidate_jar(version_dir, args.candidate_jar, args.candidate_sha256)
    publication_output = (args.publication_output or
                          (Path(tempfile.gettempdir()) / f"mcvulkanrt-g2-{uuid.uuid4().hex}.package")).expanduser().resolve()
    if args.preflight_publication is not None:
        run_g3_preflight(Path(args.preflight_publication).expanduser().resolve(),
                         Path(__file__).resolve().parents[1], args.dry_run)
    world = prepare_managed_world(version_dir, args.smoke_world_id, args.fresh_smoke_world,
                                  args.keep_smoke_world, args.dry_run)
    minecraft_root = version_dir.parent.parent
    natives_dir = Path(tempfile.gettempdir()) / "mcvulkanrt-smoke-natives" / version_dir.name
    prepare_native_dirs(natives_dir)
    classpath = build_classpath(metadata, version_dir, minecraft_root / "libraries")
    quick_play_path = resolve_quick_play_path(version_dir, world.identifier)
    variables = build_variables(metadata, version_dir, minecraft_root / "assets", natives_dir,
                                classpath, args.username, args.width, args.height,
                                quick_play_path, world.identifier)
    features = {
        "has_custom_resolution": True,
        "has_quick_plays_support": True,
        "is_demo_user": False,
        "is_quick_play_singleplayer": True,
        "is_quick_play_multiplayer": False,
        "is_quick_play_realms": False,
    }
    java_major = detect_java_major_version(java)
    jvm_metadata = filter_jvm_args_for_java(
        expand_argument_list(metadata.get("arguments", {}).get("jvm", []), variables, features), java_major)
    game_args = force_opengl_backend(
        expand_argument_list(metadata.get("arguments", {}).get("game", []), variables, features))
    # G2 is the semantic convergence gate, not the RT takeover gate. Keep the
    # normal G2 performance run free of the expensive observers; the explicit
    # high-observation mode enables them without enabling G3.
    runtime_requested = args.gate_stage == "g3" and not args.capture_only
    semantic_verification = args.gate_stage == "g3" or (
        args.gate_stage == "g2" and args.high_observation)
    trace_path = None
    if args.high_observation and runtime_requested:
        trace_path = Path(tempfile.gettempdir()) / f"mcvulkanrt-semantic-{uuid.uuid4().hex}.trace"
    disable_jvmci = os.environ.get("MCVULKANRT_DISABLE_JVMCI", "").lower() in {"1", "true", "yes"}
    jvmci_override = (["-XX:-UseJVMCICompiler", "-XX:-UseJVMCINativeLibrary", "-XX:TieredStopAtLevel=1",
                       "-XX:CompileCommand=exclude,org.lwjgl.system.MemoryUtil::memAddress0",
                       "-XX:CompileCommand=exclude,sun.misc.Unsafe::getLong"]
                      if disable_jvmci else [])
    command = [
        str(java),
        "-Dfile.encoding=UTF-8",
        "-XX:NativeMemoryTracking=summary",
        "-Dmcvulkanrt.capture.verifyBindingState=" + str(semantic_verification).lower(),
        "-Dmcvulkanrt.capture.highObservation=" + str(args.high_observation).lower(),
        "-Dmcvulkanrt.semantic.capture=true",
        # World-load registration is part of the ordinary producer. Keep both modes on the
        # same bounded ingress so high observation cannot hide ordinary-mode overflow.
        "-Dmcvulkanrt.semantic.ingress.chunks=256",
        "-Dmcvulkanrt.semantic.ingress.slots=8192",
        *(["-Dmcvulkanrt.semantic.replay=true"] if semantic_verification else []),
        *(["-Dmcvulkanrt.rt.builtin=true", "-Dmcvulkanrt.rt.enabled=true"] if runtime_requested else []),
        *( ["-Dmcvulkanrt.semantic.tracePath=" + str(trace_path),
           "-Dmcvulkanrt.semantic.maximumTraceBytes=67108864"] if trace_path is not None else []),
        *( ["-Dmcvulkanrt.semantic.audit=true"] if args.high_observation else []),
        *( ["-Dmcvulkanrt.semantic.publicationPath=" + str(publication_output)]
           if args.capture_only else []),
        f"-Xmx{args.max_heap}",
        "-XX:+UnlockExperimentalVMOptions",
        "-XX:-UseJVMCICompiler",
        *jvm_metadata,
        # Keep the opt-in override after version metadata so a GraalVM metadata flag cannot
        # silently re-enable JVMCI for a retry after a VM/compiler crash.
        *jvmci_override,
        metadata["mainClass"],
        *game_args,
    ]
    if args.dry_run:
        print(f"gate={args.gate_stage}")
        print(f"highObservation={args.high_observation}")
        print(f"g3Enabled={runtime_requested}")
        print(f"captureOnly={args.capture_only}")
        if args.capture_only:
            print(f"publicationOutput={publication_output}")
        if trace_path is not None:
            print(f"semanticTracePath={trace_path}")
        print(f"candidate={{path={candidate.path},sha256={candidate.sha256},version={candidate.version},minecraft={candidate.minecraft_version},revision={candidate.build_revision}}}")
        print(f"managedWorld={{id={world.identifier},path={world.directory},cleanup={str(world.cleanup).lower()}}}")
        print(" ".join(quote_for_display(part) for part in command))
        return 0
    try:
        with temporary_smoke_options(version_dir, args.smoke_max_fps, args.smoke_disable_vsync):
            args.publication_output = publication_output
            return launch_and_evaluate(command, java, version_dir, args, candidate, world, trace_path)
    finally:
        if world.cleanup:
            remove_managed_world(world.directory)
        if not args.keep_natives:
            shutil.rmtree(natives_dir, ignore_errors=True)


def parse_args(arguments: Sequence[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Run a 40-second Minecraft G1/G2/G3 smoke test.")
    parser.add_argument("--version-dir", type=Path,
                        help="HMCL/Fabric version directory; defaults to the canonical local 26.2 test install.")
    parser.add_argument("--gate-stage", choices=GATES, default=DEFAULT_GATE_STAGE,
                        help="g1 relay, g2 generic semantic convergence, or g3 RT takeover.")
    parser.add_argument("--high-observation", action="store_true",
                        help="For G2/G3, enable binding verification, replay, and a bounded semantic trace.")
    parser.add_argument("--capture-only", action="store_true",
                        help="Run the real G2 capture phase without starting G3; write one immutable publication.")
    parser.add_argument("--publication-output", type=Path,
                        help="Path for the capture-only G2 publication, or the generated path printed by the harness.")
    parser.add_argument("--preflight-publication", type=Path,
                        help="Read and preflight a real G2 publication before launching a G3 smoke.")
    parser.add_argument("--candidate-jar", type=Path,
                        help="Deployed MCVulkanRT JAR. Defaults to the sole mcvulkanrt JAR under mods.")
    parser.add_argument("--build-and-deploy", action="store_true",
                        help="Run verifyCaptureCandidate (including remapJar), atomically deploy the result, then smoke.")
    parser.add_argument("--candidate-sha256", default="", help="Optional expected SHA-256 for the candidate JAR.")
    parser.add_argument("--java", type=Path, help="Path to java.exe; defaults to JAVA_HOME or PATH.")
    parser.add_argument("--timeout", type=float, default=DEFAULT_TIMEOUT_SECONDS,
                        help="Fixed in-world smoke duration; must be 40.")
    parser.add_argument("--max-heap", default=DEFAULT_MAX_HEAP, help="Fixed smoke heap; must be 5G.")
    parser.add_argument("--username", default="CodexSmoke", help="Offline player name for world-entry proof.")
    parser.add_argument("--width", default=str(DEFAULT_WIDTH), help="Fixed smoke width; must be 2560.")
    parser.add_argument("--height", default=str(DEFAULT_HEIGHT), help="Fixed smoke height; must be 1440.")
    parser.add_argument("--smoke-max-fps", type=int, default=0,
                        help="Temporary options.txt frame cap; zero preserves the user setting.")
    parser.add_argument("--smoke-disable-vsync", action="store_true",
                        help="Temporarily disable VSync in this smoke process only.")
    parser.add_argument("--smoke-world-id", default=DEFAULT_SMOKE_WORLD_ID,
                        help="Managed save folder under the version saves directory.")
    parser.add_argument("--fresh-smoke-world", action="store_true",
                        help="Copy the reusable managed save to a disposable run-specific slot.")
    parser.add_argument("--keep-smoke-world", action="store_true",
                        help="Keep a disposable managed world after the smoke run.")
    parser.add_argument("--runtime-audit-interval", type=float, default=5.0,
                        help="Read-only process sampling interval in seconds.")
    parser.add_argument("--memory-audit-output", type=Path,
                        help="Optional UTF-8 path for final class-histogram and NMT evidence.")
    parser.add_argument("--keep-natives", action="store_true", help="Keep temporary native extraction directories.")
    parser.add_argument("--dry-run", action="store_true", help="Validate and print the exact launch command.")
    return parser.parse_args(arguments)


def validate_arguments(args: argparse.Namespace) -> None:
    if not math.isfinite(args.timeout) or args.timeout != DEFAULT_TIMEOUT_SECONDS:
        fail("--timeout must be exactly 40 seconds")
    if smoke_heap_bytes(args.max_heap) != MAX_SMOKE_HEAP_BYTES:
        fail("--max-heap must be exactly 5G")
    if positive_int(args.width, "--width") != DEFAULT_WIDTH or positive_int(args.height, "--height") != DEFAULT_HEIGHT:
        fail("smoke resolution must be exactly 2560x1440")
    if args.smoke_max_fps < 0:
        fail("--smoke-max-fps must be non-negative")
    if not math.isfinite(args.runtime_audit_interval) or args.runtime_audit_interval <= 0.0:
        fail("--runtime-audit-interval must be finite and positive")
    if getattr(args, "high_observation", False) and args.gate_stage not in {"g2", "g3"}:
        fail("--high-observation is valid only for G2 or G3")
    if getattr(args, "capture_only", False) and (getattr(args, "gate_stage", "") != "g3"
                                                   or not getattr(args, "high_observation", False)):
        fail("--capture-only requires --gate-stage g3 --high-observation")
    if getattr(args, "preflight_publication", None) is not None and getattr(args, "gate_stage", "") != "g3":
        fail("--preflight-publication requires --gate-stage g3")
    if getattr(args, "capture_only", False) and getattr(args, "preflight_publication", None) is not None:
        fail("--capture-only and --preflight-publication are separate phases")


def inspect_candidate_jar(version_dir: Path, explicit: Path | None, expected_sha256: str) -> CandidateJar:
    mods_dir = (version_dir / "mods").resolve()
    if explicit is not None:
        candidate = explicit.expanduser().resolve()
    else:
        matches: list[Path] = []
        for jar in sorted(mods_dir.glob("*.jar")):
            try:
                with zipfile.ZipFile(jar) as archive:
                    metadata = json.loads(archive.read("fabric.mod.json").decode("utf-8"))
                if metadata.get("id") == "mcvulkanrt":
                    matches.append(jar.resolve())
            except (KeyError, OSError, UnicodeDecodeError, json.JSONDecodeError, zipfile.BadZipFile):
                continue
        if len(matches) != 1:
            fail(f"expected exactly one deployed mcvulkanrt JAR under {mods_dir}; found={matches}")
        candidate = matches[0]
    if not candidate.is_file() or candidate.parent != mods_dir:
        fail(f"candidate JAR must be a deployed file under {mods_dir}: {candidate}")
    digest = sha256_file(candidate)
    expected = expected_sha256.strip().lower()
    if expected and (re.fullmatch(r"[0-9a-f]{64}", expected) is None or expected != digest):
        fail(f"candidate SHA-256 mismatch: expected={expected} actual={digest}")
    try:
        with zipfile.ZipFile(candidate) as archive:
            fabric = json.loads(archive.read("fabric.mod.json").decode("utf-8"))
            properties = parse_properties(archive.read("mcvulkanrt-build.properties").decode("utf-8"))
    except (KeyError, OSError, UnicodeDecodeError, json.JSONDecodeError, zipfile.BadZipFile) as error:
        fail(f"candidate metadata is unreadable: {type(error).__name__}:{error}")
    if fabric.get("id") != "mcvulkanrt":
        fail("candidate fabric.mod.json does not declare id=mcvulkanrt")
    version = properties.get("version", "")
    minecraft_version = properties.get("minecraftVersion", "")
    build_revision = properties.get("revision", "")
    if not version or not minecraft_version or not build_revision:
        fail("candidate build identity lacks version, minecraftVersion, or revision")
    return CandidateJar(candidate, digest, version, minecraft_version, build_revision)


def deploy_candidate_from_remap(project_root: Path, version_dir: Path, dry_run: bool) -> Path:
    """Build the remapped candidate and atomically install it as the sole smoke mod.

    Deployment is explicit because it overwrites the previously deployed candidate. The target
    is resolved from the mod metadata and constrained to ``version_dir/mods`` before any write.
    ``verifyCaptureCandidate`` is used instead of a bare copy so the same source/layout checks
    that guard manual smoke runs also guard the one-command path.
    """
    project_root = project_root.expanduser().resolve()
    version_dir = version_dir.expanduser().resolve()
    gradle = project_root / "gradlew.bat"
    if not gradle.is_file():
        fail(f"Gradle wrapper is missing: {gradle}")
    mods_dir = (version_dir / "mods").resolve()
    if not mods_dir.is_dir():
        fail(f"Minecraft mods directory is missing: {mods_dir}")
    source = (project_root / "build" / "libs" / DEFAULT_CANDIDATE_NAME).resolve()
    if dry_run:
        print(f"build_and_deploy={{task=verifyCaptureCandidate,source={source},mods={mods_dir}}}")
        return source
    completed = subprocess.run([str(gradle), "verifyCaptureCandidate"], cwd=project_root, check=False)
    if completed.returncode != 0:
        fail(f"remapped candidate build failed with exit code {completed.returncode}")
    if not source.is_file():
        fail(f"remapped candidate was not produced: {source}")

    deployed = find_mcvulkanrt_mods(mods_dir)
    if len(deployed) > 1:
        fail(f"cannot choose a deployment target; multiple mcvulkanrt JARs exist: {deployed}")
    target = deployed[0] if deployed else (mods_dir / DEFAULT_CANDIDATE_NAME).resolve()
    if target.parent != mods_dir:
        fail(f"deployment target escapes mods directory: {target}")
    temporary = target.with_name(f".{target.name}.{os.getpid()}.{uuid.uuid4().hex}.tmp")
    try:
        shutil.copy2(source, temporary)
        os.replace(temporary, target)
    finally:
        temporary.unlink(missing_ok=True)
    print(f"smoke_candidate_deployed={{source={source},target={target},bytes={target.stat().st_size}}}")
    return target


def run_g3_preflight(publication: Path, project_root: Path, dry_run: bool) -> None:
    """Run the real publication gate before any G3 Minecraft process is launched."""
    publication = publication.expanduser().resolve()
    if not publication.is_file():
        fail(f"G3 preflight publication is missing: {publication}")
    gradle = project_root.expanduser().resolve() / "gradlew.bat"
    if not gradle.is_file():
        fail(f"Gradle wrapper is missing for G3 preflight: {gradle}")
    command = [str(gradle), "g3PreflightPublication", "--no-daemon",
               f"-PpublicationPath={publication}"]
    if dry_run:
        print("g3_preflight=" + " ".join(quote_for_display(part) for part in command))
        return
    completed = subprocess.run(command, cwd=project_root, check=False)
    if completed.returncode != 0:
        fail(f"G3 preflight blocked; Minecraft was not launched (exit={completed.returncode})")
    print(f"g3_preflight=PASS publication={publication}")


def find_mcvulkanrt_mods(mods_dir: Path) -> list[Path]:
    """Return only mod jars whose manifest declares the MCVulkanRT id."""
    result: list[Path] = []
    for jar in sorted(mods_dir.glob("*.jar")):
        try:
            with zipfile.ZipFile(jar) as archive:
                metadata = json.loads(archive.read("fabric.mod.json").decode("utf-8"))
            if metadata.get("id") == "mcvulkanrt":
                result.append(jar.resolve())
        except (KeyError, OSError, UnicodeDecodeError, json.JSONDecodeError, zipfile.BadZipFile):
            continue
    return result


def parse_properties(raw: str) -> dict[str, str]:
    result: dict[str, str] = {}
    for line in raw.splitlines():
        key, separator, value = line.partition("=")
        if separator:
            result[key.strip()] = value.strip()
    return result


def prepare_managed_world(version_dir: Path, requested_id: str, fresh: bool, keep: bool,
                          dry_run: bool) -> ManagedWorld:
    identifier = new_world_id() if fresh else managed_world_id(requested_id)
    saves_dir = (version_dir / "saves").resolve()
    target = (saves_dir / identifier).resolve()
    if target.parent != saves_dir:
        fail(f"managed smoke world escapes saves directory: {target}")
    if target.is_file():
        fail(f"managed smoke world is not a directory: {target}")
    if not target.is_dir() and not dry_run:
        seed = saves_dir / DEFAULT_SMOKE_WORLD_ID
        if not seed.is_dir() or not (seed / "level.dat").is_file():
            fail(f"managed smoke seed world is unavailable: {seed}")
        shutil.copytree(seed, target, ignore=shutil.ignore_patterns("session.lock"))
        (target / "session.lock").unlink(missing_ok=True)
        print(f"managed_smoke_world_prepared={{source={seed},target={target}}}")
    return ManagedWorld(identifier, target, fresh and not keep)


def new_world_id() -> str:
    return f"{SMOKE_WORLD_ID_PREFIX}{int(time.time())}-{uuid.uuid4().hex[:8]}"


def managed_world_id(value: str) -> str:
    text = (value or DEFAULT_SMOKE_WORLD_ID).strip()
    sanitized = "".join(character if character.isalnum() or character in "-_." else "_" for character in text)
    sanitized = sanitized.lstrip("._") or DEFAULT_SMOKE_WORLD_ID
    return sanitized if sanitized.startswith(SMOKE_WORLD_ID_PREFIX) else SMOKE_WORLD_ID_PREFIX + sanitized


def resolve_java(explicit: Path | None) -> Path:
    if explicit is not None:
        java = explicit
    elif os.environ.get("JAVA_HOME"):
        java = Path(os.environ["JAVA_HOME"]) / "bin" / ("java.exe" if os.name == "nt" else "java")
    else:
        located = shutil.which("java")
        if located is None:
            fail("java is unavailable; pass --java or set JAVA_HOME")
        java = Path(located)
    java = java.expanduser().resolve()
    if not java.is_file():
        fail(f"java launcher is not a file: {java}")
    return java


def detect_java_major_version(java: Path) -> int:
    completed = subprocess.run([str(java), "-version"], capture_output=True, text=True,
                               encoding="utf-8", errors="replace", check=False)
    text = (completed.stdout or "") + "\n" + (completed.stderr or "")
    match = re.search(r'(?:version "|openjdk |java )([0-9]+)', text, re.IGNORECASE)
    return int(match.group(1)) if match else 0


def filter_jvm_args_for_java(arguments: list[str], java_major: int) -> list[str]:
    return [argument for argument in arguments
            if argument != "--sun-misc-unsafe-memory-access=allow" or java_major >= 24]


def prepare_native_dirs(natives_dir: Path) -> None:
    for child in ("java", "jna", "lwjgl", "netty"):
        (natives_dir / child).mkdir(parents=True, exist_ok=True)


def build_classpath(metadata: dict, version_dir: Path, libraries_dir: Path) -> str:
    entries: list[Path] = []
    for library in metadata.get("libraries", []):
        if item_allowed(library, {}):
            relative = library_artifact_path(library)
            if relative:
                entries.append(libraries_dir / relative)
    entries.append(version_dir / f"{metadata.get('jar') or metadata.get('id') or version_dir.name}.jar")
    seen: set[Path] = set()
    missing: list[Path] = []
    result: list[str] = []
    for entry in entries:
        resolved = entry.resolve()
        if resolved in seen:
            continue
        seen.add(resolved)
        if not resolved.is_file():
            missing.append(resolved)
        else:
            result.append(str(resolved))
    if missing:
        fail("missing classpath entries: " + ", ".join(map(str, missing[:8])))
    return os.pathsep.join(result)


def library_artifact_path(library: dict) -> str:
    artifact = library.get("downloads", {}).get("artifact")
    if artifact and artifact.get("path"):
        return str(artifact["path"])
    parts = str(library.get("name", "")).split(":")
    if len(parts) < 3:
        return ""
    group, artifact_id, version = parts[:3]
    classifier = parts[3] if len(parts) > 3 else ""
    return str(Path(*group.split("."), artifact_id, version,
                    f"{artifact_id}-{version}{('-' + classifier) if classifier else ''}.jar"))


def build_variables(metadata: dict, version_dir: Path, assets_dir: Path, natives_dir: Path,
                    classpath: str, username: str, width: str, height: str,
                    quick_play_path: str, world_id: str) -> dict[str, str]:
    return {
        "auth_player_name": username,
        "auth_uuid": uuid.uuid5(uuid.NAMESPACE_DNS, f"mcvulkanrt:{username}").hex,
        "auth_access_token": "0",
        "auth_xuid": "0",
        "clientid": "0",
        "version_name": str(metadata.get("id") or version_dir.name),
        "version_type": "MCVulkanRT smoke",
        "game_directory": str(version_dir),
        "assets_root": str(assets_dir),
        "assets_index_name": str(metadata.get("assetIndex", {}).get("id") or metadata.get("assets") or ""),
        "natives_directory": str(natives_dir),
        "launcher_name": "MCVulkanRT-CodexSmoke",
        "launcher_version": "1",
        "classpath": classpath,
        "resolution_width": width,
        "resolution_height": height,
        "quickPlayPath": quick_play_path,
        "quickPlaySingleplayer": world_id,
        "quickPlayMultiplayer": "",
        "quickPlayRealms": "",
    }


def resolve_quick_play_path(version_dir: Path, world_id: str) -> str:
    directory = version_dir / "logs" / "mcvulkanrt-smoke"
    directory.mkdir(parents=True, exist_ok=True)
    return str(directory / f"quickplay-{world_id}-{uuid.uuid4().hex}.json")


def expand_argument_list(items: Iterable[object], variables: dict[str, str], features: dict[str, bool]) -> list[str]:
    result: list[str] = []
    for item in items:
        if isinstance(item, str):
            result.append(substitute(item, variables))
        elif isinstance(item, dict) and item_allowed(item, features):
            value = item.get("value", [])
            values = [value] if isinstance(value, str) else value
            result.extend(substitute(str(part), variables) for part in values)
    return result


def substitute(value: str, variables: dict[str, str]) -> str:
    for key, replacement in variables.items():
        value = value.replace("${" + key + "}", replacement)
    return value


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
    if os_rule:
        if os_rule.get("name") not in {None, "universal", minecraft_os_name()}:
            return False
        if os_rule.get("arch") == "x86" and platform.machine().lower() not in {"x86", "i386", "i686"}:
            return False
    return all(bool(features.get(name, False)) == bool(expected)
               for name, expected in rule.get("features", {}).items())


def minecraft_os_name() -> str:
    return "windows" if sys.platform.startswith("win") else "osx" if sys.platform == "darwin" else "linux"


def force_opengl_backend(arguments: list[str]) -> list[str]:
    result: list[str] = []
    index = 0
    while index < len(arguments):
        if arguments[index] == "--graphicsBackend":
            if index + 1 >= len(arguments):
                fail("Minecraft launch metadata has --graphicsBackend without a value")
            index += 2
        else:
            result.append(arguments[index])
            index += 1
    result.extend(("--graphicsBackend", "opengl"))
    return result


@contextlib.contextmanager
def temporary_smoke_options(version_dir: Path, max_fps: int, disable_vsync: bool):
    updates: dict[str, str] = {}
    if max_fps > 0:
        updates["maxFps"] = str(min(max_fps, 260))
    if disable_vsync:
        updates["enableVsync"] = "false"
    if not updates:
        yield
        return
    path = version_dir / "options.txt"
    original_exists = path.is_file()
    original = path.read_text(encoding="utf-8", errors="replace") if original_exists else ""
    path.write_text(upsert_options(original, updates), encoding="utf-8", newline="")
    try:
        yield
    finally:
        if original_exists:
            path.write_text(original, encoding="utf-8", newline="")
        else:
            path.unlink(missing_ok=True)


def upsert_options(text: str, updates: dict[str, str]) -> str:
    result: list[str] = []
    seen: set[str] = set()
    for line in text.splitlines():
        key, separator, _ = line.partition(":")
        if separator and key in updates:
            if key not in seen:
                result.append(f"{key}:{updates[key]}")
                seen.add(key)
        else:
            result.append(line)
    result.extend(f"{key}:{value}" for key, value in updates.items() if key not in seen)
    return "\n".join(result) + ("\n" if result else "")


def launch_and_evaluate(command: list[str], java: Path, game_dir: Path, args: argparse.Namespace,
                        candidate: CandidateJar, world: ManagedWorld,
                        trace_path: Path | None) -> int:
    log_path = game_dir / "logs" / "latest.log"
    log_offset = log_path.stat().st_size if log_path.is_file() else 0
    launched_at = time.time()
    recording_name = f"MCVulkanRTSmoke_{int(launched_at)}"
    jfr_path = Path(tempfile.gettempdir()) / f"mcvulkanrt-smoke-{int(launched_at)}.jfr"
    command = with_startup_jfr_recording(command, recording_name, jfr_path)
    output_path = Path(tempfile.gettempdir()) / f"mcvulkanrt-smoke-{int(launched_at)}.log"
    with output_path.open("w", encoding="utf-8", errors="replace") as output:
        process = subprocess.Popen(command, cwd=str(game_dir), stdin=subprocess.DEVNULL,
                                   stdout=output, stderr=subprocess.STDOUT,
                                   creationflags=getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0))
    audit = RuntimeAudit(process.pid, java, game_dir, args.runtime_audit_interval)
    print(f"launched={{pid={process.pid},gate={args.gate_stage},backend=opengl,candidateSha256={candidate.sha256}}}")
    print(f"jfr_path={jfr_path}")
    joined_at: float | None = None
    deadline = time.monotonic() + WORLD_STARTUP_TIMEOUT_SECONDS
    final_log = ""
    try:
        while time.monotonic() < deadline:
            audit.sample_if_due()
            final_log = read_new_log(log_path, log_offset)
            if process.poll() is not None:
                return print_failure(args.gate_stage, "clientExitedBeforeSmokeWindow", final_log, output_path, audit, jfr_path)
            early = g3_early_failure_reason(args.gate_stage, final_log)
            if early:
                return stop_early_for_diagnosis(process, java, recording_name, jfr_path, audit,
                                                output_path, log_path, log_offset, args.gate_stage,
                                                early, final_log)
            if world_entry_reason(final_log, args.username) == "":
                joined_at = time.monotonic()
                deadline = joined_at + args.timeout
                print("world_entry=complete windowSeconds=40")
                break
            time.sleep(0.25)
        if joined_at is None:
            return print_failure(args.gate_stage, "managedWorldEntryTimedOut", final_log, output_path, audit, jfr_path)
        while time.monotonic() < deadline:
            audit.sample_if_due()
            final_log = read_new_log(log_path, log_offset)
            if process.poll() is not None:
                return print_failure(args.gate_stage, "clientExitedDuringSmokeWindow", final_log, output_path, audit, jfr_path)
            early = g3_early_failure_reason(args.gate_stage, final_log)
            if early:
                return stop_early_for_diagnosis(process, java, recording_name, jfr_path, audit,
                                                output_path, log_path, log_offset, args.gate_stage,
                                                early, final_log)
            time.sleep(0.25)
        dump_jfr_recording(java, process.pid, recording_name, jfr_path)
        audit.capture_final_memory()
        memory_path = audit.write(args.memory_audit_output)
        shutdown_process(process)
        final_log = read_new_log(log_path, log_offset)
        launcher_log = output_path.read_text(encoding="utf-8", errors="replace") \
            if output_path.is_file() else ""
        combined_log = final_log + "\n" + launcher_log
        if args.capture_only:
            publication = getattr(args, "publication_output", None)
            if publication is None or not publication.is_file():
                return print_failure(args.gate_stage, "capturePublicationMissing", combined_log,
                                     output_path, audit, jfr_path)
            print(f"capture_only_result=PASS publication={publication}")
            return 0
        reason = smoke_reason(args.gate_stage, combined_log, audit, jfr_path,
                              args.high_observation, trace_path, java, candidate)
        print(f"memory_audit_path={memory_path}")
        print(f"jfr_result={'ready' if jfr_path.is_file() and jfr_path.stat().st_size > 0 else 'missing'}")
        if trace_path is not None:
            print(f"semantic_trace_path={trace_path}")
        if reason:
            return print_failure(args.gate_stage, reason, combined_log, output_path, audit, jfr_path)
        print(f"smoke_harness_result=PASS gate={args.gate_stage}")
        print_gate_evidence(args.gate_stage, combined_log)
        return 0
    finally:
        if process.poll() is None:
            dump_jfr_recording(java, process.pid, recording_name, jfr_path)
            audit.capture_final_memory()
            shutdown_process(process)


def g3_early_failure_reason(stage: str, log: str) -> str:
    """Deprecated compatibility hook; smoke always runs its complete window."""
    return ""


def stop_early_for_diagnosis(process: subprocess.Popen, java: Path, recording_name: str,
                             jfr_path: Path, audit: RuntimeAudit, output_path: Path,
                             log_path: Path, log_offset: int, stage: str, reason: str,
                             final_log: str) -> int:
    """Persist the same evidence as a normal run before ending a known-failing G3 process."""
    print(f"g3_early_stop={{reason={reason}}}")
    dump_jfr_recording(java, process.pid, recording_name, jfr_path)
    audit.capture_final_memory()
    memory_path = audit.write(None)
    shutdown_process(process)
    final_log = read_new_log(log_path, log_offset)
    launcher_log = output_path.read_text(encoding="utf-8", errors="replace") \
        if output_path.is_file() else ""
    combined_log = final_log + "\n" + launcher_log
    print(f"memory_audit_path={memory_path}")
    print(f"jfr_result={'ready' if jfr_path.is_file() and jfr_path.stat().st_size > 0 else 'missing'}")
    return print_failure(stage, reason, combined_log, output_path, audit, jfr_path)


def smoke_reason(stage: str, log: str, audit: RuntimeAudit, jfr_path: Path,
                 high_observation: bool = False, trace_path: Path | None = None,
                 java: Path | None = None, candidate: CandidateJar | None = None) -> str:
    for marker in FATAL_LOG_MARKERS:
        if marker in log:
            return f"fatalLog:{marker}"
    if not jfr_path.is_file() or jfr_path.stat().st_size <= 0:
        return "jfrMissing"
    memory_reason = audit.evidence_reason()
    if memory_reason:
        return memory_reason
    # Ordinary G2 deliberately omits the diagnostic terminal aggregate so its
    # performance run measures the semantic path without high-observation log
    # traffic. G1 and high-observation G2 still require that physical summary.
    reason = relay_reason(log, require_terminal=(stage == "g1" or high_observation))
    if reason or stage == "g1":
        return reason
    # Ordinary G2 is the production semantic path. It must still publish a
    # healthy aggregate (draw work, resources, ownership pages and no retained
    # history), but package seals, ordered replay and coverage are deliberately
    # reserved for the paired high-observation run. Requiring a seal here would
    # turn the performance run into a diagnostic run and falsely report a
    # normal package as missing proof.
    if stage == "g2" and not high_observation:
        return semantic_reason(log, require_package=False, require_aggregate=True)
    # G2 isolation emits one durable package-seal line per captured world.  G3
    # consumes that same package directly, so its runtime gate has independent
    # accepted/visible evidence instead of the isolation-only summary line.
    reason = semantic_reason(log, require_package=(stage == "g2"),
                             require_aggregate=(high_observation or stage == "g3"))
    if reason or stage == "g2":
        if not reason and high_observation:
            return high_observation_reason(log, trace_path, java, candidate)
        return reason
    return takeover_reason(log)


def relay_reason(log: str, require_terminal: bool = True) -> str:
    if TERMINAL_RELAY_MARKER not in log:
        return "terminalRelayMarkerMissing"
    if not re.search(r"borrowedBytesCopied=0, gpuCowBytes=0, deferredBorrow=0, backgroundBorrowConsumer=0", log):
        return "terminalRelayOwnershipInvariantMissing"
    line = latest_log_line(log, TERMINAL_CAPTURE_MARKER)
    if line is None:
        return "" if not require_terminal else "terminalCaptureAggregateMissing"
    fields = numeric_fields(line, ("submissions", "passes", "draws", "rejected", "copied", "cow", "deferred", "background"))
    if fields is None:
        return "terminalCaptureAggregateMalformed"
    if fields["submissions"] <= 0 or fields["passes"] <= 0 or fields["draws"] <= 0:
        return "terminalCaptureHasNoPhysicalWorldWork"
    for field in ("rejected", "copied", "cow", "deferred", "background"):
        if fields[field] != 0:
            return f"terminalCaptureInvariantViolation:{field}={fields[field]}"
    return ""


def semantic_reason(log: str, require_package: bool = True, require_aggregate: bool = True) -> str:
    if require_package:
        package_reason = semantic_package_reason(log)
        if package_reason:
            return package_reason
    if not require_aggregate:
        return ""
    line = latest_log_line(log, SEMANTIC_AGGREGATE_MARKER)
    if line is None:
        return "semanticAggregateMissing"
    fields = numeric_fields(line, ("submitted", "published", "queued", "dropped", "workerFailures"))
    if fields is None:
        return "semanticAggregateMalformed"
    if fields["submitted"] <= 0 or fields["published"] <= 0:
        return "semanticAggregateHasNoPublishedPackage"
    if fields["dropped"] != 0:
        return f"semanticAggregateQueueOverflow:dropped={fields['dropped']}"
    if fields["workerFailures"] != 0:
        return f"semanticAggregateWorkerFailure:count={fields['workerFailures']}"
    return ""


def semantic_package_reason(log: str) -> str:
    """Require every sealed world package to prove completeness.

    Startup and non-world submits remain observable, but the G2 world admission
    contract explicitly isolates them from downstream world packages.  Requiring
    every startup surface to be a complete world package would recreate the old
    admission coupling.  At least one explicitly tagged world package must exist,
    and every such package must pass the same completeness and audit gate.
    """
    lines = [line for line in log.splitlines() if SEMANTIC_PACKAGE_MARKER in line]
    if not lines:
        return "semanticPackageSealMissing"
    world_packages = 0
    for line in lines:
        fields = numeric_fields(line, ("world", "complete", "submissions", "rejections", "auditValid", "auditEvents"))
        if fields is None:
            return "semanticPackageSealMalformed"
        if fields["world"] != 1:
            continue
        world_packages += 1
        if fields["complete"] != 1:
            return "semanticPackageIncomplete"
        if fields["rejections"] != 0:
            return f"semanticPackageRejected:rejections={fields['rejections']}"
        if fields["submissions"] <= 0:
            return "semanticPackageHasNoSubmit"
        if fields["auditValid"] != 1 or fields["auditEvents"] <= 0:
            return "semanticPackageAuditMissing"
    if world_packages == 0:
        return "semanticWorldPackageMissing"
    return ""


def high_observation_reason(log: str, trace_path: Path | None,
                            java: Path | None = None, candidate: CandidateJar | None = None) -> str:
    terminal = latest_log_line(log, TERMINAL_CAPTURE_MARKER)
    if terminal is None:
        return "highObservationTerminalAggregateMissing"
    checks = numeric_fields(terminal, ("stateChecks",))
    if checks is None or checks["stateChecks"] <= 0:
        return "highObservationBindingChecksMissing"
    packages = [line for line in log.splitlines() if SEMANTIC_PACKAGE_MARKER in line]
    if not packages:
        return "highObservationPackageEvidenceMissing"
    world_packages = 0
    for line in packages:
        fields = numeric_fields(line, ("world", "complete", "submissions", "rejections", "auditValid", "auditEvents"))
        if fields is None:
            return "highObservationPackageEvidenceMalformed"
        if fields["world"] != 1:
            continue
        world_packages += 1
        if fields["complete"] != 1 or fields["rejections"] != 0:
            return "highObservationPackageIncomplete"
        if fields["submissions"] <= 0 or fields["auditValid"] != 1 or fields["auditEvents"] <= 0:
            return "highObservationPackageAuditMissing"
    if world_packages == 0:
        return "highObservationWorldPackageMissing"
    return ""


def takeover_reason(log: str) -> str:
    if RUNTIME_ACTIVE_MARKER not in log:
        return "rendererApiRuntimeInactive"
    if RUNTIME_UNAVAILABLE_MARKER in log:
        return "rendererApiRuntimeUnavailable"
    accepted_markers = (RT_ACCEPTED_MARKER, GRAPHICS_ACCEPTED_MARKER)
    visible_markers = (RT_VISIBLE_MARKER, GRAPHICS_VISIBLE_MARKER)
    if not any(marker in log for marker in accepted_markers):
        return "rendererApiFrameNotAccepted"
    if not any(marker in log for marker in visible_markers):
        return "rendererApiFrameNotVisible"
    accepted_at = max(log.rfind(marker) for marker in accepted_markers)
    visible_at = max(log.rfind(marker) for marker in visible_markers)
    if visible_at < accepted_at:
        return "rendererApiVisibleEvidencePrecedesAcceptedFrame"
    if RT_NOT_PRESENTED_MARKER in log[accepted_at:]:
        return "rendererApiPresentationFailure"
    return ""


def latest_log_line(log: str, marker: str) -> str | None:
    return next((line for line in reversed(log.splitlines()) if marker in line), None)


def numeric_fields(line: str, names: tuple[str, ...]) -> dict[str, int] | None:
    values: dict[str, int] = {}
    for name in names:
        match = re.search(rf"\b{re.escape(name)}=(true|false|[0-9]+)\b", line, re.IGNORECASE)
        if match is None:
            return None
        token = match.group(1).lower()
        values[name] = 1 if token == "true" else 0 if token == "false" else int(token)
    return values


def world_entry_reason(log: str, username: str) -> str:
    if "Starting integrated minecraft server" not in log:
        return "noIntegratedServerStart"
    escaped = re.escape(username)
    if re.search(rf"\b{escaped}\[[^\r\n]*\] logged in with entity id \d+", log) is None:
        return "noManagedPlayerLogin"
    if re.search(rf"\b{escaped} joined the game\b", log) is None:
        return "noManagedPlayerJoin"
    return ""


def print_failure(stage: str, reason: str, log: str, output_path: Path, audit: RuntimeAudit, jfr_path: Path) -> int:
    print(f"smoke_harness_result=FAIL gate={stage} reason={reason}", file=sys.stderr)
    print(f"jfr_path={jfr_path}", file=sys.stderr)
    for line in selected_log_lines(log):
        print(line, file=sys.stderr)
    if output_path.is_file():
        print("launcher_output_tail:", file=sys.stderr)
        for line in output_path.read_text(encoding="utf-8", errors="replace").splitlines()[-40:]:
            print(line, file=sys.stderr)
    for line in audit.samples:
        print(line, file=sys.stderr)
    return 1


def print_gate_evidence(stage: str, log: str) -> None:
    markers = [TERMINAL_CAPTURE_MARKER]
    if stage in {"g2", "g3"}:
        markers.extend((SEMANTIC_AGGREGATE_MARKER, SEMANTIC_PACKAGE_MARKER))
    if stage == "g3":
        markers.extend((RUNTIME_ACTIVE_MARKER, RT_ACCEPTED_MARKER, GRAPHICS_ACCEPTED_MARKER,
                        RT_VISIBLE_MARKER, GRAPHICS_VISIBLE_MARKER))
    for marker in markers:
        line = latest_log_line(log, marker)
        if line is not None:
            print(line)


def selected_log_lines(log: str) -> list[str]:
    needles = (
        "MCVulkanRT", TERMINAL_CAPTURE_MARKER, SEMANTIC_AGGREGATE_MARKER, SEMANTIC_PACKAGE_MARKER,
        RUNTIME_ACTIVE_MARKER, RT_ACCEPTED_MARKER, GRAPHICS_ACCEPTED_MARKER,
        RT_VISIBLE_MARKER, GRAPHICS_VISIBLE_MARKER, RT_NOT_PRESENTED_MARKER,
        "Mixin apply failed", "Crash report",
    )
    return [line for line in log.splitlines() if any(needle in line for needle in needles)][-100:]


def read_new_log(path: Path, offset: int) -> str:
    if not path.is_file():
        return ""
    size = path.stat().st_size
    with path.open("rb") as handle:
        handle.seek(0 if size < offset else offset)
        return handle.read().decode("utf-8", errors="replace")


def with_startup_jfr_recording(command: list[str], recording_name: str, output_path: Path) -> list[str]:
    option = ("-XX:StartFlightRecording="
              f"name={recording_name},settings=profile,disk=true,maxsize=256m,stackdepth=64,"
              f"dumponexit=true,filename={output_path}")
    return [command[0], option, *command[1:]]


def dump_jfr_recording(java: Path, pid: int, recording_name: str, output_path: Path) -> bool:
    if not process_exists(pid):
        return output_path.is_file() and output_path.stat().st_size > 0
    jcmd = java.with_name("jcmd.exe" if os.name == "nt" else "jcmd")
    completed = run_jcmd([str(jcmd), str(pid), "JFR.dump", f"name={recording_name}", f"filename={output_path}"])
    return completed.returncode == 0 and output_path.is_file() and output_path.stat().st_size > 0


def run_jcmd(command: list[str]) -> subprocess.CompletedProcess[str]:
    try:
        return subprocess.run(command, capture_output=True, text=True, encoding="utf-8", errors="replace",
                              timeout=20.0, check=False, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    except (OSError, subprocess.SubprocessError) as error:
        return subprocess.CompletedProcess(command, 1, "", f"{type(error).__name__}:{error}")


def assert_no_existing_minecraft_client(java: Path, game_dir: Path) -> None:
    jcmd = java.with_name("jcmd.exe" if os.name == "nt" else "jcmd")
    completed = run_jcmd([str(jcmd), "-l"])
    if completed.returncode != 0:
        fail(f"cannot audit existing Minecraft JVMs: {command_output(completed)}")
    normalized = str(game_dir.resolve()).replace("\\", "/").casefold()
    pids = [line.split(maxsplit=1)[0] for line in completed.stdout.splitlines()
            if "net.minecraft.client.main.main" in line.casefold()
            and normalized in line.replace("\\", "/").casefold()]
    if pids:
        fail("refusing a second client for this game directory; existingPids=" + ",".join(pids))


def process_exists(pid: int) -> bool:
    if pid <= 0:
        return False
    if os.name == "nt":
        completed = subprocess.run(["powershell", "-NoProfile", "-Command",
                                    f"exit [int](-not (Get-Process -Id {pid} -ErrorAction SilentlyContinue))"],
                                   capture_output=True, check=False, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        return completed.returncode == 0
    try:
        os.kill(pid, 0)
        return True
    except OSError:
        return False


def run_powershell_process_sample(pid: int) -> str:
    if os.name != "nt":
        return ""
    command = ("$p=Get-Process -Id " + str(pid) + " -ErrorAction SilentlyContinue; "
               "if($null -ne $p){\"process_sample{pid=" + str(pid) + ",workingSetMiB=$([math]::Floor($p.WorkingSet64/1MB)),privateMiB=$([math]::Floor($p.PrivateMemorySize64/1MB))}\"}")
    completed = subprocess.run(["powershell", "-NoProfile", "-Command", command], capture_output=True,
                               text=True, encoding="utf-8", errors="replace", check=False,
                               creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    return completed.stdout.strip()


def shutdown_process(process: subprocess.Popen[str]) -> None:
    """Close the owned GUI process so Minecraft can flush device-bound evidence.

    ``Popen.terminate`` maps to TerminateProcess on Windows. That bypasses
    GlDevice.close(), which is the semantic command-source boundary that seals
    the trace footer. Request a normal window close first and retain the hard
    termination path only as a bounded failure fallback.
    """
    if process.poll() is not None:
        return
    if os.name == "nt":
        command = ("$p=Get-Process -Id " + str(process.pid)
                   + " -ErrorAction SilentlyContinue; "
                   + "if($null -ne $p){$null=$p.CloseMainWindow()}" )
        subprocess.run(["powershell", "-NoProfile", "-NonInteractive", "-Command", command],
                       capture_output=True, text=True, encoding="utf-8", errors="replace",
                       check=False, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    try:
        process.wait(timeout=15.0)
    except subprocess.TimeoutExpired:
        process.terminate()
        try:
            process.wait(timeout=8.0)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait(timeout=8.0)


def raw_command_output(completed: subprocess.CompletedProcess[str] | None) -> list[str]:
    if completed is None:
        return ["unavailable"]
    return [f"exitCode={completed.returncode}", "stdout:", completed.stdout or "<empty>", "stderr:", completed.stderr or "<empty>"]


def command_output(completed: subprocess.CompletedProcess[str]) -> str:
    return (completed.stdout or "") + "\n" + (completed.stderr or "")


def remove_managed_world(path: Path) -> None:
    if path.exists() and path.name.startswith(SMOKE_WORLD_ID_PREFIX):
        shutil.rmtree(path, ignore_errors=True)


def smoke_heap_bytes(value: str) -> int:
    match = re.fullmatch(r"([1-9][0-9]*)([kKmMgG]?)", value.strip())
    if match is None:
        fail("--max-heap must be a positive JVM size with optional K, M, or G suffix")
    multiplier = {"": 1, "k": 1024, "m": 1024 ** 2, "g": 1024 ** 3}[match.group(2).lower()]
    return int(match.group(1)) * multiplier


def positive_int(value: str, option: str) -> int:
    try:
        parsed = int(value)
    except ValueError:
        fail(f"{option} must be a positive integer: {value}")
    if parsed <= 0:
        fail(f"{option} must be a positive integer: {value}")
    return parsed


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def quote_for_display(part: str) -> str:
    return '"' + part.replace('"', '\\"') + '"' if not part or any(char.isspace() for char in part) else part


def force_utf8_stdio() -> None:
    for stream in (sys.stdout, sys.stderr):
        reconfigure = getattr(stream, "reconfigure", None)
        if reconfigure is not None:
            reconfigure(encoding="utf-8", errors="replace")


def fail(message: str) -> None:
    raise SystemExit(message)


if __name__ == "__main__":
    raise SystemExit(main())

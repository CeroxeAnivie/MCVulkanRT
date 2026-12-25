"""Stage a hidden water or glass replay from a prepared acceptance candidate."""

import hashlib
import json
from pathlib import Path
import shutil
import tempfile
from zipfile import ZipFile

from capture_artifacts import read_json


RUNTIME_MEMBER = "META-INF/native/windows-x86_64/rtxpt-runtime.zip"
RTXPT_JAR_PREFIX = "META-INF/jars/renderer-rtxpt-adapter-"
STAGED_MOD_PREFIX = "-Dfabric.addMods="
# TerrainRenderer passes <game>/mcvulkanrt to the bridge, even with a runtime bin override.
PIPELINE_LIBRARY = Path("mcvulkanrt/D3D12PipelineCache/pipeline-library.bin")
PIPELINE_LIBRARY_FORMAT = b"RTR-D3D12-PIPELINE-LIBRARY-1"
# Matches the bridge's persisted D3D12 pipeline-library format limit.
PIPELINE_LIBRARY_MAX_BYTES = 64 * 1024 * 1024
DIAGNOSTIC_FLAGS = (
    "-XX:StartFlightRecording", "-Dmcvulkanrt.nativeSlowFrame",
    "-Dmcvulkanrt.componentTiming", "-Dmcvulkanrt.frameTrace",
)


def staged_mod_argument(launch):
    arguments = [arg for arg in launch["vm"] if arg.startswith(STAGED_MOD_PREFIX)]
    if len(arguments) != 1:
        raise ValueError(f"Expected one staged mod argument ({STAGED_MOD_PREFIX}), got {len(arguments)}")
    return arguments[0]


def write_json(path, contents):
    path.write_text(json.dumps(contents, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest().upper()


def require_hash(path, expected):
    if sha256(path) != expected.upper():
        raise ValueError(f"SHA-256 mismatch: {path}")


def read_pipeline_library(path):
    if path.resolve() != path:
        raise ValueError(f"Original candidate PSO cache must be inside its private game directory: {path}")
    try:
        with path.open("rb") as stream:
            contents = stream.read(PIPELINE_LIBRARY_MAX_BYTES + 1)
    except FileNotFoundError as error:
        raise ValueError(f"Original candidate PSO cache is missing: {path}") from error

    fields = contents.split(b"\n", 4)
    if len(contents) <= PIPELINE_LIBRARY_MAX_BYTES and len(fields) == 5:
        version, adapter, size, digest, blob = fields
        adapter_ids = adapter.split(b" ")
        if (version == PIPELINE_LIBRARY_FORMAT and len(adapter_ids) == 4
                and all(part.isdigit() for part in adapter_ids)
                and 0 < len(blob) <= PIPELINE_LIBRARY_MAX_BYTES - 256
                and size == str(len(blob)).encode("ascii")
                and digest == hashlib.sha256(blob).hexdigest().encode("ascii")):
            return contents
    raise ValueError(f"Original candidate PSO cache has an invalid header, length or checksum: {path}")


def renderer_member(mod):
    # Acceptance stages Gradle's jar output, whose nested providers may not be listed in Fabric metadata yet.
    members = [name for name in mod.namelist() if name.startswith(RTXPT_JAR_PREFIX) and name.endswith(".jar")]
    if len(members) != 1:
        raise ValueError(f"Expected one embedded RTXPT provider in {mod.filename}, got {len(members)}")
    return members[0]


def runtime_from_jar(jar, runtime):
    with tempfile.TemporaryFile() as nested, tempfile.TemporaryFile() as payload:
        with ZipFile(jar) as mod:
            with mod.open(renderer_member(mod)) as entry:
                shutil.copyfileobj(entry, nested)
        with ZipFile(nested) as provider, provider.open(RUNTIME_MEMBER) as entry:
            shutil.copyfileobj(entry, payload)
        with ZipFile(payload) as package:
            package.extractall(runtime)


def prepare_replay(source, save, output, visual):
    manifest = read_json(source / "suite.json")
    fixture = read_json(source / "water-fixture.json")
    launch = read_json(source / "launch.json")
    if (manifest["suite"] != "WaterSweep" or manifest["windowVisible"]
            or fixture["vanillaWater"] or fixture["skipOpticalDiffuse"]
            or fixture["staticOccluders"]):
        raise ValueError("An unmodified, hidden effect-water candidate is required")
    jar_flag = staged_mod_argument(launch)
    jar = Path(jar_flag.partition("=")[2])
    if jar.parent.resolve() != source / "artifacts":
        raise ValueError("Candidate must use its staged mod JAR")
    require_hash(jar, fixture["modJarSha256"])
    require_hash(save / "level.dat", fixture["levelDatSha256"])

    source_game = Path(launch["directory"]).resolve()
    if source_game != source / "game" or source_game != Path(manifest["runDirectory"]).resolve():
        raise ValueError("Candidate launch and suite must point to its isolated game directory")
    source_library = source_game / PIPELINE_LIBRARY
    library_contents = read_pipeline_library(source_library)

    output.mkdir()
    runtime = output / "runtime"
    runtime_from_jar(jar, runtime)
    bin_dir = runtime / "bin"
    host = Path(launch["host"]).resolve(strict=True)
    require_hash(host, fixture["jvmHostSha256"])
    require_hash(bin_dir / "rtrenderer_rtxpt.dll", fixture["rtxptDllSha256"])
    for stage in ("Deposit", "Resolve"):
        require_hash(bin_dir / "AdapterShaders/app/ProcessingPasses" / f"RtrNativeFlux{stage}.bin",
                     fixture[f"flux{stage}ShaderSha256"])
    game, reports, mods = output / "game", output / "benchmark", output / "mods"
    reports.mkdir()
    mods.mkdir()
    shutil.copytree(save, game / "saves" / "water-sweep", ignore=shutil.ignore_patterns("session.lock"))
    replay_library = game / PIPELINE_LIBRARY
    replay_library.parent.mkdir(parents=True)
    replay_library.write_bytes(library_contents)

    descriptor = output / "launch.json"
    manifest.update(descriptor=str(descriptor), directory=str(output), runDirectory=str(game),
                    reports=str(reports), releaseFile=str(output / "inspection-finished"))
    manifest["psoCache"] = {
        "source": str(source_library),
        "file": str(replay_library),
        "sha256": hashlib.sha256(library_contents).hexdigest(),
    }
    manifest.pop("gradleArguments", None)
    replaced = ("-Dmcvulkanrt.benchmarkOutput=", "-Dfabric.modsFolder=", "-Dtop.ceroxe.rt.rtxpt.runtime=")
    flags = [arg for arg in launch["vm"] if not arg.startswith(DIAGNOSTIC_FLAGS + replaced)]
    flags += [f"-Dmcvulkanrt.benchmarkOutput={reports}", f"-Dfabric.modsFolder={mods}",
              f"-Dtop.ceroxe.rt.rtxpt.runtime={bin_dir}"]
    if visual:
        flags = [arg for arg in flags if not arg.startswith(("-Dmcvulkanrt.waterSweepRoute=",
                 "-Dmcvulkanrt.waterSweepTiming=", "-Dmcvulkanrt.waterSweepSteadyTimingCycles="))]
        fixture.update(route=visual, timingOnly=False)
        if visual == "glass":
            flags.append("-Dmcvulkanrt.glassSweepSave=water-sweep")
            manifest["suite"] = "LightingCorrectness"
        else:
            # Paired camera routes need identical wave time, independent of render latency.
            flags = [arg for arg in flags if not arg.startswith("-Dmcvulkanrt.waterSweepMotion=")]
            flags.extend((f"-Dmcvulkanrt.waterSweepRoute={visual}", "-Dmcvulkanrt.waterSweepMotion=combined"))
            fixture["motion"] = "combined"
    launch.update(host=str(host), hostSha256=sha256(host).lower(), directory=str(game), vm=flags)
    write_json(output / "suite.json", manifest)
    write_json(output / "water-fixture.json", fixture)
    write_json(descriptor, launch)
    return descriptor

from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
from dataclasses import dataclass
from pathlib import Path
from typing import Sequence


DEFAULT_VERSION_DIR = Path(
    r"D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST"
)
DEFAULT_JFR_PATTERN = "mcvulkanrt-smoke-*.jfr"
ANALYZERS = {
    "summary": "AnalyzeSmokeJfr.java",
    "sections": "AnalyzeSectionLifecycleJfr.java",
}


@dataclass(frozen=True)
class ExtractionRequest:
    jfr: Path
    log: Path | None
    modes: tuple[str, ...]
    java: Path
    top: int
    zone: str | None
    active_start: str | None
    cache_dir: Path
    refresh: bool


def parse_args(arguments: Sequence[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description=(
            "Stream a large MCVulkanRT JFR through the repository's JDK analyzers "
            "and cache the compact report."
        )
    )
    parser.add_argument("--jfr", type=Path, help="JFR recording; defaults to the newest smoke JFR.")
    parser.add_argument("--log", type=Path, help="Minecraft log paired with the recording.")
    parser.add_argument(
        "--version-dir",
        type=Path,
        default=DEFAULT_VERSION_DIR,
        help="Minecraft version directory used to find logs/latest.log.",
    )
    parser.add_argument(
        "--mode",
        choices=("summary", "sections", "all"),
        default="all",
        help="Compact report to extract.",
    )
    parser.add_argument("--top", type=int, default=20, help="Top rows in the summary report (1..200).")
    parser.add_argument("--zone", help="Time zone used to align log time with JFR time.")
    parser.add_argument("--active-start", help="ISO-8601 RT ACTIVE boundary; bypasses log lookup.")
    parser.add_argument("--java", type=Path, help="Java launcher; defaults to JAVA_HOME/bin/java or PATH.")
    parser.add_argument(
        "--cache-dir",
        type=Path,
        default=Path(tempfile.gettempdir()) / "mcvulkanrt-jfr-extract",
        help="Directory for compact cached reports.",
    )
    parser.add_argument("--output", type=Path, help="Write the combined report atomically to this file.")
    parser.add_argument("--refresh", action="store_true", help="Ignore a matching cached report.")
    parser.add_argument("--print-path", action="store_true", help="Print the cached report path to stderr.")
    return parser.parse_args(arguments)


def newest_file(directory: Path, pattern: str) -> Path:
    candidates = [path for path in directory.glob(pattern) if path.is_file()]
    if not candidates:
        raise FileNotFoundError(f"no files matching {pattern!r} under {directory}")
    return max(candidates, key=lambda path: (path.stat().st_mtime_ns, path.name))


def resolve_java(explicit: Path | None) -> Path:
    if explicit is not None:
        candidate = explicit
    else:
        java_home = os.environ.get("JAVA_HOME")
        if java_home:
            candidate = Path(java_home) / "bin" / ("java.exe" if os.name == "nt" else "java")
        else:
            resolved = shutil.which("java")
            if resolved is None:
                raise FileNotFoundError("java is unavailable; set JAVA_HOME or pass --java")
            candidate = Path(resolved)
    candidate = candidate.expanduser().resolve()
    if not candidate.is_file():
        raise FileNotFoundError(f"java launcher is not a file: {candidate}")
    return candidate


def resolve_request(args: argparse.Namespace) -> ExtractionRequest:
    jfr = (args.jfr or newest_file(Path(tempfile.gettempdir()), DEFAULT_JFR_PATTERN)).expanduser().resolve()
    if not jfr.is_file():
        raise FileNotFoundError(f"JFR recording is not a file: {jfr}")
    if args.top < 1 or args.top > 200:
        raise ValueError("--top must be within 1..200")
    modes = tuple(ANALYZERS) if args.mode == "all" else (args.mode,)
    log = args.log
    if "summary" in modes and args.active_start is None:
        log = log or args.version_dir / "logs" / "latest.log"
        log = log.expanduser().resolve()
        if not log.is_file():
            raise FileNotFoundError(
                f"summary mode requires a log or --active-start; log is not a file: {log}"
            )
    elif log is not None:
        log = log.expanduser().resolve()
        if not log.is_file():
            raise FileNotFoundError(f"log is not a file: {log}")
    return ExtractionRequest(
        jfr=jfr,
        log=log,
        modes=modes,
        java=resolve_java(args.java),
        top=args.top,
        zone=args.zone,
        active_start=args.active_start,
        cache_dir=args.cache_dir.expanduser().resolve(),
        refresh=args.refresh,
    )


def file_identity(path: Path) -> dict[str, int | str]:
    stat = path.stat()
    return {
        "path": str(path),
        "size": stat.st_size,
        "mtimeNs": stat.st_mtime_ns,
    }


def cache_key(request: ExtractionRequest, tools_dir: Path) -> str:
    payload = {
        "format": 1,
        "jfr": file_identity(request.jfr),
        "log": file_identity(request.log) if request.log is not None else None,
        "modes": request.modes,
        "top": request.top,
        "zone": request.zone,
        "activeStart": request.active_start,
        "analyzers": [file_identity(tools_dir / ANALYZERS[mode]) for mode in request.modes],
    }
    encoded = json.dumps(payload, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode("utf-8")
    return hashlib.sha256(encoded).hexdigest()[:20]


def analyzer_command(request: ExtractionRequest, tools_dir: Path, mode: str) -> list[str]:
    command = [str(request.java), str(tools_dir / ANALYZERS[mode])]
    if mode == "sections":
        return [*command, str(request.jfr)]
    command.extend(("--jfr", str(request.jfr), "--top", str(request.top)))
    if request.active_start is not None:
        command.extend(("--active-start", request.active_start))
    else:
        assert request.log is not None
        command.extend(("--log", str(request.log)))
    if request.zone:
        command.extend(("--zone", request.zone))
    return command


def run_analyzer(command: Sequence[str], cwd: Path) -> str:
    completed = subprocess.run(
        command,
        cwd=cwd,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=False,
    )
    if completed.returncode != 0:
        detail = completed.stderr.strip() or completed.stdout.strip() or "no diagnostic output"
        raise RuntimeError(f"JFR analyzer exited with {completed.returncode}: {detail}")
    return completed.stdout.rstrip()


def atomic_write(path: Path, content: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(f".{path.name}.{os.getpid()}.tmp")
    try:
        temporary.write_text(content, encoding="utf-8", newline="\n")
        temporary.replace(path)
    finally:
        temporary.unlink(missing_ok=True)


def extract(request: ExtractionRequest, tools_dir: Path) -> tuple[Path, str, bool]:
    key = cache_key(request, tools_dir)
    report_path = request.cache_dir / f"{request.jfr.stem}-{key}.txt"
    if report_path.is_file() and not request.refresh:
        return report_path, report_path.read_text(encoding="utf-8"), True

    reports: list[str] = []
    for mode in request.modes:
        body = run_analyzer(analyzer_command(request, tools_dir, mode), tools_dir.parent)
        reports.append(f"=== {mode} ===\n{body}")
    report = "\n\n".join(reports) + "\n"
    atomic_write(report_path, report)
    return report_path, report, False


def main(arguments: Sequence[str] | None = None) -> int:
    try:
        args = parse_args(arguments)
        request = resolve_request(args)
        tools_dir = Path(__file__).resolve().parent
        report_path, report, cache_hit = extract(request, tools_dir)
        if args.output is not None:
            atomic_write(args.output.expanduser().resolve(), report)
        sys.stdout.write(report)
        if args.print_path:
            state = "cache-hit" if cache_hit else "generated"
            print(f"[{state}] {report_path}", file=sys.stderr)
        return 0
    except (FileNotFoundError, OSError, RuntimeError, ValueError) as failure:
        print(f"extract_jfr: {failure}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())

"""Shared UTF-8, subprocess and fixture utilities for project scripts."""
import argparse
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

TOOLS = Path(__file__).resolve().parent
REPO = TOOLS.parent


def configure_utf8():
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, 'reconfigure'):
            stream.reconfigure(encoding='utf-8', errors='backslashreplace')
    os.environ['PYTHONUTF8'] = '1'
    os.environ['PYTHONIOENCODING'] = 'utf-8'


def cli(main):
    configure_utf8()
    try:
        raise SystemExit(main())
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError) as exc:
        print(f'Error: {exc}', file=sys.stderr)
        raise SystemExit(1) from None


def read_json(path):
    return json.loads(Path(path).read_text(encoding='utf-8-sig'))


def write_json(path, payload):
    target = Path(path)
    target.parent.mkdir(parents=True, exist_ok=True)
    temporary = target.with_name(target.name + '.tmp')
    temporary.write_text(json.dumps(payload, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    temporary.replace(target)


def stamp():
    return datetime.now(timezone.utc).strftime('%Y%m%d-%H%M%S-%f')[:-3]


def bounded(convert, minimum, maximum):
    def parse(value):
        number = convert(value)
        if not minimum <= number <= maximum:
            raise argparse.ArgumentTypeError(f'expected {minimum}..{maximum}, got {value}')
        return number
    return parse


def tool_command(script, *args):
    return [sys.executable, '-X', 'utf8', str(TOOLS / script), *map(str, args)]


def run_tool(script, *args, **kwargs):
    return subprocess.run(tool_command(script, *args), check=True, **kwargs)


def copy_fixture(source, target, *, exclude_lock=True, exclude_entities=False):
    args = ['robocopy.exe', str(source), str(target), '/E', '/XJ', '/R:0', '/W:0',
            '/NFL', '/NDL', '/NJH', '/NJS', '/NP']
    if exclude_lock:
        args.extend(('/XF', 'session.lock'))
    if exclude_entities:
        args.extend(('/XD', 'entities'))
    result = subprocess.run(args, stdout=subprocess.DEVNULL)
    if result.returncode >= 8:
        raise RuntimeError(f'Could not copy {source} to {target} (robocopy {result.returncode})')


def private_game(source, target):
    source = Path(source)
    target.mkdir(parents=True)
    for part in ('saves', 'mcvulkanrt/D3D12PipelineCache'):
        copy_fixture(source / part, target / part)
    shutil.copy2(source / 'options.txt', target)


def bounded_client(descriptor, log, timeout):
    run_tool('invoke_bounded_build.py', '--background-desktop', '--timeout-seconds', timeout,
             '--file-path', sys.executable, '--argument-list',
             *tool_command('invoke_prepared_rtxpt_client.py', '--descriptor', descriptor, '--log-path', log)[1:])

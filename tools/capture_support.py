"""Shared file, process, and CLI handling for the capture entry points."""

import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys

from script_support import REPO, TOOLS, configure_utf8, read_json, write_json


def bounded_int(minimum, maximum):
    def parse(value):
        number = int(value)
        if not minimum <= number <= maximum:
            raise argparse.ArgumentTypeError(f'expected {minimum}..{maximum}, got {number}')
        return number
    return parse



def executable(name):
    path = shutil.which(name)
    if path is None:
        raise RuntimeError(f'{name} not found on PATH.')
    return path


def vtune_executable(requested):
    path = requested or shutil.which('vtune.exe')
    if not path:
        raise RuntimeError('Pass --vtune-executable or add vtune.exe to PATH.')
    if not Path(path).is_file():
        raise RuntimeError(f'VTune not found: {path}')
    return str(Path(path).resolve())


def python_command(script, *args):
    return [sys.executable, '-u', TOOLS / script, *args]


def spawn(command, *, stdout=None, stderr=None, hidden=True, **kwargs):
    from contextlib import ExitStack

    if hidden and os.name == 'nt':
        startup = subprocess.STARTUPINFO(dwFlags=subprocess.STARTF_USESHOWWINDOW, wShowWindow=subprocess.SW_HIDE)
        kwargs.update(startupinfo=startup, creationflags=subprocess.CREATE_NO_WINDOW)
    with ExitStack() as files:
        out = files.enter_context(stdout.open('wb')) if stdout else None
        if stderr is None:
            err = None
        elif stderr == stdout:
            err = subprocess.STDOUT
        else:
            err = files.enter_context(stderr.open('wb'))
        return subprocess.Popen(command, stdout=out, stderr=err, **kwargs)


def stop_process(process, *, tree=False):
    if process is None or process.poll() is not None:
        return
    children = []
    if tree:
        import psutil
        try:
            children = psutil.Process(process.pid).children(recursive=True)
        except psutil.NoSuchProcess:
            pass
    process.kill()
    failures = []
    for child in reversed(children):
        try:
            child.kill()
        except psutil.NoSuchProcess:
            pass
        except psutil.AccessDenied as exc:
            failures.append(str(exc))
    process.wait(timeout=5)
    if failures:
        raise RuntimeError('Could not terminate capture descendants: ' + ', '.join(failures))


def wait_for(process, timeout):
    try:
        process.wait(timeout=timeout)
        return True
    except subprocess.TimeoutExpired:
        return False


def warning(message):
    print(f'WARNING: {message}', file=sys.stderr, flush=True)


def run_cli(main):
    configure_utf8()
    try:
        main()
    except (OSError, ValueError, KeyError, RuntimeError, subprocess.SubprocessError) as exc:
        print(f'ERROR: {exc}', file=sys.stderr)
        raise SystemExit(1) from None

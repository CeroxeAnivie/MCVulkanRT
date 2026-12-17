"""Build and run the standalone D3D12/OpenGL probe from an x64 MSVC prompt."""
import argparse
import ctypes
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

from script_support import TOOLS, cli


def hidden(command, cwd, seconds, encoding):
    flags = subprocess.CREATE_NO_WINDOW
    with subprocess.Popen(command, cwd=cwd, creationflags=flags, stdout=subprocess.PIPE,
                          stderr=subprocess.PIPE) as process:
        timed_out = False
        try:
            stdout, stderr = process.communicate(timeout=seconds)
        except subprocess.TimeoutExpired:
            timed_out = True
            subprocess.run(['taskkill.exe', '/PID', str(process.pid), '/T', '/F'], timeout=10,
                           creationflags=flags, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            process.kill()
            stdout, stderr = process.communicate(timeout=10)
    if stdout:
        print('\n'.join(stdout.decode(encoding, errors='replace').rstrip().splitlines()))
    if stderr:
        print('\n'.join(stderr.decode(encoding, errors='replace').rstrip().splitlines()), file=sys.stderr)
    if timed_out:
        raise RuntimeError(f'Process timed out after {seconds} seconds: {command[0]}')
    if process.returncode:
        raise RuntimeError(f'Process failed ({process.returncode}): {command[0]}')


def main():
    argparse.ArgumentParser(description=__doc__).parse_args()
    compiler = shutil.which('cl.exe')
    sdk = next((Path(folder) for folder in os.getenv('INCLUDE', '').split(';')
                if folder and (Path(folder) / 'd3d12.h').is_file()), None)
    if not compiler or not sdk:
        raise RuntimeError('Start in an x64 MSVC developer environment with Windows SDK headers.')
    with tempfile.TemporaryDirectory(prefix='mc-gl-future-fence-') as temp:
        exe = Path(temp) / 'probe.exe'
        hidden([compiler, '/nologo', '/std:c++20', '/O2', '/EHsc', '/utf-8', '/W4',
                f'/I{sdk.parent / "winrt"}', TOOLS / 'D3D12GlFutureFence.cpp', f'/Fe:{exe}',
                '/link', '/MACHINE:X64', 'd3d12.lib', 'dxgi.lib', 'opengl32.lib', 'gdi32.lib', 'user32.lib'],
               temp, 90, f'cp{ctypes.windll.kernel32.GetACP()}')
        hidden([exe], temp, 60, 'utf-8')


if __name__ == '__main__':
    cli(main)

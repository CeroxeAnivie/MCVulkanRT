"""Build the Windows frame-delivery bridge against the packaged Streamline runtime."""
import argparse
import ctypes as ct
from ctypes import wintypes as wt
import os
from pathlib import Path
import re
import shutil
import subprocess
from script_support import cli


def dll_version(path):
    api = ct.WinDLL('version', use_last_error=True)
    api.GetFileVersionInfoSizeW.argtypes = (wt.LPCWSTR, ct.POINTER(wt.DWORD))
    api.GetFileVersionInfoW.argtypes = (wt.LPCWSTR, wt.DWORD, wt.DWORD, wt.LPVOID)
    api.VerQueryValueW.argtypes = (wt.LPCVOID, wt.LPCWSTR, ct.POINTER(ct.c_void_p), ct.POINTER(wt.UINT))
    size = api.GetFileVersionInfoSizeW(str(path), None)
    if not size:
        raise ct.WinError(ct.get_last_error())
    buf = ct.create_string_buffer(size)
    addr, length = ct.c_void_p(), wt.UINT()
    if not api.GetFileVersionInfoW(str(path), 0, size, buf) or not api.VerQueryValueW(buf, '\\', ct.byref(addr), ct.byref(length)):
        raise ct.WinError(ct.get_last_error())
    if length.value < 52:
        raise ValueError(f'Invalid fixed file info: {path}')
    signature, _, ms, ls = ct.cast(addr, ct.POINTER(wt.DWORD))[:4]
    if signature != 0xFEEF04BD:
        raise ValueError(f'Invalid file version signature: {path}')
    return ms >> 16, ms & 65535, ls >> 16


def msvc_environment():
    vswhere = Path(os.environ['ProgramFiles(x86)']) / 'Microsoft Visual Studio/Installer/vswhere.exe'
    location = subprocess.check_output([vswhere, '-latest', '-products', '*', '-requires',
        'Microsoft.VisualStudio.Component.VC.Tools.x86.x64', '-property', 'installationPath', '-utf8'], encoding='utf-8-sig').strip()
    vcvars = Path(location) / 'VC/Auxiliary/Build/vcvars64.bat'
    if not location or not vcvars.is_file():
        raise RuntimeError('Install Visual Studio x64 C++ build tools and the Windows SDK.')
    # vcvars64 is Microsoft's batch entry point. Import its environment; run cl without a shell.
    environment = dict(os.environ, MCVRT_VCVARS=str(vcvars))
    command = 'cmd.exe /d /u /c call "%MCVRT_VCVARS%" >nul && set'
    data = subprocess.check_output(command, executable=os.environ['COMSPEC'], env=environment).decode('utf-16-le')
    return dict(line.split('=', 1) for line in data.splitlines() if '=' in line and not line.startswith('='))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--sdk-root', type=Path, default=os.environ.get('STREAMLINE_SDK_ROOT') or None,
                        help='Streamline SDK root (default: STREAMLINE_SDK_ROOT)')
    for name in ('java-home', 'output', 'interposer'):
        parser.add_argument('--' + name, type=Path, required=True)
    args = parser.parse_args()
    if args.sdk_root is None:
        parser.error('Pass --sdk-root or set STREAMLINE_SDK_ROOT to the Streamline SDK root')
    sdk, java, out, dll = (p.resolve() for p in (args.sdk_root, args.java_home, args.output, args.interposer))
    header = sdk / 'include/sl_version.h'
    for path in (header, sdk / 'license.txt', java / 'include/jni.h', dll):
        if not path.is_file():
            raise FileNotFoundError(path)
    definitions = dict(re.findall(r'^#define SL_VERSION_(MAJOR|MINOR|PATCH)\s+(\d+)', header.read_text(encoding='utf-8-sig'), re.M))
    version = tuple(int(definitions[p]) for p in ('MAJOR','MINOR','PATCH'))
    runtime = dll_version(dll)
    if version != runtime:
        raise ValueError(f'Streamline headers {version} do not match runtime {runtime}')
    env = msvc_environment()
    search = next(v for k,v in env.items() if k.upper() == 'PATH')
    compiler = shutil.which('cl.exe', path=search)
    if not compiler:
        raise RuntimeError('vcvars64 did not provide cl.exe')
    out.parent.mkdir(exist_ok=True, parents=True)
    completed = subprocess.run([compiler, '/nologo', '/LD', '/O2', '/MT', '/EHsc', '/std:c++20', '/utf-8',
        f'/I{sdk / "include"}', f'/I{java / "include"}', f'/I{java / "include/win32"}',
        Path(__file__).with_name('FrameDeliveryProbe.cpp').resolve(), '/link', f'/OUT:{out}',
        'd3d12.lib', 'dxgi.lib', 'dxguid.lib', 'opengl32.lib', 'user32.lib'], cwd=out.parent, env=env,
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    # /utf-8 controls source and execution character sets, not linker diagnostics.
    try:
        message = completed.stdout.decode('utf-8')
    except UnicodeDecodeError:
        message = completed.stdout.decode(f'cp{ct.windll.kernel32.GetACP()}', errors='backslashreplace')
    import sys
    sys.stdout.buffer.write(message.encode('utf-8'))
    sys.stdout.buffer.flush()
    completed.check_returncode()


if __name__ == '__main__':
    cli(main)

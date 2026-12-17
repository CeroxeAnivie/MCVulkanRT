"""Windows process discovery and graceful close for game capture."""

import ctypes
from ctypes import wintypes
from pathlib import Path

import psutil


def process_paths(name=None, parent_pid=None):
    for process in psutil.process_iter(['name', 'ppid', 'exe']):
        info = process.info
        if name is not None and (info['name'] or '').casefold() != name.casefold():
            continue
        if parent_pid is not None and info['ppid'] != parent_pid:
            continue
        if info['exe']:
            yield process, Path(info['exe'])


def target_host(pid, host):
    try:
        process = psutil.Process(pid)
        if Path(process.exe()).resolve() == Path(host).resolve():
            return process
    except (psutil.NoSuchProcess, psutil.AccessDenied):
        pass
    return None


def main_window(pid):
    user32 = ctypes.WinDLL('user32', use_last_error=True)
    hwnd_type = wintypes.HWND
    callback_type = ctypes.WINFUNCTYPE(wintypes.BOOL, hwnd_type, wintypes.LPARAM)
    user32.EnumWindows.argtypes = (callback_type, wintypes.LPARAM)
    user32.GetWindowThreadProcessId.argtypes = (hwnd_type, ctypes.POINTER(wintypes.DWORD))
    user32.IsWindowVisible.argtypes = (hwnd_type,)
    user32.GetWindow.argtypes = (hwnd_type, wintypes.UINT)
    user32.GetWindow.restype = hwnd_type
    windows = []

    @callback_type
    def visit(hwnd, _):
        owner_pid = wintypes.DWORD()
        user32.GetWindowThreadProcessId(hwnd, ctypes.byref(owner_pid))
        if owner_pid.value == pid and user32.IsWindowVisible(hwnd) and not user32.GetWindow(hwnd, 4):  # GW_OWNER
            windows.append(hwnd)
            return False
        return True

    user32.EnumWindows(visit, 0)
    return next(iter(windows), None)


def close_main_window(pid):
    hwnd = main_window(pid)
    if hwnd:
        user32 = ctypes.WinDLL('user32', use_last_error=True)
        user32.PostMessageW.argtypes = (wintypes.HWND, wintypes.UINT, wintypes.WPARAM, wintypes.LPARAM)
        if not user32.PostMessageW(hwnd, 0x0010, 0, 0):  # WM_CLOSE
            raise ctypes.WinError(ctypes.get_last_error())


def require_elevated_vtune():
    # A directly launched collector inherits this process token. Do not begin
    # a recording from a non-elevated shell; offline analysis does not need it.
    if not ctypes.windll.shell32.IsUserAnAdmin():
        raise RuntimeError('VTune capture requires an elevated terminal.')

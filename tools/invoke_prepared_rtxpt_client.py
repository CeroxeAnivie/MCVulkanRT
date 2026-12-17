"""Validate and launch the exact Loom-prepared native client."""

import argparse
import codecs
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from zipfile import BadZipFile, ZipFile

from acceptance_preparation import read_json, write_json
from invoke_bounded_build import full_path
from script_support import configure_utf8

MOD_PREFIX = '-Dfabric.addMods='
VISIBLE_FLAG = '-Dmcvulkanrt.visibleAcceptance=true'
DIAGNOSTIC_OPTION = re.compile(
    r'^(-XX:StartFlightRecording(?:=|$)|-agent(?:path|lib):.*(?:profiler|jprofilerti|vtune)|'
    r'-Dmcvulkanrt\.(?:manualAcceptanceOnly|nativeSlowFrame\w*|nativeSampleStride|componentTiming\w*|'
    r'frameTrace\w*|cacheAudit)(?:=|$))', re.IGNORECASE)
INHERITED_PROFILER = re.compile(
    r'(?:^|\s|")(-XX:StartFlightRecording|-agent(?:lib|path):\S*(?:profiler|jprofilerti|vtune)|'
    r'-Dmcvulkanrt\.(?:componentTiming|frameTrace|nativeSlowFrames|cacheAudit)=true)', re.IGNORECASE)


def sha256(path):
    with Path(path).open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def matching_options(flags, prefix):
    return [flag.removeprefix(prefix) for flag in flags if flag.startswith(prefix)]


def validate_launch(launch, unprofiled_manual):
    if launch.get('schema') != 1:
        raise ValueError('Unsupported prepared launch schema')
    if not all(launch.get(key) and Path(launch[key]).is_file() for key in ('host', 'jvm')):
        raise ValueError('A prepared native launch input is missing')
    if sha256(launch['host']) != str(launch.get('hostSha256', '')).lower():
        raise ValueError('The prepared native host changed after runtime verification')
    if not launch.get('main') or not launch.get('directory') or not Path(launch['directory']).is_dir():
        raise ValueError('Incomplete prepared launch')
    vm, program, classpath = (launch.get(key, []) for key in ('vm', 'program', 'classpath'))
    if any(not isinstance(args, list) or not all(isinstance(arg, str) for arg in args)
           for args in (vm, program, classpath)) or len(vm) > 4096 or len(program) > 4096 or not classpath:
        raise ValueError('Invalid prepared argument count or type')
    if any(not path or not Path(path).exists() for path in classpath):
        raise ValueError('A prepared classpath entry is missing')
    if launch['main'].casefold() == 'net.fabricmc.devlaunchinjector.main':
        mods = matching_options(vm, MOD_PREFIX)
        if len(mods) != 1:
            raise ValueError('Expected exactly one packaged MCVulkanRT candidate; prepare a fresh acceptance suite')
        mod_path = full_path(mods[0], launch['directory'])
        if not mod_path.is_file():
            raise ValueError(f'Prepared MCVulkanRT JAR is missing: {mod_path}. Prepare a fresh acceptance suite.')
        try:
            with ZipFile(mod_path) as archive:
                mod = json.loads(archive.read('fabric.mod.json').decode('utf-8-sig'))
            if mod.get('id') != 'mcvulkanrt':
                raise ValueError(f"Expected mod id mcvulkanrt, found '{mod.get('id')}'")
        except (KeyError, BadZipFile, ValueError, OSError) as exc:
            raise ValueError(f'Invalid prepared MCVulkanRT JAR: {mod_path}. {exc}') from exc
        configs = matching_options(vm, '-Dfabric.dli.config=')
        if len(configs) != 1:
            raise ValueError('The prepared client needs exactly one Fabric dev-launch config')
        config_path = full_path(configs[0], launch['directory'])
        if not config_path.is_file() or not config_path.read_text(encoding='utf-8-sig'):
            raise ValueError(f'The prepared Fabric dev-launch config is missing or empty: {config_path}')
    if unprofiled_manual:
        if VISIBLE_FLAG.casefold() not in {flag.casefold() for flag in vm}:
            raise ValueError('Manual mode requires a visible acceptance descriptor')
        vm = [flag for flag in vm if not DIAGNOSTIC_OPTION.search(flag)] + ['-Dmcvulkanrt.manualAcceptanceOnly=true']
    return vm, program


def launch_environment(launch, vm, program, unprofiled_manual):
    env = {key.upper(): value for key, value in os.environ.items() if not key.upper().startswith('RTR_JVM_')}
    for name, value in (launch.get('environmentOverrides') or {}).items():
        if value is None or value == '':
            env.pop(name.upper(), None)
        else:
            env[name.upper()] = str(value)
    if unprofiled_manual:
        for name in ('RTR_DIELECTRIC_PROBE', 'RTR_RTXPT_GPU_TIMING', 'RTR_RTXPT_GPU_PROFILE'):
            env.pop(name, None)
        for name in ('JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS'):
            if INHERITED_PROFILER.search(env.get(name, '')):
                raise ValueError(f'Manual acceptance cannot start with a profiler enabled by {name}. '
                                 'Remove the profiling option and retry.')
    env.update(RTR_JVM_DLL=launch['jvm'], RTR_JVM_CLASSPATH=os.pathsep.join(launch['classpath']),
               RTR_JVM_MAIN=launch['main'], RTR_JVM_OPTION_COUNT=str(len(vm)), RTR_JVM_ARG_COUNT=str(len(program)))
    env.update({f'RTR_JVM_OPTION_{index}': arg for index, arg in enumerate(vm)})
    env.update({f'RTR_JVM_ARG_{index}': arg for index, arg in enumerate(program)})
    return env


def invoke_prepared_client(descriptor, log_path, *, check_only=False, unprofiled_manual=False):
    descriptor, log_path = Path(descriptor), Path(log_path)
    launch = read_json(descriptor)
    vm, program = validate_launch(launch, unprofiled_manual)
    if check_only:
        return 0
    env = launch_environment(launch, vm, program, unprofiled_manual)
    owner_path = descriptor.with_name('native-launch-owner.json')
    owner_pid = os.getpid()
    started = datetime.now(timezone.utc).isoformat()
    write_json(owner_path, dict(processId=owner_pid, host=launch['host'], hostSha256=launch['hostSha256'],
                                startedUtc=started))
    # Stream both child channels into a single UTF-8 log. JVM/application output is
    # UTF-8; malformed native bytes are replaced rather than corrupting the log.
    with log_path.open('w', encoding='utf-8', newline='', buffering=1) as log:
        with subprocess.Popen([str(full_path(launch['host'], Path.cwd()))], cwd=launch['directory'],
                              env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT) as child:
            write_json(owner_path, dict(processId=owner_pid, hostProcessId=child.pid, host=launch['host'],
                                        hostSha256=launch['hostSha256'], startedUtc=started))
            decode = codecs.getincrementaldecoder('utf-8')(errors='replace')
            while chunk := child.stdout.read1(65536):
                log.write(decode.decode(chunk))
                log.flush()
            log.write(decode.decode(b'', final=True))
            return child.wait()


def main():
    configure_utf8()
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument('--descriptor', required=True)
    parser.add_argument('--log-path', required=True)
    parser.add_argument('--check-only', action='store_true')
    parser.add_argument('--unprofiled-manual', action='store_true')
    try:
        return invoke_prepared_client(**vars(parser.parse_args()))
    except (ValueError, OSError) as exc:
        print(f'Prepared RTXPT client: {exc}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    raise SystemExit(main())

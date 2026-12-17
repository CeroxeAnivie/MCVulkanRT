"""Prepare the native JUnit descriptor without starting the GPU client."""
import argparse
import os
from pathlib import Path

from script_support import REPO, cli, stamp, write_json


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output-directory', type=Path)
    parser.add_argument('--test-classes')
    parser.add_argument('--jvm-host', type=Path)
    parser.add_argument('--gradle-executable', type=Path, default=REPO / 'gradlew.bat')
    parser.add_argument('--init-script', type=Path)
    parser.add_argument('--plan-only', action='store_true')
    args = parser.parse_args()
    output = args.output_directory or Path(f'build/acceptance/native-tests-{stamp()}')
    output = (REPO / output).resolve()
    descriptor = output / 'launch.json'
    host = args.jvm_host or os.getenv('RTR_JVM_HOST')
    if not host and (local := os.getenv('LOCALAPPDATA')):
        host = max((Path(local) / 'RTRendererAPI/RTXPT').rglob('rtrenderer_jvm_host.exe'),
                   key=lambda path: path.stat().st_mtime, default=None)
    if not host or not Path(host).is_file():
        raise ValueError('Specify --jvm-host or RTR_JVM_HOST for the installed native JVM launcher')
    if not args.gradle_executable.is_file():
        raise ValueError(f'Gradle executable is missing: {args.gradle_executable}')
    gradle = ['--offline', '--no-daemon', '--no-parallel', '--max-workers=1', '--console=plain',
              'prepareNativeTests', f'-PacceptanceRunDirectory={REPO}',
              f'-PacceptanceLaunchDescriptor={descriptor}', f'-PacceptanceJvmHost={Path(host).resolve()}',
              f'-PnativeTestReports={output / "reports"}']
    if args.test_classes:
        gradle.append(f'-PnativeTestClasses={args.test_classes}')
    if args.init_script:
        gradle.extend(('-I', str((REPO / args.init_script).resolve())))
    plan = dict(schema=1, suite='NativeTests', descriptor=str(descriptor), directory=str(output),
                runDirectory=str(REPO), windowVisible=False, clientStarted=False, gradleArguments=gradle)
    if args.plan_only:
        import json
        print(json.dumps(plan, ensure_ascii=False, indent=2))
        return
    from acceptance_preparation import prepare_acceptance
    prepare_acceptance(plan, REPO, args.gradle_executable.resolve(), 10)
    print(f'NATIVE_TESTS_PREPARED gpuStarted=false descriptor={descriptor}')


if __name__ == '__main__':
    cli(main)

"""Run Gradle with the arguments from an acceptance preparation plan."""

import argparse
import json
import os
from pathlib import Path
import subprocess
import sys

from invoke_bounded_build import process_command
from script_support import configure_utf8


def run_gradle(executable, arguments_file):
    arguments = json.loads(Path(arguments_file).read_text(encoding='utf-8-sig'))
    if not isinstance(arguments, list) or not all(isinstance(arg, str) for arg in arguments):
        raise ValueError('The Gradle arguments file must contain a JSON array of strings')
    env = dict(os.environ)
    # Direct Gradle/JVM output (including that of a single-use daemon) to UTF-8.
    env['JAVA_TOOL_OPTIONS'] = (env.get('JAVA_TOOL_OPTIONS', '') +
                                ' -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8').strip()
    app, command = process_command(executable, arguments, env)
    return subprocess.call(command, executable=app, cwd=Path(executable).parent, env=env)


def main():
    configure_utf8()
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument('--executable', required=True)
    parser.add_argument('--arguments-file', required=True)
    args = parser.parse_args()
    try:
        return run_gradle(args.executable, args.arguments_file)
    except (OSError, ValueError) as exc:
        print(f'Acceptance Gradle: {exc}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    raise SystemExit(main())

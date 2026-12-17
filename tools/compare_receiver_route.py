"""Capture a receiver fixture in a private copy of its prepared game directory."""
import argparse
from pathlib import Path

from script_support import bounded_client, cli, private_game, read_json, write_json

ROUTE = '-Dmcvulkanrt.captureRoute='
REQUIRED = ('camera.json', '13-world-final.png', '13-world-final-depth.f32', '01a-direct-gain.f32')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--descriptor', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--append-route', default='')
    parser.add_argument('--timeout-seconds', default=700, type=int)
    args = parser.parse_args()
    launch = read_json(args.descriptor)
    routes = [option for option in launch['vm'] if option.startswith(ROUTE)]
    if len(routes) != 1 or '-Dmcvulkanrt.receiverFixture=true' not in launch['vm']:
        raise ValueError('Expected one prepared receiver fixture route')
    root = args.output.resolve()
    if root.exists():
        raise ValueError(f'Capture output already exists: {root}')
    route = routes[0][len(ROUTE):] + (f';{args.append_route}' if args.append_route else '')
    try:
        frames = [int(stop.split('|')[3]) for stop in route.split(';')]
        if not all(1 <= count <= 120 for count in frames):
            raise ValueError
    except (IndexError, ValueError):
        raise ValueError('Invalid stop frame count') from None
    game = root / 'game'
    private_game(launch['directory'], game)
    launch['directory'] = str(game)
    launch['vm'] = [option for option in launch['vm'] if option != routes[0]] + [ROUTE + route]
    descriptor, log = root / 'probe.json', root / 'client.log'
    write_json(descriptor, launch)
    bounded_client(descriptor, log, args.timeout_seconds)
    for index, count in enumerate(frames):
        stop = game / 'world-stages' / f'stop-{index}'
        for frame in range(count):
            folder = stop / f'frame-{frame}' if count > 1 else stop
            for name in REQUIRED:
                if not (folder / name).is_file():
                    raise RuntimeError(f'Missing {name} in {folder}')
    print(f'Receiver capture complete: {root}')


if __name__ == '__main__':
    cli(main)

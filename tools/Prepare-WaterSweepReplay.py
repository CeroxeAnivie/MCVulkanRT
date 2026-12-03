"""Prepare a fresh hidden replay with the staged candidate's saved PSO cache, without Gradle."""

import argparse
from pathlib import Path

from replay_preparation import prepare_replay


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, help="Prepared candidate's suite directory")
    parser.add_argument("save", type=Path, help="Unchanged 1122 fixture save")
    parser.add_argument("output", type=Path, help="Fresh output directory outside the game instance")
    parser.add_argument("--visual", choices=("ocean-floor", "ocean-top", "ocean-up", "glass"))
    args = parser.parse_args()
    try:
        print(prepare_replay(args.source.resolve(), args.save.resolve(), args.output.resolve(), args.visual))
    except (OSError, ValueError) as error:
        parser.exit(1, f"Replay preparation failed: {error}\n")


if __name__ == "__main__":
    main()

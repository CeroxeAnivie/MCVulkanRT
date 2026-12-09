"""Compare two (or three) same-pose 1440p captures of the demo ship; no game dependencies."""

import argparse
from pathlib import Path
from statistics import pstdev

from PIL import Image


# Normalised image rectangles for the fixed icefleet-day camera (FOV 70).
REGIONS = {
    "far cliff": (.015, .50, .095, .68),
    "distant snow": (.15, .67, .25, .77),
    "near ice": (.61, .87, .70, .95),
    "rigging": (.65, .07, .69, .23),
}


def measure(path):
    result = {}
    with Image.open(path) as image:
        if image.size != (2560, 1440):
            raise ValueError(f"{path}: expected 2560x1440, got {image.size}")
        for name, rect in REGIONS.items():
            box = tuple(int(v * image.size[i % 2]) for i, v in enumerate(rect))
            pixels = image.crop(box).convert("RGB").tobytes()
            y = sorted(.2126*r + .7152*g + .0722*b for r, g, b in zip(pixels[::3], pixels[1::3], pixels[2::3]))
            result[name] = pstdev(y), y[int(.90*(len(y)-1))] - y[int(.10*(len(y)-1))]
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    parser.add_argument("--reference", type=Path)
    args = parser.parse_args()
    captures = [(name, measure(path)) for name, path in vars(args).items() if path is not None]
    print("region | " + " | ".join(name + " (std, P90-P10)" for name, _ in captures))
    for region in REGIONS:
        print(region + " | " + " | ".join(f"{v[region][0]:.2f}, {v[region][1]:.2f}" for _, v in captures))


if __name__ == "__main__":
    main()

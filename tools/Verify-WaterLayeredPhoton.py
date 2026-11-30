"""Verify the primary water/air/glass path and summed branches of the layered pool fixture."""

import argparse
import math
import re
from pathlib import Path


def verify(log, phase):
    camera = re.search(r"stage=coordinates sequence=(\d+) revision=(\d+) .*?phase=" + re.escape(phase) + r" .*?signalPixelTopLeft=(\d+),(\d+)", log)
    if not camera:
        raise ValueError(f"missing MC camera for {phase}")
    seq, revision, x, y = camera.groups()
    prefix = rf"RTXPT_DIELECTRIC_PROBE sequence={seq} "
    header = re.search(prefix + rf"revision={revision} .*?x={x} y={y} count=(\d+) overflow=0", log)
    if not header:
        raise ValueError(f"missing matching native frame for {phase}")
    pattern = prefix + r"slot=(\d+) event=\d+ name=(\S+) i0=(\d+) i1=\d+ i2=\d+ f0=(\S+) f1=(\S+) f2=(\S+) f3=(\S+)"
    events = re.findall(pattern, log)
    if len(events) != int(header[1]):
        raise ValueError(f"incomplete photon for {phase}")
    power = (1.0,) * 3
    contributions = [0.0] * 3
    interfaces = []
    segment = None
    signal = None
    residual = 0.0
    for slot, (_, name, path, *fields) in enumerate(events):
        if int(events[slot][0]) != slot:
            raise ValueError(f"missing photon slot for {phase}")
        r, g, b, w = map(float, fields)
        if not all(math.isfinite(v) for v in (r, g, b, w)):
            raise ValueError(f"non-finite {name} for {phase}")
        rgb = (r, g, b)
        if name in ("terminal-contribution", "escape-contribution"):
            contributions = [a + c for a, c in zip(contributions, rgb)]
        elif name == "signal":
            signal = rgb
        elif path == "0":
            if name == "segment-transmittance":
                if segment is not None or not all(0 < c <= 1 for c in rgb) or w <= 0:
                    raise ValueError(f"invalid attenuation at slot {slot}")
                segment = rgb
            elif name == "segment-power":
                if segment is None:
                    raise ValueError(f"missing attenuation at slot {slot}")
                residual = max(residual, *(abs(a * t - c) for a, t, c in zip(power, segment, rgb)))
                power, segment = rgb, None
            elif name == "fresnel":
                interfaces.append((round(b, 3), round(w, 3)))
            elif name == "path-choice":
                power = rgb
    if interfaces != [(1.333, 1.0), (1.0, 1.52), (1.52, 1.0)] or segment is not None or signal is None:
        raise ValueError(f"incomplete layered transmission for {phase}: {interfaces}")
    residual = max(residual, *(abs(a - c) for a, c in zip(contributions, signal)))
    if residual > 1e-6:
        raise ValueError(f"{phase}: power conservation residual {residual:g}")
    return residual


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path)
    args = parser.parse_args()
    log = args.log.read_text(encoding="utf-8")
    peak = max(verify(log, f"pool-up-layered-{frame}") for frame in range(12, 17))
    print(f"5 layered photons verified; max segment/branch residual={peak:.3g}")

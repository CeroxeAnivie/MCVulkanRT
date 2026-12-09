"""Measure the left silhouette in WorldStageSweep's sealed local-light fixture."""
import argparse
import json
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw


def sample(image, xy):
    lo = np.floor(xy).astype(int)
    x, y = lo
    if np.any(lo < 0) or np.any(x + 1 >= image.shape[1]) or np.any(y + 1 >= image.shape[0]):
        raise ValueError("Shadow scan is outside the capture")
    u, v = xy - lo
    return ((1-u)*(1-v)*image[y, x] + u*(1-v)*image[y, x+1]
            + (1-u)*v*image[y+1, x] + u*v*image[y+1, x+1])


def monotone(samples):
    # Pool adjacent violations, without smoothing across a monotone edge.
    blocks = []
    for value in samples:
        blocks.append((float(value), 1))
        while len(blocks) > 1 and blocks[-2][0] > blocks[-1][0]:
            b, nb = blocks.pop(); a, na = blocks.pop()
            blocks.append(((a*na+b*nb)/(na+nb), na+nb))
    return np.repeat([v for v, _ in blocks], [n for _, n in blocks])


def measure(folder, stage, annotated, emitter_radius=.5):
    camera = json.loads((folder / "camera.json").read_text(encoding="utf-8"))
    view = np.array(camera["viewToWorld"]).reshape(4, 4)
    projection = np.array(camera["projection"]).reshape(4, 4)
    picture = Image.open(folder / (stage + ".png")).convert("RGB")
    luma = np.asarray(picture, dtype=np.float32) @ np.array([.2126, .7152, .0722])
    w,h=picture.size
    depth=np.fromfile(folder/'01-opaque-raster-depth.f32',dtype='<f4',offset=12).reshape(h,w)[::-1]
    inverse=np.linalg.inv(projection)

    def floor_samples(xy):
        # Linear filtering a column face together with the floor creates a
        # fictitious transition precisely at the foot. Check all four taps.
        lo=np.floor(xy).astype(int);valid=np.ones(xy.shape[1],dtype=bool)
        for dx,dy in ((0,0),(1,0),(0,1),(1,1)):
            x,y=lo+[ [dx],[dy] ]; ndc=np.array([2*(x+.5)/w-1,1-2*(y+.5)/h,1-depth[y,x],np.ones_like(x)])
            local=inverse@ndc;world_y=view[1,:3]@(local[:3]/local[3])+view[1,3]
            valid &= np.abs(world_y-255.)<.015
        return np.where(valid,sample(luma,xy),np.nan)

    def project(point):
        clip = projection @ np.r_[view[:3, :3].T @ (point-view[:3, 3]), 1]
        return (.5+.5*clip[:2]/clip[3]*[1, -1])*picture.size-.5

    # The silhouette here is the outside vertical edge, not the near face of the column.
    light = np.array([134.5, 258.5, 130.5])
    foot = np.array([135., 255., 134.])
    top = foot + [0, 2, 0]
    tip = light + (top-light) * ((foot[1]-light[1])/(top[1]-light[1]))
    tangent = project(tip)-project(foot)
    tangent /= np.linalg.norm(tangent)
    normal = np.array([-tangent[1], tangent[0]])
    draw = ImageDraw.Draw(picture)
    rows = []
    for label, fraction in [("contact", .025), ("near", .09), ("middle", .45), ("far", .88)]:
        position = project(foot+(tip-foot)*fraction)
        # Median along, not across, the edge suppresses texture and quartz grout.
        # Project the limiting emitter positions past this same physical edge.
        # Choose the sampling window before looking at the captured intensities.
        limits = []
        for corner in np.ndindex(2, 2, 2):
            emitter = light + emitter_radius * (2*np.array(corner)-1)
            end = emitter + (top-emitter)*((foot[1]-emitter[1])/(top[1]-emitter[1]))
            edge = project(end)-project(foot)
            cross = lambda a, b: a[0]*b[1]-a[1]*b[0]
            limits.append(cross(project(foot)-position, edge)/cross(normal, edge))
        left, right = min(-14., min(limits)-6), max(14., max(limits)+6)
        offsets = np.arange(left, right+.01, .1)
        xy = position[:, None] + normal[:, None]*offsets
        span = 2 if label == "contact" else 7
        scans=np.array([floor_samples(xy+tangent[:,None]*k) for k in range(-span,span+1)])
        usable=np.sum(np.isfinite(scans),axis=0)>span
        if not np.all(usable):
            rows.append({"section":label,"width_px":None,"reason":"scan intersects caster or another receiver"})
            continue
        v = np.nanmedian(scans,axis=0)
        dark, lit = np.median(v[:41]), np.median(v[-41:])
        if lit-dark < 8:
            # A finite-range lamp can stop contributing before the geometric
            # tip. A width fitted there would measure floor texture and noise.
            rows.append({"section":label,"width_px":None,"dark_luma":round(float(dark),2),
                         "lit_luma":round(float(lit),2),"reason":"insufficient edge contrast"})
            draw.text(tuple(position),f"{label}: low contrast",fill="white",stroke_fill="black",stroke_width=2,font_size=26)
            continue
        response = monotone((v-dark)/(lit-dark))
        crossings = []
        for level in (.1, .9):
            i = np.flatnonzero((response[:-1] < level) & (response[1:] >= level))
            if len(i) != 1:
                raise ValueError(f"{label}: ambiguous {level} crossing; inspect the profile")
            i = i[0]
            crossings.append(np.interp(level, response[i:i+2], offsets[i:i+2]))
        width = crossings[1]-crossings[0]
        rows.append({"section": label, "width_px": round(width, 2),
                     "dark_luma": round(float(dark), 2), "lit_luma": round(float(lit), 2)})
        draw.line([tuple(position+x*normal) for x in crossings], fill="cyan", width=3)
        draw.text(tuple(position+(crossings[1]+6)*normal), f"{label}: {width:.1f} px", fill="white", stroke_fill="black", stroke_width=2, font_size=26)
    if annotated:
        picture.save(annotated)
    return rows


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("capture", type=Path)
    parser.add_argument("--stage", default="13-world-final")
    parser.add_argument("--annotated", type=Path)
    parser.add_argument("--emitter-radius", type=float, default=.5)
    args = parser.parse_args()
    print(json.dumps(measure(args.capture, args.stage, args.annotated, args.emitter_radius), indent=2))

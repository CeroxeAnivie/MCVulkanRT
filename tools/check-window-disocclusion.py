"""Compare the disoccluded canopy against a matched full-resolution optical capture."""
import argparse
import json
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw


def frames(folder):
    return sorted(folder.glob('frame-*')) or [folder]


def crop(folder):
    image = Image.open(folder / '13-world-final.png').convert('RGB')
    w, h = image.size
    return image.crop(tuple(round(v*n) for v, n in zip((.88, .54, .985, .685), (w, h, w, h))))


def metrics(image, reference):
    a, b = [np.asarray(im, dtype=float) for im in (image, reference)]
    # Signed one-pixel gradients retain edge locations and polarity. Grain or
    # sharpening unrelated to the reference cannot score well by adding energy.
    def edges(rgb):
        y = rgb @ np.array([.2126, .7152, .0722])
        return np.concatenate([np.diff(y, axis=k).ravel() for k in (0, 1)])
    x, y = edges(a), edges(b)
    return dict(rgb_mae=round(np.abs(a-b).mean(), 3), edge_mae=round(np.abs(x-y).mean(), 3),
                edge_correlation=round(float(np.corrcoef(x,y)[0,1]), 4),
                edge_energy_ratio=round(np.abs(x).mean()/np.abs(y).mean(), 4))


def compare(old, new, reference, output):
    groups = [frames(f) for f in (old, new, reference)]
    if len(set(map(len, groups))) != 1:
        raise ValueError('Frame counts differ')
    rows = []
    for i, paths in enumerate(zip(*groups)):
        cameras = [json.loads((p/'camera.json').read_text()) for p in paths]
        for key in ('projection','viewToWorld'):
            if any(not np.allclose(cameras[0][key],c[key], rtol=0, atol=.00001) for c in cameras[1:]):
                raise ValueError(f'Unmatched camera in frame {i}: {key}')
        before, after, target = map(crop, paths)
        rows.append(dict(frame=i, before=metrics(before, target), after=metrics(after, target)))
        if i == 0 and output:
            w,h=target.size; sheet=Image.new('RGB',(w*3,h+24)); labels=ImageDraw.Draw(sheet)
            for j,(image,name) in enumerate(zip((before,after,target),('Previous','Candidate','Native 1:1'))):
                sheet.paste(image,(w*j,0));labels.text((w*j+4,h+4),name,fill='white')
            sheet.save(output)
    return rows


if __name__ == '__main__':
    p=argparse.ArgumentParser(description=__doc__)
    for name in ('previous','candidate','reference'):p.add_argument(name,type=Path)
    p.add_argument('--comparison',type=Path)
    args=p.parse_args();print(json.dumps(compare(args.previous,args.candidate,args.reference,args.comparison),indent=2))

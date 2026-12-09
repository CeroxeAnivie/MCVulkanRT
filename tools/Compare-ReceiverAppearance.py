"""Inspect the exposed/sheltered brick floor and authored lamp faces in ReceiverAppearanceFixture."""
import argparse
import importlib.util
import json
from pathlib import Path

import numpy as np
from PIL import Image
from scipy.stats import spearmanr

module=importlib.util.spec_from_file_location('caster_motion',Path(__file__).with_name('Compare-CasterMotion.py'))
motion=importlib.util.module_from_spec(module);module.loader.exec_module(motion)


def rain_film(disabled,enabled):
    a,b=motion.Frame(disabled),motion.Frame(enabled)
    if not np.array_equal(a.clip,b.clip) or a.depth.shape!=b.depth.shape:raise ValueError('Rain cameras differ')
    h,w=a.depth.shape;xyz=[frame.visible_world()[:3].reshape(3,h,w) for frame in (a,b)]
    x,y,z=xyz[0];floor=(abs(y-280)<.002)&(abs(xyz[1][1]-280)<.002)&(z>113)&(z<140)
    masks={'exposed':floor&(x>136)&(x<148),'sheltered':floor&(x>123)&(x<133)}
    result={}
    for region,mask in masks.items():
        if not mask.any():raise ValueError('No visible floor: '+region)
        result[region]={'pixels':int(mask.sum())}
        for stage in ('01-opaque-raster','02-rt-light','13-world-final'):
            read=lambda p:np.asarray(Image.open(p/(stage+'.png')).convert('RGB'),dtype=float)
            change=(read(enabled)-read(disabled))[mask];magnitude=np.abs(change).max(axis=1)
            result[region][stage]={'p95_change':round(float(np.percentile(magnitude,95)),2),'fraction_over_3':round(float(np.mean(magnitude>3)),3)}
    return result


def lamp_faces(frames):
    samples={}
    for directory in frames:
        f=motion.Frame(directory);h,w=f.depth.shape;x,y,z=f.visible_world()[:3].reshape(3,h,w)
        base=np.asarray(Image.open(directory/'01-opaque-raster.png').convert('RGB'),float)
        for name,bx in [('sea_lantern',128),('glowstone',132),('shroomlight',136),('jack_o_lantern',140)]:
            for face,mask in [('front',(abs(z-132)<.002)&(x>bx+.04)&(x<bx+.96)&(y>280.04)&(y<280.96)),
                              ('top',(abs(y-281)<.002)&(x>bx+.04)&(x<bx+.96)&(z>132.04)&(z<132.96))]:
                if mask.sum()<64:continue
                raw,final=[img[mask]@[.2126,.7152,.0722] for img in (base,f.rgb)]
                if np.ptp(raw)<1:continue
                samples.setdefault(name+'/'+face,[]).append((len(raw),float(spearmanr(raw,final).statistic),np.diff(np.percentile(final,[10,90]))[0]))
    return {name:{'frames':len(rows),'min_pixels':min(row[0] for row in rows),
                  'min_texture_rank_correlation':round(min(row[1] for row in rows),3),
                  'min_final_contrast':round(min(row[2] for row in rows),2)} for name,rows in samples.items()}


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__);ap.add_argument('without_film',type=Path);ap.add_argument('with_film',type=Path);ap.add_argument('lamps',type=Path)
    args=ap.parse_args();sequence=sorted(args.lamps.glob('frame-*'))
    if len(sequence)<2:raise ValueError('Missing lamp sweep')
    print(json.dumps({'rain':rain_film(args.without_film,args.with_film),'lamps':lamp_faces(sequence)},indent=2))

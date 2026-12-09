"""Compare final images from matched receiver-fixture captures against a full-rate reference.

Pass the two world-stages/stop-N directories. Reproject the same visible world
points across the route, rather than comparing image coordinates as the camera moves.
Transparent surfaces which did not write depth are not counted as visible opaque faces.
"""
import argparse
import json
from pathlib import Path

import numpy as np
from PIL import Image
from scipy.ndimage import map_coordinates


CASTERS = {'stone': (145, 281, 154), 'stairs': (148, 281, 154), 'fence': (151, 281, 154),
           'stained_glass': (154, 281, 154), 'pane': (157, 281, 154),
           'leaves': (153, 281, 150), 'grass': (149, 280, 150)}
DEPTH_TOLERANCE = 2.5e-5


class Frame:
    def __init__(self, directory):
        cam = json.loads((directory / 'camera.json').read_text(encoding='utf-8'))
        self.eye = np.array(cam['viewToWorld']).reshape(4, 4)
        self.projection = np.array(cam['projection']).reshape(4, 4)
        self.clip = self.projection @ np.linalg.inv(self.eye)
        self.directory = directory
        with (directory / '13-world-final-depth.f32').open('rb') as f:
            w,h,c = np.fromfile(f, '<i4', 3)
            self.depth = np.fromfile(f, '<f4').reshape(h,w,c)[::-1,:,0]
        self.rgb = np.asarray(Image.open(directory / '13-world-final.png').convert('RGB'), dtype=float)
        if self.rgb.shape[:2] != (h,w):
            raise ValueError(f'Color and depth extents differ: {directory}')

    def visible_world(self):
        h,w = self.depth.shape
        y,x = np.indices((h,w))
        clip = np.stack((2*(x+.5)/w-1, 1-2*(y+.5)/h, 1-self.depth, np.ones((h,w))))
        pts = np.linalg.inv(self.clip) @ clip.reshape(4,-1)
        return pts / pts[3]

    def sample(self, pts):
        q = self.clip @ pts
        ndc = q[:3] / q[3]
        h,w = self.depth.shape
        xy = [(1-ndc[1])*h/2-.5, (1+ndc[0])*w/2-.5]
        valid = (q[3]>0)&(xy[0]>=0)&(xy[0]<h-1)&(xy[1]>=0)&(xy[1]<w-1)
        valid &= abs(map_coordinates(self.depth,xy,order=1)-(1-ndc[2])) < DEPTH_TOLERANCE
        color = np.stack([map_coordinates(c,xy,order=1) for c in self.rgb.transpose(2,0,1)], axis=-1)
        return color,valid

    def glass_points(self, name):
        # The isolated disconnected pane is its 2/16-wide central post.
        inset=7/16 if name=='pane' else 0.
        base=np.array(CASTERS[name]); lo=base+[inset,0,inset]; hi=base+[1-inset,1,1-inset]
        h,w=self.depth.shape; y,x=np.indices((h,w)); eye=self.eye[:3,3:4]
        q=np.stack((2*(x+.5)/w-1,1-2*(y+.5)/h,np.full((h,w),.1),np.ones((h,w))))
        view=np.linalg.inv(self.projection)@q.reshape(4,-1)
        ray=self.eye[:3,:3]@(view[:3]/view[3]);ray/=np.linalg.norm(ray,axis=0)
        with np.errstate(divide='ignore',invalid='ignore'):
            a=(lo[:,None]-eye)/ray; b=(hi[:,None]-eye)/ray
        entry=np.minimum(a,b).max(axis=0);exit=np.maximum(a,b).min(axis=0)
        with (self.directory/'08b-interface-radiance-distance.f32').open('rb') as file:
            sw,sh,c=np.fromfile(file,'<i4',3)
            if (sw,sh)!=(w,h) or c!=4:raise ValueError('Need full-rate interface witnesses in reference')
            traced=np.fromfile(file,'<f4').reshape(-1,4)[:,3]
        valid=(entry>0)&(entry<=exit)&(abs(traced-entry)<.001)
        pts=eye+ray[:,valid]*entry[valid];return np.vstack((pts,np.ones(pts.shape[1])))


def compare_candidates(reference, candidates):
    """Use one visibility intersection for every candidate in an A/B."""
    frames = sorted((p for p in reference.glob('frame-*') if p.is_dir()), key=lambda p:int(p.name.split('-')[-1]))
    names = {p.name for p in frames}
    if len(frames)<2 or any({p.name for p in candidate.glob('frame-*')}!=names for candidate in candidates):
        raise ValueError('Need matching complete multi-frame stops')
    rows = [(Frame(p), [Frame(candidate/p.name) for candidate in candidates]) for p in frames]
    if all(np.array_equal(r.clip,rows[0][0].clip) for r,_ in rows):
        raise ValueError('No camera motion in this stop')
    for ref, captures in rows:
        if any(not np.array_equal(ref.clip,c.clip) or ref.depth.shape!=c.depth.shape for c in captures):
            raise ValueError('Reference and candidate camera or viewport differ')
    world = rows[0][0].visible_world(); x,y,z = world[:3]
    results=[{} for _ in candidates]
    for name,(bx,by,bz) in CASTERS.items():
        masks={'ground':(abs(y-280)<.002)&(x>bx-1.65)&(x<bx+1.22)&(z>bz-.35)&(z<bz+1.35),
               'depth_writing_surface':(x>=bx-.002)&(x<=bx+1.002)&(z>=bz-.002)&(z<=bz+1.002)&
                                       (y>=by-.002)&(y<=by+1.002)&(y>280.002)}
        for result in results:result[name]={}
        regions={region:world[:,mask] for region,mask in masks.items()}
        if name in ('stained_glass','pane') and (frames[0]/'08b-interface-radiance-distance.f32').is_file():
            regions['traced_front_interface']=rows[0][0].glass_points(name)
        for region,pts in regions.items():
            valid=np.ones(pts.shape[1],bool); residual=[[] for _ in candidates]
            for ref,captures in rows:
                a,va=ref.sample(pts)
                samples=[cur.sample(pts) for cur in captures]
                if region=='traced_front_interface':
                    # Translucent surfaces need not write raster depth. Keep points
                    # only if the reference still sees that face and neither opaque
                    # depth hides it (reversed Z). Never score the wall behind it.
                    q=ref.clip@pts; ndc=q[:3]/q[3];h,w=ref.depth.shape
                    xy=[(1-ndc[1])*h/2-.5,(1+ndc[0])*w/2-.5]
                    with (ref.directory/'08b-interface-radiance-distance.f32').open('rb') as file:
                        sw,sh,c=np.fromfile(file,'<i4',3)
                        if (sw,sh,c)!=(w,h,4):raise ValueError('Reference interface extent changed')
                        distance=np.fromfile(file,'<f4').reshape(h,w,4)[:,:,3]
                    valid &= (q[3]>0)&(xy[0]>=0)&(xy[0]<h-1)&(xy[1]>=0)&(xy[1]<w-1)
                    valid &= abs(map_coordinates(distance,xy,order=1)-np.linalg.norm(pts[:3]-ref.eye[:3,3:4],axis=0))<.01
                    for frame in (ref,*captures):valid &= map_coordinates(frame.depth,xy,order=1)<=1-ndc[2]+DEPTH_TOLERANCE
                else:
                    valid &= va
                    for _,visible in samples:valid &= visible
                for trace,(b,_) in zip(residual,samples):trace.append(b-a)
            for result,trace in zip(results,residual):
                if not valid.any():
                    result[name][region]={'points':0};continue
                err=np.asarray(trace)[:,valid,:]
                absolute=np.abs(err).max(axis=2); swing=np.ptp(err,axis=0).max(axis=1)
                result[name][region]={'points':int(valid.sum()), 'rgb_error_mean':round(float(absolute.mean()),3),
                    'rgb_error_p95':round(float(np.percentile(absolute,95)),3), 'swing_p95':round(float(np.percentile(swing,95)),3),
                    'points_swing_over_12':int(np.count_nonzero(swing>12))}
    return results


def compare(reference, candidate):
    return compare_candidates(reference,[candidate])[0]


def supersampled_ground(reference, candidate):
    """Compare the visible floor against a 2x render, not another edge fit at the same rate."""
    totals={}
    candidates=sorted(candidate.glob('frame-*'))
    if len(candidates)<2 or {p.name for p in candidates}!={p.name for p in reference.glob('frame-*')}:
        raise ValueError('Incomplete paired sweep')
    for path in candidates:
        low=Frame(path);hi=Frame(reference/path.name)
        h,w=low.depth.shape
        if hi.depth.shape!=(2*h,2*w) or not np.allclose(hi.projection,low.projection,atol=1e-8,rtol=0) or not np.array_equal(hi.eye,low.eye):
            raise ValueError('2x comparison needs identical camera and exactly twice the width and height')
        # The final print is display encoded; pixel area averages scene light.
        display=hi.rgb/255.;linear=np.where(display<=.04045,display/12.92,((display+.055)/1.055)**2.4)
        box=linear.reshape(h,2,w,2,3).mean(axis=(1,3))
        target=255*np.where(box<=.0031308,12.92*box,1.055*box**(1/2.4)-.055)
        error=np.abs(low.rgb-target).max(axis=2)
        x,y,z=low.visible_world()[:3].reshape(3,h,w)
        top=hi.visible_world()[1].reshape(h,2,w,2)
        ground=(abs(y-280)<.002)&(abs(top-280)<.002).all(axis=(1,3))
        for name,(bx,_,bz) in CASTERS.items():
            mask=ground&(x>bx-1.65)&(x<bx+1.22)&(z>bz-.35)&(z<bz+1.35)
            totals.setdefault(name,[]).append(error[mask])
    result={}
    for name,rows in totals.items():
        error=np.concatenate(rows)
        result[name]={'pixel_frames':len(error),'mean':round(float(error.mean()),3),
            'p95':round(float(np.percentile(error,95)),3),'over_12':int((error>12).sum())} if len(error) else {'pixel_frames':0}
    return result


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__);ap.add_argument('reference',type=Path);ap.add_argument('candidate',type=Path)
    ap.add_argument('--previous',type=Path,help='Score both candidates on the same visible world points')
    ap.add_argument('--supersampled-ground',action='store_true',help='Use a 2x reference and require the floor in all four subpixels')
    args=ap.parse_args()
    if args.previous is not None:
        if args.supersampled_ground:ap.error('--previous uses the full-rate world-point reference')
        previous,current=compare_candidates(args.reference,[args.previous,args.candidate])
        result={'previous':previous,'candidate':current}
    else:
        fn=supersampled_ground if args.supersampled_ground else compare
        result=fn(args.reference,args.candidate)
    print(json.dumps(result,indent=2))

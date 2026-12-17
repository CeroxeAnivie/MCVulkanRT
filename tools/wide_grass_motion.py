"""Compare two seven-frame grass strafes before frame generation."""
from pathlib import Path
import os
os.environ['OPENBLAS_NUM_THREADS']='1'
import numpy as np
from PIL import Image
import struct,json,hashlib
W,H=2560,1494
Yw=np.array([.2126,.7152,.0722])

def plane(d,name,channels):
    p=d/(name+'.f32')
    with p.open('rb') as f: header=struct.unpack('<3i',f.read(12))
    assert header==(W,H,channels) and p.stat().st_size==12+W*H*channels*4
    return np.memmap(p,'<f4','r',12,(H,W,channels))[::-1]

def rgb(d,name):
    with Image.open(d/(name+'.png')) as im:
        assert im.size==(W,H)
        return np.asarray(im.convert('RGB'))

class Frame:
    def __init__(self,run,i):
        d=run/'game/world-stages'/f'frame-{i}'; self.z=plane(d,'01-opaque-raster-depth',1)[:,:,0]; self.m=plane(d,'01m-receiver-displacement',4); self.a=plane(d,'02a-albedo-raw',4); self.g=plane(d,'01i-final-gain-path',4); self.raw=rgb(d,'01-opaque-raster'); self.lit=rgb(d,'02-rt-light');c=json.loads((d/'camera.json').read_text());self.T=np.reshape(c['viewToWorld'],(4,4)); self.P=np.reshape(c['projection'],(4,4))@np.linalg.inv(self.T);self.I=np.linalg.inv(self.P)
    def rest(self,x,y):
        clip=np.stack([(2*x+1)/W-1,1-(2*y+1)/H,1-self.z[y,x].astype(float),np.ones(len(x))],axis=1);a=clip@self.I.T; p=a[:,:3]/a[:,3:];p[:,[0,2]]-=self.m[y,x,:2];return p
    def project(self,p):
        c=p@self.P[:,:3].T+self.P[:,3]; xy=((c[:,:2]/c[:,3:])*[.5,-.5]+.5)*[W,H];return xy,1-c[:,2]/c[:,3]
    def material(self,x,y):
        a=self.a[y,x,:];green=(a[:,1]>a[:,0]+.015)&(a[:,1]>a[:,2]+.03); m=self.m[y,x,:2];return green & np.any(m!=0,axis=1)&(self.z[y,x]>0)
    def neighborhood(self,x,y,s=None):
        center=self.rest(x,y); err=np.zeros((len(x),2)); ok=self.material(x,y)
        for dx,dy in [(-1,-1),(0,-1),(1,-1),(-1,0),(1,0),(-1,1),(0,1),(1,1)]:
            xx=x+dx; yy=y+dy;delta=self.rest(xx,yy)-center; err=np.maximum(err,abs(delta[:,0,None]+delta[:,2,None]*np.array([-1.,1.]))/np.sqrt(2));ok&=self.material(xx,yy)
        if s is None:s=np.where(err[:,0]<=err[:,1],-1,1)
        error=err[np.arange(len(x)),(s==1).astype(int)]; return ok&(error<.0008),s,center

def measure(f,p,s,seedmat,m0):
    disp=m0.copy();last=np.full((len(p),2),-999); stable=np.zeros(len(p),bool)
    for step in range(9):
        moved=p.copy();moved[:,[0,2]]+=disp;xy,depth=f.project(moved);pixel=np.floor(xy).astype(int);x=np.clip(pixel[:,0],1,W-2);y=np.clip(pixel[:,1],1,H-2);stable=np.all(pixel==last,axis=1);disp=f.m[y,x,:2];last=pixel
        if stable.all():break
    ok=stable&(pixel[:,0]==x)&(pixel[:,1]==y);mat=np.rint(f.a[y,x]*255).astype(int);ok&=(np.max(abs(mat[:,:3]-seedmat[:,:3]),axis=1)<=2)&(mat[:,3]==seedmat[:,3]);interior,_,world=f.neighborhood(x,y,s); delta=world-p;ok&=interior&(abs(delta[:,0]+s*delta[:,2])/np.sqrt(2)<.001)&(abs(f.z[y,x]-depth)<.0025*depth)
    return dict(ok=ok,raw=f.raw[y,x].astype(int),lit=f.lit[y,x].astype(int),gain=f.g[y,x,:3].copy(),path=f.g[y,x,3].copy(),xy=pixel)

def compare(control, candidate):
    f=Frame(control,0);y,x=np.mgrid[1:H-1:2,1:W-1:2].reshape(2,-1); keep=f.material(x,y);x=x[keep];y=y[keep];ok,s,p=f.neighborhood(x,y);x=x[ok];y=y[ok];p=p[ok];s=s[ok];m=f.m[y,x,:2];a=np.rint(f.a[y,x]*255).astype(int);regions=(x//640)+4*(y>=747); print('seeds',len(x),flush=True);del f
    data=[]
    for run in [control,candidate]:
        rows=[]
        for i in range(7):
            f=Frame(run,i);rows.append(measure(f,p,s,a,m));del f
        data.append({k:np.stack([r[k] for r in rows]) for k in rows[0]})
    c,t=data; raw=lambda a:np.max(abs(np.diff(a,axis=0)),axis=-1); pair=lambda a:a[1:]&a[:-1]
    valid=pair(c['ok'] & t['ok'] & (np.max(abs(c['raw']-t['raw']),axis=-1)<=3));
    for r in data:valid&=(raw(r['raw'])<=2)&np.any(np.diff(r['xy'],axis=0)!=0,axis=-1)
    # Signed luminance jumps: direct gain and emitted base light must agree.
    severe=[]; jumps=[]
    for r in data:
        dy=np.diff(r['lit']@Yw,axis=0);dg=np.diff(r['gain']@Yw,axis=0); severe.append((abs(dy)>=12)&(abs(dg)>=.20)&(dy*dg>0));jumps.append(abs(dy))
    old,new=severe
    def counts(v):
        v=valid&v;return dict(eligible=int(v.sum()),control_severe=int((v&old).sum()),candidate_severe=int((v&new).sum()),resolved=int((v&old&~new).sum()),newly_severe=int((v&new&~old).sum()),persistent=int((v&old&new).sum()))
    allvalid=valid.all(axis=0);ct=counts(True);b=np.any(old&valid,axis=0);n=np.any(new&valid,axis=0)
    report={'script_sha256':hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),'control':control.name,'candidate':candidate.name,'stage':'02-rt-light; pre-FG base frames only','unit':'One seed point / one adjacent moving-frame pair. Nearby pixels and reverse traversal are correlated; counts are not independent blades.','sampling':'Fixed odd/odd 2-pixel lattice of screen-space pixel centres in control frame 0; wind-responsive green surfaces on a 45-degree vertical rest plane. No lighting-based selection. All eight surrounding pixels must be wind-responsive green and on same rest plane within 0.0008 world units on every endpoint. Excludes thin/silhouette-only blades.','matching':'Reconstruct rest world point from actual reverse depth, camera and wind per pixel; solve each frame forward with actual sampled wind until its pixel converges. Require reverse-depth residual <0.25%, rest-plane residual <0.001, albedo <=2/255 RGB from seed, material alpha identical. Both captures must pass, vanilla RGB <=2 between motion endpoints and <=3 across captures, screen pixel must change in both.','severe':'Absolute display-coded Rec.709 weighted RGB jump >=12/255 with same-direction direct-gain luminance jump >=0.20.','seeds':len(x),'comparable_unique_points':int(valid.any(axis=0).sum()),'all_7_frames_unique_points':int(allvalid.sum()),'transitions':ct,'all_7_frames_transitions':counts(allvalid),'points_with_any_severe':{'control':int(b.sum()),'candidate':int(n.sum()),'control_only':int((b&~n).sum()),'candidate_only':int((~b&n).sum()),'both':int((b&n).sum())},'tiles':{str(i):counts(regions==i) for i in range(8)},'tile_definition':'Columns 640 px wide; region = column + 4 if reference y>=747 else column.','path13_hits_among_eligible_pairs':int((valid&((t['path'][1:]==13)|(t['path'][:-1]==13))).sum()),'examples':[]}
    seen=set();sort=np.argsort(np.where(valid&new, jumps[1], -1).ravel())[::-1];N=len(x)
    for idx in sort:
        k,j=divmod(int(idx),N);cell=tuple(np.floor(p[j]).astype(int));
        if not(valid[k,j] and new[k,j]):break
        if cell in seen:continue
        seen.add(cell);report['examples'].append(dict(point_rest=np.round(p[j],6).tolist(),source_pixel=[int(x[j]),int(y[j])],region=int(regions[j]),pair=[k,k+1],control_also_severe=bool(old[k,j]),candidate_pixels=t['xy'][k:k+2,j].tolist(),candidate_raw=t['raw'][k:k+2,j].tolist(),candidate_lit=t['lit'][k:k+2,j].tolist(),control_lit=c['lit'][k:k+2,j].tolist(),candidate_gain_luma=np.round(t['gain'][k:k+2,j]@Yw,4).tolist(),candidate_path=t['path'][k:k+2,j].astype(int).tolist(),valid_pairs=np.where(valid[:,j])[0].tolist()))
        if len(seen)>=12:break
    report['threshold_sensitivity']={}
    for dy_min,dg_min in [(18,.3),(24,.4)]:
        flags=[]
        for r in data:
            dy=np.diff(r['lit']@Yw,axis=0); dg=np.diff(r['gain']@Yw,axis=0);flags.append((abs(dy)>=dy_min)&(abs(dg)>=dg_min)&(dy*dg>0))
        b,n=flags;report['threshold_sensitivity'][f'luma_{dy_min}_gain_{dg_min}']={'control':int((valid&b).sum()),'candidate':int((valid&n).sum()),'both':int((valid&b&n).sum())}
    out=candidate/'wide_grass_motion.json';out.write_text(json.dumps(report,indent=2)+'\n',encoding='utf-8');print('Transitions',report['transitions'],'thresholds',report['threshold_sensitivity']); print('Examples:',[(e['point_rest'],e['pair'],e['candidate_lit'],e['candidate_path']) for e in report['examples'][:4]])
    return report

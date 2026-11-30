import re, math, os, sys
import numpy as np
from PIL import Image

# ---------------- engine-conform MD5 (Sauerbraten src/engine/md5.h + shared/geom.h) ----------------

def v4(x,y,z,w=0.0): return np.array([x,y,z,w], float)

def q_mul(p,o):
    return np.array([
        p[3]*o[0] + p[0]*o[3] + p[1]*o[2] - p[2]*o[1],
        p[3]*o[1] - p[0]*o[2] + p[1]*o[3] + p[2]*o[0],
        p[3]*o[2] + p[0]*o[1] - p[1]*o[0] + p[2]*o[3],
        p[3]*o[3] - p[0]*o[0] - p[1]*o[1] - p[2]*o[2],
    ])

def q_invert(q):
    return np.array([-q[0],-q[1],-q[2],q[3]])

def q_dot(a,b): return float(np.dot(a,b))

def q_rotate(q,v):
    # vec().cross(*this, vec().cross(*this, v).add(vec(v).mul(w))).mul(2).add(v)
    qv=q[:3]
    c1=np.cross(qv,v)+v*q[3]
    c2=np.cross(qv,c1)
    return c2*2.0+v

def restorew(x,y,z):
    w=1.0-x*x-y*y-z*z
    w=0.0 if w<0 else -math.sqrt(w)
    return np.array([x,y,z,w])

def load_joint_line(line):
    m=re.match(r'\s*"([^"]+)"\s+(-?\d+)\s+\(\s*([-\d.eE+]+)\s+([-\d.eE+]+)\s+([-\d.eE+]+)\s*\)\s+\(\s*([-\d.eE+]+)\s+([-\d.eE+]+)\s+([-\d.eE+]+)\s*\)',line)
    if not m: return None
    name=m.group(1); parent=int(m.group(2))
    px,py,pz=[float(m.group(i)) for i in (3,4,5)]
    ox,oy,oz=[float(m.group(i)) for i in (6,7,8)]
    # engine: pos.y = -pos.y; orient.x=-x; orient.z=-z; restorew()
    return dict(name=name,parent=parent,pos=np.array([px,-py,pz]),
                quat=restorew(-ox,oy,-oz))

def parse_md5mesh(path):
    text=open(path,encoding='utf-8',errors='replace').read()
    numJoints=int(re.search(r'numJoints\s+(\d+)',text).group(1))
    jm=re.search(r'joints\s*\{(.*?)\n\s*\}',text,re.S)
    joints=[j for j in (load_joint_line(l) for l in jm.group(1).splitlines()) if j]
    assert len(joints)==numJoints
    meshes=[]
    for mm in re.finditer(r'mesh\s*\{(.*?)\n\s*\}',text,re.S):
        body=mm.group(1); shader=re.search(r'shader\s+"([^"]*)"',body).group(1)
        nv=int(re.search(r'numverts\s+(\d+)',body).group(1))
        nt=int(re.search(r'numtris\s+(\d+)',body).group(1))
        nw=int(re.search(r'numweights\s+(\d+)',body).group(1))
        verts=[]
        for line in body.splitlines():
            m=re.match(r'\s*vert\s+(\d+)\s+\(\s*([-\d.eE+]+)\s+([-\d.eE+]+)\s*\)\s+(\d+)\s+(\d+)',line)
            if m: verts.append(dict(uv=np.array([float(m.group(2)),float(m.group(3))]),start=int(m.group(4)),count=int(m.group(5))))
        tris=[]
        for line in body.splitlines():
            m=re.match(r'\s*tri\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)',line)
            if m: tris.append([int(m.group(2)),int(m.group(3)),int(m.group(4))])
        weights=[]
        for line in body.splitlines():
            m=re.match(r'\s*weight\s+(\d+)\s+(\d+)\s+([-\d.eE+]+)\s+\(\s*([-\d.eE+]+)\s+([-\d.eE+]+)\s+([-\d.eE+]+)\s*\)',line)
            if m: weights.append(dict(joint=int(m.group(2)),w=float(m.group(3)),pos=np.array([float(m.group(i)) for i in (4,5,6)])))
        assert len(verts)==nv and len(tris)==nt and len(weights)==nw
        meshes.append(dict(shader=shader,verts=verts,tris=tris,weights=weights))
    return joints,meshes

def build_bind(joints,meshes):
    out=[]
    for mesh in meshes:
        P=np.zeros((len(mesh['verts']),3))
        for vi,v in enumerate(mesh['verts']):
            p=np.zeros(3)
            for k in range(v['start'],v['start']+v['count']):
                w=mesh['weights'][k]; j=joints[w['joint']]
                p += (q_rotate(j['quat'],w['pos'])+j['pos'])*w['w']
            P[vi]=p
        out.append(P)
    return out

def parse_md5anim(path):
    text=open(path).read()
    nf=int(re.search(r'numFrames\s+(\d+)',text).group(1))
    nj=int(re.search(r'numJoints\s+(\d+)',text).group(1))
    nac=int(re.search(r'numAnimatedComponents\s+(\d+)',text).group(1))
    hm=re.search(r'hierarchy\s*\{(.*?)\n\s*\}',text,re.S)
    hier=[]
    for line in hm.group(1).splitlines():
        m=re.match(r'\s*"([^"]+)"\s+(-?\d+)\s+(\d+)\s+(\d+)',line)
        if m: hier.append((m.group(1),int(m.group(2)),int(m.group(3)),int(m.group(4))))
    bm=re.search(r'baseframe\s*\{(.*?)\n\s*\}',text,re.S)
    base=[]
    for line in bm.group(1).splitlines():
        m=re.match(r'\s*\(\s*([-\d.eE+]+)\s+([-\d.eE+]+)\s+([-\d.eE+]+)\s*\)\s*\(\s*([-\d.eE+]+)\s+([-\d.eE+]+)\s+([-\d.eE+]+)\s*\)',line)
        if m:
            px,py,pz=[float(m.group(i)) for i in (1,2,3)]
            ox,oy,oz=[float(m.group(i)) for i in (4,5,6)]
            base.append((np.array([px,-py,pz]),restorew(-ox,oy,-oz)))
    frames=[]
    for fm in re.finditer(r'frame\s+\d+\s*\{(.*?)\n\s*\}',text,re.S):
        frames.append(np.array([float(x) for x in fm.group(1).split()]))
    assert len(frames)==nf and len(base)==nj
    return hier,base,frames,nac

def anim_frame_transform(joints,hier,base,frame):
    # returns F_i = transform from bind-space vertex to animated space
    def dq(q,p):
        return (q, 0.5*np.array([
             p[0]*q[3]+p[1]*q[2]-p[2]*q[1],
            -p[0]*q[2]+p[1]*q[3]+p[2]*q[0],
             p[0]*q[1]-p[1]*q[0]+p[2]*q[3],
            -(p[0]*q[0]+p[1]*q[1]+p[2]*q[2])]))
    def dq_mul(A,B):
        ra,da=A; rb,db=B
        return (q_mul(ra,rb), q_mul(ra,db)+q_mul(da,rb))
    def dq_inv(A):
        r,d=A
        ri=q_invert(r); di=q_invert(d)
        return (ri, di - ri*(2*q_dot(ri,di)))
    def dq_norm(A):
        r,d=A; n=np.linalg.norm(r)
        return (r/n,d/n)
    def dq_transform(A,v):
        r,d=A
        c1=np.cross(r[:3],v)+v*r[3]+d[:3]
        c2=np.cross(r[:3],c1)+d[:3]*r[3]-r[:3]*d[3]
        return c2*2.0+v
    baseDQ=[dq(j['quat'],j['pos']) for j in joints]
    invbase=[dq_inv(b) for b in baseDQ]
    out=[]
    for i,(name,parent,flags,start) in enumerate(hier):
        pos=base[i][0].copy(); quat=base[i][1].copy()
        if flags and start < len(frame):
            idx=start
            if flags&1: pos[0]=frame[idx]; idx+=1
            if flags&2: pos[1]=-frame[idx]; idx+=1
            if flags&4: pos[2]=frame[idx]; idx+=1
            if flags&8: quat[0]=-frame[idx]; idx+=1
            if flags&16: quat[1]=frame[idx]; idx+=1
            if flags&32: quat[2]=-frame[idx]; idx+=1
            quat=restorew(quat[0],quat[1],quat[2])
        f=dq(quat,pos)
        f=dq_mul(f,invbase[i])
        if parent>=0:
            f=dq_mul(baseDQ[parent],f)
        out.append(dq_norm(f))
    return out,dq_transform

def animate_vertices(joints,meshes,bind,dqframes,dq_transform):
    out=[]
    for mi,mesh in enumerate(meshes):
        P=np.zeros_like(bind[mi])
        for vi,v in enumerate(mesh['verts']):
            p=np.zeros(3)
            for k in range(v['start'],v['start']+v['count']):
                w=mesh['weights'][k]
                p += dq_transform(dqframes[w['joint']],bind[mi][vi])*w['w']
            P[vi]=p
        out.append(P)
    return out

class Tex:
    def __init__(self,path): self.im=np.asarray(Image.open(path).convert('RGB'))
    def sample(self,u,v):
        h,w,_=self.im.shape
        x=np.clip((u%1.0)*w,0,w-1).astype(int)
        y=np.clip((1-(v%1.0))*h,0,h-1).astype(int)
        return self.im[y,x]

def render(P,textures,axis,up,size=600,return_mask=False):
    axis=np.array(axis,float); axis/=np.linalg.norm(axis)
    up=np.array(up,float); up/=np.linalg.norm(up)
    right=np.cross(up,axis); right/=np.linalg.norm(right)
    up2=np.cross(axis,right)
    allxy=[(p[0]@right,p[0]@up2) for p in P]
    mn=np.array([min(a.min() for a,b in allxy),min(b.min() for a,b in allxy)])
    mx=np.array([max(a.max() for a,b in allxy),max(b.max() for a,b in allxy)])
    span=max(mx-mn); scale=(size*0.92)/span
    buf=np.zeros((size,size,3),np.uint8); zbuf=np.full((size,size),-1e9)
    filled=np.zeros((size,size),bool)
    for mi,(verts,tris,uvs) in enumerate(P):
        tex=textures[mi]; a2,b2=allxy[mi]
        xy=np.stack([a2,b2],1); xy=(xy-(mn+mx)/2)*scale+size/2; xy[:,1]=size-xy[:,1]
        depth=verts@axis
        for t in tris:
            p0,p1,p2=xy[t[0]],xy[t[1]],xy[t[2]]; d0,d1,d2=depth[t[0]],depth[t[1]],depth[t[2]]
            minx=int(max(0,math.floor(min(p0[0],p1[0],p2[0])))); maxx=int(min(size-1,math.ceil(max(p0[0],p1[0],p2[0]))))
            miny=int(max(0,math.floor(min(p0[1],p1[1],p2[1])))); maxy=int(min(size-1,math.ceil(max(p0[1],p1[1],p2[1]))))
            if minx>maxx or miny>maxy: continue
            x0,y0=p0; x1,y1=p1; x2,y2=p2
            den=(y1-y2)*(x0-x2)+(x2-x1)*(y0-y2)
            if abs(den)<1e-9: continue
            ys,xs=np.mgrid[miny:maxy+1,minx:maxx+1]
            a=((y1-y2)*(xs-x2)+(x2-x1)*(ys-y2))/den
            b=((y2-y0)*(xs-x2)+(x0-x2)*(ys-y2))/den
            c=1-a-b
            mask=(a>=-1e-6)&(b>=-1e-6)&(c>=-1e-6)
            if not mask.any(): continue
            dd=a*d0+b*d1+c*d2
            zsel=zbuf[miny:maxy+1,minx:maxx+1]
            m2=mask&(dd>zsel)
            if not m2.any(): continue
            uv0=uvs[t[0]]; uv1=uvs[t[1]]; uv2=uvs[t[2]]
            uu=uv0[0]*a+uv1[0]*b+uv2[0]*c; vv=uv0[1]*a+uv1[1]*b+uv2[1]*c
            cols=tex.sample(uu[m2],vv[m2]); yy,xx=np.nonzero(m2)
            buf[miny+yy,minx+xx]=cols; zsel[m2]=dd[m2]
            filled[miny+yy,minx+xx]=True
    if return_mask: return buf, filled
    return buf

def load_model(root,mesh_name,tex_names,anim_name=None,frame_idx=0):
    joints,meshes=parse_md5mesh(os.path.join(root,mesh_name))
    bind=build_bind(joints,meshes)
    P=bind
    if anim_name:
        hier,base,frames,nac=parse_md5anim(os.path.join(root,anim_name))
        dqframes,dqt=anim_frame_transform(joints,hier,base,frames[frame_idx])
        P=animate_vertices(joints,meshes,bind,dqframes,dqt)
    textures=[Tex(os.path.join(root,t)) for t in tex_names]
    PP=[]
    for mi,mesh in enumerate(meshes):
        PP.append((P[mi],mesh['tris'],[v['uv'] for v in mesh['verts']]))
    return joints,meshes,P,textures,PP

if __name__=='__main__':
    root=sys.argv[1]
    joints,meshes,bind,textures,PP=load_model(root,'mrfixit.md5mesh',['Body.png','Head.png'])
    print('bind local aabb',np.min([p.min(0) for p in bind],0),np.max([p.max(0) for p in bind],0))
    joints2,meshes2,P2,tex2,PP2=load_model(root,'mrfixit.md5mesh',['Body.png','Head.png'],'idle.md5anim',0)
    print('idle aabb',np.min([p.min(0) for p in P2],0),np.max([p.max(0) for p in P2],0))
    for tag,PPx in [('bind',PP),('idle',PP2)]:
        for name,axis,up in [('front',(1,0,0),(0,0,1)),('back',(-1,0,0),(0,0,1)),('left',(0,1,0),(0,0,1)),('right',(0,-1,0),(0,0,1)),('top',(0,0,1),(0,1,0))]:
            Image.fromarray(render(PPx,textures,axis,up)).save(os.path.join(root,f'{tag}_{name}.png'))
    print('done')

"""Quick flat-shaded preview of a 64x64 Minecraft skin on the vanilla player cuboids."""
import numpy as np
from PIL import Image
import md5b

class FlippedTex:
    def __init__(self, img):
        self.im = np.asarray(img.convert('RGB').transpose(Image.FLIP_TOP_BOTTOM))

    def sample(self, u, v):
        h, w, _ = self.im.shape
        x = np.clip((u % 1.0) * w, 0, w - 1).astype(int)
        y = np.clip((v % 1.0) * h, 0, h - 1).astype(int)
        return self.im[y, x]

class ArrTex:
    def __init__(self, img):
        self.im = np.asarray(img.convert('RGB'))

    def sample(self, u, v):
        h, w, _ = self.im.shape
        x = np.clip((u % 1.0) * w, 0, w - 1).astype(int)
        y = np.clip((1 - (v % 1.0)) * h, 0, h - 1).astype(int)
        return self.im[y, x]

# rect in skin pixels (x,y,w,h)
HEAD = {'top': (8,0,8,8), 'bottom': (16,0,8,8), 'right': (0,8,8,8), 'front': (8,8,8,8), 'left': (16,8,8,8), 'back': (24,8,8,8)}
BODY = {'top': (20,16,8,4), 'bottom': (28,16,8,4), 'right': (16,20,4,12), 'front': (20,20,8,12), 'left': (28,20,4,12), 'back': (32,20,8,12)}
RARM = {'top': (44,16,4,4), 'bottom': (48,16,4,4), 'right': (40,20,4,12), 'front': (44,20,4,12), 'left': (48,20,4,12), 'back': (52,20,4,12)}
LARM = {'top': (36,48,4,4), 'bottom': (40,48,4,4), 'right': (32,52,4,12), 'front': (36,52,4,12), 'left': (40,52,4,12), 'back': (44,52,4,12)}
RLEG = {'top': (4,16,4,4), 'bottom': (8,16,4,4), 'right': (0,20,4,12), 'front': (4,20,4,12), 'left': (8,20,4,12), 'back': (12,20,4,12)}
LLEG = {'top': (20,48,4,4), 'bottom': (24,48,4,4), 'right': (16,52,4,12), 'front': (20,52,4,12), 'left': (24,52,4,12), 'back': (28,52,4,12)}

# part name -> (center xyz, size xyz, rects)
PARTS = [
    ('head', (0, 32 - 4, 0), (8, 8, 8), HEAD),
    ('body', (0, 24 - 6, 0), (8, 12, 4), BODY),
    ('armR', (4 + 2, 24 - 6, 0), (4, 12, 4), RARM),
    ('armL', (-4 - 2, 24 - 6, 0), (4, 12, 4), LARM),
    ('legR', (2, 6, 0), (4, 12, 4), RLEG),
    ('legL', (-2, 6, 0), (4, 12, 4), LLEG),
]

def face_vertices(center, size, face, rect, W=64, H=64):
    cx, cy, cz = center
    w, h, d = size
    x0, x1 = cx - w/2, cx + w/2
    y0, y1 = cy - h/2, cy + h/2
    z0, z1 = cz - d/2, cz + d/2
    rx, ry, rw, rh = rect
    u0, u1 = rx / W, (rx + rw) / W
    v0, v1 = 1 - ry / H, 1 - (ry + rh) / H  # v0 = image top, v1 = image bottom
    # (positions for image TL, TR, BR, BL) per face
    if face == 'front':
        pos = [(x1,y1,z0),(x0,y1,z0),(x0,y0,z0),(x1,y0,z0)]
    elif face == 'back':
        pos = [(x0,y1,z1),(x1,y1,z1),(x1,y0,z1),(x0,y0,z1)]
    elif face == 'right':
        pos = [(x1,y1,z1),(x1,y1,z0),(x1,y0,z0),(x1,y0,z1)]
    elif face == 'left':
        pos = [(x0,y1,z0),(x0,y1,z1),(x0,y0,z1),(x0,y0,z0)]
    elif face == 'top':
        pos = [(x0,y1,z1),(x1,y1,z1),(x1,y1,z0),(x0,y1,z0)]
    else: # bottom
        pos = [(x0,y0,z0),(x1,y0,z0),(x1,y0,z1),(x0,y0,z1)]
    uv = [(u0,v0),(u1,v0),(u1,v1),(u0,v1)]
    return pos, uv

def build(skin):
    P = []
    tris = []
    uvs = []
    for name, center, size, rects in PARTS:
        for face, rect in rects.items():
            pos, uv = face_vertices(center, size, face, rect)
            base = len(P)
            P.extend(pos)
            uvs.extend(uv)
            tris.append([base, base+1, base+2])
            tris.append([base, base+2, base+3])
    return np.asarray(P, float), tris, np.asarray(uvs)

def render(skin, axis, up, size=500):
    P, tris, uvs = build(skin)
    PP = [(P, tris, uvs)]
    tex = [ArrTex(skin)]
    img, mask = md5b.render(PP, tex, axis, up, size=size, return_mask=True)
    # flat shading: cheap depth-based darkening
    return img, mask

if __name__ == '__main__':
    import sys
    im = Image.open(sys.argv[1])
    for name, axis, up in [('front', (0,0,1), (0,1,0)), ('right', (-1,0,0), (0,1,0)),
                            ('back', (0,0,-1), (0,1,0)), ('left', (1,0,0), (0,1,0))]:
        rgb, mask = render(im, axis, up)
        Image.fromarray(rgb).save(sys.argv[1].replace('.png', f'_{name}.png'))
    print('ok')

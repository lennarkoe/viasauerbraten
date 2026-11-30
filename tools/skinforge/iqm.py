import struct, os
import numpy as np
import md5b

HEADER_FIELDS = [
    'version', 'filesize', 'flags',
    'num_text', 'ofs_text',
    'num_meshes', 'ofs_meshes',
    'num_vertexarrays', 'num_vertexes', 'ofs_vertexarrays',
    'num_triangles', 'ofs_triangles', 'ofs_adjacency',
    'num_joints', 'ofs_joints',
    'num_poses', 'ofs_poses',
    'num_anims', 'ofs_anims',
    'num_frames', 'num_framechannels', 'ofs_frames', 'ofs_bounds',
    'num_comment', 'ofs_comment',
    'num_extensions', 'ofs_extensions',
]

def parse_iqm(path):
    b = open(path, 'rb').read()
    assert b[:16].startswith(b'INTERQUAKEMODEL')
    vals = struct.unpack_from('<27I', b, 16)
    h = dict(zip(HEADER_FIELDS, vals))
    assert h['version'] == 2
    textbase = h['ofs_text']
    def s(off):
        off = textbase + off
        end = b.index(b'\0', off)
        return b[off:end].decode('utf-8', 'replace')
    # vertex arrays
    arrays = {}
    for i in range(h['num_vertexarrays']):
        o = h['ofs_vertexarrays'] + i * 20
        typ, flags, fmt, size, off = struct.unpack_from('<5I', b, o)
        arrays[typ] = (fmt, size, off)
    nv = h['num_vertexes']
    def arr(typ, dtype, comps):
        fmt, size, off = arrays[typ]
        a = np.frombuffer(b, dtype=dtype, count=nv * comps, offset=off).reshape(nv, comps)
        return a
    pos = arr(0, '<f4', 3).astype(float)
    pos[:, 1] *= -1.0
    uv = arr(1, '<f4', 2).astype(float)
    bi = arr(4, 'u1', 4).astype(int)
    bw = arr(5, 'u1', 4).astype(float) / 255.0
    # meshes
    meshes = []
    for i in range(h['num_meshes']):
        o = h['ofs_meshes'] + i * 24
        nameofs, material, firstv, numv, firstt, numt = struct.unpack_from('<6I', b, o)
        tris = np.frombuffer(b, dtype='<u4', count=numt * 3, offset=h['ofs_triangles'] + firstt * 12).reshape(numt, 3).astype(int)
        tris -= firstv
        m = dict(name=s(nameofs), material=material, firstv=firstv, numv=numv)
        m['verts'] = []
        m['weights'] = []
        for j in range(numv):
            gi = firstv + j
            w = [(int(bi[gi, k]), float(bw[gi, k])) for k in range(4) if bw[gi, k] > 0]
            start = len(m['weights'])
            m['weights'].extend(dict(joint=jj, w=ww) for jj, ww in w)
            m['verts'].append(dict(uv=uv[gi], start=start, count=len(w)))
        m['tris'] = tris.tolist()
        meshes.append(m)
    # joints
    joints = []
    for i in range(h['num_joints']):
        o = h['ofs_joints'] + i * 48
        nameofs, parent = struct.unpack_from('<Ii', b, o)
        p = list(struct.unpack_from('<3f', b, o + 8))
        q = list(struct.unpack_from('<4f', b, o + 20))
        # engine conversion: y -> -y, quat x/z -> -x/-z (w unchanged)
        p[1] = -p[1]
        q[0] = -q[0]; q[2] = -q[2]
        n = sum(x * x for x in q) ** 0.5 or 1.0
        q = [x / n for x in q]
        joints.append(dict(name=s(nameofs), parent=parent, pos=np.array(p), quat=np.array(q)))
    return joints, meshes, [pos], h

def load_iqm_model(path, tex_path):
    joints, meshes, P, h = parse_iqm(path)
    tex = [md5b.Tex(tex_path)]
    return joints, meshes, P, tex


def _mat(q, p):
    x, y, z, w = q
    return np.array([
        [1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w), p[0]],
        [2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w), p[1]],
        [2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y), p[2]],
        [0, 0, 0, 1],
    ])


def joint_world_pos(joints, name):
    G = []
    for j in joints:
        m = _mat(j['quat'], j['pos'])
        G.append(m if j['parent'] < 0 else G[j['parent']] @ m)
    for j, g in zip(joints, G):
        if j['name'].lower() == name.lower():
            return g[:3, 3]
    raise KeyError(name)

if __name__ == '__main__':
    root = os.path.join(os.environ['TEMP'], 'opencode', 'sauerbraten', 'packages', 'models', 'ogro2')
    joints, meshes, P, h = parse_iqm(os.path.join(root, 'ogro.iqm'))
    print('verts', len(P[0]), 'meshes', [(m['name'], len(m['verts']), len(m['tris'])) for m in meshes])
    print('joints', [j['name'] for j in joints])
    print('aabb', P[0].min(0), P[0].max(0))
    tex = [md5b.Tex(os.path.join(root, 'green.jpg'))]
    j, ms, PP, t = load_iqm_model(os.path.join(root, 'ogro.iqm'), os.path.join(root, 'green.jpg'))
    PP2 = [(P[0], ms[0]['tris'], [v['uv'] for v in ms[0]['verts']])]
    from PIL import Image
    for name, axis, up in [('front', (1, 0, 0), (0, 0, 1)), ('top', (0, 0, 1), (0, 1, 0)), ('right', (0, 1, 0), (0, 0, 1))]:
        Image.fromarray(md5b.render(PP2, tex, axis, up, 400)).save(os.path.join(root, 'iqm_' + name + '.png'))
    print('ok')

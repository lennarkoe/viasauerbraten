"""Generate Minecraft 64x64 player skins from Cube 2: Sauerbraten player models.

The source models are the MD5 player models shipped with Sauerbraten 2020.  Each
model is split into head / torso / arms / legs by its joint weights, the bind
pose geometry is rotated into the Minecraft player orientation, rendered from
the six Minecraft cuboid directions and written into the vanilla skin layout.

Run with:
    python skinforge.py <path-to-sauerbraten/packages/models> <out-dir>
"""
from __future__ import annotations

import math
import os
import re
import sys
from collections import deque

import numpy as np
from PIL import Image, ImageFilter, ImageOps

import md5b
import iqm

# --------------------------------------------------------------------------- model catalogue

MODELS = {
    "mrfixit": {
        "mesh": "mrfixit.md5mesh",
        "textures": ["Body.png", "Head.png"],
        "title": "Mr. Fixit (default)",
    },
    "snoutx10k": {
        "mesh": "snoutx10k.md5mesh",
        "textures": ["lower.png", "upper.png"],
        "title": "Snout x10k",
    },
    "ogro2": {
        "mesh": "ogro.iqm",
        "textures": ["green.jpg"],
        "title": "Ogro 2",
    },
    "inky": {
        "mesh": "inky.md5mesh",
        "textures": ["inky.png", "inky_wings.png", "inky_wings.png"],
        "title": "Inky",
    },
    "captaincannon": {
        "mesh": "captaincannon.md5mesh",
        "textures": ["cc_body.png", "cc_head.png"],
        "title": "Captain Cannon",
    },
}

# --------------------------------------------------------------------------- joint -> body part

HEAD_WORDS = ("head", "ear", "eye", "lip", "smile", "jaw", "face", "neck")
ARM_WORDS = ("upperarm", "lowerarm", "forearm", "bicep", "elbow", "hand", "finger",
             "thumb", "index", "middle", "pinky", "ring", "armik", "handgoal",
             "shoulder", "wingarm")
LEG_WORDS = ("thigh", "shin", "knee", "ankle", "foot", "toe", "upper_leg", "lower_leg", "hip")
TORSO_WORDS = ("torso", "spine", "hips", "cape", "root")
SKIP_WORDS = ("weapon", "wing")


def side_of(name: str) -> str | None:
    m = re.search(r"[._]([lr])(?:[._]|$)", name.lower())
    return m.group(1).upper() if m else None


def part_of(joint: str, model: str) -> str:
    n = joint.lower()
    if any(w in n for w in SKIP_WORDS):
        return "skip"
    if model == "inky" and n.startswith("ten"):
        return "head"
    if "head" in n or "ear" in n or "eye" in n or "lip" in n or "smile" in n or "jaw" in n:
        return "head"
    # Neck belongs to the torso so it does not stretch the head render.
    if "neck" in n:
        return "torso"
    side = side_of(joint)
    if any(w in n for w in ARM_WORDS) and side:
        return "arm" + side
    if any(w in n for w in LEG_WORDS) and side:
        return "leg" + side
    if any(w in n for w in TORSO_WORDS):
        return "torso"
    # Anything unknown is body, never lose geometry.
    if side and any(w in n for w in ("hip",)):
        return "leg" + side
    return "torso"


# --------------------------------------------------------------------------- rotations

def frame_rotation(src_len, src_front, dst_len, dst_front) -> np.ndarray:
    e1 = np.asarray(src_len, float); e1 /= np.linalg.norm(e1)
    e2 = np.asarray(src_front, float) - np.dot(src_front, e1) * e1
    e2 /= np.linalg.norm(e2)
    e3 = np.cross(e1, e2)
    t1 = np.asarray(dst_len, float); t1 /= np.linalg.norm(t1)
    t2 = np.asarray(dst_front, float) - np.dot(dst_front, t1) * t1
    t2 /= np.linalg.norm(t2)
    t3 = np.cross(t1, t2)
    return np.column_stack([t1, t2, t3]) @ np.column_stack([e1, e2, e3]).T


ROT = {
    "head": frame_rotation((0, 0, 1), (-1, 0, 0), (0, 1, 0), (0, 0, -1)),
    "torso": frame_rotation((0, 0, 1), (-1, 0, 0), (0, 1, 0), (0, 0, -1)),
    "armR": frame_rotation((0, 1, 0), (-1, 0, 0), (0, -1, 0), (0, 0, -1)),
    "armL": frame_rotation((0, -1, 0), (-1, 0, 0), (0, -1, 0), (0, 0, -1)),
    "legR": frame_rotation((0, 0, -1), (-1, 0, 0), (0, -1, 0), (0, 0, -1)),
    "legL": frame_rotation((0, 0, -1), (-1, 0, 0), (0, -1, 0), (0, 0, -1)),
}

# view name -> (camera axis, up vector, flip horizontally)
VIEWS = {
    "front":  ((0, 0, 1), (0, 1, 0), True),
    "back":   ((0, 0, -1), (0, 1, 0), True),
    "right":  ((-1, 0, 0), (0, 1, 0), True),
    "left":   ((1, 0, 0), (0, 1, 0), True),
    "top":    ((0, -1, 0), (0, 0, 1), False),
    "bottom": ((0, 1, 0), (0, 0, -1), False),
}

# --------------------------------------------------------------------------- Minecraft skin layout

HEAD = {"top": (8, 0, 8, 8), "bottom": (16, 0, 8, 8),
        "right": (0, 8, 8, 8), "front": (8, 8, 8, 8),
        "left": (16, 8, 8, 8), "back": (24, 8, 8, 8)}
BODY = {"top": (20, 16, 8, 4), "bottom": (28, 16, 8, 4),
        "right": (16, 20, 4, 12), "front": (20, 20, 8, 12),
        "left": (28, 20, 4, 12), "back": (32, 20, 8, 12)}
RARM = {"top": (44, 16, 4, 4), "bottom": (48, 16, 4, 4),
        "right": (40, 20, 4, 12), "front": (44, 20, 4, 12),
        "left": (48, 20, 4, 12), "back": (52, 20, 4, 12)}
LARM = {"top": (36, 48, 4, 4), "bottom": (40, 48, 4, 4),
        "right": (32, 52, 4, 12), "front": (36, 52, 4, 12),
        "left": (40, 52, 4, 12), "back": (44, 52, 4, 12)}
RLEG = {"top": (4, 16, 4, 4), "bottom": (8, 16, 4, 4),
        "right": (0, 20, 4, 12), "front": (4, 20, 4, 12),
        "left": (8, 20, 4, 12), "back": (12, 20, 4, 12)}
LLEG = {"top": (20, 48, 4, 4), "bottom": (24, 48, 4, 4),
        "right": (16, 52, 4, 12), "front": (20, 52, 4, 12),
        "left": (24, 52, 4, 12), "back": (28, 52, 4, 12)}

PARTS = {
    "head": (HEAD, "head"),
    "torso": (BODY, "torso"),
    "armR": (RARM, "armR"),
    "armL": (LARM, "armL"),
    "legR": (RLEG, "legR"),
    "legL": (LLEG, "legL"),
}


# --------------------------------------------------------------------------- image helpers

COLOR_MODE = False


def fill_background(rgb: np.ndarray, mask: np.ndarray) -> np.ndarray:
    """Propagate edge colours into every transparent pixel (nearest-neighbour inpainting)."""
    h, w, _ = rgb.shape
    out = rgb.copy()
    m = mask.copy()
    q = deque()
    ys, xs = np.nonzero(m)
    for y, x in zip(ys.tolist(), xs.tolist()):
        q.append((y, x))
    while q:
        y, x = q.popleft()
        c = out[y, x]
        for dy, dx in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            ny, nx = y + dy, x + dx
            if 0 <= ny < h and 0 <= nx < w and not m[ny, nx]:
                out[ny, nx] = c
                m[ny, nx] = True
                q.append((ny, nx))
    return out


def crop_and_fit(rgb: np.ndarray, mask: np.ndarray, w: int, h: int, flip: bool,
                 keep_top: float | None = None) -> Image.Image:
    if not mask.any():
        return Image.new("RGB", (w, h), (128, 128, 128))
    ys, xs = np.nonzero(mask)
    y0, y1, x0, x1 = ys.min(), ys.max() + 1, xs.min(), xs.max() + 1
    if keep_top is not None and (y1 - y0) / max(1, x1 - x0) > 1.4:
        y1 = max(y0 + 1, y0 + int((y1 - y0) * keep_top))
    crop = fill_background(rgb[y0:y1, x0:x1], mask[y0:y1, x0:x1])
    img = Image.fromarray(crop).filter(ImageFilter.MedianFilter(5)).resize((w, h), Image.LANCZOS)
    if COLOR_MODE:
        a = np.asarray(img).astype(np.float32)
        lum = 0.2126 * a[:, :, 0] + 0.7152 * a[:, :, 1] + 0.0722 * a[:, :, 2]
        hi = max(1.0, float(np.percentile(lum, 98)))
        a = np.clip(a * (210.0 / hi), 0, 255).astype(np.uint8)
        img = Image.fromarray(a, "RGB")
    else:
        img = ImageOps.autocontrast(img, cutoff=1)
        img = ImageOps.posterize(img, 3)
    if flip:
        img = img.transpose(Image.FLIP_LEFT_RIGHT)
    return img


# --------------------------------------------------------------------------- main skin builder

FACE_CROPS = {
    "mrfixit": ("Head.png", (0, 60, 330, 340)),
    "snoutx10k": ("upper.png", (64, 64, 384, 256)),
    "captaincannon": ("cc_head.png", (96, 160, 384, 192)),
    "inky": ("inky.png", (680, 680, 344, 300)),
    "ogro2": ("green.jpg", (150, 180, 106, 76)),
}


def build_skin(model: str, models_dir: str, size: int = 320) -> Image.Image:
    cfg = MODELS[model]
    root = os.path.join(models_dir, model)
    if model == "ogro2":
        joints, meshes, bind, textures = iqm.load_iqm_model(
            os.path.join(root, "ogro.iqm"), os.path.join(root, "green.jpg"))
        head_pos = iqm.joint_world_pos(joints, "Head")
        head_radius = 0.55
    else:
        joints, meshes = md5b.parse_md5mesh(os.path.join(root, cfg["mesh"]))
        bind = md5b.build_bind(joints, meshes)
        textures = [md5b.Tex(os.path.join(root, t)) for t in cfg["textures"]]
        head_joint = next(j for j in joints if j["name"].lower() == "head")
        head_pos = md5b.q_rotate(head_joint["quat"], np.zeros(3)) + head_joint["pos"]
        head_radius = {"mrfixit": 0.95, "snoutx10k": 0.95, "inky": 1.5, "captaincannon": 0.75}.get(model, 1.0)

    # Each vertex belongs to one part; each triangle follows the majority vote.
    tri_parts = []
    for mi, mesh in enumerate(meshes):
        vp = [part_of(joints[max(((mesh["weights"][k]["joint"], mesh["weights"][k]["w"])
                                   for k in range(v["start"], v["start"] + v["count"])),
                                  key=lambda t: t[1])[0]]["name"], model) for v in mesh["verts"]]
        tp = []
        for t in mesh["tris"]:
            votes = [vp[t[0]], vp[t[1]], vp[t[2]]]
            best = max(("head", "torso", "armR", "armL", "legR", "legL", "skip"),
                       key=lambda p: votes.count(p))
            if best == "head":
                c = (bind[mi][t[0]] + bind[mi][t[1]] + bind[mi][t[2]]) / 3.0
                if np.linalg.norm(c - head_pos) > head_radius:
                    best = "torso"
            tp.append(best)
        tri_parts.append(tp)

    skin = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
    for part, (rects, rot_key) in PARTS.items():
        R = ROT[rot_key]
        # rotate this part's geometry once (translation does not matter for ortho renders)
        PP = []
        for mi, mesh in enumerate(meshes):
            P = bind[mi] @ R.T
            tris = [t for t, tp in zip(mesh["tris"], tri_parts[mi]) if tp == part]
            if tris:
                PP.append((P, tris, [v["uv"] for v in mesh["verts"]]))
        if not PP:
            continue
        for view, (axis, up, flip) in VIEWS.items():
            rgb, mask = md5b.render(PP, textures, axis, up, size=size, return_mask=True)
            x, y, w, h = rects[view]
            keep_top = 0.46 if part == "head" and view in ("front", "back", "left", "right") else None
            img = crop_and_fit(rgb, mask, w, h, flip, keep_top)
            skin.paste(img.convert("RGBA"), (x, y))

    # The painted face from the atlas is more readable on an 8x8 head than a
    # downscaled 3D close-up.
    if model in FACE_CROPS:
        fn, (fx, fy, fw, fh) = FACE_CROPS[model]
        face = Image.open(os.path.join(root, fn)).convert("RGB").crop((fx, fy, fx + fw, fy + fh))
        face = face.resize((8, 8), Image.LANCZOS)
        if COLOR_MODE:
            a = np.asarray(face).astype(np.float32)
            lum = 0.2126 * a[:, :, 0] + 0.7152 * a[:, :, 1] + 0.0722 * a[:, :, 2]
            hi = max(1.0, float(np.percentile(lum, 98)))
            face = Image.fromarray(np.clip(a * (210.0 / hi), 0, 255).astype(np.uint8), "RGB")
        else:
            face = ImageOps.autocontrast(face, cutoff=1)
        skin.paste(face.convert("RGBA"), (HEAD["front"][0], HEAD["front"][1]))
    return skin


# --------------------------------------------------------------------------- grey / team tints

def to_gray(skin: Image.Image) -> Image.Image:
    rgba = np.asarray(skin.convert("RGBA"))
    a = rgba[:, :, :3].astype(np.float32)
    alpha = rgba[:, :, 3]
    lum = 0.2126 * a[:, :, 0] + 0.7152 * a[:, :, 1] + 0.0722 * a[:, :, 2]
    # Lift the very dark Sauerbraten lightmaps into a usable skin range.
    lo, hi = np.percentile(lum, 2), np.percentile(lum, 98)
    if hi - lo < 1:
        hi = lo + 1
    lum = (lum - lo) / (hi - lo)
    lum = np.clip(lum, 0, 1) ** 1.08
    lum = 36 + lum * 176
    out = np.dstack([lum, lum, lum, alpha]).astype(np.uint8)
    return Image.fromarray(out, "RGBA")


TEAM_TINTS = {
    "red": (1.00, 0.28, 0.26),
    "blue": (0.30, 0.48, 1.00),
    "green": (0.30, 0.90, 0.38),
}


def tint(gray: Image.Image, rgb: tuple[float, float, float]) -> Image.Image:
    arr = np.asarray(gray.convert("RGBA"))
    a = arr[:, :, :3].astype(np.float32) / 255.0
    alpha = arr[:, :, 3]
    out = a * np.asarray(rgb, np.float32)
    # Keep highlights from becoming muddy.
    out = np.clip(out, 0, 1) ** 0.92
    return Image.fromarray(np.dstack([(out * 255).astype(np.uint8), alpha]), "RGBA")


def main() -> None:
    global COLOR_MODE
    if len(sys.argv) < 3:
        print("usage: python skinforge.py <packages/models> <out-dir> [model ...]")
        raise SystemExit(2)
    models_dir, out_dir = sys.argv[1], sys.argv[2]
    names = sys.argv[3:] or list(MODELS)
    os.makedirs(out_dir, exist_ok=True)
    for name in names:
        if name not in MODELS:
            print("unknown model", name)
            continue
        print("building", name, "...")
        COLOR_MODE = True
        colour = build_skin(name, models_dir)
        colour.save(os.path.join(out_dir, f"{name}_color.png"))
        COLOR_MODE = False
        skin = build_skin(name, models_dir)
        gray = to_gray(skin)
        gray.save(os.path.join(out_dir, f"{name}_gray.png"))
        for team, rgb in TEAM_TINTS.items():
            tint(gray, rgb).save(os.path.join(out_dir, f"{name}_{team}.png"))
        # enlarged preview of the flat sheet
        skin.resize((512, 512), Image.NEAREST).save(os.path.join(out_dir, f"{name}_sheet.png"))
        print("  ->", os.path.join(out_dir, f"{name}_gray.png"))


if __name__ == "__main__":
    main()

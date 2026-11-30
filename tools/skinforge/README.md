# skinforge

Turns Cube 2: Sauerbraten player models into 64×64 Minecraft skins.

```bash
python -m pip install pillow numpy
python skinforge.py <sauerbraten>/packages/models <out-dir> [model ...]
```

Without model names all five 2020 playermodels are built:

| id | playermodel index | format | default |
|---|---:|---|---|
| `mrfixit` | 0 | MD5 | ✔ (Sauerbraten default) |
| `snoutx10k` | 1 | MD5 | |
| `ogro2` | 2 | IQM | |
| `inky` | 3 | MD5 | |
| `captaincannon` | 4 | MD5 | |

Output per model: `<model>_color.png` (original colours), `<model>_gray.png`,
`<model>_red.png`, `<model>_blue.png`, `<model>_green.png` plus a 512×512 flat
preview.

## Pipeline

1. **`md5b.py`** – Sauerbraten-conform MD5 loader. It reproduces the coordinate
   conversions from `src/engine/md5.h` (negated Y positions, negated X/Z
   quaternion components, `restorew()` with the negative root) and builds the
   bind-pose vertices exactly like `md5mesh::buildverts`.
2. **`iqm.py`** – the packed IQM header used by Sauerbraten (`src/engine/iqm.h`),
   including blend indices/weights. Ogro 2 stores its bind pose in the mesh, so
   no skinning is needed.
3. **part classification** – each vertex belongs to the part of its strongest
   joint; each triangle follows the majority of its vertices. Joint names are
   matched for `Head/Ear/Eye/..., UpperArm/Forearm/Hand/Finger/..., Thigh/
   Shin/Foot/Toe/Hip...` (and the IQM spellings `Bicep`, `Calf`, `Upper_Leg`, …).
4. **orientation** – the Sauerbraten models face `-X`, up is `+Z`. A rotation
   maps that to Minecraft's `-Z` forward / `+Y` up. Arms are T-posed, so each
   arm gets its own rotation that maps the source arm direction to `-Y`.
5. **render** – a small z-buffered orthographic triangle rasterizer renders each
   part from the six cuboid directions. The silhouette is edge-extended into
   the background, median-filtered, posterised and downsampled. Side faces are
   mirrored to match the vanilla skin net.
6. **face** – an 8×8 crop of the painted face from the atlas is pasted over the
   head front, because a downscaled 3D close-up loses the eyes/teeth.
7. **gray + tint** – luminance is normalised, lifted into a usable range and
   multiplied by the team colour.

## Files

- `skinforge.py` – main pipeline / CLI
- `md5b.py` – MD5 parser + rasterizer
- `iqm.py` – IQM parser
- `mcpreview.py` – renders a skin on the vanilla player cuboids (preview only)
- `make_previews.py` – contact sheets used in `skins/sauerbraten/previews`
- `build_pack.py` – packs the generated skins into a Minecraft resource pack
- `upload_textures.py` – uploads the PNGs to MineSkin and writes the signed
  `value`/`signature` pairs used by the proxy (`textures.json`). This is what
  lets the proxy hand out skins without a resource pack.

The tool does not ship Sauerbraten assets. Point it at a checkout of
`packages/models`; see `skins/sauerbraten/README.md` for the sparse clone
command.

## Notes

- Skins are **classic/wide** (4 px arms), not slim.
- The generator assumes the bind pose is upright with the face on `-X`; this is
  true for the five 2020 playermodels.
- The team tints are intentionally simple multipliers. Keep the grayscale PNG
  if you want to do the tinting in the proxy/resource pack instead.
- Source assets are CC-BY-NC / CC-BY / Quake II derived; see `NOTICE.md`.

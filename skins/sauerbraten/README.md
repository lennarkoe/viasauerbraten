# Sauerbraten skins for Minecraft

64×64 Minecraft (classic/wide) player skins derived from the five player models
of **Cube 2: Sauerbraten** (2020 edition):

| Index | Model | Notes |
|---:|---|---|
| 0 | **Mr. Fixit** | Sauerbraten's default playermodel (`playermodel 0`) |
| 1 | Snout x10k | |
| 2 | Ogro 2 | the classic green Ogro |
| 3 | Inky | |
| 4 | Captain Cannon | |

Each model exists in five variants:

- `*_color.png` – the original Sauerbraten texture colours (use this for the
  classic look)
- `*_gray.png` – neutral grayscale, meant to be tinted at runtime
- `*_red.png`, `*_blue.png`, `*_green.png` – the same skin tinted for the three
  Sauerbraten team colours

`default_*.png` is an alias of the **Mr. Fixit** set (the default Sauerbraten
skin). If you just want a skin for yourself, upload `default_color.png` for the
original look or `default_gray.png` if you want to tint it.

## Previews

| | |
|---|---|
| ![all models](previews/preview_gray_all.png) | ![default teams](previews/preview_default_teams.png) |

`previews/preview_flat_all.png` shows the raw 64×64 UV sheets.

## Using the skins

The proxy uses the signed texture data in `textures.json` **directly** — no
resource pack is needed:

- **Local player** – always the **blue** variant of your configured Sauerbraten
  playermodel (default: Mr. Fixit, model 0). You can also upload
  `default_blue.png` in the Minecraft launcher.
- **Remote players** – in team modes (CTF/capture/collect) your team is always
  **blue** and the enemy is always **red**. **Green is only used in FFA**, where
  everyone gets a stable red/blue/green colour of their own. No client mod, no
  pack.

`textures.json` contains MineSkin-generated `value`/`signature` pairs; the
textures are hosted on `textures.minecraft.net`, which vanilla clients accept.
`upload_textures.py` regenerates that file after you rebuild the PNGs.

For other servers / manual use:

1. **Your own player** – upload `default_color.png` (original) or
   `default_gray.png` (tintable) as your Minecraft skin.
2. **Resource pack (optional)** – a ready-made pack is included as
   `sauerbraten-skins.zip`. Put it at
   `assets/minecraft/textures/entity/player/wide/sauer/<model>_<team>.png` and
   reference it from a `PlayerSkin.Patch`, e.g.
   `Key.key("minecraft", "entity/player/wide/sauer/mrfixit_red")`. Rebuild it
   with
   `python tools/skinforge/build_pack.py skins/sauerbraten skins/sauerbraten/sauerbraten-skins.zip`.
3. **Server-side tinting** – use the gray texture and multiply it with the team
   colour. The generated variants use these factors:

   | Team | RGB multiplier |
   |---|---|
   | red | `(1.00, 0.28, 0.26)` |
   | blue | `(0.30, 0.48, 1.00)` |
   | green | `(0.30, 0.90, 0.38)` |

The grayscale conversion keeps the luminance (armour edges, face, straps), so a
simple multiply tint stays readable.

## How they were generated

The skins are **not hand-drawn**. The generator in `tools/skinforge/`:

1. parses the original MD5/IQM player meshes and their skin atlases,
2. splits the bind-pose geometry into head / torso / arms / legs using the
   joint weights,
3. rotates each part into the Minecraft player orientation,
4. renders each part from the six Minecraft cuboid directions, fills the
   background by edge propagation and downsamples it into the vanilla 64×64 UV
   layout,
5. replaces the 8×8 face with a crop of the painted face from the atlas,
6. converts the result to luminance and writes the red/blue/green tints,
7. uploads the PNGs to MineSkin (`upload_textures.py`) and stores the signed
   `value`/`signature` pairs in `textures.json`. The proxy uses those pairs
   directly, so players get the skins without a resource pack.

To regenerate (requires a Sauerbraten checkout with `packages/models`):

```bash
python -m pip install pillow numpy
git clone --depth 1 --filter=blob:none --sparse https://github.com/embeddedc/sauerbraten.git sauerbraten
git -C sauerbraten sparse-checkout set packages/models
python tools/skinforge/skinforge.py sauerbraten/packages/models skins/sauerbraten
```

## Licence / attribution

The source models and textures are the work of the Sauerbraten community
(John "geartrooper" Siar, Anthony Cord, Nieb, Magarnigal, Ogro_Fix, Deranged
and others). See `NOTICE.md` in the repository root. Mr. Fixit, Inky and
Captain Cannon are **CC-BY-NC 3.0**, Snout x10k is **CC-BY 3.0**, and Ogro 2
is derived from the Quake II Ogro model. These derived skins are therefore
for **non-commercial** use with attribution.

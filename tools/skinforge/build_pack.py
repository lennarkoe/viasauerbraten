"""Build a resource pack containing the generated Sauerbraten skins.

Usage:
    python build_pack.py <skins-dir> <out.zip>

The textures are placed under
    assets/minecraft/textures/entity/player/wide/sauer/<name>.png
so a server can reference them with
    PlayerSkin.Patch(Key.key("minecraft", "entity/player/wide/sauer/mrfixit_red"))
"""
from __future__ import annotations

import json
import os
import sys
import zipfile

PACK_META = {
    "pack": {
        "pack_format": 64,
        "description": "Sauerbraten playermodel skins (gray + team tints)",
        "supported_formats": {"min_inclusive": 15, "max_inclusive": 999},
    }
}


def main() -> None:
    if len(sys.argv) != 3:
        print(__doc__)
        raise SystemExit(2)
    skins_dir, out_zip = sys.argv[1], sys.argv[2]
    if not os.path.isdir(skins_dir):
        raise SystemExit(f"not a directory: {skins_dir}")

    with zipfile.ZipFile(out_zip, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("pack.mcmeta", json.dumps(PACK_META, indent=2))
        count = 0
        for name in sorted(os.listdir(skins_dir)):
            if not name.endswith(".png"):
                continue
            path = os.path.join(skins_dir, name)
            arc = f"assets/minecraft/textures/entity/player/wide/sauer/{name}"
            z.write(path, arc)
            count += 1
        print(f"{count} skins -> {out_zip}")
        print("keys: minecraft:entity/player/wide/sauer/<file-without-.png>")


if __name__ == "__main__":
    main()

"""Upload the generated skins to MineSkin and store Mojang-signed texture data.

MineSkin returns a signed `value`/`signature` pair whose texture URL lives on
textures.minecraft.net, so vanilla clients accept it without a resource pack.

Usage:
    python upload_textures.py <skins-dir> [out.json]

The public API allows ~10 requests/minute and 60/hour; the script waits between
requests and writes progress after every upload.
"""
from __future__ import annotations

import json
import os
import sys
import time

import requests

API = "https://api.mineskin.org/v2/generate"
USER_AGENT = "viasauerbraten-skinforge/1.0"


def upload(path: str) -> dict:
    with open(path, "rb") as f:
        files = {"file": (os.path.basename(path), f, "image/png")}
        data = {"variant": "classic", "visibility": "unlisted", "name": os.path.basename(path)}
        r = requests.post(API, files=files, data=data,
                          headers={"User-Agent": USER_AGENT}, timeout=120)
    if r.status_code == 429:
        retry = 20
        try:
            retry = max(2, int(r.json()["rateLimit"]["delay"]["seconds"]) + 2)
        except Exception:
            pass
        print(f"  rate limited, waiting {retry}s")
        time.sleep(retry)
        return upload(path)
    r.raise_for_status()
    j = r.json()
    if not j.get("success"):
        raise RuntimeError(j)
    tex = j["skin"]["texture"]["data"]
    return {"value": tex["value"], "signature": tex["signature"],
            "url": j["skin"]["texture"]["url"]["skin"],
            "duplicate": bool(j["skin"].get("duplicate"))}


def main() -> None:
    if len(sys.argv) < 2:
        print(__doc__)
        raise SystemExit(2)
    skins_dir = sys.argv[1]
    out = sys.argv[2] if len(sys.argv) > 2 else os.path.join(skins_dir, "textures.json")
    existing = {}
    if os.path.exists(out):
        existing = json.load(open(out, encoding="utf-8"))

    names = []
    for model in ("mrfixit", "snoutx10k", "ogro2", "inky", "captaincannon"):
        for variant in ("color", "gray", "red", "blue", "green"):
            names.append(f"{model}_{variant}.png")

    for i, name in enumerate(names, 1):
        key = name[:-4]
        if key in existing and existing[key].get("value"):
            print(f"[{i}/{len(names)}] {key}: cached")
            continue
        path = os.path.join(skins_dir, name)
        print(f"[{i}/{len(names)}] {key}: uploading ...", flush=True)
        result = upload(path)
        existing[key] = result
        with open(out, "w", encoding="utf-8") as f:
            json.dump(existing, f, indent=2, ensure_ascii=False)
            f.write("\n")
        print(f"  ok {result['url']}")
        time.sleep(7)
    print("done ->", out)


if __name__ == "__main__":
    main()

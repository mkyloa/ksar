#!/usr/bin/env python3
"""Build assets/themes.json from Omarchy's themes (basecamp/omarchy, MIT).

Every Omarchy theme has themes/<name>/colors.toml with the same keys. This fetches
them all with `gh api` and writes one small JSON file the launcher reads.
Run again to pick up new themes: python3 tools/themes.py
"""
import base64
import json
import os
import subprocess
import tomllib

REPO = "basecamp/omarchy"
ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")


def gh(path, jq=None):
    cmd = ["gh", "api", f"repos/{REPO}/contents/{path}"]
    if jq:
        cmd += ["--jq", jq]
    return subprocess.run(cmd, check=True, capture_output=True, text=True).stdout


def gh_file(path):
    return base64.b64decode(gh(path, ".content"))


names = gh("themes", '.[] | select(.type == "dir") | .name').split()
themes = {}
for name in names:
    try:
        colors = tomllib.loads(gh_file(f"themes/{name}/colors.toml").decode())
    except subprocess.CalledProcessError:
        print("skip (no colors.toml):", name)
        continue
    themes[name] = {k: v for k, v in colors.items() if isinstance(v, str)}

# Gruvbox first (the default, as in Erg), the rest alphabetically.
order = ["gruvbox"] + sorted(n for n in themes if n != "gruvbox")
out = os.path.join(ROOT, "assets", "themes.json")
os.makedirs(os.path.dirname(out), exist_ok=True)
with open(out, "w") as f:
    json.dump({"source": f"https://github.com/{REPO} (MIT)", "order": order, "themes": themes}, f, separators=(",", ":"))
print(f"{len(themes)} themes -> {out}")


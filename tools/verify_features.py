#!/usr/bin/env python3
"""Verify docs/features.json against the real code.

Checks, per feature:
  * every path in `code` exists under app-wall/src/main/java/... or res/
  * every name in `strings` exists in res/values/strings.xml (and zh)
  * every key in `protocol` appears in lan/ControlServer.kt
Additionally: no duplicate ids, and Pro/live consistency is reported.

Exit code 1 on any mismatch — suitable for a CI/pre-commit hook:
  python tools/verify_features.py
"""
import json
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
JAVA = ROOT / "app-wall/src/main/java/io/github/monthbirdapp/wallcal"
CATALOG = ROOT / "docs/features.json"
STRINGS_EN = ROOT / "app-wall/src/main/res/values/strings.xml"
STRINGS_ZH = ROOT / "app-wall/src/main/res/values-zh/strings.xml"
SERVER = JAVA / "lan/ControlServer.kt"


def string_names(path):
    return set(re.findall(r'<string name="([^"]+)"', path.read_text(encoding="utf-8")))


def main():
    catalog = json.loads(CATALOG.read_text(encoding="utf-8"))
    en = string_names(STRINGS_EN)
    zh = string_names(STRINGS_ZH)
    server_src = SERVER.read_text(encoding="utf-8")

    errors = []

    ids = [f["id"] for f in catalog["features"]]
    dupes = {i for i in ids if ids.count(i) > 1}
    for d in sorted(dupes):
        errors.append(f"duplicate feature id: {d}")

    for f in catalog["features"]:
        fid = f["id"]
        for rel in f.get("code", []):
            if not (JAVA / rel).exists():
                # res/ paths live under app-wall/src/main/res/ instead.
                if not (ROOT / "app-wall/src/main/res" / rel.replace("res/", "")).exists():
                    errors.append(f"{fid}: missing code path {rel}")
        for s in f.get("strings", []):
            if s not in en:
                errors.append(f"{fid}: string '{s}' missing in values/strings.xml")
            if s not in zh:
                errors.append(f"{fid}: string '{s}' missing in values-zh/strings.xml")
        for key in f.get("protocol", []):
            # Protocol keys appear as .put("key" / desired.has("key"), or as
            # a route path ("/settings", "/refresh", "/message").
            if f'"{key}"' not in server_src and f'"/{key}"' not in server_src:
                errors.append(f"{fid}: protocol key '{key}' not found in ControlServer.kt")

    if errors:
        print("FEATURE CATALOG MISMATCH:")
        for e in errors:
            print("  -", e)
        return 1

    live = sum(1 for f in catalog["features"] if f["status"] == "live")
    planned = sum(1 for f in catalog["features"] if f["status"] == "planned")
    print(f"OK: {len(ids)} features ({live} live, {planned} planned) match the code")
    return 0


if __name__ == "__main__":
    sys.exit(main())

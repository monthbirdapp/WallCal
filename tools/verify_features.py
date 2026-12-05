#!/usr/bin/env python3
"""Verify docs/features.json against the real code.

Checks, per feature:
  * every path in `code` exists under app-wall/src/main/java/... or res/
  * every name in `strings` exists in res/values/strings.xml (and zh)
  * every key in `protocol` appears in the LAN layer (app-wall's adapter plus
    the :hub route package, where the handlers now live)
  * if any of acceptance/platforms/tests is present, all three are valid
    (tests are existing paths or `manual: ...` anchors)
Additionally: no duplicate ids, and Pro/live consistency is reported.

Features without acceptance criteria produce a warning; `--strict` turns
those warnings into errors (use it once the catalog migration is complete).

Exit code 1 on any mismatch — suitable for a CI/pre-commit hook:
  python tools/verify_features.py [--strict]
"""
import json
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
JAVA = ROOT / "app-wall/src/main/java/com/monthbird/app"
CATALOG = ROOT / "docs/features.json"
STRINGS_EN = ROOT / "app-wall/src/main/res/values/strings.xml"
STRINGS_ZH = ROOT / "app-wall/src/main/res/values-zh/strings.xml"
# Protocol keys live in the route classes, not the transport. Those classes moved
# to :hub so a headless host can serve the same wire format; the app keeps only
# the NanoHTTPD adapter. Scan both, so a key is found wherever its handler sits.
LAN_DIRS = [
    JAVA / "lan",
    ROOT / "hub/src/jvmCommonMain/kotlin/com/monthbird/app/hub/lan",
]
# Since the protobuf migration a setting is no longer a string literal in a
# route: it is a field of the published contract, and the routes only build and
# read those messages. A protocol key is therefore satisfied by the schema OR by
# the route layer (paths, and anything the schema cannot express).
CONTRACT = ROOT / "contract/proto/contract/v0/hub_api.proto"

SURFACES = {"wall", "controller"}
# How a feature is driven. "microphone" joins the list with voice input: it is a
# real input surface with its own permission and its own failure modes, not a
# kind of touch.
INPUTS = {"touch", "dpad", "remote", "microphone"}


def string_names(path):
    return set(re.findall(r'<string name="([^"]+)"', path.read_text(encoding="utf-8")))


def main():
    strict = "--strict" in sys.argv[1:]
    catalog = json.loads(CATALOG.read_text(encoding="utf-8"))
    en = string_names(STRINGS_EN)
    zh = string_names(STRINGS_ZH)
    server_src = "\n".join(
        p.read_text(encoding="utf-8")
        for d in LAN_DIRS
        for p in sorted(d.glob("*.kt"))
    )
    contract_src = CONTRACT.read_text(encoding="utf-8")

    errors = []
    warnings = []

    ids = [f["id"] for f in catalog["features"]]
    dupes = {i for i in ids if ids.count(i) > 1}
    for d in sorted(dupes):
        errors.append(f"duplicate feature id: {d}")

    for f in catalog["features"]:
        fid = f["id"]
        for rel in f.get("code", []):
            # Paths are relative to the app source root by default. A feature
            # owned by a shared module states a repo-relative path instead, so
            # the catalog keeps pointing at the real owner rather than at a
            # launcher file that merely calls into it.
            if (JAVA / rel).exists() or (ROOT / rel).exists():
                continue
            # res/ paths live under app-wall/src/main/res/ instead.
            if (ROOT / "app-wall/src/main/res" / rel.replace("res/", "")).exists():
                continue
            errors.append(f"{fid}: missing code path {rel}")
        for s in f.get("strings", []):
            if s not in en:
                errors.append(f"{fid}: string '{s}' missing in values/strings.xml")
            if s not in zh:
                errors.append(f"{fid}: string '{s}' missing in values-zh/strings.xml")
        for key in f.get("protocol", []):
            # A protocol key is a route path ("/settings") or a field of the
            # contract. Anything else would be a key the hub cannot read.
            if f'"/{key}"' in server_src:
                continue
            if re.search(rf"\b{re.escape(key)}\s*=\s*\d+\s*;", contract_src):
                continue
            errors.append(
                f"{fid}: protocol key '{key}' is neither a route nor a contract field"
            )

        has_spec = any(k in f for k in ("acceptance", "platforms", "tests"))
        if has_spec:
            acceptance = f.get("acceptance")
            if not isinstance(acceptance, list) or not acceptance:
                errors.append(f"{fid}: acceptance must be a non-empty list")
            else:
                for i, item in enumerate(acceptance):
                    if not isinstance(item, str) or not item.strip():
                        errors.append(f"{fid}: acceptance[{i}] must be a non-empty string")

            platforms = f.get("platforms")
            if not isinstance(platforms, dict) or not platforms:
                errors.append(f"{fid}: platforms must be a non-empty object")
            else:
                for surface, spec in platforms.items():
                    if surface not in SURFACES:
                        errors.append(f"{fid}: unknown surface '{surface}' in platforms")
                    if not isinstance(spec, dict):
                        errors.append(f"{fid}: platforms.{surface} must be an object")
                        continue
                    if not isinstance(spec.get("min_api"), int):
                        errors.append(f"{fid}: platforms.{surface}.min_api must be an int")
                    inputs = spec.get("input")
                    if not isinstance(inputs, list) or not inputs:
                        errors.append(f"{fid}: platforms.{surface}.input must be a non-empty list")
                    else:
                        for item in inputs:
                            if item not in INPUTS:
                                errors.append(
                                    f"{fid}: platforms.{surface}.input has unknown '{item}'"
                                )

            tests = f.get("tests")
            if not isinstance(tests, list) or not tests:
                errors.append(f"{fid}: tests must be a non-empty list")
            else:
                for t in tests:
                    if not isinstance(t, str) or not t.strip():
                        errors.append(f"{fid}: tests entries must be non-empty strings")
                    elif not t.startswith("manual:") and not (ROOT / t).exists():
                        errors.append(f"{fid}: test anchor not found: {t}")
        elif f["status"] == "live":
            warnings.append(f"{fid}: live feature has no acceptance criteria")

    if warnings:
        print("FEATURE SPEC WARNINGS:")
        for w in warnings:
            print("  -", w)
        if strict:
            errors.extend(f"strict: {w}" for w in warnings)

    if errors:
        print("FEATURE CATALOG MISMATCH:")
        for e in errors:
            print("  -", e)
        return 1

    live = sum(1 for f in catalog["features"] if f["status"] == "live")
    planned = sum(1 for f in catalog["features"] if f["status"] == "planned")
    specified = sum(1 for f in catalog["features"] if f.get("acceptance"))
    print(
        f"OK: {len(ids)} features ({live} live, {planned} planned), "
        f"{specified} with acceptance criteria"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())

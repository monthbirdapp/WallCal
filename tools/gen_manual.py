#!/usr/bin/env python3
"""Generate the product manual and the free/Pro tier map from docs/features.json.

Single source of truth: docs/features.json. Everything else here is output —
never edit the generated files by hand.

Outputs (private, outside the public repo):
  ../docs/WallCal/MANUAL.zh.md                     (Chinese user manual)
  ../docs/WallCal/MANUAL.en.md                     (English user manual)
  ../docs/WallCal/SPEC.md                          (behavior spec: acceptance criteria)
  ../docs/WallCal/TESTPLAN.md                      (checklist generated from the spec)
  app-wall/src/main/java/com/monthbird/app/feature/FeatureTiers.kt
                                                   (generated tier map for gating)

Run from the repo root:  python tools/gen_manual.py
Never touches code semantics: the catalog itself is verified by
tools/verify_features.py against the real sources.
"""
import json
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
CATALOG = ROOT / "docs" / "features.json"
# Design/spec docs are private: kept beside the repos, never in the public tree.
DOCS_OUT = ROOT.parent / "docs" / "WallCal"

SURFACES = {
    "zh": [
        ("wall", "挂墙日历（平板）"),
        ("controller", "手机控制端"),
    ],
    "en": [
        ("wall", "Wall calendar (tablet)"),
        ("controller", "Phone controller"),
    ],
}

SCOPE_LABEL = {
    "zh": {"free": "基础版", "pro": "Pro 版"},
    "en": {"free": "Free", "pro": "Pro"},
}
STATUS_LABEL = {
    "zh": {"live": "已上线", "planned": "规划中"},
    "en": {"live": "Live", "planned": "Planned"},
}


def load():
    with open(CATALOG, encoding="utf-8") as fh:
        return json.load(fh)


def render_manual(catalog, lang):
    L = SCOPE_LABEL[lang]
    S = STATUS_LABEL[lang]
    out = []
    title = "Monthbird 产品使用说明书" if lang == "zh" else "Monthbird User Manual"
    out.append(f"# {title}\n")
    out.append(
        "> 本文档由 `docs/features.json` 自动生成，请勿手工编辑。"
        "修改功能描述请改 catalog 后运行 `python tools/gen_manual.py`。\n"
        if lang == "zh"
        else "> Generated from `docs/features.json` — do not edit by hand. "
        "Change the catalog and run `python tools/gen_manual.py`.\n"
    )

    features = catalog["features"]
    live = [f for f in features if f["status"] == "live"]
    planned = [f for f in features if f["status"] == "planned"]

    for surface, heading in SURFACES[lang]:
        section = [f for f in live if f["surface"] in (surface, "both")]
        if not section:
            continue
        out.append(f"## {heading}\n")
        for f in section:
            scope = L[f["scope"]]
            out.append(f"### {f['title'][lang]}  \n`{scope}`\n")
            out.append(f["desc"][lang] + "\n")

    if planned:
        out.append("## " + ("规划与 Pro 版" if lang == "zh" else "Planned and Pro") + "\n")
        for f in planned:
            out.append(f"### {f['title'][lang]}  \n`{L[f['scope']]} · {S[f['status']]}`\n")
            out.append(f["desc"][lang] + "\n")

    # Developer appendix: feature -> code anchors, so docs can be checked
    # against the implementation.
    out.append("## " + ("附录：功能与代码对照" if lang == "zh" else "Appendix: features and code") + "\n")
    out.append(("| 功能 | 版本 | 代码 | 协议字段 |" if lang == "zh"
                else "| Feature | Tier | Code | Protocol |") + "\n|---|---|---|---|\n")
    for f in features:
        code = ", ".join(f"`{c}`" for c in f["code"]) or "—"
        proto = ", ".join(f"`{p}`" for p in f["protocol"]) or "—"
        out.append(f"| {f['title'][lang]} | {L[f['scope']]} | {code} | {proto} |\n")
    return "".join(out)


def platform_text(feature):
    parts = []
    for surface, spec in (feature.get("platforms") or {}).items():
        inputs = ", ".join(spec.get("input") or ["touch"])
        parts.append(f"{surface}: API {spec.get('min_api', '?')}+ ({inputs})")
    return "; ".join(parts) or "not specified"


def render_spec(catalog):
    """Behavior spec: what must be true, per feature, in testable language.

    Only features with `acceptance` appear; the rest are listed at the bottom
    so the gap stays visible while the catalog is migrated.
    """
    out = ["# Monthbird behavior spec\n"]
    out.append(
        "> Generated from `docs/features.json` — do not edit by hand. "
        "Acceptance criteria are written for both humans and agents; "
        "change the catalog and rerun `python tools/gen_manual.py`.\n"
    )
    out.append(
        "Platforms list the minimum API and input model per surface. "
        "A criterion is met only when it holds on every listed platform.\n"
    )
    specified = [f for f in catalog["features"] if f.get("acceptance")]
    missing = [f for f in catalog["features"] if not f.get("acceptance")]

    for f in specified:
        out.append(f"## {f['id']} — {f['title']['en']}\n")
        out.append(
            f"Surface: {f['surface']} · Tier: {f['scope']} · "
            f"Status: {f['status']} · Platforms: {platform_text(f)}\n"
        )
        out.append("Code: " + (", ".join(f"`{c}`" for c in f.get("code", [])) or "—") + "\n")
        out.append("Protocol: " + (", ".join(f"`{p}`" for p in f.get("protocol", [])) or "—") + "\n")
        out.append("\n### Acceptance\n\n")
        for item in f["acceptance"]:
            out.append(f"- [ ] {item}\n")
        if f.get("tests"):
            out.append("\n### Test anchors\n\n")
            for t in f["tests"]:
                out.append(f"- `{t}`\n")
        out.append("\n")

    if missing:
        out.append("## Not yet specified\n\n")
        out.append(
            f"{len(missing)} features still need acceptance criteria. "
            "Add `acceptance`, `platforms` and `tests` to the catalog.\n\n"
        )
        out.append(", ".join(f"`{f['id']}`" for f in missing) + "\n")
    return "".join(out)


def render_testplan(catalog):
    out = ["# Monthbird test plan\n"]
    out.append(
        "> Generated from `docs/features.json`. One checkbox per acceptance "
        "criterion; copy this list into a test run and tick there — "
        "regenerating overwrites ticks.\n"
    )
    specified = [f for f in catalog["features"] if f.get("acceptance")]
    for f in specified:
        out.append(f"\n## {f['id']} — {f['title']['en']}\n\n")
        out.append(f"Platforms: {platform_text(f)}\n\n")
        for item in f["acceptance"]:
            out.append(f"- [ ] {item}\n")
        if f.get("tests"):
            out.append("\nAnchors: " + ", ".join(f"`{t}`" for t in f["tests"]) + "\n")
    return "".join(out)


def render_tiers(catalog):
    free = [f["id"] for f in catalog["features"] if f["scope"] == "free"]
    pro = [f["id"] for f in catalog["features"] if f["scope"] == "pro"]
    lines = [
        "// GENERATED FILE — do not edit.",
        "// Source: docs/features.json (run tools/gen_manual.py).",
        "package com.monthbird.app.feature",
        "",
        "/**",
        " * Feature tiers, generated from the feature catalog. Pro gating should",
        " * read this map through LicenseRepository when billing lands.",
        " */",
        "object FeatureTiers {",
        "    val FREE: Set<String> = setOf(",
    ]
    lines += [f'        "{fid}",' for fid in free]
    lines += ["    )", "", "    val PRO: Set<String> = setOf("]
    # Only the closing line: an extra `or ["    )"]` here produced a second
    # `)` whenever the Pro set was empty, which is every build that has not
    # gated anything yet — a generated file that fails to compile.
    lines += [f'        "{fid}",' for fid in pro]
    lines += ["    )", "", "    fun isPro(featureId: String): Boolean = featureId in PRO", "}"]
    return "\n".join(lines) + "\n"


def main():
    catalog = load()
    ids = [f["id"] for f in catalog["features"]]
    duplicates = {i for i in ids if ids.count(i) > 1}
    if duplicates:
        sys.exit(f"duplicate feature ids: {sorted(duplicates)}")

    pro_live = [f["id"] for f in catalog["features"] if f["scope"] == "pro" and f["status"] == "live"]
    if pro_live:
        print("note: Pro features marked live are not gated yet (LicenseRepository is a stub):", pro_live)

    DOCS_OUT.mkdir(parents=True, exist_ok=True)
    (DOCS_OUT / "MANUAL.zh.md").write_text(render_manual(catalog, "zh"), encoding="utf-8")
    (DOCS_OUT / "MANUAL.en.md").write_text(render_manual(catalog, "en"), encoding="utf-8")
    (DOCS_OUT / "SPEC.md").write_text(render_spec(catalog), encoding="utf-8")
    (DOCS_OUT / "TESTPLAN.md").write_text(render_testplan(catalog), encoding="utf-8")
    tiers = ROOT / "app-wall/src/main/java/com/monthbird/app/feature/FeatureTiers.kt"
    tiers.parent.mkdir(parents=True, exist_ok=True)
    tiers.write_text(render_tiers(catalog), encoding="utf-8")
    print(
        "generated: " + str(DOCS_OUT) + "/MANUAL.zh.md, MANUAL.en.md, "
        "SPEC.md, TESTPLAN.md, " + str(tiers.relative_to(ROOT))
    )


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Fail if the vendored contract has drifted from the published one.

The .proto files under contract/proto/contract/v0/ are a copy of the
DeviceCalendarCore contract. A copy is necessary — the app must build from a
clean clone with no extra repository — but an unchecked copy is how two
"identical" schemas quietly become different ones.

This check compares the vendored files byte-for-byte against a sibling checkout
of DeviceCalendarCore, when one is present. Missing sibling is not an error: a
public clone has no reason to hold both repos.
"""
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
VENDORED = ROOT / "contract/proto/contract/v0"
UPSTREAM = ROOT.parent / "DeviceCalendarCore/contract/v0"


def main() -> int:
    if not UPSTREAM.is_dir():
        print(f"contract check skipped: no checkout at {UPSTREAM}")
        return 0
    drifted = []
    for name in ("device_calendar_core.proto", "hub_api.proto"):
        mine = VENDORED / name
        theirs = UPSTREAM / name
        if not mine.is_file():
            drifted.append(f"{name}: missing from the vendored copy")
            continue
        if not theirs.is_file():
            drifted.append(f"{name}: missing upstream")
            continue
        if mine.read_bytes() != theirs.read_bytes():
            drifted.append(f"{name}: differs from {theirs}")
    if drifted:
        print("contract drift:")
        for line in drifted:
            print(f"  - {line}")
        print("copy the upstream file into contract/proto/contract/v0/ and re-run")
        return 1
    print("contract matches the published schema")
    return 0


if __name__ == "__main__":
    sys.exit(main())

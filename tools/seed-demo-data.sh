#!/usr/bin/env bash
# Seeds a hub with a month of demo events, over the LAN protocol.
#
# Why a script and not "add a few events by hand": every time the APK is
# reinstalled with a signature change the app's data is wiped, and a wall with
# no calendars shows the setup card instead of a month. That made "does the
# remote frame look right" impossible to answer without ten minutes of tapping.
# Re-running this is the whole setup.
#
#   ./tools/seed-demo-data.sh [host:port]      # default 127.0.0.1:8734
#
# Writes through POST /events with protobuf bodies encoded inline: no protoc,
# no jq, no SDK. Idempotent — it removes its own events by title first.
set -euo pipefail

HOST="${1:-127.0.0.1:8734}"
BASE="http://$HOST"

echo "seeding $BASE"

python - "$BASE" <<'PY'
import json, sys, urllib.request

base = sys.argv[1]


def varint(n):
    out = bytearray()
    while n > 127:
        out.append((n & 0x7F) | 0x80)
        n >>= 7
    out.append(n)
    return bytes(out)


def s(field, value):
    b = value.encode()
    return varint(field << 3 | 2) + varint(len(b)) + b


def i(field, value):
    return varint(field << 3 | 0) + varint(value)


def msg(field, body):
    return varint(field << 3 | 2) + varint(len(body)) + body


def date(y, m, d):
    return i(1, y) + i(2, m) + i(3, d)


# LocalEventInput: id=1 title=2 kind=3 date=4 all_day=5 start_minute=6
# duration_minutes=7 yearly=8 color_index=9 note=10 calendar_id=11
def event(title, day, all_day=True, start=0, dur=0, color=0, cal="family"):
    inner = s(2, title) + s(3, "personal") + msg(4, date(2026, 12, day))
    inner += i(5, 1 if all_day else 0)
    if not all_day:
        inner += i(6, start) + i(7, dur)
    inner += i(9, color) + s(11, cal)
    return msg(2, inner)  # EventWrite.add is field 2


# A month with something on most days, several days carrying 2-3 events so the
# "+N" overflow and the multi-line cells are exercised rather than assumed.
ITEMS = [
    ("妈妈 体检", 8, True, 0, 0, 0),
    ("团队周会", 8, False, 540, 60, 1),
    ("牙医", 9, False, 240, 45, 2),
    ("妹妹 钢琴课", 10, False, 960, 45, 3),
    ("爸爸 出差", 11, True, 0, 0, 1),
    ("家庭聚餐", 12, False, 1080, 120, 0),
    ("缴费 水电", 15, True, 0, 0, 4),
    ("读书会", 18, False, 1140, 90, 2),
    ("奶奶 生日", 20, True, 0, 0, 5),
    ("滑雪", 25, False, 480, 240, 1),
    ("期末汇报", 28, False, 600, 90, 3),
    ("跨年", 31, True, 0, 0, 0),
    ("晨跑", 6, False, 420, 30, 1),
    ("晚餐 火锅", 13, False, 1140, 90, 0),
    ("客户来访", 16, False, 840, 60, 2),
    ("外卖 送到", 4, False, 720, 0, 4),
]


def post(body):
    req = urllib.request.Request(base + "/events", data=body, method="POST")
    req.add_header("Content-Type", "application/x-protobuf")
    with urllib.request.urlopen(req, timeout=25) as resp:
        if resp.status != 200:
            raise SystemExit("POST /events failed: %s" % resp.status)


# Remove anything already carrying our titles, so re-running is not additive.
titles = {t for (t, *_rest) in ITEMS}
try:
    with urllib.request.urlopen(base + "/events", timeout=25) as resp:
        existing = json.load(resp).get("events", [])
except Exception as exc:
    raise SystemExit("cannot read /events: %s" % exc)

removed = 0
for e in existing:
    if e.get("title") in titles:
        eid = e["id"].encode()
        post(varint(3 << 3 | 2) + varint(len(eid)) + eid)  # EventWrite.remove
        removed += 1

for (title, day, all_day, start, dur, color) in ITEMS:
    post(event(title, day, all_day, start, dur, color))

print("removed %d stale, inserted %d" % (removed, len(ITEMS)))
PY

echo "done. fetch a frame:"
echo "  curl -s -o frame.png '$BASE/render?w=1280&h=800'"

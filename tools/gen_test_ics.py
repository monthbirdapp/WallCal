#!/usr/bin/env python3
"""Generate three months of dense test calendars for UI review.

Not shipped and not part of the product: it exists so the wall calendar can
be judged with realistic data (0–20 events a day, all-day items, recurring
series, long and short titles) instead of three lonely demo events.

  python tools/gen_test_ics.py            # writes testdata/*.ics
  ./tools/serve_test_ics.sh               # pushes them and serves on the emulator
"""
import argparse
import datetime as dt
import pathlib
import random

TODAY = dt.date(2026, 10, 17)
START = dt.date(2026, 9, 1)
END = dt.date(2026, 11, 30)

SHORT = ["Gym", "牙医", "钢琴", "菜场", "散步", "读绘本", "快递", "理发", "眼科", "游泳"]
MEDIUM = [
    "Team standup", "家长会", "周末露营装备清单", "和装修师傅确认瓷砖", "社区疫苗第二针",
    "物业费缴纳", "外婆生日蛋糕预订", "篮球训练", "英文绘本阅读", "幼儿园接送",
]
LONG = [
    "和产品、设计、测试一起评审下个季度的家庭共享日历方案",
    "去浦东机场接表姐一家顺便把年货带回家（记得带折叠推车）",
    "带小朋友去科技馆看机器人展并在附近吃晚饭——需要提前预约",
    "整理九月份所有发票并提交给财务，附上出差审批单和行程单",
    "小区业主委员会月度会议，讨论地下车库照明改造预算",
]
LOCATIONS = ["Home", "Office", "幼儿园", "社区中心", "医院 3F", "体育馆", "", "", ""]
DESCRIPTIONS = [
    "记得带水杯。",
    "带上合同和身份证复印件。",
    "",
    "如果下雨改到室内。",
    "联系人：王老师 138****2210。",
]


def esc(text: str) -> str:
    return text.replace("\\", "\\\\").replace(",", "\\,").replace(";", "\\;")


def stamp(d: dt.date, t: dt.time) -> str:
    return dt.datetime.combine(d, t).strftime("%Y%m%dT%H%M%S")


def event(uid, d: dt.date, start: dt.time, minutes: int, title: str, allday=False,
          rrule=None, seq=0, alarm=False) -> list[str]:
    lines = ["BEGIN:VEVENT", f"UID:{uid}@monthbird.test", f"DTSTAMP:20260901T000000Z"]
    if allday:
        lines.append(f"DTSTART;VALUE=DATE:{d:%Y%m%d}")
        lines.append(f"DTEND;VALUE=DATE:{d + dt.timedelta(days=1):%Y%m%d}")
    else:
        end = (dt.datetime.combine(d, start) + dt.timedelta(minutes=minutes)).time()
        lines.append(f"DTSTART:{stamp(d, start)}")
        lines.append(f"DTEND:{stamp(d, end) if end > start else stamp(d + dt.timedelta(days=1), end)}")
    lines.append(f"SUMMARY:{esc(title)}")
    loc = random.choice(LOCATIONS)
    if loc:
        lines.append(f"LOCATION:{esc(loc)}")
    desc = random.choice(DESCRIPTIONS)
    if desc:
        lines.append(f"DESCRIPTION:{esc(desc)}")
    if rrule:
        lines.append(f"RRULE:{rrule}")
    if seq:
        lines.append(f"SEQUENCE:{seq}")
    if alarm:
        lines += ["BEGIN:VALARM", "TRIGGER:-PT15M", "ACTION:DISPLAY", "DESCRIPTION:Reminder", "END:VALARM"]
    lines.append("END:VEVENT")
    return lines


def pick_title():
    r = random.random()
    if r < 0.35:
        return random.choice(SHORT)
    if r < 0.80:
        return random.choice(MEDIUM)
    return random.choice(LONG)


def fill(days, lo, hi, prefix, recurring_weekdays=(), all_day_rate=0.15):
    out = []
    n = 0
    # One recurring series, not one per day: a weekly VEVENT with DTSTART on
    # the first matching day already expands to every occurrence.
    if recurring_weekdays:
        start = next(d for d in days if d.weekday() == recurring_weekdays[0])
        out += event(f"{prefix}-rec", start, dt.time(9, 30), 15, "Team standup",
                     rrule="FREQ=WEEKLY;BYDAY=" +
                     ",".join("MO TU WE TH FR SA SU".split()[i] for i in recurring_weekdays))
    for d in days:
        for _ in range(random.randint(lo, hi)):
            n += 1
            if random.random() < all_day_rate:
                span = random.choice([1, 1, 1, 2])
                title = pick_title() + "（全天）"
                out += event(f"{prefix}-{n}", d, dt.time(0, 0), 0, title, allday=True)
            else:
                hour = random.choice([7, 8, 9, 10, 11, 12, 14, 15, 16, 17, 18, 19, 20, 21])
                minute = random.choice([0, 15, 30, 45])
                mins = random.choice([30, 45, 60, 90, 120])
                out += event(f"{prefix}-{n}", d, dt.time(hour, minute), mins, pick_title(),
                             alarm=random.random() < 0.2)
    return out


def write_ics(path, lines):
    """RFC 5545 wants CRLF; write bytes so no platform newline doubles it."""
    crlf = bytes([13, 10])
    path.write_bytes(crlf.join(line.encode("utf-8") for line in lines) + crlf)


def calendar(name, events):
    return ["BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Monthbird//Test//EN",
            "CALSCALE:GREGORIAN", f"X-WR-CALNAME:{name}"] + events + ["END:VCALENDAR"]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="testdata")
    ap.add_argument("--seed", type=int, default=20261017)
    # The default window is a fixed quarter so the output is reproducible.
    # Pass --month to centre it on the month being reviewed: the wall only
    # renders events near "today", and a fixture three months in the past
    # produces an empty grid that looks like a bug.
    ap.add_argument(
        "--month", help="YYYY-MM; generates the whole month centred on it",
        type=lambda s: dt.datetime.strptime(s, "%Y-%m").date(),
    )
    args = ap.parse_args()
    random.seed(args.seed)

    if args.month:
        first = args.month.replace(day=1)
        nm = (first.replace(day=28) + dt.timedelta(days=4)).replace(day=1)
        start, end = first, nm - dt.timedelta(days=1)
    else:
        start, end = START, END

    days = [start + dt.timedelta(days=i) for i in range((end - start).days + 1)]
    out = pathlib.Path(args.out)
    out.mkdir(parents=True, exist_ok=True)

    # Family: dense, 2–8 a day, all-day birthdays, a weekly swim class.
    fam = fill(days, 2, 8, "fam", recurring_weekdays=())
    for d in days:
        if d.day in (3, 18):  # birthdays / anniversaries
            fam += event(f"fam-bd-{d:%Y%m%d}", d, dt.time(0, 0), 0, "外婆生日" if d.day == 3 else "结婚纪念日",
                         allday=True)
    write_ics(out / "family.ics", calendar("Family", fam))

    # Work: weekday standup + meetings, 1–5 extra.
    work = fill(days, 1, 5, "work", recurring_weekdays=(0, 1, 2, 3, 4))
    write_ics(out / "work.ics", calendar("Work", work))

    # School: sparse, some days empty, multi-day all-day items.
    school = fill(days, 0, 4, "school", recurring_weekdays=(2,), all_day_rate=0.35)
    write_ics(out / "school.ics", calendar("School", school))

    total = sum(1 for f in ("family.ics", "work.ics", "school.ics")
                for line in (out / f).read_text(encoding="utf-8").split("BEGIN:VEVENT")[1:])
    print(f"wrote {out}/family.ics work.ics school.ics — {total} events over {len(days)} days")


if __name__ == "__main__":
    main()

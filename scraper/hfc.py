#!/usr/bin/env python3
"""
HFC (Hardcore Fighting Championship, Moscow) cards for data/events.json. Called by wiki.py.

HFC has no fight cards on English Wikipedia, so they come from three places:

  1. Sherdog's page for the promotion: upcoming cards, plus results from the last week.
     Fighters get their record, flag, nickname, age, height and team from their Sherdog page
     (kept in data/debug/hfc-cache.json, each fighter re-read weekly). Sherdog's photos are not
     free to reuse, so photos come from Wikimedia like everyone else's.
  2. Their YouTube channel (hfc_youtube.py): new full cards as they are released, and exact start
     times for anything scheduled ahead.
  3. data/manual-events.json: cards typed in by hand (e.g. from a poster). When Sherdog lists
     the same night, its fights and results are used and the hand-typed start time is kept.

manual-events.json is a list; only "title" and "date" are required:
  [{"title": "Hardcore MMA 109: A vs. B", "date": "2027-02-06", "time": "2027-02-06 19:00 Europe/Moscow",
    "city": "Moscow", "url": "https://...", "bouts": [
      {"a": "Name One", "b": "Name Two", "weight": "Lightweight", "section": "Main card", "title": false,
       "aUrl": "https://www.sherdog.com/fighter/...", "bUrl": ""}]}]
After changing it, run the "Update fight data" workflow to see the card straight away (else within 2 hours).
Main event first. "time" is the main card's start with the time zone of the venue; the app shows it
in the phone's own time zone. Without it the start is estimated and marked "(approx.)".
"""
import datetime as dt
import html
import json
import os
import re
import time

import requests

import hfc_youtube
import times
import wiki

SITE = "https://www.sherdog.com"
ORG_URL = SITE + "/organizations/Hardcore-Fighting-Championships-Russia-16741"
FIGHTER_DAYS = 7           # re-read a fighter's page this often
MAX_FIGHTERS_PER_RUN = 40  # the rest wait for the next run
DAY_MS = 86_400_000


def get(url):
    last = None
    for attempt in range(3):
        try:
            r = wiki.session.get(url, timeout=25)
            time.sleep(1)  # be polite
            if r.status_code == 200:
                r.encoding = "utf-8"
                return r.text
            last = f"HTTP {r.status_code}"
            if r.status_code in (403, 404):
                break
        except requests.RequestException as e:
            last = str(e)
        time.sleep(3 * (attempt + 1))
    raise wiki.ScrapeError(f"Could not load {url}: {last}")


def text(s):
    s = re.sub(r"<br\s*/?>", " ", s or "")
    return re.sub(r"\s+", " ", html.unescape(re.sub(r"<[^>]+>", " ", s))).strip()


def find(rx, s):
    m = re.search(rx, s or "", re.S)
    return m.group(1) if m else ""


# ---------------------------------------------------------------- Sherdog pages

def parse_org(page):
    """Promotion page -> [(date, title, url, city)], upcoming and recent."""
    if 'id="upcoming_tab"' not in page or 'id="recent_tab"' not in page:
        raise wiki.ScrapeError("Sherdog's HFC page has no events lists (layout changed?)")
    out = []
    for row in re.findall(r"<tr\b[^>]*schema\.org/Event[^>]*>(.*?)</tr>", page, re.S):
        day = find(r'itemprop="startDate" content="(\d{4}-\d{2}-\d{2})', row)
        href = find(r'itemprop="url" href="(/events/[^"]+)"', row)
        name = text(find(r'<span itemprop="name">(.*?)</span>', row))
        if day and href and name:
            title = re.sub(r"^Hardcore FC\s*-\s*", "", name)
            out.append((dt.date.fromisoformat(day), title, SITE + href,
                        text(find(r'<td itemprop="location">(.*?)</td>', row))))
    if not out:
        raise wiki.ScrapeError("No events could be read from Sherdog's HFC page (layout changed?)")
    return out


def parse_side(block):
    """One fighter's block -> (fighter, 'win' / 'loss' / 'draw' / 'nc' / '')."""
    f = {"name": text(find(r'<span itemprop="name">(.*?)</span>', block))}
    href = find(r'href="(/fighter/[^"]+)"', block)
    if href:
        f["url"] = SITE + href
    record = find(r'class="record">\D*?(\d+-\d+(?:-\d+)?)', block)
    if record:
        f["record"] = record if record.count("-") == 2 else record + "-0"
    outcome = re.sub(r"<!--.*?-->", "", block, flags=re.S)
    return f, find(r'final_result (\w+)', outcome).lower()


def make_bout(fa, ra, fb, rb, weight, method, rnd, tm):
    if not fa["name"] or not fb["name"] or "unknown" in (fa["name"] + fb["name"]).lower():
        return None
    bout = {"a": fa["name"], "b": fb["name"], "section": "Main card", "weight": weight,
            "title": False, "notes": "", "fa": fa, "fb": fb}
    if "win" in (ra, rb) or ra in ("draw", "nc", "no_contest"):
        bout["result"] = {"winner": "a" if ra == "win" else "b" if rb == "win" else "",
                          "method": method, "round": rnd, "time": tm}
    return bout


def parse_event(page):
    """Event page -> bouts, main event first."""
    bouts = []
    start = page.find('class="fight_card"')
    if start >= 0:
        top = page[start: page.find("</section>", start)]
        left, _, right = top.partition('class="fighter right_side"')
        fa, ra = parse_side(left)
        fb, rb = parse_side(right)
        info = {k.lower(): text(v) for k, v in re.findall(r"<td><em>(\w+)</em>(.*?)</td>", top, re.S)}
        bouts.append(make_bout(fa, ra, fb, rb, text(find(r'class="weight_class">(.*?)</span>', top)),
                               info.get("method", ""), info.get("round", ""), info.get("time", "")))
    for row in re.findall(r'<tr itemprop="subEvent".*?</tr>', page, re.S):
        left, _, right = row.partition('class="fighter_list right"')
        cells = re.findall(r"<td\b[^>]*>(.*?)</td>", row, re.S)
        fa, ra = parse_side(left)
        fb, rb = parse_side(right)
        done = len(cells) >= 7
        bouts.append(make_bout(fa, ra, fb, rb, text(find(r'class="weight_class">(.*?)</span>', row)),
                               text(find(r"<b>(.*?)</b>", cells[4])) if done else "",
                               text(cells[5]) if done else "", text(cells[6]) if done else ""))
    return [b for b in bouts if b]


def parse_fighter(page):
    """Fighter page -> country, flag, nickname, record and stats, named as in wiki.fighter_details()."""
    out, stats = {}, {}
    country = text(find(r'itemprop="nationality">(.*?)</strong>', page))
    iso = find(r"/img/flags/big/([a-z]{2})\.png", page)
    if country:
        out["country"] = country
    if iso:
        out["flag"] = wiki.flag_emoji(iso.upper())
    nick = text(find(r'class="nickname">(.*?)</span>', page)).strip('"“” ')
    if nick:
        out["nickname"] = nick
    tally = [find(r'class="winloses ' + k + r'">\s*<span>\w+</span>\s*<span>(\d+)</span>', page)
             for k in ("win", "lose", "draws")]
    if tally[0] and tally[1]:
        out["record"] = f"{tally[0]}-{tally[1]}-{tally[2] or 0}"
    age = text(find(r"<td>AGE</td>\s*<td><b>(.*?)</b>", page))
    if age.isdigit():
        stats["Age"] = age
    height = re.match(r"(\d+)'\s*(\d+)", text(find(r'itemprop="height">(.*?)</b>', page)))
    if height and height.group(1) != "0":
        stats["Height"] = f"{height.group(1)} ft {height.group(2)} in"
    team = text(find(r"ASSOCIATION<br />(.*?)<br", page))
    if team and team != "N/A":
        stats["Team"] = team
    if stats:
        out["stats"] = stats
    return out


# ---------------------------------------------------------------- putting it together

def add_fighter_details(events, cache_path):
    try:
        with open(cache_path) as f:
            cache = json.load(f)
    except Exception:
        cache = {}
    now = int(time.time() * 1000)
    fighters = [f for e in events for b in e["bouts"] for f in (b["fa"], b["fb"])
                if f.get("url", "").startswith(SITE + "/fighter/")]
    todo = [u for u in dict.fromkeys(f["url"] for f in fighters)
            if now - cache.get(u, {}).get("checked", 0) > FIGHTER_DAYS * DAY_MS]
    for url in todo[:MAX_FIGHTERS_PER_RUN]:
        try:
            cache[url] = {"checked": now, "details": parse_fighter(get(url))}
        except wiki.ScrapeError as e:   # extras only: the fight card still shows
            print(f"  {e}")
            break
    for f in fighters:
        details = cache.get(f["url"], {}).get("details", {})
        # the record on the fight card is the fresher one
        f.update({k: v for k, v in details.items() if k != "record" or not f.get("record")})
    cache = {u: c for u, c in cache.items() if now - c.get("checked", 0) < 90 * DAY_MS}
    os.makedirs(os.path.dirname(cache_path), exist_ok=True)
    with open(cache_path, "w") as f:
        json.dump(cache, f, indent=1, ensure_ascii=False, sort_keys=True)


def from_sherdog(today):
    listed = parse_org(get(ORG_URL))
    first = today - dt.timedelta(days=wiki.RESULTS_DAYS)
    wanted = sorted({x for x in listed if x[0] >= first})
    past = [x for x in wanted if x[0] < today - dt.timedelta(days=1)]
    upcoming = [x for x in wanted if x[0] >= today - dt.timedelta(days=1)]
    return [wiki.event_record("HFC", title, day, url, parse_event(get(url)), city)
            for day, title, url, city in past[-wiki.MAX_RESULTS_PER_PROMO:] + upcoming[:wiki.MAX_EVENTS_PER_PROMO]]


def manual_event(m):
    bouts = []
    for b in m.get("bouts", []):
        sides = []
        for k in ("a", "b"):
            f = {"name": b[k].strip()}
            if b.get(k + "Url"):
                f["url"] = b[k + "Url"]
            sides.append(f)
        bouts.append({"a": sides[0]["name"], "b": sides[1]["name"], "section": b.get("section") or "Main card",
                      "weight": b.get("weight", ""), "title": bool(b.get("title")), "notes": b.get("notes", ""),
                      "fa": sides[0], "fb": sides[1]})
    e = wiki.event_record("HFC", m["title"], dt.date.fromisoformat(m["date"]), m.get("url", ""), bouts,
                          m.get("city", ""))
    if m.get("time"):
        e["startMs"] = e["setStartMs"] = times.parse_when(m["time"])   # times.py keeps this one
        e["timeEstimated"], e["timeSource"] = False, "Set by you"
    return e


def load_manual(path, today):
    """-> (events, problems). One bad entry never hides the others."""
    try:
        with open(path) as f:
            entries = json.load(f)
    except FileNotFoundError:
        return [], []
    except ValueError as e:
        return [], [f"data/manual-events.json is not valid JSON: {e}"]
    events, problems = [], []
    for i, m in enumerate(entries):
        try:
            e = manual_event(m)
        except (KeyError, TypeError, ValueError, AttributeError) as err:
            problems.append(f"data/manual-events.json entry {i + 1} could not be read: {err!r}")
            continue
        if e["date"] >= (today - dt.timedelta(days=wiki.RESULTS_DAYS)).isoformat():
            events.append(e)
    return events, problems


def same_night(a, b):
    """A shared fighter surname within a day of each other, or simply the same date."""
    gap = abs((dt.date.fromisoformat(a["date"]) - dt.date.fromisoformat(b["date"])).days)
    if gap == 0:
        return True

    def names(e):
        return {n.split()[-1].lower() for x in e["bouts"] for n in (x["a"], x["b"])}
    return gap == 1 and bool(names(a) & names(b))


def merge(sherdog, manual):
    out = list(sherdog)
    for m in manual:
        s = next((e for e in sherdog if same_night(e, m)), None)
        if not s:
            out.append(m)
            continue
        if not s["bouts"]:
            s["bouts"], s["finished"] = m["bouts"], m["finished"]
        if m.get("setStartMs"):
            for k in ("startMs", "setStartMs", "timeEstimated", "timeSource"):
                s[k] = m[k]
    return sorted(out, key=lambda e: e["startMs"])


def fetch(previous, folder):
    """-> (events, error message or ""). Hand-typed cards still work when Sherdog doesn't."""
    today = dt.datetime.now(wiki.ET).date()
    now = int(time.time() * 1000)
    manual, problems = load_manual(os.path.join(folder, "manual-events.json"), today)
    try:
        sherdog = from_sherdog(today)
    except wiki.ScrapeError as e:
        problems.append(str(e))
        sherdog = [e for e in previous.get("events", []) if e.get("promotion") == "HFC"
                   and "sherdog.com/events/" in e.get("url", "") and (e.get("startMs") or 0) > now - 6 * 3600_000]
    events = merge(sherdog, manual)
    add_fighter_details(events, os.path.join(folder, "debug", "hfc-cache.json"))
    try:
        videos, msg = hfc_youtube.fetch(os.path.join(folder, "debug", "hfc-youtube.json"))
    except Exception as e:   # never lose the other HFC cards over it
        videos, msg = [], f"HFC YouTube step failed: {e!r}"
    if msg:
        problems.append(msg)
    events = sorted(events + videos, key=lambda e: e["startMs"])
    return events, "; ".join(problems)

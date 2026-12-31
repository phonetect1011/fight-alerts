#!/usr/bin/env python3
"""
Fighter profiles: official photo, body stats, how they win, striking numbers and last fights.

  - ONE fighters: their page on onefc.com, plus the face photo from the event page.
  - Everyone else: ESPN's public athlete feed (keyless, the one espn.com itself uses).

Each fighter is looked up once a week and kept in data/debug/profile-cache.json, so nearly
every run asks for nothing. A run stops after TIME_BUDGET_S; whoever is left goes next run.
Only links to photos are stored, never the pictures.

A wrong face is worse than no face, so ESPN is only believed when
  - ESPN's own card for that event has the same bout (UFC, PFL), or
  - exactly one MMA fighter has exactly that name, with a photo, and the country agrees.

Run by scraper/records.py.
"""
import datetime as dt
import json
import os
import re
import threading
import time
from concurrent.futures import ThreadPoolExecutor

import requests

import onefc
from wiki import COUNTRIES, flag_emoji

DAY = 86_400_000
KEEP_DAYS = 7
TIME_BUDGET_S = 95
LEAGUES = {"UFC": "ufc", "PFL": "pfl"}
SCOREBOARD = "https://site.api.espn.com/apis/site/v2/sports/mma/{}/scoreboard"
SEARCH = "https://site.web.api.espn.com/apis/common/v3/search"
ATHLETE = "https://site.web.api.espn.com/apis/common/v3/sports/mma/athletes/{}"
NUMBERS = "https://sports.core.api.espn.com/v2/sports/mma/athletes/{}/statistics"
MORE_COUNTRIES = {
    "england": ("GB", "England"), "scotland": ("GB", "Scotland"), "wales": ("GB", "Wales"),
    "northern ireland": ("GB", "Northern Ireland"), "türkiye": ("TR", "Turkey"), "turkey": ("TR", "Turkey"),
    "puerto rico": ("PR", "Puerto Rico"), "cuba": ("CU", "Cuba"), "peru": ("PE", "Peru"), "chile": ("CL", "Chile"),
    "ecuador": ("EC", "Ecuador"), "argentina": ("AR", "Argentina"), "hungary": ("HU", "Hungary"),
    "lithuania": ("LT", "Lithuania"), "myanmar": ("MM", "Myanmar"), "morocco": ("MA", "Morocco"),
    "azerbaijan": ("AZ", "Azerbaijan"), "nigeria": ("NG", "Nigeria"), "croatia": ("HR", "Croatia"),
    "uzbekistan": ("UZ", "Uzbekistan"), "japan": ("JP", "Japan"), "china": ("CN", "China"),
}


def norm(name):
    from records import norm as n
    return n(name)


def country(name):
    """'USA' -> ('US', 'United States'); unknown names give ('', '')."""
    name = (name or "").strip()
    return MORE_COUNTRIES.get(name.lower()) or COUNTRIES.get(name.upper()) or ("", "")


def same_country(ours, theirs):
    """True unless both are known and differ (England counts as the United Kingdom)."""
    a, b = country(ours)[0], country(theirs)[0]
    return not a or not b or a == b


def feet(s):
    """5' 11\" -> 5 ft 11 in"""
    m = re.match(r"\s*(\d)\s*'\s*(\d+(?:\.\d+)?)?", s or "")
    return f"{m.group(1)} ft {float(m.group(2) or 0):g} in" if m else ""


def get_json(url, **params):
    r = requests.get(url, params=params, headers=onefc.HEADERS, timeout=15)
    r.raise_for_status()
    return r.json()


# ---------------------------------------------------------------- ESPN

def card_ids(events, fetch=get_json):
    """{(event title, fighter): ESPN id} from ESPN's own cards."""
    out = {}
    for ev in events:
        league = LEAGUES.get(ev.get("promotion"))
        if not league or not ev.get("bouts"):
            continue
        day = dt.date.fromisoformat(ev["date"])
        span = f"{day - dt.timedelta(days=1):%Y%m%d}-{day + dt.timedelta(days=1):%Y%m%d}"
        try:
            board = fetch(SCOREBOARD.format(league), dates=span)
        except (requests.RequestException, ValueError) as e:
            print(f"  ESPN card for {ev['title']}: {e}")
            continue
        pairs = []
        for comp in (c for e in board.get("events", []) for c in e.get("competitions", [])):
            cs = [(str(x.get("id") or ""), norm((x.get("athlete") or {}).get("displayName"))) for x in comp.get("competitors") or []]
            if len(cs) == 2 and all(i and n for i, n in cs):
                pairs.append(cs)
        for b in ev["bouts"]:
            out.update({(ev["title"], n): i for n, i in match_bout(b["fa"]["name"], b["fb"]["name"], pairs).items()})
    return out


def match_bout(a, b, pairs):
    """Exact names, then the other half of the same bout if the names share a word
    ('Carlos Diego Ferreira' is ESPN's 'Diego Ferreira')."""
    found = {}
    for one, two in pairs:
        for x, y in ((one, two), (two, one)):
            for mine, other in ((a, b), (b, a)):
                if norm(mine) != x[1]:
                    continue
                found[mine] = x[0]
                words = {w for w in norm(other).split() if len(w) > 2}
                if other not in found and words & set(y[1].split()):
                    found[other] = y[0]
    return found


def search_id(name, fetch=get_json):
    items = fetch(SEARCH, query=name, type="player", sport="mma", limit=10).get("items") or []
    ids = {str(i["id"]) for i in items if i.get("sport") == "mma" and norm(i.get("displayName")) == norm(name)}
    return ids.pop() if len(ids) == 1 else ""


def parse_espn(d, numbers):
    a = d.get("athlete") or {}
    p = {"name": a.get("displayName") or "", "country": a.get("citizenship") or ""}
    if (a.get("headshot") or {}).get("href"):
        p["photo"], p["photoCredit"] = a["headshot"]["href"], "Photo: ESPN"
    if a.get("nickname"):
        p["nickname"] = a["nickname"]
    reach = re.match(r"[\d.]+", a.get("displayReach") or "")
    stats = {
        "Age": str(a.get("age") or ""), "Height": feet(a.get("displayHeight")),
        "Reach": f"{float(reach.group()):g} in" if reach else "",
        "Weight": (a.get("displayWeight") or "").replace("lbs", "lb"),
        "Stance": (a.get("stance") or {}).get("text") or "", "Team": (a.get("association") or {}).get("name") or "",
    }
    p["stats"] = {k: v for k, v in stats.items() if v}
    summary = {s.get("name"): s.get("displayValue") or "" for s in (a.get("statsSummary") or {}).get("statistics") or []}
    rec = summary.get("wins-losses-draws", "")
    if re.fullmatch(r"\d+-\d+-\d+", rec) and rec != "0-0-0":
        p["record"] = rec
        ko, sub = (summary.get(k, "").split("-")[0] for k in ("tkos-tkoLosses", "submissions-submissionLosses"))
        wins = int(rec.split("-")[0])
        if ko.isdigit() and sub.isdigit() and 0 < wins >= int(ko) + int(sub):
            p["wins"] = {"ko": int(ko), "sub": int(sub), "dec": wins - int(ko) - int(sub)}
    recent = []
    for key in d.get("events") or []:
        e = (d.get("eventsMap") or {}).get(key) or {}
        res, opp = e.get("gameResult"), (e.get("opponent") or {}).get("displayName")
        if res not in ("W", "L", "D", "NC") or not opp:
            continue
        st = e.get("status") or {}
        how = ((st.get("result") or {}).get("displayName") or "").replace("Decision - ", "").replace("KO/TKO", "KO")
        if how in ("Unanimous", "Split", "Majority"):
            how += " decision"
        elif how and st.get("period"):
            how += f", round {st['period']}"
        if how.lower().startswith("no contest"):   # ESPN files these as draws
            res, how = "NC", ""
        recent.append({"r": res, "opp": opp, "how": how, "event": e.get("shortName") or "", "date": (e.get("gameDate") or "")[:10]})
    if recent:
        p["recent"] = sorted(recent, key=lambda x: x["date"], reverse=True)[:5]
    val = {s["name"]: s.get("value") or 0 for c in ((numbers.get("splits") or {}).get("categories") or []) for s in c.get("stats") or []}
    if val.get("strikeLPM"):
        p["numbers"] = {
            "Strikes landed per minute": f"{val['strikeLPM']:.1f}", "Strikes that land": f"{val.get('strikeAccuracy', 0):.0f}%",
            "Takedowns per 15 minutes": f"{val.get('takedownAvg', 0):.1f}",
        }
        if val.get("takedownAvg"):
            p["numbers"]["Takedowns that work"] = f"{val.get('takedownAccuracy', 0):.0f}%"
        p["numbers"]["Submission tries per 15 minutes"] = f"{val.get('submissionAvg', 0):.1f}"
    return p


def espn_profile(name, known_id, ours, fetch=get_json):
    """The profile, or {} when ESPN has nobody we can be sure of."""
    i = known_id or search_id(name, fetch)
    if not i:
        return {}
    d = fetch(ATHLETE.format(i))
    try:
        numbers = fetch(NUMBERS.format(i))
    except requests.HTTPError:   # newcomers have none
        numbers = {}
    p = parse_espn(d, numbers)
    if not known_id and (not p.get("photo") or not same_country(ours, p["country"])):
        return {}
    return p


# ---------------------------------------------------------------- ONE

def parse_one(html):
    attrs = {onefc.text(k): onefc.text(v) for k, v in
             re.findall(r'(?s)<h5 class="title">(.*?)</h5>\s*<div class="value">(.*?)</div>', html)}
    kg = re.match(r"([\d.]+)\s*LBS", attrs.get("Weight Limit", ""), re.I)
    stats = {"Age": (re.match(r"\d+", attrs.get("Age", "")) or [""])[0], "Height": feet(attrs.get("Height")),
             "Weight": f"{float(kg.group(1)):g} lb" if kg else "", "Team": attrs.get("Team", "")}
    p = {"stats": {k: v for k, v in stats.items() if v}}
    nick = re.search(r"“([^”]+)”", onefc.text((re.search(r"(?s)<h1[^>]*>(.*?)</h1>", html) or ["", ""])[1]))
    if nick:
        p["nickname"] = nick.group(1)
    recent = []
    for row in re.findall(r'(?s)<tr class="is-data-row">(.*?)</tr>', html):
        cell = lambda cls: onefc.text((re.search(rf'(?s)<td class="{cls}[^"]*">(.*?)</td>', row) or ["", ""])[1])
        res = re.match(r"(WIN|LOSS|DRAW|NO CONTEST|NC)\b", cell("result"), re.I)
        opp = onefc.text((re.search(r'(?s)<td class="opponent">.*?<h5[^>]*>(.*?)</h5>', row) or ["", ""])[1])
        if not res or not opp:
            continue
        rnd = re.match(r"R(\d+)", cell("round"))
        how = re.sub(r"\s*R\d+.*$", "", cell("method")).replace("Decision", "decision").replace("Knockout", "KO")
        if rnd and "decision" not in how.lower():
            how += f", round {rnd.group(1)}"
        recent.append({"r": {"WIN": "W", "LOSS": "L", "DRAW": "D"}.get(res.group(1).upper(), "NC"), "opp": opp, "how": how,
                       "event": cell("event").split(":")[0], "date": ""})
    if recent:
        p["recent"] = recent[:5]
    i = html.find('<h4 class="title">Breakdown</h4>')
    tally = re.search(r"Wins\s*-\s*(\d+)\s+Losses\s*-\s*(\d+)", onefc.text(html[i:i + 20000])) if i > 0 else None
    if tally and tally.groups() != ("0", "0"):
        p["stats"]["Record in ONE"] = "-".join(tally.groups())
    return p


def one_faces(cache_path):
    """{athlete page: face photo} from the event pages onefc.py keeps."""
    try:
        with open(cache_path) as f:
            pages = json.load(f).get("pages", {})
    except (OSError, ValueError):
        return {}
    out = {}
    for page in pages.values():
        for b in (b for e in page.get("events") or [] for b in e.get("bouts") or []):
            out.update({u: x for u, x in zip(b.get("pages") or [], b.get("faces") or []) if u and x})
    return out


# ---------------------------------------------------------------- putting it together

def fights(record):
    return sum(int(x) for x in re.findall(r"\d+", record or ""))


def apply(f, p, promo, checked):
    """Adds a profile to a fighter from the fight data."""
    if p.get("photo"):
        f["photo"], f["photoCredit"] = p["photo"], p.get("photoCredit", "")
    if p.get("nickname") and not f.get("nickname"):
        f["nickname"] = p["nickname"]
    if not f.get("flag"):
        iso, name = country(p.get("country"))
        if iso:
            f["country"], f["flag"] = f.get("country") or name, flag_emoji(iso)
    ours, theirs = f.get("stats") or {}, dict(p.get("stats") or {})
    if p.get("record") and promo == "BKFC":     # ESPN counts MMA only, BKFC cards show bare-knuckle records
        theirs["MMA record"] = re.sub(r"-0$", "", p["record"])
    elif p.get("record") and fights(p["record"]) >= fights(f.get("record")):   # whoever has counted the latest fight
        f["record"] = p["record"]
    merged = {**ours, **theirs}
    if merged.get("Reach"):
        merged["Reach"] = merged["Reach"].replace(".0 ", " ")
    if ours.get("Team"):
        merged["Team"] = ours["Team"]
    order = ["Age", "Height", "Reach", "Weight", "Stance", "Team"]
    if merged:
        f["stats"] = {k: merged[k] for k in order + [k for k in merged if k not in order] if merged.get(k)}
    for k in ("wins", "numbers", "recent"):
        if p.get(k):
            f[k] = p[k]
    if any(p.get(k) for k in ("stats", "wins", "numbers", "recent")):
        f["statsMs"] = checked


def update(data, folder, now=None):
    now = now or int(time.time() * 1000)
    path = os.path.join(folder, "profile-cache.json")
    try:
        with open(path) as f:
            cache = json.load(f)
    except (OSError, ValueError):
        cache = {}
    who = {}    # key -> (fighter, promotion, event title), soonest event first
    for ev in data.get("events", []):
        for b in ev.get("bouts", []):
            for f in (b["fa"], b["fb"]):
                key = f.get("url") if ev["promotion"] == "ONE" else f"{f['name']}|{ev['promotion'] if ev['promotion'] in LEAGUES else f.get('country', '')}"
                if key and "TBA" not in f["name"] and "TBD" not in f["name"]:
                    who.setdefault(key, []).append((f, ev["promotion"], ev["title"]))
    due = [k for k in who if now - cache.get(k, {}).get("checked", 0) >= KEEP_DAYS * DAY]
    end = time.time() + TIME_BUDGET_S
    done, failed, lock = [], [], threading.Lock()

    def look(key, make):
        if time.time() > end:
            return
        try:
            p = make()
        except (requests.RequestException, onefc.OneError, ValueError, KeyError, TypeError, AttributeError) as e:
            with lock:
                failed.append(f"{key}: {str(e)[:120]}")
            return      # what we had stays, and the next run tries again
        with lock:
            cache[key] = {"checked": now, "profile": p}
            done.append(key)

    is_one = lambda k: k.startswith("https://www.onefc.com/athletes/")
    rest = [k for k in due if not k.startswith("http")]
    ids = card_ids([e for e in data["events"] if any((f, p, t) for k in rest for f, p, t in who[k] if t == e["title"])]) if rest else {}

    def espn(key):
        f, _, _ = who[key][0]
        known = next((ids[(t, x["name"])] for x, _, t in who[key] if (t, x["name"]) in ids), "")
        look(key, lambda: espn_profile(f["name"], known, f.get("country")))

    def ones():
        for k in filter(is_one, due):
            look(k, lambda: parse_one(onefc.get(k)))

    with ThreadPoolExecutor(5) as pool:
        jobs = [pool.submit(ones)] + [pool.submit(espn, k) for k in rest]
        for j in jobs:
            j.result()

    faces = one_faces(os.path.join(folder, "one-cache.json"))
    for key, people in who.items():
        c = cache.get(key) or {}
        for f, promo, _ in people:
            p = dict(c.get("profile") or {})
            if faces.get(f.get("url")):
                p["photo"], p["photoCredit"] = faces[f["url"]], "Photo: ONE Championship"
            if p:
                apply(f, p, promo, c.get("checked", now))
    cache = {k: c for k, c in cache.items() if k in who or now - c.get("checked", 0) < 60 * DAY}
    os.makedirs(folder, exist_ok=True)
    with open(path, "w") as f:
        json.dump(cache, f, indent=1, ensure_ascii=False, sort_keys=True)
    everyone = {k: v[0][0] for k, v in who.items()}
    print(f"Profiles: {len(everyone)} fighters, {len(due)} due, {len(done)} updated, {len(failed)} failed, "
          f"{sum(bool(f.get('photo')) for f in everyone.values())} with photos")
    for line in failed[:10]:
        print("  failed", line)

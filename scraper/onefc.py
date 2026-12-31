#!/usr/bin/env python3
"""
ONE Championship cards from ONE's own site (onefc.com), used by wiki.py.

The events page lists every upcoming event with its exact start (data-timestamp, unix seconds).
Each event's page has the fight card, and the results once the fights are done. A Friday night is
two shows (The Inner Circle, then ONE Friday Fights); each is its own event here because each has
its own start time, even after ONE merges the two pages into one.

Pages are kept in data/debug/one-cache.json: an event page is only re-read every 6 hours,
or on every run while the event is on.
"""
import datetime as dt
import json
import os
import re
import time
from html import unescape

import requests

SITE = "https://www.onefc.com/events/"
HEADERS = {"User-Agent": "Mozilla/5.0 (compatible; FightAlertsBot/1.0; +https://github.com/phonetect1011/fight-alerts)"}
HOUR = 3_600_000
MAX_UPCOMING, MAX_PAST, PAST_DAYS = 8, 4, 8
PAGE_HOURS = 6            # how old a saved event page may be
LISTING_KEEP_DAYS = 3     # use the saved list this long if the site is down, then report it as broken


class OneError(Exception):
    pass


def text(html):
    return re.sub(r"\s+", " ", unescape(re.sub(r"<[^>]+>", " ", html or ""))).strip()


def get(url):
    for attempt in range(3):
        try:
            r = requests.get(url, headers=HEADERS, timeout=30)
            time.sleep(1.5)  # be polite
            if r.ok:
                return r.text
            err = f"HTTP {r.status_code}"
            if r.status_code == 404:
                break
        except requests.RequestException as e:
            err = str(e)
        time.sleep(3 * (attempt + 1))
    raise OneError(f"Could not load {url}: {err}")


def parse_listing(html):
    """Events page -> {event page url: start ms}"""
    marks = [(m.start(), m.group(1)) for m in re.finditer(r'href="(https://www\.onefc\.com/events/[a-z0-9-]+/)"', html)]
    out = {}
    for i, (pos, url) in enumerate(marks):
        end = next((p for p, u in marks[i + 1:] if u != url), len(html))
        m = re.search(r'data-timestamp="(\d{9,11})"', html[pos:end])
        if m:
            out.setdefault(url, int(m.group(1)) * 1000)
    return out


def first_country(s):
    """'Malaysia / United States' -> 'Malaysia', 'Hong Kong SAR China' -> 'Hong Kong', 'Myanmar [Burma]' -> 'Myanmar'"""
    return re.sub(r"\s*(\[.*?\]|SAR China)\s*", "", text(s).split(" / ")[0]).strip()


def parse_bout(html):
    names = [text(n) for n in re.findall(r'title="([^"]*)"', (re.search(r'(?s)<tr class="vs">(.*?)</tr>', html) or [""])[0])]
    if len(names) != 2:   # a fighter without a page has no link: read the cells instead
        row = re.search(r'(?s)<tr class="vs">(.*?)</tr>', html)
        names = [text(n) for n in re.findall(r"(?s)<td[^>]*>(.*?)</td>", row.group(1))] if row else []
    if len(names) != 2 or any(not n or n.upper() in ("TBA", "TBD") for n in names):
        return None
    names = [n.replace(" Or ", " or ") for n in names]
    pages = re.findall(r'<a class="face face[12]" href="([^"]*)"', html)
    faces = ["" if "generic_" in u else u for u in re.findall(r'(?s)<a class="face face[12]".*?<img[^>]*?src="([^"]*)"', html)]
    country = re.search(r"(?s)<td>([^<]*)</td>\s*<th>\s*Country\s*</th>\s*<td>([^<]*)</td>", html)
    label = text((re.search(r'(?s)<div class="title">(.*?)</div>', html) or ["", ""])[1])
    bout = {"names": names, "countries": [first_country(c) for c in country.groups()] if country else ["", ""],
            "pages": pages if len(pages) == 2 else ["", ""],
            "faces": faces if len(faces) == 2 else ["", ""],
            "weight": re.sub(r"\s*World Championship$", "", label), "title": label.endswith("World Championship")}
    stickers = re.findall(r'(?s)<div class="sticker\s*([^"]*)"[^>]*>(.*?)</div>', html)[:2]
    wins = ["is-win" in cls for cls, _ in stickers]
    how = next((text(m) for _, body in stickers
                for m in re.findall(r'(?s)<span class="opacity-50 d-none[^>]*>(.*?)</span>', body) if text(m)), "")
    said = " ".join(text(body) for _, body in stickers)
    if wins.count(True) == 1 or re.search(r"draw|no contest|\bNC\b", said, re.I):
        rnd = re.search(r"\(R(\d+)\)", how)
        method = re.sub(r"\s*\(R\d+\)", "", how) or ("" if any(wins) else said)
        bout["result"] = {"winner": "ab"[wins.index(True)] if any(wins) else "", "method": method,
                          "round": rnd.group(1) if rnd else "", "time": ""}
    return bout


def parse_event(html, url, listed_ms):
    """Event page -> [{title, ms, url, bouts}], one per show on the page."""
    m = re.search(r'property="og:title" content="([^"]*)"', html)
    heading = text(m.group(1)) if m else ""
    html = html[html.find("<body"):]
    html = re.sub(r"(?s)<(script|style|svg|template)\b.*?</\1>", "", html)
    if not heading:
        raise OneError(f"No title on {url} (layout changed?)")
    heads = [(m.start(), m.end(), text(m.group(1))) for m in re.finditer(r"(?s)<h[23][^>]*>(.*?)</h[23]>", html)]
    shows = []
    for i, (start, _, name) in enumerate(heads):   # the show's own start time is inside its heading
        seg = html[start: heads[i + 1][0] if i + 1 < len(heads) else len(html)]
        chunks = seg.split('<div class="event-matchup')
        if len(chunks) < 2:
            continue
        ts = re.search(r'data-timestamp="(\d{9,11})"', chunks[0])
        shows.append({"name": name, "ms": int(ts.group(1)) * 1000 if ts else None,
                      "bouts": [b for b in map(parse_bout, chunks[1:]) if b]})
    parts = [p.strip() for p in heading.split(" & ")]
    out = []
    if len(parts) > 1:
        for part in parts:
            show = next((s for s in shows if s["name"] and part.lower().startswith(s["name"].lower())), None)
            if show:
                out.append({"title": part, "ms": show["ms"] or listed_ms, "url": url, "bouts": show["bouts"]})
    if not out:
        out = [{"title": heading, "ms": listed_ms, "url": url, "bouts": [b for s in shows for b in s["bouts"]]}]
    for e in out:
        e["title"] = e["title"].replace(" Vs. ", " vs. ")
    return out


def load(cache_path, now=None, fetch=get):
    """Upcoming and just-finished ONE events, soonest first."""
    now = now or int(time.time() * 1000)
    try:
        with open(cache_path) as f:
            cache = json.load(f)
    except Exception:
        cache = {}
    try:
        listing = parse_listing(fetch(SITE))
        if not any(ms > now for ms in listing.values()):
            raise OneError("No upcoming events on onefc.com (layout changed?)")
        cache["listing"], cache["listed"] = listing, now
    except OneError as e:
        if now - cache.get("listed", 0) > LISTING_KEEP_DAYS * 24 * HOUR:
            raise
        print(f"  ONE: {e}; using the saved list")
        listing = cache["listing"]

    pages = cache.setdefault("pages", {})
    todo = sorted(listing.items(), key=lambda x: x[1])
    upcoming = [x for x in todo if x[1] > now - 12 * HOUR][:MAX_UPCOMING]
    past = [x for x in todo if now - PAST_DAYS * 24 * HOUR < x[1] <= now - 12 * HOUR][-MAX_PAST:]
    events, failed = [], 0
    for url, ms in past + upcoming:
        c = pages.get(url)
        live = ms - HOUR < now < ms + 12 * HOUR
        old = c and any("faces" not in b for e in c["events"] for b in e["bouts"])   # saved before photos were read
        if not c or old or c["ms"] != ms or live or now - c["checked"] > PAGE_HOURS * HOUR:
            try:
                c = {"checked": now, "ms": ms, "events": parse_event(fetch(url), url, ms)}
                pages[url] = c
            except OneError as e:
                failed += 1
                print(f"  ONE: {e}")
                if not c:   # still show the event and its time
                    name = url.rstrip("/").rsplit("/", 1)[-1].replace("-", " ").title().replace("One ", "ONE ")
                    c = {"events": [{"title": name, "ms": ms, "url": url, "bouts": []}]}
        events += c["events"]
    if failed and failed == len(past + upcoming):
        raise OneError("None of ONE's event pages could be read (layout changed?)")
    cache["pages"] = {u: p for u, p in pages.items() if u in dict(past + upcoming)}
    os.makedirs(os.path.dirname(cache_path) or ".", exist_ok=True)
    with open(cache_path, "w") as f:
        json.dump(cache, f, indent=1, ensure_ascii=False, sort_keys=True)
    return sorted(events, key=lambda e: e["ms"])


def day_of(ms):
    return dt.datetime.fromtimestamp(ms / 1000, dt.timezone.utc).date()

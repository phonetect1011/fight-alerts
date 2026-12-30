#!/usr/bin/env python3
"""
HFC cards from their YouTube channel. Called by hfc.py.

HFC films its shows and puts each full card on YouTube, usually without announcing a time. So:
  - a new full card becomes an event with "release": true, and the app alerts that it's out;
  - a video or stream they schedule ahead becomes a normal event with its exact start time.
Clips and trailers (under 25 minutes) are ignored. What has been seen is kept in
data/debug/hfc-youtube.json, so a card's release time stays put and a YouTube hiccup loses nothing.
"""
import datetime as dt
import json
import re
import time

import requests

import wiki

CHANNEL = "UC1_FrNtrgzFPQVHuwAAR3xQ"
PAGES = [f"https://www.youtube.com/channel/{CHANNEL}/{tab}" for tab in ("videos", "streams")]
FEED = f"https://www.youtube.com/feeds/videos.xml?channel_id={CHANNEL}"
COOKIES = {"SOCS": "CAI", "PREF": "hl=en&tz=UTC"}   # English, and scheduled times in UTC
MIN_CARD_SECONDS = 25 * 60
KEEP_DAYS = 8
QUIET_HOURS = 24           # only report YouTube as broken after this long without a good read
UNITS = {"mi": 60, "m": 60, "h": 3600, "d": 86400, "w": 7 * 86400, "mo": 30 * 86400, "y": 365 * 86400, "s": 1}
HOUR_MS = 3_600_000


def walk(node):
    """Every video entry anywhere in the page's data."""
    if isinstance(node, dict):
        if "lockupViewModel" in node:
            yield node["lockupViewModel"]
        for v in node.values():
            yield from walk(v)
    elif isinstance(node, list):
        for v in node:
            yield from walk(v)


def seconds(text):
    return sum(int(x) * 60 ** i for i, x in enumerate(reversed(text.split(":"))))


def clean_title(title, length):
    """Their English title, unless it's still Russian or an upload file name like 'HFC 0407 CARD 4'."""
    title = re.sub(r"\s+", " ", title).strip()
    if re.search(r"[А-Яа-яЁё]", title) or re.match(r"HFC \d+ CARD", title, re.I):
        if not length:
            return "HFC fight card"
        h, m = length // 3600, length % 3600 // 60
        return "HFC full fight card (" + (f"{h} h {m} min" if h else f"{m} min") + ")"
    return title if len(title) <= 110 else title[:110].rsplit(" ", 1)[0] + "…"


def parse_page(page, now):
    """Channel page -> [{id, title, state: out / live / scheduled, ms, exact}]."""
    # YouTube serves two versions of the page: the data in a script, or in a JSON tag of its own
    m = re.search(r"var ytInitialData = (\{.*?\});</script>", page, re.S) \
        or re.search(r'<script[^>]*type="application/json"[^>]*>\s*(\{"responseContext".*?\})\s*</script>', page, re.S)
    if not m:
        raise wiki.ScrapeError("YouTube's HFC page could not be read (layout changed?)")
    out = []
    for v in walk(json.loads(m.group(1))):
        raw = json.dumps(v, ensure_ascii=False)
        title = re.search(r'"lockupMetadataViewModel": \{"title": \{"content": ("(?:[^"\\]|\\.)*")', raw)
        vid = v.get("contentId", "")
        if not title or not re.fullmatch(r"[\w-]{11}", vid):
            continue
        title = json.loads(title.group(1))
        badges = re.findall(r'"thumbnailBadgeViewModel": \{(?:"icon": \{[^}]*\}, )?"text": "([^"]+)"', raw)
        length = next((seconds(b) for b in badges if re.fullmatch(r"\d+(:\d\d)+", b)), 0)
        planned = re.search(r'"(?:Scheduled for|Premieres) (\d+/\d+/\d+),? (\d+:\d\d)\s*([AP]M)"', raw)
        if planned:
            when = dt.datetime.strptime(" ".join(planned.groups()), "%m/%d/%y %I:%M %p").replace(tzinfo=dt.timezone.utc)
            out.append({"id": vid, "title": clean_title(title, 0), "state": "scheduled",
                        "ms": int(when.timestamp() * 1000), "exact": True})
        elif any(b.upper() in ("LIVE", "PREMIERE") for b in badges):
            out.append({"id": vid, "title": clean_title(title, 0), "state": "live", "ms": now, "exact": False})
        elif length >= MIN_CARD_SECONDS:
            ago = re.search(r'"(?:Streamed |Premiered )?(\d+)\s?(mo|mi|[smhdwy])[a-z]* ago"', raw)
            if ago:
                out.append({"id": vid, "title": clean_title(title, length), "state": "out", "exact": False,
                            "ms": now - int(ago.group(1)) * UNITS[ago.group(2)] * 1000})
    return out


def load(url):
    try:
        r = wiki.session.get(url, cookies=COOKIES, headers={"Accept-Language": "en"}, timeout=25)
    except requests.RequestException as e:
        raise wiki.ScrapeError(f"Could not load {url}: {e}")
    time.sleep(1)  # be polite
    if r.status_code != 200:
        raise wiki.ScrapeError(f"Could not load {url}: HTTP {r.status_code}")
    r.encoding = "utf-8"
    return r.text


def published_times():
    """The feed has exact release times but only the newest 15 uploads; without it 'x hours ago' is used."""
    try:
        feed = load(FEED)
    except wiki.ScrapeError as e:
        print(f"  {e}")
        return {}
    return {v: int(dt.datetime.fromisoformat(p).timestamp() * 1000) for v, p in
            re.findall(r"<yt:videoId>(.*?)</yt:videoId>.*?<published>(.*?)</published>", feed, re.S)}


def update(known, seen, published, now):
    """Known videos + what the channel shows now -> known videos."""
    known = dict(known)
    for v in seen:
        old = known.get(v["id"])
        v = dict(v)
        if v["state"] != "scheduled":
            if old and (old["exact"] or v["id"] not in published):
                v["ms"], v["exact"] = min(old["ms"], now), old["exact"]   # planned or first-seen time stands
            elif v["id"] in published:
                v["ms"], v["exact"] = published[v["id"]], True
        known[v["id"]] = v
    ids = {v["id"] for v in seen}
    return {i: v for i, v in known.items() if v["ms"] > now - KEEP_DAYS * 24 * HOUR_MS
            and (v["state"] == "out" or i in ids)}   # a cancelled stream disappears


def to_event(v):
    when = dt.datetime.fromtimestamp(v["ms"] / 1000, dt.timezone.utc)
    e = wiki.event_record("HFC", v["title"], when.date(), "https://www.youtube.com/watch?v=" + v["id"], [], "Moscow")
    e["id"] = "hfc-yt-" + v["id"]
    e["startMs"] = e["setStartMs"] = v["ms"]
    e["timeEstimated"], e["timeSource"] = False, "YouTube"
    if v["state"] != "scheduled":
        e["release"] = e["finished"] = True   # finished: nothing left to wait for, it can be watched now
    return e


def fetch(state_path):
    """-> (events, error message or "")"""
    now = int(time.time() * 1000)
    try:
        with open(state_path) as f:
            state = json.load(f)
    except Exception:
        state = {}
    known, msg = state.get("videos", {}), ""
    try:
        seen = [v for url in PAGES for v in parse_page(load(url), now)]
        if not seen:
            raise wiki.ScrapeError("No fight cards found on HFC's YouTube channel (layout changed?)")
        known = update(known, seen, published_times(), now)
        state = {"checked": now, "videos": known}
    except (wiki.ScrapeError, ValueError, KeyError) as e:
        print(f"  HFC YouTube: {e}")
        state.setdefault("checked", now)
        if now - state["checked"] > QUIET_HOURS * HOUR_MS:
            msg = str(e)
    with open(state_path, "w") as f:
        json.dump(state, f, indent=1, ensure_ascii=False, sort_keys=True)
    return [to_event(v) for v in known.values()], msg

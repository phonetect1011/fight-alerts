#!/usr/bin/env python3
"""
Fight card builder for the Fight Alerts app, using Wikipedia.

Wikipedia content is free to reuse under CC BY-SA (the app credits it), and the
official MediaWiki API is the sanctioned way for apps to read it. We make a
handful of polite, sequential requests per run with an identifying User-Agent.

Sources:
  UFC   "List of UFC events" -> Scheduled events table -> each event page's fight card
  RAF   "Real American Freestyle" -> Scheduled events table -> each event page
  BKFC  "<year> in Bare Knuckle Fighting Championship" -> one section per event
  ONE   onefc.com, their own site (see onefc.py): cards, exact start times and results
  PFL   "<year> in Professional Fighters League" -> one section per event
        (falls back to "List of PFL events" -> Scheduled events table if that page changes)

Fighters with their own Wikipedia page also get a photo (free-licence images
only, with the photographer and licence credited), record, nickname and stats.
Fighters still without a photo are looked up on Wikidata, which links their
pages on other-language Wikipedias (Japanese, Thai, Portuguese...). Those
lookups are cached in data/photo-cache.json so each fighter is checked weekly.

Finished events from the last week are kept, with each bout's result (winner,
method, round, time), so the app can show results.

Wikipedia gives dates but not start times, so each event gets an estimated
start time (flagged timeEstimated). scraper/odds.py later replaces it with the
real start time when bookmakers are pricing the fights.

Writes data/events.json. If a promotion fails, its previous data is kept, a
report goes to data/health.txt and the script exits 1 so the workflow opens an issue.

Usage: python scraper/wiki.py data/events.json
"""
import datetime as dt
import json
import os
import re
import sys
import time
from urllib.parse import quote, unquote
from zoneinfo import ZoneInfo

import requests

import onefc

API = "https://en.wikipedia.org/w/api.php"
HEADERS = {"User-Agent": "FightAlertsBot/1.0 (https://github.com/phonetect1011/fight-alerts; personal non-commercial app)"}
ET = ZoneInfo("America/New_York")
MAX_EVENTS_PER_PROMO = 8     # upcoming events kept per promotion
RESULTS_DAYS = 8             # finished events stay this long so the app can show results
MAX_RESULTS_PER_PROMO = 4


class ScrapeError(Exception):
    pass


session = requests.Session()
session.headers.update(HEADERS)


def wikitext(page, required=True):
    for attempt in range(3):
        try:
            r = session.get(API, params={
                "action": "parse", "page": page, "prop": "wikitext", "format": "json",
                "formatversion": 2, "redirects": 1, "maxlag": 5,
            }, timeout=30)
            j = r.json()
            if "error" in j:
                if j["error"].get("code") == "missingtitle":
                    if required:
                        raise ScrapeError(f"Wikipedia page not found: {page}")
                    return None, None
                if j["error"].get("code") == "maxlag":
                    time.sleep(5)
                    continue
                raise ScrapeError(f"Wikipedia error for {page}: {j['error'].get('info')}")
            time.sleep(0.5)  # be polite
            return j["parse"]["title"], j["parse"]["wikitext"]
        except (requests.RequestException, ValueError) as e:
            last = e
            time.sleep(3 * (attempt + 1))
    raise ScrapeError(f"Could not load Wikipedia page {page}: {last}")


def wiki_url(title, anchor=None):
    url = "https://en.wikipedia.org/wiki/" + quote(title.replace(" ", "_"))
    if anchor:
        url += "#" + quote(anchor.replace(" ", "_"))
    return url


# ---------------------------------------------------------------- flags

# flagicon codes/names -> (ISO 3166 alpha-2, display name)
COUNTRIES = {
    "USA": ("US", "United States"), "US": ("US", "United States"), "UNITED STATES": ("US", "United States"),
    "BRA": ("BR", "Brazil"), "BRAZIL": ("BR", "Brazil"), "RUS": ("RU", "Russia"), "RUSSIA": ("RU", "Russia"),
    "GEO": ("GE", "Georgia"), "GEORGIA": ("GE", "Georgia"), "ARM": ("AM", "Armenia"), "ARMENIA": ("AM", "Armenia"),
    "UAE": ("AE", "United Arab Emirates"), "ARE": ("AE", "United Arab Emirates"), "UNITED ARAB EMIRATES": ("AE", "United Arab Emirates"),
    "GBR": ("GB", "United Kingdom"), "UK": ("GB", "United Kingdom"), "UNITED KINGDOM": ("GB", "United Kingdom"),
    "IRL": ("IE", "Ireland"), "IRELAND": ("IE", "Ireland"), "CAN": ("CA", "Canada"), "CANADA": ("CA", "Canada"),
    "MEX": ("MX", "Mexico"), "MEXICO": ("MX", "Mexico"), "AUS": ("AU", "Australia"), "AUSTRALIA": ("AU", "Australia"),
    "NZL": ("NZ", "New Zealand"), "NEW ZEALAND": ("NZ", "New Zealand"), "FRA": ("FR", "France"), "FRANCE": ("FR", "France"),
    "GER": ("DE", "Germany"), "DEU": ("DE", "Germany"), "GERMANY": ("DE", "Germany"), "POL": ("PL", "Poland"), "POLAND": ("PL", "Poland"),
    "ITA": ("IT", "Italy"), "ITALY": ("IT", "Italy"), "ESP": ("ES", "Spain"), "SPAIN": ("ES", "Spain"),
    "POR": ("PT", "Portugal"), "PRT": ("PT", "Portugal"), "PORTUGAL": ("PT", "Portugal"), "NED": ("NL", "Netherlands"),
    "NLD": ("NL", "Netherlands"), "NETHERLANDS": ("NL", "Netherlands"), "BEL": ("BE", "Belgium"), "SUI": ("CH", "Switzerland"),
    "SWE": ("SE", "Sweden"), "SWEDEN": ("SE", "Sweden"), "NOR": ("NO", "Norway"), "DEN": ("DK", "Denmark"), "FIN": ("FI", "Finland"),
    "AUT": ("AT", "Austria"), "CZE": ("CZ", "Czech Republic"), "SVK": ("SK", "Slovakia"), "UKR": ("UA", "Ukraine"),
    "UKRAINE": ("UA", "Ukraine"), "BLR": ("BY", "Belarus"), "LTU": ("LT", "Lithuania"), "LAT": ("LV", "Latvia"), "EST": ("EE", "Estonia"),
    "MDA": ("MD", "Moldova"), "ROU": ("RO", "Romania"), "BUL": ("BG", "Bulgaria"), "BGR": ("BG", "Bulgaria"), "SRB": ("RS", "Serbia"),
    "SERBIA": ("RS", "Serbia"), "CRO": ("HR", "Croatia"), "HRV": ("HR", "Croatia"), "BIH": ("BA", "Bosnia and Herzegovina"),
    "MNE": ("ME", "Montenegro"), "MKD": ("MK", "North Macedonia"), "ALB": ("AL", "Albania"), "SLO": ("SI", "Slovenia"),
    "SVN": ("SI", "Slovenia"), "HUN": ("HU", "Hungary"), "GRE": ("GR", "Greece"), "GRC": ("GR", "Greece"), "CYP": ("CY", "Cyprus"),
    "TUR": ("TR", "Turkey"), "TURKEY": ("TR", "Turkey"), "AZE": ("AZ", "Azerbaijan"), "KAZ": ("KZ", "Kazakhstan"),
    "UZB": ("UZ", "Uzbekistan"), "KGZ": ("KG", "Kyrgyzstan"), "TJK": ("TJ", "Tajikistan"), "TKM": ("TM", "Turkmenistan"),
    "MGL": ("MN", "Mongolia"), "MNG": ("MN", "Mongolia"), "CHN": ("CN", "China"), "CHINA": ("CN", "China"), "JPN": ("JP", "Japan"),
    "JAPAN": ("JP", "Japan"), "KOR": ("KR", "South Korea"), "SOUTH KOREA": ("KR", "South Korea"), "PRK": ("KP", "North Korea"),
    "TPE": ("TW", "Taiwan"), "HKG": ("HK", "Hong Kong"), "THA": ("TH", "Thailand"), "THAILAND": ("TH", "Thailand"),
    "PHI": ("PH", "Philippines"), "PHL": ("PH", "Philippines"), "PHILIPPINES": ("PH", "Philippines"), "VIE": ("VN", "Vietnam"),
    "VNM": ("VN", "Vietnam"), "MAS": ("MY", "Malaysia"), "MYS": ("MY", "Malaysia"), "SGP": ("SG", "Singapore"), "SIN": ("SG", "Singapore"),
    "INA": ("ID", "Indonesia"), "IDN": ("ID", "Indonesia"), "IND": ("IN", "India"), "INDIA": ("IN", "India"), "PAK": ("PK", "Pakistan"),
    "AFG": ("AF", "Afghanistan"), "IRI": ("IR", "Iran"), "IRN": ("IR", "Iran"), "IRQ": ("IQ", "Iraq"), "SYR": ("SY", "Syria"),
    "JOR": ("JO", "Jordan"), "LBN": ("LB", "Lebanon"), "ISR": ("IL", "Israel"), "KSA": ("SA", "Saudi Arabia"), "SAU": ("SA", "Saudi Arabia"),
    "BHR": ("BH", "Bahrain"), "BRN": ("BH", "Bahrain"), "QAT": ("QA", "Qatar"), "KUW": ("KW", "Kuwait"), "EGY": ("EG", "Egypt"),
    "MAR": ("MA", "Morocco"), "TUN": ("TN", "Tunisia"), "ALG": ("DZ", "Algeria"), "NGR": ("NG", "Nigeria"), "NGA": ("NG", "Nigeria"),
    "CMR": ("CM", "Cameroon"), "COD": ("CD", "DR Congo"), "RSA": ("ZA", "South Africa"), "ZAF": ("ZA", "South Africa"),
    "GHA": ("GH", "Ghana"), "SEN": ("SN", "Senegal"), "ANG": ("AO", "Angola"), "ARG": ("AR", "Argentina"), "CHI": ("CL", "Chile"),
    "CHL": ("CL", "Chile"), "PER": ("PE", "Peru"), "COL": ("CO", "Colombia"), "VEN": ("VE", "Venezuela"), "ECU": ("EC", "Ecuador"),
    "ECUADOR": ("EC", "Ecuador"), "BOL": ("BO", "Bolivia"), "URU": ("UY", "Uruguay"), "URY": ("UY", "Uruguay"), "PAR": ("PY", "Paraguay"),
    "CUB": ("CU", "Cuba"), "CUBA": ("CU", "Cuba"), "DOM": ("DO", "Dominican Republic"), "PUR": ("PR", "Puerto Rico"),
    "PRI": ("PR", "Puerto Rico"), "JAM": ("JM", "Jamaica"), "HAI": ("HT", "Haiti"), "PAN": ("PA", "Panama"), "CRC": ("CR", "Costa Rica"),
    "GUA": ("GT", "Guatemala"), "SUR": ("SR", "Suriname"), "ISL": ("IS", "Iceland"), "MLT": ("MT", "Malta"),
    "ENG": ("ENG", "England"), "ENGLAND": ("ENG", "England"), "SCO": ("SCT", "Scotland"), "SCOTLAND": ("SCT", "Scotland"),
    "MYA": ("MM", "Myanmar"), "LAO": ("LA", "Laos"), "CAM": ("KH", "Cambodia"), "CUW": ("CW", "Curaçao"), "NEP": ("NP", "Nepal"), "SRI": ("LK", "Sri Lanka"), "MLI": ("ML", "Mali"),
    "WAL": ("WLS", "Wales"), "WALES": ("WLS", "Wales"), "NIR": ("GB", "Northern Ireland"),
}
SUBDIVISION_FLAGS = {"ENG": "gbeng", "SCT": "gbsct", "WLS": "gbwls"}


def flag_emoji(iso):
    if iso in SUBDIVISION_FLAGS:
        tag = "".join(chr(0xE0000 + ord(ch)) for ch in SUBDIVISION_FLAGS[iso])
        return "\U0001F3F4" + tag + "\U000E007F"
    if len(iso) == 2 and iso.isalpha():
        return "".join(chr(0x1F1E6 + ord(ch) - ord("A")) for ch in iso.upper())
    return ""


def country_from(cell):
    m = re.search(r"\{\{\s*(?:flagicon|flag|flagathlete|flagcountry)\s*\|\s*([^|}]+)", cell, re.I)
    if not m:
        return "", ""
    key = m.group(1).strip().upper()
    if key in COUNTRIES:
        iso, name = COUNTRIES[key]
        return name, flag_emoji(iso)
    if len(key) == 2 and key.isalpha():
        return "", flag_emoji(key)
    return m.group(1).strip(), ""


# ---------------------------------------------------------------- wikitext helpers

def strip_refs(s):
    s = re.sub(r"<ref[^>]*/>", "", s, flags=re.S)
    return re.sub(r"<ref[^>]*>.*?</ref>", "", s, flags=re.S)


def plain(s):
    """Wikitext -> plain text (links -> their label, templates removed)."""
    s = strip_refs(s or "")
    s = re.sub(r"\{\{\s*sortname\s*\|([^|}]*)\|([^|}]*)[^}]*\}\}", r"\1 \2", s, flags=re.I)
    s = re.sub(r"\{\{\s*(?:nowrap|small)\s*\|([^{}]*)\}\}", r"\1", s, flags=re.I)
    for _ in range(3):
        s = re.sub(r"\{\{[^{}]*\}\}", "", s)
    s = re.sub(r"\[\[(?:[^|\]]*\|)?([^\]]*)\]\]", r"\1", s)
    s = re.sub(r"<[^>]+>", "", s)
    s = s.replace("'''", "").replace("''", "").replace("&nbsp;", " ")
    return re.sub(r"\s+", " ", s).strip()


def link_target(s):
    m = re.search(r"\[\[([^|\]#]+)(?:#[^|\]]*)?(?:\|[^\]]*)?\]\]", s or "")
    return m.group(1).strip() if m else None


def find_template_end(text, start):
    depth, i = 0, start
    while i < len(text) - 1:
        two = text[i:i + 2]
        if two == "{{":
            depth += 1
            i += 2
            continue
        if two == "}}":
            depth -= 1
            i += 2
            if depth == 0:
                return i
            continue
        i += 1
    return len(text)


def split_params(body):
    """Split template body on top-level pipes (not inside {{ }} or [[ ]])."""
    parts, depth_t, depth_l, cur, i = [], 0, 0, "", 0
    while i < len(body):
        two = body[i:i + 2]
        if two == "{{":
            depth_t += 1; cur += two; i += 2; continue
        if two == "}}":
            depth_t -= 1; cur += two; i += 2; continue
        if two == "[[":
            depth_l += 1; cur += two; i += 2; continue
        if two == "]]":
            depth_l -= 1; cur += two; i += 2; continue
        if body[i] == "|" and depth_t == 0 and depth_l == 0:
            parts.append(cur); cur = ""; i += 1; continue
        cur += body[i]
        i += 1
    parts.append(cur)
    return parts


MONTHS = {m: i for i, m in enumerate(
    ["jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"], 1)}


def parse_date(s):
    s = s or ""
    m = re.search(r"\{\{\s*(?:start date|dts|date)\s*\|\s*(\d{4})\s*\|\s*([A-Za-z]+|\d{1,2})\s*\|\s*(\d{1,2})", s, re.I)
    if m:
        y, mo, d = m.groups()
        mo = int(mo) if mo.isdigit() else MONTHS.get(mo[:3].lower())
        if mo:
            return dt.date(int(y), mo, int(d))
    m = re.search(r"([A-Za-z]+)\s+(\d{1,2}),?\s+(\d{4})", plain(s))
    if m and m.group(1)[:3].lower() in MONTHS:
        return dt.date(int(m.group(3)), MONTHS[m.group(1)[:3].lower()], int(m.group(2)))
    m = re.search(r"(\d{1,2})\s+([A-Za-z]+)\s+(\d{4})", plain(s))
    if m and m.group(2)[:3].lower() in MONTHS:
        return dt.date(int(m.group(3)), MONTHS[m.group(2)[:3].lower()], int(m.group(1)))
    return None


def infobox_field(text, field):
    m = re.search(r"^\s*\|\s*" + field + r"\s*=\s*(.*)$", text, re.M | re.I)
    return m.group(1).strip() if m else ""


def section(text, heading_rx):
    m = re.search(r"^(==+)\s*" + heading_rx + r"\s*\1\s*$", text, re.M | re.I)
    if not m:
        return ""
    level = len(m.group(1))
    nxt = re.search(r"^={2," + str(level) + r"}[^=].*?={2," + str(level) + r"}\s*$", text[m.end():], re.M)
    return text[m.end(): m.end() + nxt.start() if nxt else len(text)]


# ---------------------------------------------------------------- fight cards

def normalise_section(name, event_title=""):
    n = plain(name)
    n = re.sub(r"\s*\(.*?\)\s*$", "", n).strip()   # drop broadcaster "(Paramount+)"
    low = n.lower()
    if not n or low in ("fight card", "card") or (event_title and low == plain(event_title).lower()):
        return "Main card"
    if "early" in low and "prelim" in low:
        return "Early prelims"
    if "prelim" in low:
        return "Prelims"
    if "main" in low:
        return "Main card"
    return n


def make_fighter(cell):
    country, flag = country_from(cell)
    raw = plain(cell)
    champ = bool(re.search(r"\(\s*c\s*\)", raw))
    name = re.sub(r"\(\s*(?:c|ic)\s*\)", "", raw).strip()
    f = {"name": name}
    if country:
        f["country"] = country
    if flag:
        f["flag"] = flag
    if champ:
        f["rank"] = "C"
    target = link_target(cell)
    if target:
        f["url"] = wiki_url(target)
        f["_page"] = target  # used by enrich_fighters(), removed before saving
    return f


def make_result(mid, method, rnd, tm):
    """Wikipedia lists the winner first with 'def.'; draws / no contests keep 'vs.' with a method."""
    m = plain(method)
    m = re.sub(r"\s*\((?:\d+\s*[–-]\s*\d+\s*,?\s*)+\)", "", m).strip()   # drop judges' scores
    won = plain(mid).lower().startswith("def")
    if not won and not re.search(r"draw|no contest|\bnc\b", m, re.I):
        return None
    return {"winner": "a" if won else "", "method": m, "round": plain(rnd), "time": plain(tm)}


def make_bout(weight, a, mid, b, notes, sect, method="", rnd="", tm=""):
    if not plain(a) or not plain(b):
        return None
    fa, fb = make_fighter(a), make_fighter(b)
    if not fa["name"] or not fb["name"] or fa["name"].upper() == "TBA" or fb["name"].upper() == "TBA":
        return None
    note = plain(notes)
    title = bool(re.search(r"\bfor the\b.*\b(championship|title)\b", note, re.I)) and "eliminator" not in note.lower()
    bout = {"a": fa["name"], "b": fb["name"], "section": sect, "weight": plain(weight),
            "title": title, "notes": note, "fa": fa, "fb": fb}
    result = make_result(mid, method, rnd, tm)
    if result:
        bout["result"] = result
    return bout


def parse_mmaevent_templates(text, event_title):
    """{{MMAevent card|Main card}} {{MMAevent bout|weight|A|vs.|B|method|round|time|notes}} (UFC/RAF pages)."""
    bouts, sect = [], "Main card"
    for m in re.finditer(r"\{\{\s*MMAevent (card|bout)\b", text, re.I):
        end = find_template_end(text, m.start())
        params = split_params(text[m.start() + 2: end - 2])[1:]
        if m.group(1).lower() == "card":
            sect = normalise_section(params[0] if params else "", event_title)
            continue
        params += [""] * (8 - len(params))
        b = make_bout(params[0], params[1], params[2], params[3], params[7], sect, params[4], params[5], params[6])
        if b:
            bouts.append(b)
    return bouts


def parse_wikitables(text, event_title):
    """Season pages: | weight || {{flagicon}} A || vs. || B || method || round || time || notes."""
    bouts = []
    for table in re.findall(r"\{\|.*?\n\|\}", text, re.S):
        sect = "Main card"
        for row in re.split(r"\n\|-[^\n]*", table):
            lines = [ln for ln in row.split("\n") if ln.strip()]
            if any(ln.lstrip().startswith("!") for ln in lines):
                head = " ".join(lines)
                bold = re.search(r"'''(.+?)'''", head)
                if bold and "colspan" in head:
                    sect = normalise_section(bold.group(1), event_title)
                continue
            cells = []
            for ln in lines:
                if not ln.startswith("|") or ln.startswith("|}") or ln.startswith("{|"):
                    if cells:
                        cells[-1] += "\n" + ln
                    continue
                for c in (ln[1:].split("||") if "||" in ln else [ln[1:]]):
                    # drop cell attributes like "align=center|vs."
                    sub = split_params(c)
                    cells.append(sub[-1] if len(sub) > 1 and "=" in sub[0] and "[[" not in sub[0] and "{{" not in sub[0] else c)
            if len(cells) >= 4 and re.match(r"\s*(vs\.?|def\.?)\s*$", plain(cells[2]), re.I):
                cells += [""] * (8 - len(cells))
                b = make_bout(cells[0], cells[1], cells[2], cells[3], cells[7], sect, cells[4], cells[5], cells[6])
                if b:
                    bouts.append(b)
    return bouts


def parse_card(text, event_title):
    card = section(text, r"(Fight card|Results|Card)") or text
    return parse_mmaevent_templates(card, event_title) or parse_wikitables(card, event_title)


# ---------------------------------------------------------------- start-time estimates

def estimate_start(promo, title, day, city=""):
    """Wikipedia only has dates. Rough usual main-card start times; replaced by real times from odds.py."""
    t = title.lower()
    tz, hour, minute = "America/New_York", 20, 0
    if promo == "ONE":
        if "friday fights" in t:
            tz, hour, minute = "Asia/Bangkok", 19, 30
        elif "samurai" in t or "japan" in city.lower() or "tokyo" in city.lower():
            tz, hour = "Asia/Tokyo", 17
        else:
            tz, hour = "Asia/Bangkok", 8
    city_l = city.lower()
    for key, zone, h in (("abu dhabi", "Asia/Dubai", 20), ("riyadh", "Asia/Riyadh", 20), ("qatar", "Asia/Qatar", 20),
                         ("al rayyan", "Asia/Qatar", 20), ("sydney", "Australia/Sydney", 13), ("perth", "Australia/Perth", 13),
                         ("england", "Europe/London", 20), ("london", "Europe/London", 20), ("newcastle", "Europe/London", 20),
                         ("glasgow", "Europe/London", 20), ("manchester", "Europe/London", 20), ("birmingham", "Europe/London", 20),
                         ("paris", "Europe/Paris", 21), ("moscow", "Europe/Moscow", 20), ("tbilisi", "Asia/Tbilisi", 20),
                         ("dubai", "Asia/Dubai", 20), ("jeddah", "Asia/Riyadh", 20), ("dublin", "Europe/Dublin", 20),
                         ("belfast", "Europe/London", 20), ("madrid", "Europe/Madrid", 21), ("brussels", "Europe/Brussels", 21),
                         ("berlin", "Europe/Berlin", 20), ("pretoria", "Africa/Johannesburg", 20),
                         ("johannesburg", "Africa/Johannesburg", 20), ("cape town", "Africa/Johannesburg", 20),
                         ("casablanca", "Africa/Casablanca", 21), ("lagos", "Africa/Lagos", 20)):
        if key in city_l and promo != "ONE":
            tz, hour, minute = zone, h, 0
            break
    start = dt.datetime.combine(day, dt.time(hour, minute), ZoneInfo(tz))
    return int(start.timestamp() * 1000)


# ---------------------------------------------------------------- per-promotion

def event_record(promo, title, day, url, bouts, city=""):
    slug = re.sub(r"[^a-z0-9]+", "-", plain(title).lower()).strip("-")
    return {
        "id": f"{promo.lower()}-{slug}",
        "promotion": promo,
        "title": plain(title),
        "url": url,
        "date": day.isoformat(),
        "startMs": estimate_start(promo, plain(title), day, city),
        "timeEstimated": True,
        "prelimsMs": None,
        "earlyPrelimsMs": None,
        "bouts": bouts,
        "finished": bool(bouts) and all(b.get("result") for b in bouts),
    }


def table_rows(table_src):
    """(date, event cell, city) for each row of a Wikipedia events table."""
    rows = []
    for row in re.split(r"\n\|-[^\n]*", table_src):
        cells = [c for c in re.split(r"\n\|", "\n" + row) if c.strip()]
        cells = [c for c in cells if not c.lstrip().startswith(("!", "{|", "}"))]
        ev_cell = next((c for c in cells if re.search(r"\[\[|^\s*\D", c) and not parse_date(c)
                        and not re.match(r"\s*(align|scope|style|rowspan|<ref)", c)), None)
        day = next((parse_date(c) for c in cells if parse_date(c)), None)
        if ev_cell and day:
            rows.append((day, ev_cell, plain(cells[-1]) if cells else ""))
    return rows


def from_list_page(promo, list_page):
    """UFC / RAF: scheduled-events table (plus recent past events, for results) linking to one page per event."""
    _, text = wikitext(list_page)
    table_src = section(text, r"Scheduled events")
    if not table_src:
        raise ScrapeError(f"No 'Scheduled events' section on {list_page} (layout changed?)")
    today = dt.datetime.now(ET).date()
    upcoming = sorted([r for r in table_rows(table_src) if r[0] >= today - dt.timedelta(days=1)], key=lambda r: r[0])
    # "<= today": editors often move an event to Past events while it is still on,
    # so on fight day it can be in neither list unless today counts as past too.
    past = [r for r in table_rows(section(text, r"Past events"))
            if today - dt.timedelta(days=RESULTS_DAYS) <= r[0] <= today]
    past = sorted(past, key=lambda r: r[0], reverse=True)[:MAX_RESULTS_PER_PROMO]
    events, seen = [], set()
    for day, ev_cell, city in upcoming[:MAX_EVENTS_PER_PROMO] + past:
        target = link_target(ev_cell)
        label = plain(ev_cell)
        key = target or label
        if key in seen:
            continue
        seen.add(key)
        if target:
            ptitle, ptext = wikitext(target, required=False)
            if ptext:
                name = plain(infobox_field(ptext, "name")) or label
                pday = parse_date(infobox_field(ptext, "date")) or day
                pcity = plain(infobox_field(ptext, "city")) or city
                events.append(event_record(promo, name, pday, wiki_url(ptitle), parse_card(ptext, name), pcity))
                continue
        events.append(event_record(promo, label, day, wiki_url(list_page), [], city))
    return events


def from_season_pages(promo, page_fmt):
    """BKFC / ONE: '<year> in ...' pages with one ==section== per event."""
    today = dt.datetime.now(ET).date()
    years = [today.year] + ([today.year + 1] if today.month >= 10 else [])
    events, found_page = [], False
    for year in years:
        page = page_fmt.format(year=year)
        ptitle, text = wikitext(page, required=(year == today.year))
        if not text:
            continue
        found_page = True
        seen = set()
        # events are usually ==Event== sections; some pages nest them as ===Event=== under ==Events==
        for m in re.finditer(r"^(={2,3})([^=].*?)\1\s*$", text, re.M):
            heading = m.group(2).strip()
            body = section(text, re.escape(heading))
            if "infobox" not in body.lower():
                continue
            if len(m.group(1)) == 2 and any("infobox" in section(body, re.escape(sub.group(1).strip())).lower()
                                            for sub in re.finditer(r"^===([^=].*?)===\s*$", body, re.M)):
                continue   # a parent section like ==Events== whose events are ===sub-sections===
            day = parse_date(infobox_field(body, "date"))
            if not day or day < today - dt.timedelta(days=RESULTS_DAYS):
                continue
            name = plain(infobox_field(body, "name")) or heading
            city = plain(infobox_field(body, "city"))
            bouts = parse_card(body, name)
            if not bouts and len(m.group(1)) == 3:
                # card in a sibling ===Fight card=== section: read on until the next event (or ==section==)
                rest = text[m.end():]
                stop = len(rest)
                for nxt in re.finditer(r"^(={2,3})([^=].*?)\1\s*$", rest, re.M):
                    if len(nxt.group(1)) == 2 or "infobox" in section(rest, re.escape(nxt.group(2).strip())).lower():
                        stop = nxt.start()
                        break
                bouts = parse_card(rest[:stop], name)
            if re.search(r"\(cancelled\)", heading, re.I):
                continue
            ev = event_record(promo, name, day, wiki_url(ptitle, heading), bouts, city)
            if ev["id"] in seen:
                continue
            seen.add(ev["id"])
            events.append(ev)
    if not found_page:
        raise ScrapeError(f"No season page found for {promo}")
    events.sort(key=lambda e: e["startMs"])
    upcoming = [e for e in events if e["date"] >= (today - dt.timedelta(days=1)).isoformat()]
    past = [e for e in events if e["date"] < (today - dt.timedelta(days=1)).isoformat()]
    return upcoming[:MAX_EVENTS_PER_PROMO] + past[-MAX_RESULTS_PER_PROMO:]


# ---------------------------------------------------------------- fighter pages (photo, record, stats)

WIKIDATA = "https://www.wikidata.org/w/api.php"
COMMONS = "https://commons.wikimedia.org/w/api.php"


def api_query(params, url=API, tries=3):
    base = {"action": "query", "format": "json", "formatversion": 2, "maxlag": 5}
    for attempt in range(tries):
        try:
            r = session.get(url, params={**base, **params}, timeout=20)
            if r.status_code == 429 or r.status_code >= 500:
                print(f"  {url.split('/')[2]} answered HTTP {r.status_code}, backing off")
                time.sleep(min(int(r.headers.get("Retry-After", "5") or 5), 15))
                continue
            j = r.json()
            if j.get("error", {}).get("code") == "maxlag":
                time.sleep(5)
                continue
            time.sleep(0.3)
            return j
        except (requests.RequestException, ValueError) as e:
            print(f"  {url.split('/')[2]} request failed: {e}")
            time.sleep(2)
    return {}


def template_params(tpl):
    """{{name|a|b|k=v}} -> (positional list, named dict)."""
    parts = split_params(tpl[2:-2])
    pos, named = [], {}
    for part in parts[1:]:
        if "=" in part and not part.lstrip().startswith(("[[", "{{")):
            k, v = part.split("=", 1)
            named[k.strip().lower()] = v.strip()
        else:
            pos.append(part.strip())
    return pos, named


def first_template(value, names):
    m = re.search(r"\{\{\s*(" + names + r")\s*\|", value or "", re.I)
    if not m:
        return None
    end = find_template_end(value, m.start())
    return template_params(value[m.start():end])


def measure(value):
    """Heights / reaches: {{height|ft=6|in=1}}, {{convert|76|in|cm}}, or plain text."""
    value = strip_refs(value or "")
    h = first_template(value, r"height")
    if h:
        _, n = h
        if n.get("ft"):
            return f"{n['ft']} ft {n.get('in', '0')} in"
        if n.get("m"):
            return f"{n['m']} m"
        if n.get("cm"):
            return f"{n['cm']} cm"
    c = first_template(value, r"convert|cvt")
    if c:
        pos, _ = c
        if len(pos) >= 2:
            if len(pos) >= 4 and pos[1] == "ft" and re.match(r"^\d", pos[2]):
                return f"{pos[0]} ft {pos[2]} in"
            return f"{pos[0]} {pos[1]}"
    return plain(re.split(r"<br\s*/?>", value)[0])


def age_from(value):
    t = first_template(value, r"birth date and age|birth-date and age|bda")
    if t:
        nums = [x for x in t[0] if re.match(r"^\d+$", x)]
        if len(nums) >= 3:
            born = dt.date(int(nums[0]), int(nums[1]), int(nums[2]))
            today = dt.date.today()
            return str(today.year - born.year - ((today.month, today.day) < (born.month, born.day)))
    return ""


def parse_infobox(text):
    m = re.search(r"\{\{\s*Infobox", text or "", re.I)
    if not m:
        return {}
    _, named = template_params(text[m.start():find_template_end(text, m.start())])
    return named


def fighter_details(text):
    box = parse_infobox(text)
    out, stats = {}, {}
    nick = plain(re.split(r"<br\s*/?>", box.get("nickname", ""))[0]).strip("\"'“” ")
    if nick:
        out["nickname"] = nick

    def num(key):
        v = re.sub(r"\D", "", plain(box.get(key, "")))
        return int(v) if v else None

    def tally(prefix):
        """Records are split by finish type: mma_ko_win, mma_sub_win, mma_dec_win ... (or a plain mma_win total)."""
        res = []
        for kind in ("win", "loss"):
            total = num(f"{prefix}_{kind}")
            if total is None:
                parts = [num(k) for k in box if re.fullmatch(prefix + r"_[a-z]+_" + kind, k)]
                parts = [x for x in parts if x is not None]
                total = sum(parts) if parts else None
            res.append(total)
        res.append(num(f"{prefix}_draw"))
        return res
    wins, losses, draws = tally("mma")
    if wins is None and losses is None:  # boxers / bare-knuckle only
        wins, losses, draws = num("wins"), num("losses"), num("draws")
    if wins is None and losses is None:  # kickboxers / Muay Thai (common on ONE cards)
        wins, losses, draws = tally("kickbox")   # Infobox martial artist: kickbox_win / kickbox_loss
    if wins is None and losses is None:
        wins, losses, draws = tally("kick")
    if wins is not None or losses is not None:
        out["record"] = f"{wins or 0}-{losses or 0}-{draws or 0}"
    age = age_from(box.get("birth_date", ""))
    if age:
        stats["Age"] = age
    for key, label in (("height", "Height"), ("reach", "Reach")):
        v = measure(box.get(key, ""))
        if v:
            stats[label] = v
    teams = [plain(t).lstrip("* ") for t in re.split(r"<br\s*/?>|\n\*", strip_refs(box.get("team", "")))]
    teams = [t for t in teams if t]
    team = re.sub(r"\s*\([^)]*\)\s*$", "", teams[-1]) if teams else ""  # most recent team, years dropped
    if team:
        stats["Team"] = team
    if stats:
        out["stats"] = stats
    return out


def credit_text(meta):
    artist = re.sub(r"<[^>]+>", "", meta.get("Artist", {}).get("value", "")).strip()
    lic = meta.get("LicenseShortName", {}).get("value", "").strip()
    return " · ".join(x for x in (artist[:60], lic) if x)


def photo_credit(c):
    return ("Photo: " + c + " (Wikimedia Commons)") if c else "Photo: Wikimedia Commons"


def enrich_fighters(events):
    """Adds photo (free-licence images only), record, nickname and stats from each fighter's Wikipedia page."""
    wanted = {}
    for e in events:
        for b in e["bouts"]:
            for f in (b["fa"], b["fb"]):
                page = f.pop("_page", None)
                if page:
                    wanted.setdefault(page, []).append(f)
    titles = list(wanted)
    found = {}      # requested title -> page dict
    for i in range(0, len(titles), 50):
        chunk = titles[i:i + 50]
        j = api_query({"prop": "pageimages|revisions|pageprops", "ppprop": "wikibase_item",
                       "piprop": "thumbnail|name", "pithumbsize": 400,
                       "pilicense": "free", "rvprop": "content", "rvslots": "main", "redirects": 1,
                       "titles": "|".join(chunk)})
        q = j.get("query", {})
        alias = {}
        for m in q.get("normalized", []) + q.get("redirects", []):
            alias[m["from"]] = m["to"]
        pages = {p["title"]: p for p in q.get("pages", [])}
        for t in chunk:
            final = t
            for _ in range(3):
                final = alias.get(final, final)
            if final in pages:
                found[t] = pages[final]

    # credits for the photos (author + licence), from Commons file metadata
    files = sorted({"File:" + p["pageimage"] for p in found.values() if p.get("pageimage") and p.get("thumbnail")})
    credit = {}
    for i in range(0, len(files), 50):
        j = api_query({"prop": "imageinfo", "iiprop": "extmetadata", "iiextmetadatalanguage": "en",
                       "iiextmetadatafilter": "Artist|LicenseShortName", "titles": "|".join(files[i:i + 50])})
        q = j.get("query", {})
        alias = {m["from"]: m["to"] for m in q.get("normalized", [])}
        back = {alias.get(f, f): f for f in files[i:i + 50]}
        for p in q.get("pages", []):
            meta = (p.get("imageinfo") or [{}])[0].get("extmetadata", {})
            credit[back.get(p["title"], p["title"]).replace(" ", "_")] = credit_text(meta)

    got = 0
    for t, page in found.items():
        text = ((page.get("revisions") or [{}])[0].get("slots", {}).get("main", {}).get("content", ""))
        details = fighter_details(text) if text else {}
        thumb = (page.get("thumbnail") or {}).get("source")
        if thumb:
            details["photo"] = thumb
            c = credit.get(("File:" + page.get("pageimage", "")).replace(" ", "_"), "")
            details["photoCredit"] = photo_credit(c)
            got += 1
        qid = (page.get("pageprops") or {}).get("wikibase_item")
        for f in wanted[t]:
            if f.get("_must_say", "").lower() not in text.lower():
                continue   # somebody else with the same name
            f.update(details)
            if qid:
                f["_qid"] = qid  # lets fill_missing_photos() skip the name search
    print(f"Fighter pages: {len(found)}/{len(titles)} found, {got} with photos")


# ---------------------------------------------------------------- photos from other-language Wikipedias

# Fighters with no free photo on English Wikipedia often have one on Japanese, Thai, Portuguese... Wikipedia.
# Wikidata links all language versions of a fighter's page, and its "image" (P18) points at Wikimedia Commons.
OTHER_WIKIS = ["jawiki", "thwiki", "ptwiki", "ruwiki", "frwiki", "eswiki", "dewiki", "kowiki", "zhwiki",
               "plwiki", "itwiki", "nlwiki", "svwiki", "kawiki", "hywiki", "kkwiki", "uzwiki", "tlwiki"]
# Name searches can hit a namesake, so only accept people described as fighters in our sports.
FIGHTER_WORDS = re.compile(r"mixed martial|martial artist|kick ?box|muay thai|bare[- ]knuckle|mma|lethwei|fighter", re.I)
CACHE_HIT_DAYS, CACHE_MISS_DAYS, MAX_LOOKUPS = 30, 7, 120
TIME_BUDGET_S = 240  # never let photo lookups hold up the fight cards; the rest happens on the next run


def find_qid(name):
    """Search Wikidata by name; only accept a result described as some kind of fighter."""
    j = api_query({"action": "wbsearchentities", "search": name, "language": "en", "uselang": "en",
                   "type": "item", "limit": 7}, url=WIKIDATA, tries=2)
    for r in j.get("search", []):
        if FIGHTER_WORDS.search(r.get("description", "") or ""):
            return r["id"]
    return None


def wikidata_entities(qids):
    out = {}
    qids = sorted(qids)
    for i in range(0, len(qids), 50):
        j = api_query({"action": "wbgetentities", "ids": "|".join(qids[i:i + 50]), "props": "claims|sitelinks"},
                      url=WIKIDATA)
        for q, ent in (j.get("entities") or {}).items():
            img = None
            for claim in (ent.get("claims") or {}).get("P18", []):
                img = ((claim.get("mainsnak") or {}).get("datavalue") or {}).get("value")
                if img:
                    break
            out[q] = {"image": img, "dead": bool((ent.get("claims") or {}).get("P570")),
                      "sitelinks": {k: v.get("title") for k, v in (ent.get("sitelinks") or {}).items()}}
    return out


def commons_files(files, want_thumb=True):
    """Commons filename -> (thumbnail url, credit text)."""
    out = {}
    files = sorted(set(files))
    for i in range(0, len(files), 50):
        chunk = files[i:i + 50]
        params = {"prop": "imageinfo", "iiprop": "url|extmetadata", "iiextmetadatalanguage": "en",
                  "iiextmetadatafilter": "Artist|LicenseShortName", "titles": "|".join("File:" + f for f in chunk)}
        if want_thumb:
            params["iiurlwidth"] = 400
        j = api_query(params, url=COMMONS)
        q = j.get("query", {})
        alias = {m["to"]: m["from"] for m in q.get("normalized", [])}
        for p in q.get("pages", []):
            info = (p.get("imageinfo") or [{}])[0]
            asked = alias.get(p["title"], p["title"])[5:]
            out[asked] = (info.get("thumburl") or info.get("url"), credit_text(info.get("extmetadata", {})))
    return out


def fill_missing_photos(events, cache_path):
    try:
        with open(cache_path) as f:
            cache = json.load(f)
    except Exception:
        cache = {}
    now = int(time.time() * 1000)
    day = 86_400_000

    groups = {}
    for e in events:
        for b in e.get("bouts", []):
            for f in (b["fa"], b["fb"]):
                if not f.get("photo") and f.get("name"):
                    groups.setdefault(f["name"], []).append(f)

    todo = []
    for name in groups:
        c = cache.get(name)
        fresh = c and now - c.get("checked", 0) < (CACHE_HIT_DAYS if c.get("photo") else CACHE_MISS_DAYS) * day
        if c and c.get("photo") and "via" not in c:
            fresh = False  # found before the stricter namesake checks: look again
        if not fresh:
            todo.append(name)
    todo = todo[:MAX_LOOKUPS]

    started = time.time()
    qids, searched, via = {}, [], {}
    for name in todo:
        if time.time() - started > TIME_BUDGET_S * 0.6:
            print(f"  time budget reached after {len(searched)} lookups; the rest wait for the next run")
            break
        searched.append(name)
        q = next((f["_qid"] for f in groups[name] if f.get("_qid")), None)
        via[name] = "page" if q else "search"
        q = q or find_qid(name)
        if q:
            qids[name] = q
    todo = searched
    ents = wikidata_entities(set(qids.values()))
    for n in [n for n, q in qids.items() if via[n] == "search" and ents.get(q, {}).get("dead")]:
        del qids[n]  # a namesake who has died is never the fighter on an upcoming card

    found = {}
    # 1) Wikidata's own image
    p18 = {n: ents.get(q, {}).get("image") for n, q in qids.items() if ents.get(q, {}).get("image")}
    info = commons_files(p18.values())
    for n, fn in p18.items():
        if info.get(fn, (None,))[0]:
            found[n] = {"photo": info[fn][0], "photoCredit": photo_credit(info[fn][1])}
    # 2) lead photo of the fighter's page on other-language Wikipedias (free-licence images only)
    for wiki in OTHER_WIKIS:
        if time.time() - started > TIME_BUDGET_S:
            break
        need = {n: ents[q]["sitelinks"][wiki] for n, q in qids.items()
                if n not in found and wiki in ents.get(q, {}).get("sitelinks", {})}
        if not need:
            continue
        host = f"https://{wiki[:-4].replace('_', '-')}.wikipedia.org/w/api.php"
        titles = list(need.items())
        for i in range(0, len(titles), 50):
            chunk = titles[i:i + 50]
            j = api_query({"prop": "pageimages", "piprop": "thumbnail|name", "pithumbsize": 400, "pilicense": "free",
                           "redirects": 1, "titles": "|".join(t for _, t in chunk)}, url=host)
            q = j.get("query", {})
            alias = {}
            for m in q.get("normalized", []) + q.get("redirects", []):
                alias[m["from"]] = m["to"]
            pages = {p["title"]: p for p in q.get("pages", [])}
            for n, t in chunk:
                final = t
                for _ in range(3):
                    final = alias.get(final, final)
                pg = pages.get(final) or {}
                thumb = (pg.get("thumbnail") or {}).get("source")
                if thumb:
                    found[n] = {"photo": thumb, "_file": pg.get("pageimage", "")}
    files = {n: v.pop("_file") for n, v in found.items() if "_file" in v}
    credits = commons_files([f.replace("_", " ") for f in files.values() if f], want_thumb=False)
    for n, fn in files.items():
        found[n]["photoCredit"] = photo_credit(credits.get(fn.replace("_", " "), (None, ""))[1])

    for name in todo:
        cache[name] = {**found.get(name, {}), "checked": now, "via": via.get(name, "search")}
    added = 0
    for name, fs in groups.items():
        c = cache.get(name) or {}
        if c.get("photo"):
            added += 1
            for f in fs:
                f["photo"], f["photoCredit"] = c["photo"], c.get("photoCredit", "Photo: Wikimedia Commons")
    with open(cache_path, "w") as f:
        json.dump(cache, f, indent=1, ensure_ascii=False, sort_keys=True)
    print(f"Other-language photos: looked up {len(todo)} fighters in {time.time() - started:.0f}s, "
          f"{len(found)} new, {added} with photos")


def pfl():
    """PFL: the yearly page has the fight cards; if its layout changes, the events list at least gives dates."""
    try:
        events = from_season_pages("PFL", "{year} in Professional Fighters League")
        today = (dt.datetime.now(ET).date() - dt.timedelta(days=1)).isoformat()
        if any(e["date"] >= today for e in events):
            return events
        print("  PFL yearly page has no upcoming events, trying List of PFL events")
    except ScrapeError as e:
        print(f"  PFL yearly page failed ({e}), trying List of PFL events")
    return from_list_page("PFL", "List of PFL events")


def keep_live_events(promo, events, previous, now_ms):
    """An event that is on right now must never vanish from the app (e.g. editors moving it between
    tables mid-event). If last run had it and this run lost it, reload its own page directly."""
    have = {e["id"] for e in events}
    for ev in previous.get("events", []):
        if ev.get("promotion") != promo or ev.get("finished") or ev.get("id") in have:
            continue
        if not (now_ms - 12 * 3600_000 <= (ev.get("startMs") or 0) <= now_ms + 6 * 3600_000):
            continue
        url = ev.get("url", "")
        if "/wiki/" not in url or "#" in url:
            continue   # season-page events: the whole page was already read this run
        title = unquote(url.split("/wiki/", 1)[1]).replace("_", " ")
        ptitle, ptext = wikitext(title, required=False)
        if not ptext:
            continue
        name = plain(infobox_field(ptext, "name")) or ev.get("title", title)
        day = parse_date(infobox_field(ptext, "date")) or dt.date.fromisoformat(ev["date"])
        city = plain(infobox_field(ptext, "city"))
        new = event_record(promo, name, day, wiki_url(ptitle), parse_card(ptext, name), city)
        print(f"  {promo}: '{name}' dropped off the list while it's on, loaded its page directly")
        events.append(new)
        have.add(new["id"])
    return events


def one(cache_path):
    """ONE: Wikipedia rarely lists their cards, so these come from onefc.com with exact start times."""
    by_name = {name.lower(): (name, iso) for iso, name in COUNTRIES.values()}

    def fighter(name, country, page):
        # try the Wikipedia page of the same name; enrich_fighters() checks it is about a ONE fighter
        f = {"name": name, "url": page, "_page": name, "_must_say": "ONE Championship"}
        if country:
            f["country"], iso = by_name.get(country.lower()) or COUNTRIES.get(country.upper(), ("", country))[::-1]
            if iso:
                f["flag"] = flag_emoji(iso)
        return f

    events, now_ms = [], int(time.time() * 1000)
    for x in onefc.load(cache_path):
        bouts = []
        for b in x["bouts"]:
            fa, fb = (fighter(*v) for v in zip(b["names"], b["countries"], b["pages"]))
            bout = {"a": fa["name"], "b": fb["name"], "section": "Main card", "weight": b["weight"], "title": b["title"],
                    "notes": f"For the ONE {b['weight']} World Championship" if b["title"] else "", "fa": fa, "fb": fb}
            if b.get("result"):
                bout["result"] = b["result"]
            bouts.append(bout)
        ev = event_record("ONE", x["title"], onefc.day_of(x["ms"]), x["url"], bouts)
        ev["id"] = "one-" + re.sub(r"[^a-z0-9]+", "-", x["title"].split(":")[0].lower()).strip("-")  # same id once names are added
        ev["startMs"], ev["timeEstimated"], ev["timeSource"] = x["ms"], False, "onefc.com"
        # a cancelled bout never gets a result: call the event done once the rest have theirs
        if any(b.get("result") for b in bouts) and now_ms > x["ms"] + 12 * 3600_000:
            ev["finished"] = True
        events.append(ev)
    return events


PROMOS = {
    "UFC": lambda: from_list_page("UFC", "List of UFC events"),
    "BKFC": lambda: from_season_pages("BKFC", "{year} in Bare Knuckle Fighting Championship"),
    "ONE": None,   # set in main(): needs the data folder
    "RAF": lambda: from_list_page("RAF", "Real American Freestyle"),
    "PFL": pfl,
}


def main():
    out_path = sys.argv[1] if len(sys.argv) > 1 else "data/events.json"
    health_path = os.path.join(os.path.dirname(out_path) or ".", "health.txt")
    try:
        with open(out_path) as f:
            previous = json.load(f)
    except Exception:
        previous = {"events": []}

    PROMOS["ONE"] = lambda: one(os.path.join(os.path.dirname(out_path) or ".", "debug", "one-cache.json"))
    now_ms = int(time.time() * 1000)
    all_events, health, report = [], {}, []
    for promo, fetch in PROMOS.items():
        try:
            events = fetch()
            if promo == "UFC" and not events:
                raise ScrapeError("No upcoming UFC events found (layout changed?)")
            try:
                events = keep_live_events(promo, events, previous, now_ms)
            except Exception as e:  # safety net only: never break the promotion over it
                print(f"[WARN] {promo}: could not check for dropped live events: {e}")
            all_events += events
            nb = sum(len(e["bouts"]) for e in events)
            health[promo] = {"ok": True, "events": len(events), "message": ""}
            print(f"[OK] {promo}: {len(events)} events, {nb} bouts")
        except Exception as e:
            msg = str(e)
            health[promo] = {"ok": False, "events": 0, "message": msg}
            print(f"[BROKEN] {promo}: {msg}")
            report.append(f"- **{promo} BROKEN**: {msg}")
            all_events += [ev for ev in previous.get("events", [])
                           if ev.get("promotion") == promo and (ev.get("startMs") or 0) > now_ms - 6 * 3600_000]

    try:
        enrich_fighters(all_events)
    except Exception as e:  # extras only: never break the fight cards over this
        print(f"[WARN] Could not load fighter pages: {e}")
    try:
        fill_missing_photos(all_events, os.path.join(os.path.dirname(out_path) or ".", "photo-cache.json"))
    except Exception as e:
        print(f"[WARN] Could not load photos from other Wikipedias: {e}")
    for ev in all_events:
        for b in ev.get("bouts", []):
            for f in (b["fa"], b["fb"]):
                f.pop("_page", None)
                f.pop("_qid", None)
                f.pop("_must_say", None)
    all_events.sort(key=lambda e: e["startMs"])
    data = {
        "generatedMs": now_ms,
        "source": "Wikipedia (CC BY-SA), onefc.com",
        "health": health,
        "events": all_events,
    }
    os.makedirs(os.path.dirname(out_path) or ".", exist_ok=True)
    with open(out_path, "w") as f:
        json.dump(data, f, indent=1, ensure_ascii=False)
    with open(health_path, "w") as f:
        if report:
            f.write("The fight card scraper (Wikipedia) hit problems:\n\n" + "\n".join(report) +
                    "\n\nThe app keeps showing the last good data for broken promotions. "
                    "Fix `scraper/wiki.py`, then re-run the **Update fight data** workflow.\n")
        else:
            f.write("All promotions OK.\n")
    sys.exit(1 if report else 0)


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Boils the public TV listings down to one small file that the app can read quickly.

Lines, tab-separated:
  LIVETV 1 <minute it was made>
  = or ~   plu:<id> or -   channel name   logo address     (~: another country's list, found by id only)
  <start>  <end>  <show>                                   (minutes since 1970)
"""
import collections, gzip, io, re, sys, time, urllib.request
import xml.etree.ElementTree as ET
from datetime import datetime

BASE = "https://raw.githubusercontent.com/matthuisman/i.mjh.nz/master/"
# In order of preference when only the channel's name is known.
SOURCES = [("SamsungTVPlus/us", "="), ("PlutoTV/us", "="), ("Roku/all", "="), ("Plex/us", "="), ("PlutoTV/all", "~")]
BEFORE, AFTER = 60, 26 * 60  # minutes to keep on either side of now

RENAME = {"TYT Network": "The Young Turks"}  # called something else in the app and most playlists

norm = lambda s: re.sub(r"[^a-z0-9+]", "", s.lower())
clean = lambda s: re.sub(r"\s+", " ", s or "").strip()

def minute(s):
    return int(datetime.strptime(s, "%Y%m%d%H%M%S %z").timestamp() // 60)

def show(title, sub, channel, repeats):
    """A channel of one program says which episode; others say the program, with the episode if it fits."""
    if not sub or norm(sub) == norm(title): return title or channel
    a, b = norm(title), norm(channel)
    if not a or repeats or a in b or b in a: return sub
    if a in norm(sub): return sub
    return f"{title}: {sub}" if len(title) + len(sub) < 60 else title

def condense(data, mark, now, seen):
    channels, shows = {}, collections.defaultdict(list)
    for _, e in ET.iterparse(io.BytesIO(data)):
        if e.tag == "channel":
            icon = e.find("icon")
            name = clean(e.findtext("display-name"))
            channels[e.get("id")] = (RENAME.get(name, name), icon.get("src", "") if icon is not None else "")
        elif e.tag == "programme":
            a, b = minute(e.get("start")), minute(e.get("stop"))
            if b > now - BEFORE and a < now + AFTER and b > a:
                shows[e.get("channel")].append((a, b, clean(e.findtext("title")), clean(e.findtext("sub-title"))))
        else: continue
        e.clear()
    for cid, (name, icon) in channels.items():
        found = sorted(shows.get(cid, []))
        if not name or not found: continue
        key = "plu:" + cid if re.fullmatch(r"[0-9a-f]{24}", cid) else "-"
        if key != "-":
            if key in seen: continue
            seen.add(key)
        titles = collections.Counter(t for _, _, t, _ in found)
        repeats = len(found) > 3 and titles.most_common(1)[0][1] > 0.8 * len(found)
        yield f"{mark}\t{key}\t{name}\t{icon}"
        last = 0
        for a, b, t, s in found:
            if a < last: continue  # the same slot listed twice
            last = b
            yield f"{a}\t{b}\t{show(t, s, name, repeats)}"

def main(out, folder=None):
    now, seen, lines, good = int(time.time() // 60), set(), [], 0
    for path, mark in SOURCES:
        try:
            if folder: raw = open(f"{folder}/{path.replace('/', '-')}.xml.gz", "rb").read()
            else: raw = urllib.request.urlopen(BASE + path + ".xml.gz", timeout=120).read()
            got = list(condense(gzip.decompress(raw), mark, now, seen))
        except Exception as e:
            print(path, "failed:", e); continue
        print(path, sum(l[0] in "=~" for l in got), "channels")
        lines += got; good += bool(got)
    if good < 3: sys.exit("too few listings came through; keeping the last guide")
    data = gzip.compress(("LIVETV 1 %d\n" % now + "\n".join(lines) + "\n").encode(), 9)
    open(out, "wb").write(data)
    print(len(data) // 1024, "KB")

main(*sys.argv[1:])

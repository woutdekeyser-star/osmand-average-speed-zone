#!/usr/bin/env python3
"""Builds the app's built-in list of Flemish trajectcontrole zones.

Inputs (fetched by .github/workflows/fetch-zone-sources.yml into data/raw/):
  osm-enforcement-be.osm   OSM relations type=enforcement in Belgium, with members (Geofabrik extract)
  regions.geojson          Boundaries of the Flemish, Brussels and Walloon regions (OSM)
  awv-trajectcontroles.csv List published by Agentschap Wegen en Verkeer (AWV), one marker per zone

Output: app/src/main/assets/builtin-zones.csv, in the app's zone CSV format, plus a report on stdout.

Camera positions and speed limits come from OpenStreetMap (ODbL). The AWV list is used to check
coverage, to name zones by municipality and to take the official section length.
"""
import csv
import json
import math
import re
import sys
import xml.etree.ElementTree as ET
from collections import Counter, defaultdict

RAW = sys.argv[1] if len(sys.argv) > 1 else "data/raw"
OUT = sys.argv[2] if len(sys.argv) > 2 else "app/src/main/assets/builtin-zones.csv"
MISSING = sys.argv[3] if len(sys.argv) > 3 else "tools/zones/awv-missing-in-osm.csv"

SITE_RADIUS_M = 60  # points closer than this are one camera site (camera + road node, both carriageways)
AWV_MATCH_M = 400   # an AWV marker this close to a zone's cameras or the line between them matches it


def dist(a, b):
    r = 6371000.0
    la1, lo1, la2, lo2 = map(math.radians, (a[0], a[1], b[0], b[1]))
    x = (lo2 - lo1) * math.cos((la1 + la2) / 2)
    return r * math.hypot(x, la2 - la1)


def seg_dist(p, a, b):
    """Distance from p to segment a-b, metres, on a local flat projection."""
    k = math.cos(math.radians(p[0]))
    ax, ay = (a[1] - p[1]) * k, a[0] - p[0]
    bx, by = (b[1] - p[1]) * k, b[0] - p[0]
    dx, dy = bx - ax, by - ay
    l2 = dx * dx + dy * dy
    t = 0 if l2 == 0 else max(0, min(1, -(ax * dx + ay * dy) / l2))
    return math.hypot(ax + t * dx, ay + t * dy) * 111195.0


def parse_speed(v):
    if not v:
        return None
    m = re.match(r"^\s*(\d+)\s*$", v)
    return int(m.group(1)) if m else None


# ---------- regions ----------

def load_regions(path):
    regions = []
    for f in json.load(open(path, encoding="utf-8"))["features"]:
        code = f["properties"].get("ISO3166-2")
        g = f["geometry"]
        polys = g["coordinates"] if g["type"] == "MultiPolygon" else [g["coordinates"]]
        regions.append((code, polys))
    return regions


def in_ring(pt, ring):
    x, y = pt[1], pt[0]
    inside = False
    j = len(ring) - 1
    for i in range(len(ring)):
        xi, yi = ring[i][0], ring[i][1]
        xj, yj = ring[j][0], ring[j][1]
        if (yi > y) != (yj > y) and x < (xj - xi) * (y - yi) / (yj - yi) + xi:
            inside = not inside
        j = i
    return inside


def region_of(pt, regions):
    for code, polys in regions:
        for poly in polys:
            if in_ring(pt, poly[0]) and not any(in_ring(pt, hole) for hole in poly[1:]):
                return code
    return None


# ---------- OSM ----------

def load_osm(path):
    root = ET.parse(path).getroot()
    tags = lambda e: {t.get("k"): t.get("v") for t in e.findall("tag")}
    nodes = {n.get("id"): ((float(n.get("lat")), float(n.get("lon"))), tags(n)) for n in root.findall("node")}
    ways = {w.get("id"): ([nd.get("ref") for nd in w.findall("nd")], tags(w)) for w in root.findall("way")}
    rels = []
    for r in root.findall("relation"):
        t = tags(r)
        if t.get("type") != "enforcement" or t.get("enforcement") != "average_speed":
            continue
        rels.append((r.get("id"), t, [(m.get("type"), m.get("ref"), m.get("role") or "") for m in r.findall("member")]))
    return nodes, ways, rels


def relation_zone(rid, t, members, nodes, ways):
    """Turns one relation into {sites, roles, speed, ref, name} or a reason string."""
    pts = []  # (role, (lat, lon))
    speeds = Counter()
    refs = Counter()
    streets = Counter()
    for typ, ref, role in members:
        if typ == "node" and ref in nodes:
            p, nt = nodes[ref]
            if role in ("from", "to", "device", ""):
                pts.append((role, p))
            s = parse_speed(nt.get("maxspeed"))
            if s:
                speeds[s] += 0.5
        elif typ == "way" and ref in ways:
            nds, wt = ways[ref]
            if role in ("from", "to", "device"):
                ps = [nodes[n][0] for n in nds if n in nodes]
                if ps:
                    pts.append((role, (sum(p[0] for p in ps) / len(ps), sum(p[1] for p in ps) / len(ps))))
            elif role == "section":
                s = parse_speed(wt.get("maxspeed"))
                if s:
                    speeds[s] += 1
                if wt.get("ref"):
                    refs[wt["ref"]] += 1
                if wt.get("name"):
                    streets[wt["name"]] += 1
    # Cluster into camera sites. Road nodes (from/to) give the site position; device nodes stand beside the road.
    sites = []  # [pos, roles set, pinned]
    for role, p in sorted(pts, key=lambda rp: rp[0] not in ("from", "to")):
        for s in sites:
            if dist(s[0], p) < SITE_RADIUS_M:
                s[1].add(role)
                break
        else:
            sites.append([p, {role}])
    speed = parse_speed(t.get("maxspeed")) or (speeds.most_common(1)[0][0] if speeds else None)
    if len(sites) < 2:
        return "fewer than 2 camera positions"
    return {
        "rid": rid,
        "sites": sites,
        "speed": speed,
        "ref": t.get("ref") or (refs.most_common(1)[0][0] if refs else None),
        "name": t.get("name"),
        "streets": [n for n, _ in streets.most_common(2)],
    }


def ordered_section(z):
    """For a 2-site zone: (start, end, bidirectional)."""
    a, b = z["sites"]
    fa, ta = "from" in a[1], "to" in a[1]
    fb, tb = "from" in b[1], "to" in b[1]
    if (fa and tb) and not (fb or ta):
        return a[0], b[0], False
    if (fb and ta) and not (fa or tb):
        return b[0], a[0], False
    if fa and not fb:
        return a[0], b[0], False
    if fb and not fa:
        return b[0], a[0], False
    if ta and not tb:
        return b[0], a[0], False
    if tb and not ta:
        return a[0], b[0], False
    return a[0], b[0], True  # direction unknown or both ways in one relation


def awv_coord(v, int_digits):
    """AWV coordinates, also as the Datawrapper export mangles them: '51,121,954' for 51.121954."""
    v = v.strip()
    if re.fullmatch(r"-?\d+\.\d+", v):
        return float(v)
    digits = re.sub(r"\D", "", v)
    return float(digits[:int_digits] + "." + digits[int_digits:])


def load_awv(path):
    rows = []
    for r in csv.DictReader(open(path, encoding="utf-8-sig")):
        r = {(k or "").strip(): (v or "").strip() for k, v in r.items()}
        if not r.get("WegNr"):
            continue
        for k in list(r):
            if k.lower().startswith("tc lengte"):
                r["TC Lengte(km)"] = r[k]
            if k.lower().startswith("status"):
                r["Status"] = r[k]
        r["Lat"] = str(awv_coord(r["Lat"], 2))
        r["Lon"] = str(awv_coord(r["Lon"], 1))
        rows.append(r)
    return rows


def zone_id(z):
    if z["ids"]:
        return "osm-" + "-".join(sorted(z["ids"], key=int))
    r = z["awv"]
    return "awv-" + re.sub(r"[^a-z0-9]+", "-", f"{r['WegNr']}-{r['Gemeente']}-{r['TC Lengte(km)']}-{r['Richting']}".lower()).strip("-")


def main():
    nodes, ways, rels = load_osm(f"{RAW}/osm-enforcement-be.osm")
    regions = load_regions(f"{RAW}/regions.geojson")
    skipped = Counter()
    zones = []
    for rid, t, members in rels:
        z = relation_zone(rid, t, members, nodes, ways)
        if isinstance(z, str):
            skipped[z] += 1
            continue
        reg = Counter(region_of(s[0], regions) for s in z["sites"]).most_common(1)[0][0]
        if reg != "BE-VLG":
            skipped[f"outside Flanders ({reg or 'unknown'})"] += 1
            continue
        if len(z["sites"]) == 2:
            z["start"], z["end"], z["bi"] = ordered_section(z)
            z["cams"] = [z["start"], z["end"]]
        else:
            z["cams"] = [s[0] for s in z["sites"]]
            z["bi"] = False
        z["ids"] = [rid]
        zones.append(z)

    # Two one-way relations over the same cameras and limit become one zone enforced both ways.
    merged = []
    used = set()
    for i, a in enumerate(zones):
        if i in used:
            continue
        for j in range(i + 1, len(zones)):
            b = zones[j]
            if j in used or a["speed"] != b["speed"] or len(a["cams"]) != len(b["cams"]):
                continue
            if len(a["cams"]) == 2:
                same = dist(a["start"], b["end"]) < 150 and dist(a["end"], b["start"]) < 150
                dup = dist(a["start"], b["start"]) < 150 and dist(a["end"], b["end"]) < 150
                if same or (dup and (a["bi"] or b["bi"])):
                    a["bi"] = True
                elif dup:
                    pass  # duplicate mapping of the same direction: keep one
                else:
                    continue
            else:
                if not all(min(dist(c, d) for d in b["cams"]) < 150 for c in a["cams"]):
                    continue
            a["ids"] += b["ids"]
            a["name"] = a["name"] or b["name"]
            a["ref"] = a["ref"] or b["ref"]
            a["streets"] = a["streets"] or b["streets"]
            used.add(j)
        merged.append(a)

    # Match AWV markers.
    awv = load_awv(f"{RAW}/awv-trajectcontroles.csv")
    awv_hit = [False] * len(awv)
    for z in merged:
        best = None
        for k, r in enumerate(awv):
            p = (float(r["Lat"]), float(r["Lon"]))
            cams = z["cams"]
            d = min(min(dist(p, c) for c in cams),
                    min(seg_dist(p, cams[i], cams[i + 1]) for i in range(len(cams) - 1)))
            if d < AWV_MATCH_M and (best is None or d < best[0]):
                best = (d, k)
        z["awv"] = None
        if best:
            r = awv[best[1]]
            awv_hit[best[1]] = True
            z["awv"] = r
            for k, r2 in enumerate(awv):  # other markers of the same AWV zone
                if (r2["WegNr"], r2["Richting"], r2["TC Lengte(km)"]) == (r["WegNr"], r["Richting"], r["TC Lengte(km)"]):
                    p = (float(r2["Lat"]), float(r2["Lon"]))
                    if min(dist(p, c) for c in z["cams"]) < 2000:
                        awv_hit[k] = True

    groups = defaultdict(list)
    for k, r in enumerate(awv):
        groups[(r["WegNr"], r["Richting"], r["TC Lengte(km)"])].append(k)
    missing_groups = [[awv[k] for k in g] for g in groups.values() if not any(awv_hit[k] for k in g)]
    sys.path.insert(0, __file__.rsplit("/", 1)[0])
    import awv_fill
    roads = awv_fill.Roads(f"{RAW}/roads-be.jsonl.gz")
    # Relations without a limit: take the one OSM has on the road between the cameras.
    for z in list(merged):
        if not z["speed"]:
            z["speed"] = awv_fill.speed_between(roads, z["cams"][0], z["cams"][1])
            if not z["speed"]:
                skipped["no speed limit"] += 1
                merged.remove(z)
    cameras = awv_fill.load_cameras(f"{RAW}/osm-surveillance-be.osm")
    existing = [c for z in merged for c in z["cams"]]
    filled, fill_reasons = awv_fill.fill(missing_groups, roads, cameras, existing)
    filled_keys = set()
    for f in filled:
        r = f["awv"]
        filled_keys.add((r["WegNr"], r["Richting"], r["TC Lengte(km)"]))
        merged.append({
            "cams": [f["start"], f["end"]], "start": f["start"], "end": f["end"], "speed": f["speed"],
            "bi": f["bi"], "ids": [], "awv": r, "name": None, "ref": None, "length": f["length"],
            "rid": None, "streets": [],
        })

    # Zones without a name or section ways: name them after the nearest named main road.
    for z in merged:
        if z["name"] or z.get("streets"):
            continue
        best = None
        for w in roads.ways:
            if not w.get("name"):
                continue
            c = w["c"]
            if not any(abs(c[0][0] - p[0]) < 0.05 and abs(c[0][1] - p[1]) < 0.08 for p in z["cams"]):
                continue
            d = min(seg_dist(p, a, b) for p in z["cams"] for a, b in zip(c, c[1:]))
            if d < 60 and (best is None or d < best[0]):
                best = (d, w["name"])
        if best:
            z["streets"] = [best[1]]

    # Names in the current file (edited by hand or with tools/zone-editor) are kept for the same zone id.
    old_names = {}
    try:
        with open(OUT, encoding="utf-8", newline="") as f:
            for rec in csv.reader(line for line in f if line.strip() and not line.startswith("#")):
                if len(rec) > 8 and rec[8] != "id":
                    old_names[rec[8]] = rec[0]
    except FileNotFoundError:
        pass
    rows = []
    for z in merged:
        cams = z["cams"]
        r = z["awv"]
        road = z["ref"] or (r and re.sub(r"^([AN])0*", r"\1", r["WegNr"]))
        place = r["Gemeente"] if r else None
        road = {"A1": "E19", "A3": "E40", "A10": "E40", "A13": "E313", "A14": "E17"}.get(road, road)
        # New zones: road - municipality - street, leaving out what is unknown.
        if zone_id(z) in old_names:
            name = old_names[zone_id(z)]
        elif z.get("streets") or z["name"] or road:
            street = " / ".join(z["streets"]) if z.get("streets") else None
            name = " - ".join(x for x in [road, place, street] if x) or z["name"]
        elif z["name"]:
            name = z["name"] if not place or place.lower() in z["name"].lower() else f"{z['name']} ({place})"
        elif z.get("streets"):
            name = "Trajectcontrole " + " / ".join(z["streets"]) + (f" ({road})" if road else "") + (f" ({place})" if place else "")
        else:
            name = " ".join(x for x in ["Trajectcontrole", road or f"OSM {z['ids'][0]}", place] if x)
        length = str(z["length"]) if z.get("length") else ""
        if r and len(cams) == 2 and not length:
            try:
                km = float(r["TC Lengte(km)"].replace(",", "."))
            except ValueError:
                km = 0
            straight = dist(cams[0], cams[1])
            if km > 0 and 0.97 * straight <= km * 1000 <= 2.0 * straight + 300:
                length = str(int(round(km * 1000)))
        extra = "|".join(f"{c[0]:.6f} {c[1]:.6f}" for c in cams[2:])
        rows.append([
            name, f"{cams[0][0]:.6f}", f"{cams[0][1]:.6f}", f"{cams[1][0]:.6f}", f"{cams[1][1]:.6f}",
            str(z["speed"]), length, "true", zone_id(z),
            "true" if z["bi"] else "false", extra, "false",
        ])
    # Zones added by hand with tools/zone-editor (ids starting with "man-") are not in OSM or the AWV
    # list; carry them over from the current file so a rebuild does not drop them.
    manual = []
    try:
        with open(OUT, encoding="utf-8", newline="") as f:
            for rec in csv.reader(line for line in f if line.strip() and not line.startswith("#")):
                if len(rec) > 8 and rec[8].startswith("man-"):
                    rec = (rec + [""] * 12)[:12]
                    rec[11] = rec[11] or "false"
                    manual.append(rec)
    except FileNotFoundError:
        pass
    rows += manual
    rows.sort(key=lambda x: (x[0].lower(), x[8]))

    with open(OUT, "w", encoding="utf-8", newline="") as f:
        # No comment lines: the header row comes first so GitHub shows the file as a table. Sources and
        # licence (OSM data, ODbL) are in the README.
        w = csv.writer(f, lineterminator="\n")
        w.writerow("name,start_lat,start_lon,end_lat,end_lon,maxspeed,length_m,enabled,id,bidirectional,extra_cameras,estimate".split(","))
        w.writerows(rows)

    awv_zones_hit = sum(1 for g in groups.values() if any(awv_hit[k] for k in g))
    print(f"OSM average_speed relations in Belgium: {len(rels)}")
    print(f"Skipped: {dict(skipped)}")
    print(f"Zones written: {len(rows)} (section {sum(1 for x in rows if not x[10])}, multi-camera {sum(1 for x in rows if x[10])}, "
          f"both ways {sum(1 for x in rows if x[9] == 'true')}, with AWV length {sum(1 for x in rows if x[6])})")
    print(f"Hand-added zones kept (man-*): {len(manual)}")
    print(f"Zones matched to an AWV marker: {sum(1 for z in merged if z['awv'])}")
    print(f"AWV zones: {len(groups)}, found in OSM: {awv_zones_hit}, built from AWV + OSM roads: {len(filled)}")
    print(f"AWV zones left out: {dict(fill_reasons)}")
    missing = [g[0] for g in missing_groups if (g[0]["WegNr"], g[0]["Richting"], g[0]["TC Lengte(km)"]) not in filled_keys]
    with open(MISSING, "w", encoding="utf-8", newline="") as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(["WegNr", "Richting", "TC Lengte(km)", "Lat", "Lon", "Gemeente", "Status"])
        for r in sorted(missing, key=lambda r: (r["WegNr"], r["Gemeente"])):
            w.writerow([r["WegNr"], r["Richting"], r["TC Lengte(km)"], r["Lat"], r["Lon"], r["Gemeente"], r["Status"]])


if __name__ == "__main__":
    main()

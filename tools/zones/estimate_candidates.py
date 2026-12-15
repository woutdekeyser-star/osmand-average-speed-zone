#!/usr/bin/env python3
"""Possible other ends for AWV zones that could not be placed (tools/zones/awv-missing-in-osm.csv).

For every AWV marker it walks the OpenStreetMap road network for the section length, in every
direction, and records each place the walk can end, with the speed limits passed on the way, the
road names, the nearest camera mapped in OSM and the one-way direction at the marker.
estimate_zones.py then picks one end per zone and writes the estimated zones.

Needs network data, so it runs in GitHub Actions (.github/workflows/zone-estimates.yml):
  estimate_candidates.py roads.jsonl.gz surveillance.osm awv-missing-in-osm.csv out.json

Road data: (c) OpenStreetMap contributors, ODbL.
"""
import csv
import gzip
import heapq
import json
import math
import re
import sys
import xml.etree.ElementTree as ET
from collections import defaultdict

sys.path.insert(0, __file__.rsplit("/", 1)[0])
from awv_fill import MOTORWAY_ALIASES, dist, norm_ref, oneway_sign, ref_tokens, speed_of  # noqa: E402

MAJOR = {"motorway", "trunk", "primary", "secondary", "tertiary",
         "motorway_link", "trunk_link", "primary_link", "secondary_link", "tertiary_link"}
SNAP_M = 120
SITE_M = 400


class Roads:
    """Ways near the markers only, to keep memory small."""

    def __init__(self, path, boxes):
        self.ways = []
        self.by_ref = defaultdict(list)
        self.by_name = defaultdict(list)
        self.grid = defaultdict(set)  # 0.01 degree cells -> way indexes
        with gzip.open(path, "rt", encoding="utf-8") as f:
            for line in f:
                w = json.loads(line)
                c = [(lat, lon) for lon, lat in w["c"]]
                if not any(s <= lat <= n and wst <= lon <= e for lat, lon in c[:: max(1, len(c) // 8)] + [c[-1]]
                           for s, wst, n, e in boxes):
                    continue
                w["c"] = c
                i = len(self.ways)
                self.ways.append(w)
                for t in ref_tokens(w.get("ref")):
                    self.by_ref[t].append(i)
                if w.get("name"):
                    self.by_name[w["name"].lower()].append(i)
                for lat, lon in c:
                    self.grid[(int(lat * 100), int(lon * 100))].add(i)

    def around(self, p, radius_m):
        """Indexes of ways with a node within roughly radius_m of p."""
        n = int(radius_m / 1000) + 1
        cy, cx = int(p[0] * 100), int(p[1] * 100)
        out = set()
        for dy in range(-n, n + 1):
            for dx in range(-n - n // 2 - 1, n + n // 2 + 2):
                out |= self.grid.get((cy + dy, cx + dx), set())
        return out

    def by_awv_ref(self, awv_ref):
        r = norm_ref(awv_ref)
        names = {r} | MOTORWAY_ALIASES.get(r, set())
        return sorted({i for n in names for i in self.by_ref.get(n, [])})

    def nearest(self, p, ids=None, classes=None):
        best = None
        for i in (ids if ids is not None else self.around(p, 500)):
            w = self.ways[i]
            if classes and w.get("hw") not in classes:
                continue
            for q in w["c"]:
                d = dist(p, q)
                if best is None or d < best[0]:
                    best = (d, i)
        return best


def walk(roads, way_ids, start, length):
    """Every point at road distance `length` from `start`, with what the route passes."""
    key = lambda p: (round(p[0], 6), round(p[1], 6))
    graph = defaultdict(list)
    for i in way_ids:
        c = roads.ways[i]["c"]
        for a, b in zip(c, c[1:]):
            d = dist(a, b)
            graph[key(a)].append((key(b), d, i))
            graph[key(b)].append((key(a), d, i))
    if not graph:
        return None
    snap = min(graph, key=lambda n: dist(n, start))
    if dist(snap, start) > SNAP_M:
        return None
    best, prev, heap, ends, reach = {snap: 0.0}, {}, [(0.0, snap)], [], (0.0, snap)
    while heap:
        d, n = heapq.heappop(heap)
        if d > best.get(n, 1e18):
            continue
        if d > reach[0]:
            reach = (d, n)
        for m, step, wi in graph[n]:
            nd = d + step
            if nd >= length:
                if d < length and step:
                    t = (length - d) / step
                    ends.append(((n[0] + (m[0] - n[0]) * t, n[1] + (m[1] - n[1]) * t), n, wi, step * t))
                continue
            if nd < best.get(m, 1e18):
                best[m] = nd
                prev[m] = (n, wi, step)
                heapq.heappush(heap, (nd, m))

    def route(n, wi_last, last_step):
        speeds, names, first = defaultdict(float), defaultdict(float), None
        items = [(wi_last, last_step)]
        while n in prev:
            p, wi, step = prev[n]
            items.append((wi, step))
            n = p
        for wi, step in items:
            w = roads.ways[wi]
            sp = speed_of(w)
            if sp:
                speeds[sp] += step
            names[w.get("name") or w.get("ref") or "?"] += step
        first = items[-1][0]  # way at the marker
        return speeds, names, first

    out = []
    for p, n, wi, last in ends:
        speeds, names, first = route(n, wi, last)
        out.append({"p": p, "speeds": speeds, "names": names, "first_way": first})
    return snap, out, reach


def sites_of(ends, cameras):
    sites = []
    for e in ends:
        for s in sites:
            if dist(s["ends"][0]["p"], e["p"]) < SITE_M:
                s["ends"].append(e)
                break
        else:
            sites.append({"ends": [e]})
    out = []
    for s in sites:
        speeds, names, ways = defaultdict(float), defaultdict(float), set()
        for e in s["ends"]:
            for k, v in e["speeds"].items():
                speeds[k] += v
            for k, v in e["names"].items():
                names[k] += v
            ways.add(e["first_way"])
        # Representative end: the one with the most-travelled-by-limit route (first is fine).
        p = s["ends"][0]["p"]
        cam = min((dist(c, p) for c in cameras), default=1e9)
        out.append({"lat": round(p[0], 6), "lon": round(p[1], 6), "n_ends": len(s["ends"]),
                    "speeds": {str(k): round(v) for k, v in speeds.items()},
                    "names": {k: round(v) for k, v in sorted(names.items(), key=lambda kv: -kv[1])[:5]},
                    "first_ways": sorted(ways), "camera_m": round(cam)})
    return out


def load_cameras(path):
    root = ET.parse(path).getroot()
    nodes = {n.get("id"): (float(n.get("lat")), float(n.get("lon"))) for n in root.findall("node")}
    is_cam = lambda t: t.get("highway") == "speed_camera" or "ALPR" in (t.get("surveillance:type") or "") \
        or t.get("enforcement") in ("average_speed", "maxspeed")
    out = []
    for n in root.findall("node"):
        if is_cam({x.get("k"): x.get("v") for x in n.findall("tag")}):
            out.append(nodes[n.get("id")])
    for w in root.findall("way"):
        if is_cam({x.get("k"): x.get("v") for x in w.findall("tag")}):
            ps = [nodes[nd.get("ref")] for nd in w.findall("nd") if nd.get("ref") in nodes]
            if ps:
                out.append((sum(p[0] for p in ps) / len(ps), sum(p[1] for p in ps) / len(ps)))
    return out


def main(roads_path, surv_path, missing_path, out_path):
    rows = list(csv.DictReader(open(missing_path, encoding="utf-8")))
    boxes = []
    for r in rows:
        lat, lon = float(r["Lat"]), float(r["Lon"])
        try:
            km = float(r["TC Lengte(km)"].replace(",", ".")) + 2
        except ValueError:
            km = 3
        dlat, dlon = km / 111.0, km / (111.0 * math.cos(math.radians(lat)))
        boxes.append((lat - dlat, lon - dlon, lat + dlat, lon + dlon))
    roads = Roads(roads_path, boxes)
    cameras = load_cameras(surv_path)
    print(f"ways near markers: {len(roads.ways)}, cameras: {len(cameras)}")
    result = []
    for r in rows:
        marker = (float(r["Lat"]), float(r["Lon"]))
        item = {"road": r["WegNr"], "direction": r["Richting"], "length_km": r["TC Lengte(km)"],
                "lat": marker[0], "lon": marker[1], "municipality": r["Gemeente"], "status": r["Status"]}
        result.append(item)
        try:
            length = float(r["TC Lengte(km)"].replace(",", ".")) * 1000
        except ValueError:
            item["problem"] = "no length"
            length = None
        near = roads.nearest(marker)
        if near:
            w = roads.ways[near[1]]
            item["nearest_way"] = {"m": round(near[0]), "name": w.get("name"), "ref": w.get("ref"), "hw": w.get("hw"),
                                   "maxspeed": w.get("ms")}
        item["start_camera_m"] = round(min((dist(c, marker) for c in cameras), default=1e9))
        if not length:
            continue
        # Road graphs to try, most specific first.
        graphs = []
        ids = roads.by_awv_ref(r["WegNr"])
        if ids:
            graphs.append(("ref", ids))
        nm = roads.nearest(marker, classes=MAJOR | {"unclassified", "residential"})
        if nm and nm[0] < 60:
            w = roads.ways[nm[1]]
            same = set()
            for t in ref_tokens(w.get("ref")):
                same.update(roads.by_ref.get(t, []))
            if w.get("name"):
                same.update(roads.by_name.get(w["name"].lower(), []))
            same.add(nm[1])
            graphs.append(("same name or ref as nearest road", sorted(same)))
        graphs.append(("all major roads", sorted(i for i in roads.around(marker, length + 1000)
                                                 if roads.ways[i].get("hw") in MAJOR)))
        for how, ids in graphs:
            res = walk(roads, ids, marker, length)
            if not res or not res[1]:
                if res:
                    item.setdefault("short", []).append({"how": how, "reach_m": round(res[2][0])})
                continue
            snap, ends, _ = res
            item["how"] = how
            item["snap"] = [round(snap[0], 6), round(snap[1], 6)]
            first = roads.ways[ends[0]["first_way"]]
            item["start_maxspeed"] = speed_of(first)
            item["sites"] = sites_of(ends, cameras)
            for s in item["sites"]:
                s["oneway_sign"] = oneway_sign(roads, ids, snap, (s["lat"], s["lon"]))
            break
    json.dump(result, open(out_path, "w", encoding="utf-8"), indent=1, ensure_ascii=False)
    print(f"rows: {len(result)}, with candidates: {sum(1 for x in result if x.get('sites'))}")


if __name__ == "__main__":
    main(*sys.argv[1:5])

#!/usr/bin/env python3
"""Adds estimated zones for the AWV zones the app could not place, without touching other zones.

    python3 tools/zones/estimate_zones.py [candidates.json] [builtin-zones.csv] [report.csv]

Input: tools/zones/estimate-candidates.json from estimate_candidates.py (GitHub Actions workflow
"Estimate unplaced zones"). For each AWV zone it has the known camera (the AWV marker) and every
place a drive of the AWV section length along the road can end. This script picks the most likely
end: one with a speed or number-plate camera mapped in OSM near it, then the one whose route keeps
one speed limit (the same as the road at the known camera, if possible), stays on the same road
and does not loop back.

The zones are added with an id starting with "man-est-", "- estimate" at the end of the name and
estimate=true. Existing zones are left as they are; estimated zones from an earlier run (man-est-
ids still flagged estimate) are replaced; ones whose flag was switched off are kept. A zone is skipped when the AWV list gives no length, when it is already covered
by a zone in the list, or when it is in SKIP below.
"""
import csv
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, os.path.join(REPO, "tools", "zone-editor"))
sys.path.insert(0, HERE)
import zone_editor as ze  # noqa: E402
from awv_fill import dist  # noqa: E402

# Zones whose cameras have since been mapped in OpenStreetMap by hand: the next rebuild places them
# for real, so an estimate would only be a duplicate. Key: (AWV road, municipality).
SKIP = {("N019", "Turnhout"), ("N115", "Brecht")}
COVERED_M = 400          # both cameras this close to cameras of one zone in the list: already covered
CAMERA_CONFIRMS_M = 150  # an OSM camera this close to an end makes it the likely end
SUFFIX = " - estimate"
MOTORWAY_E = {"A1": "E19", "A2": "E314", "A3": "E40", "A4": "E411", "A7": "E42", "A8": "E429", "A10": "E40", "A13": "E313",
              "A14": "E17", "A17": "E403", "A18": "E40", "A21": "E34", "A22": "E314", "A24": "E313", "A25": "E25"}


def seg_dist(p, a, b):
    """Distance from p to segment a-b in metres (flat projection)."""
    import math
    k = math.cos(math.radians(p[0]))
    ax, ay = (a[1] - p[1]) * k, a[0] - p[0]
    bx, by = (b[1] - p[1]) * k, b[0] - p[0]
    dx, dy = bx - ax, by - ay
    l2 = dx * dx + dy * dy
    t = 0 if l2 == 0 else max(0, min(1, -(ax * dx + ay * dy) / l2))
    return math.hypot(ax + t * dx, ay + t * dy) * 111195.0


def near_zone(p, z, m):
    cams = z["cameras"]
    pairs = list(zip(cams, cams[1:])) + ([(cams[-1], cams[0])] if len(cams) > 2 else [])
    return any(seg_dist(p, a, b) < m for a, b in pairs)


def slug(s):
    return re.sub(r"[^a-z0-9]+", "-", s.lower()).strip("-")


def default_limit(road):
    return 120 if road.startswith(("A", "E")) else 70


def route_share(site, limit):
    total = sum(site["speeds"].values())
    return site["speeds"].get(str(limit), 0) / total if total and limit else 0.0


def same_road_share(site, names):
    total = sum(site["names"].values()) or 1
    return sum(v for k, v in site["names"].items() if k in names) / total


def straight_share(item, site):
    """Straight-line distance over road distance: low when the route loops back on itself."""
    length = float(str(item["length_km"]).replace(",", ".")) * 1000
    return min(1.0, dist((item["lat"], item["lon"]), (site["lat"], site["lon"])) / length) if length else 0.0


def dominant_limit(site):
    return int(max(site["speeds"].items(), key=lambda kv: kv[1])[0]) if site["speeds"] else None


def choose(item):
    """Returns (site, score details) for the most likely other end.

    Score: an OSM camera near the end, a route that keeps one speed limit (a zone has one limit),
    the same limit as the road at the known camera, staying on the same road, and not looping back.
    """
    start_limit = item.get("start_maxspeed")
    way = item.get("nearest_way") or {}
    names = {x for x in (way.get("name"), way.get("ref")) if x}
    scored = []
    for s in item["sites"]:
        straight = straight_share(item, s)
        if straight < 0.5 and len(item["sites"]) > 1:
            continue  # the route turns back: not a section of this road
        cam = 1.0 if s["camera_m"] < CAMERA_CONFIRMS_M else 0.3 if s["camera_m"] < 400 else 0.0
        dom = dominant_limit(s)
        uniform = route_share(s, dom)
        same_limit = 1.0 if dom and dom == start_limit else 0.0
        road = same_road_share(s, names)
        score = cam + uniform + 0.5 * same_limit + 0.5 * road + 0.3 * straight
        scored.append((score, cam, uniform, road, straight, s))
    if not scored:
        return None, None
    scored.sort(key=lambda x: -x[0])
    best = scored[0]
    runner = scored[1][0] if len(scored) > 1 else None
    return best[5], {"score": round(best[0], 2), "camera": best[1], "limit_share": round(best[2], 2),
                     "same_road_share": round(best[3], 2), "straight": round(best[4], 2), "options": len(scored),
                     "margin": round(best[0] - runner, 2) if runner is not None else None}


def zone_name(item):
    """road - municipality - street - estimate, leaving out what is unknown (motorways use the E number)."""
    way = item.get("nearest_way") or {}
    road = re.sub(r"^([ANR])0*", r"\1", item["road"])
    road = MOTORWAY_E.get(road, road)
    street = way.get("name")
    if street and street.lower() == road.lower():
        street = None
    return " - ".join(x for x in [road, item["municipality"], street] if x) + SUFFIX


def main(cand_path, csv_path, report_path):
    items = json.load(open(cand_path, encoding="utf-8"))
    with open(csv_path, encoding="utf-8") as f:
        comments, zones, errors = ze.parse_csv(f.read())
    if errors:
        sys.exit(f"{csv_path} has errors: {errors}")
    # Estimates someone has since checked (estimate flag switched off) are kept as they are.
    kept = [z for z in zones if not (z["id"].startswith("man-est-") and z.get("estimate"))]
    existing = list(kept)
    added, report = [], []
    used_ids = {z["id"] for z in kept}
    # Names given earlier (possibly edited by hand) stay when the same estimate is made again.
    old_names = {z["id"]: z["name"] for z in zones}
    for item in items:
        key = (item["road"], item["municipality"])
        row = {"road": item["road"], "municipality": item["municipality"], "direction": item["direction"],
               "length_km": item["length_km"], "status": item["status"], "known_lat": item["lat"], "known_lon": item["lon"]}
        report.append(row)
        if key in SKIP:
            row["result"] = "skipped: cameras already mapped in OSM by hand"
            continue
        if item.get("problem") == "no length" or not item.get("sites"):
            row["result"] = "skipped: " + ("no section length in the source" if item.get("problem") else "road not found in OSM")
            continue
        site, why = choose(item)
        if site is None:
            row["result"] = "skipped: every possible end loops back"
            continue
        start = (item["lat"], item["lon"])
        end = (site["lat"], site["lon"])
        # Already in the list: both cameras on (or near) one zone, or, for flitspalen.be entries whose
        # camera may be listed at an older spot, the camera on a zone of the list.
        # AWV entries are compared with confirmed zones only: two AWV entries on one road are usually
        # the two directions. flitspalen.be entries are also compared with the estimates just made.
        flits = item["status"] == "flitspalen.be"
        pool = existing + added if flits else existing
        cover = next((z for z in pool if near_zone(start, z, COVERED_M) and near_zone(end, z, COVERED_M)), None)
        if not cover and flits:
            cover = next((z for z in pool if near_zone(start, z, 300)), None)
        if cover:
            row["result"] = f"skipped: already covered by {cover['name']}"
            continue
        bidirectional = item["direction"] == "beide"
        if not bidirectional:
            sign = site.get("oneway_sign", 0)
            if sign < 0:
                start, end = end, start
            elif sign == 0:
                bidirectional = True  # one carriageway, but which one is unclear: track both ways
        # A zone has one limit: take the one that covers most of the route, else the road's at the camera.
        limit = dominant_limit(site) or item.get("start_maxspeed") or default_limit(item["road"])
        length = round(float(str(item["length_km"]).replace(",", ".")) * 1000)
        zid = "man-est-" + slug(f"{item['road']}-{item['municipality']}-{item['length_km']}-{item['direction']}")
        if zid in used_ids and any(z["id"] == zid and z["id"].startswith("man-est-") for z in kept):
            row["result"] = "skipped: checked by hand already"
            continue
        while zid in used_ids:
            zid += "-2"
        used_ids.add(zid)
        z = {"name": old_names.get(zid) or zone_name(item), "cameras": [[round(start[0], 6), round(start[1], 6)], [round(end[0], 6), round(end[1], 6)]],
             "maxspeed": limit, "length_m": length, "enabled": True, "id": zid,
             "bidirectional": bidirectional, "estimate": True}
        added.append(z)
        margin = 1.0 if why["margin"] is None else why["margin"]  # None: the road gave only one possible end
        conf = "good" if why["camera"] >= 1 or (why["limit_share"] > 0.9 and margin > 0.3) else \
               "fair" if margin > 0.15 else "weak"
        row.update({"result": "added", "zone": z["name"], "id": zid, "limit": limit, "both_ways": bidirectional, "enabled": z["enabled"],
                    "confidence": conf, "camera_near_end_m": site["camera_m"], "limit_share": why["limit_share"],
                    "same_road_share": why["same_road_share"], "straight": why["straight"], "options": why["options"], "margin": why["margin"], "found_via": item.get("how")})
        row["estimated_lat"], row["estimated_lon"] = site["lat"], site["lon"]
    problems = ze.validate(kept + added)
    if problems:
        sys.exit("Not written: " + "; ".join(problems))
    comments = []  # header row first, so GitHub shows the file as a table
    with open(csv_path, "w", encoding="utf-8", newline="") as f:
        f.write(ze.write_csv(comments, kept + added))
    cols = ["road", "municipality", "direction", "length_km", "status", "result", "zone", "id", "confidence", "limit",
            "both_ways", "enabled", "known_lat", "known_lon", "estimated_lat", "estimated_lon", "camera_near_end_m", "limit_share",
            "same_road_share", "straight", "options", "margin", "found_via"]
    with open(report_path, "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, cols, extrasaction="ignore")
        w.writeheader()
        w.writerows(report)
    print(f"estimated zones added: {len(added)} (kept {len(kept)} other zones)")
    from collections import Counter
    print(Counter(r["result"].split(":")[0] if r["result"].startswith("skipped") else r["result"] for r in report))
    print(Counter(r.get("result", "")[:40] for r in report if r["result"].startswith("skipped")))
    print(Counter(r.get("confidence") for r in report if r["result"] == "added"))


if __name__ == "__main__":
    a = sys.argv[1:]
    main(a[0] if a else os.path.join(HERE, "estimate-candidates.json"),
         a[1] if len(a) > 1 else ze.DEFAULT_CSV,
         a[2] if len(a) > 2 else os.path.join(HERE, "estimate-report.csv"))

"""Builds zones for AWV markers that OpenStreetMap has no enforcement relation for.

The AWV list gives, per zone, one marker that sits on one of the two cameras (checked against the
zones OSM does have: within about 100 m in nearly every case), the road number, the direction and the
section length. The other camera is then about that length further along the same road. Walking the
OSM road network both ways from the marker gives two candidate positions; the one with an OSM
speed camera near it wins. Without a camera on exactly one side the zone is left out, rather than guess.
"""
import gzip
import heapq
import json
import math
import re
import xml.etree.ElementTree as ET
from collections import defaultdict

CAMERA_NEAR_M = 150    # an OSM speed camera this close to a candidate end confirms it
MARKER_SNAP_M = 120    # the AWV marker must be this close to a road with its number


def dist(a, b):
    la1, lo1, la2, lo2 = map(math.radians, (a[0], a[1], b[0], b[1]))
    return 6371000.0 * math.hypot((lo2 - lo1) * math.cos((la1 + la2) / 2), la2 - la1)


def norm_ref(r):
    """'N018' -> 'N18', 'R000' -> 'R0', 'A010' -> 'A10'."""
    m = re.match(r"^([A-Z]+)0*(\d+)([a-z]?)$", r.strip())
    return f"{m.group(1)}{m.group(2)}{m.group(3)}" if m else r.strip()


# AWV numbers motorways A..; OSM in Belgium mostly tags the European number.
MOTORWAY_ALIASES = {
    "A1": {"E19"}, "A2": {"E314"}, "A3": {"E40"}, "A4": {"E411"}, "A7": {"E42"}, "A8": {"E429"},
    "A10": {"E40"}, "A11": {"A11"}, "A12": {"A12"}, "A13": {"E313"}, "A14": {"E17"}, "A17": {"E403"},
    "A18": {"E40"}, "A19": {"A19"}, "A21": {"E34"}, "A22": {"E314"}, "A24": {"E313"}, "A25": {"E25"},
    "A201": {"A201"}, "R0": {"R0"}, "R1": {"R1"}, "R2": {"R2"}, "R4": {"R4"},
}


def ref_tokens(ref):
    return {t.replace(" ", "") for t in re.split(r"[;,/]", ref or "") if t.strip()}


class Roads:
    def __init__(self, path):
        self.ways = []
        self.by_ref = defaultdict(list)
        with gzip.open(path, "rt", encoding="utf-8") as f:
            for line in f:
                w = json.loads(line)
                w["c"] = [(lat, lon) for lon, lat in w["c"]]
                i = len(self.ways)
                self.ways.append(w)
                for t in ref_tokens(w.get("ref")):
                    self.by_ref[t].append(i)

    def ways_for(self, awv_ref):
        r = norm_ref(awv_ref)
        names = {r} | MOTORWAY_ALIASES.get(r, set())
        return sorted({i for n in names for i in self.by_ref.get(n, [])})


def speed_of(w):
    v = w.get("ms") or ""
    m = re.match(r"^\s*(\d+)\s*$", v)
    return int(m.group(1)) if m else None


def walk(roads, way_ids, start, length):
    """Positions at road distance `length` from `start` over the given ways, with the limits passed."""
    key = lambda p: (round(p[0], 6), round(p[1], 6))
    graph = defaultdict(list)  # node -> [(node, metres, speed)]
    for i in way_ids:
        w = roads.ways[i]
        c = w["c"]
        for a, b in zip(c, c[1:]):
            d = dist(a, b)
            graph[key(a)].append((key(b), d, speed_of(w)))
            graph[key(b)].append((key(a), d, speed_of(w)))
    if not graph:
        return None
    snap = min(graph, key=lambda n: dist(n, start))
    if dist(snap, start) > MARKER_SNAP_M:
        return None
    best = {snap: 0.0}
    prev = {}
    heap = [(0.0, snap)]
    ends = []
    while heap:
        d, n = heapq.heappop(heap)
        if d > best.get(n, 1e18):
            continue
        for m, step, sp in graph[n]:
            nd = d + step
            if nd >= length:
                # The edge crosses `length`: interpolate the exact point on it.
                if d < length and step:
                    t = (length - d) / step
                    ends.append(((n[0] + (m[0] - n[0]) * t, n[1] + (m[1] - n[1]) * t), n, sp))
                continue
            if nd < best.get(m, 1e18):
                best[m] = nd
                prev[m] = (n, sp, step)
                heapq.heappush(heap, (nd, m))

    def speeds_to(n, sp_last):
        acc = defaultdict(float)
        if sp_last:
            acc[sp_last] += 1
        while n in prev:
            p, sp, step = prev[n]
            if sp:
                acc[sp] += step
            n = p
        return acc

    out = []
    for p, n, sp in ends:
        out.append((p, speeds_to(n, sp)))
    return snap, out


def oneway_sign(roads, way_ids, at, toward):
    """+1 if the one-way road at `at` runs toward `toward`, -1 if away, 0 if not one-way or unclear."""
    best = None
    for i in way_ids:
        w = roads.ways[i]
        for a, b in zip(w["c"], w["c"][1:]):
            d = min(dist(at, a), dist(at, b))
            if best is None or d < best[0]:
                best = (d, w, a, b)
    if not best or best[0] > 60:
        return 0
    _, w, a, b = best
    ow = w.get("ow")
    if w.get("hw") == "motorway" and ow is None:
        ow = "yes"
    if ow not in ("yes", "-1"):
        return 0
    k = math.cos(math.radians(at[0]))
    dx, dy = (b[1] - a[1]) * k, b[0] - a[0]
    tx, ty = (toward[1] - at[1]) * k, toward[0] - at[0]
    dot = dx * tx + dy * ty
    if ow == "-1":
        dot = -dot
    return 1 if dot > 0 else -1


def speed_between(roads, a, b):
    """Limit OSM has on the road from a to b, length-weighted, or None. For zones whose relation lacks one."""
    best = None
    for i, w in enumerate(roads.ways):
        c = w["c"]
        if not w.get("ref") or abs(c[0][0] - a[0]) > 0.05 or abs(c[0][1] - a[1]) > 0.08:
            continue
        d = min((dist(a, p) for p in c), default=1e9)
        if d < 300 and (best is None or d < best[0]):
            best = (d, w["ref"])
    if not best:
        return None
    ids = sorted({i for t in ref_tokens(best[1]) for i in roads.by_ref.get(t, [])})
    straight = dist(a, b)
    found = None
    for f in (1.0, 1.05, 1.1, 1.2, 1.35, 1.5):
        res = walk(roads, ids, a, straight * f)
        if not res:
            return None
        for p, speeds in res[1]:
            d = dist(p, b)
            if d < 150 and speeds and (found is None or d < found[0]):
                found = (d, max(speeds.items(), key=lambda kv: kv[1])[0])
    return found[1] if found else None


def load_cameras(path):
    """Speed cameras and number-plate (ALPR/ANPR) cameras, which is what trajectcontroles use."""
    root = ET.parse(path).getroot()
    nodes = {n.get("id"): (float(n.get("lat")), float(n.get("lon"))) for n in root.findall("node")}
    is_cam = lambda t: t.get("highway") == "speed_camera" or "ALPR" in (t.get("surveillance:type") or "") \
        or t.get("enforcement") in ("average_speed", "maxspeed")
    out = []
    for n in root.findall("node"):
        if is_cam({x.get("k"): x.get("v") for x in n.findall("tag")}):
            out.append(nodes[n.get("id")])
    for w in root.findall("way"):  # cameras on a gantry mapped as a line across the road
        if is_cam({x.get("k"): x.get("v") for x in w.findall("tag")}):
            ps = [nodes[nd.get("ref")] for nd in w.findall("nd") if nd.get("ref") in nodes]
            if ps:
                out.append((sum(p[0] for p in ps) / len(ps), sum(p[1] for p in ps) / len(ps)))
    return out


def fill(awv_groups, roads, cameras, existing_cams):
    """awv_groups: list of AWV row lists (one zone each) without an OSM zone.

    Returns (zones, reasons) where each zone is a dict like the OSM-derived ones.
    """
    zones = []
    reasons = defaultdict(int)
    for rows in awv_groups:
        r = rows[0]
        try:
            length = float(r["TC Lengte(km)"].replace(",", ".")) * 1000
        except ValueError:
            reasons["no length"] += 1
            continue
        if length < 200 or length > 30000:
            reasons["no usable length"] += 1
            continue
        marker = (float(r["Lat"]), float(r["Lon"]))
        res = walk(roads, roads.ways_for(r["WegNr"]), marker, length)
        if not res:
            reasons["road not found in OSM"] += 1
            continue
        snap, ends = res
        if not ends:
            reasons["road too short in OSM"] += 1
            continue
        # The marker itself should be a camera too; take the camera position when there is one.
        near_start = [c for c in cameras if dist(c, snap) < CAMERA_NEAR_M]
        confirmed = []
        for p, speeds in ends:
            cams = [c for c in cameras if dist(c, p) < CAMERA_NEAR_M]
            if cams:
                confirmed.append((min(cams, key=lambda c: dist(c, p)), p, speeds))
        # Group confirmed ends by camera site (both carriageways give nearby ends).
        sites = []
        for cam, p, speeds in confirmed:
            for s in sites:
                if dist(s[0], cam) < 400:
                    for k, v in speeds.items():
                        s[2][k] += v
                    break
            else:
                acc = defaultdict(float)
                for k, v in speeds.items():
                    acc[k] += v
                sites.append([cam, p, acc])
        if len(sites) != 1:
            reasons["no camera found at the other end" if not sites else "cameras on both sides, ambiguous"] += 1
            continue
        _, end_on_road, speeds = sites[0]
        if not speeds:
            reasons["no speed limit on the road in OSM"] += 1
            continue
        speed = max(speeds.items(), key=lambda kv: kv[1])[0]
        if any(dist(snap, c) < 400 for c in existing_cams) and any(dist(end_on_road, c) < 400 for c in existing_cams):
            reasons["already covered"] += 1
            continue
        start, end, bi = snap, end_on_road, True
        if r["Richting"] in ("positief", "negatief"):
            # One carriageway only: the marker lies on it, so drive the way it is one-way in.
            sign = oneway_sign(roads, roads.ways_for(r["WegNr"]), snap, end_on_road)
            if sign == 0:
                reasons["one-way zone with unknown direction"] += 1
                continue
            bi = False
            if sign < 0:
                start, end = end, start
        zones.append({
            "start": start,
            "end": end,
            "speed": speed,
            "length": int(round(length)),
            "bi": bi,
            "awv": r,
            "start_camera_confirmed": bool(near_start),
        })
    return zones, dict(reasons)

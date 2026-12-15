"""Look up road, street and municipality for every zone point in builtin-zones.csv.

Usage: zone_places.py ROADS.jsonl.gz ADMIN.geojsonseq builtin-zones.csv OUT.json

ROADS is the road file made by the zone-estimates workflow; ADMIN holds the OSM
administrative boundaries (admin_level 8 = municipality, 9 = deelgemeente) exported by osmium.
For every zone the start, end and extra cameras get the nearest named road within 80 m
(name, ref) and the municipality and deelgemeente they lie in.
"""
import csv, gzip, json, math, sys
from shapely.geometry import shape, Point
from shapely.strtree import STRtree


def main(roads_path, admin_path, csv_path, out_path):
    zones = list(csv.DictReader(open(csv_path, encoding='utf-8')))
    pts = []
    for z in zones:
        cams = [(float(z['start_lat']), float(z['start_lon'])), (float(z['end_lat']), float(z['end_lon']))]
        for p in (z.get('extra_cameras') or '').split('|'):
            if p.strip():
                a, b = p.split()
                cams.append((float(a), float(b)))
        pts.append(cams)
    allpts = [p for cams in pts for p in cams]
    lat0 = sum(p[0] for p in allpts) / len(allpts)
    kx = 111320 * math.cos(math.radians(lat0)); ky = 110540

    # roads near any point (grid filter first to keep memory small)
    cell = 0.01
    want = {(int(lat / cell), int(lon / cell)) for lat, lon in allpts}
    near = set()
    for a, b in want:
        for da in (-1, 0, 1):
            for db in (-1, 0, 1):
                near.add((a + da, b + db))
    roads = []
    with gzip.open(roads_path, 'rt') as f:
        for line in f:
            r = json.loads(line)
            if not (r.get('name') or r.get('ref')):
                continue
            if any((int(y / cell), int(x / cell)) in near for x, y in r['c']):
                roads.append(r)

    def seg_dist(px, py, ax, ay, bx, by):
        dx, dy = bx - ax, by - ay
        t = 0 if dx == dy == 0 else max(0, min(1, ((px - ax) * dx + (py - ay) * dy) / (dx * dx + dy * dy)))
        return math.hypot(px - ax - t * dx, py - ay - t * dy)

    def nearest_roads(lat, lon):
        px, py = lon * kx, lat * ky
        best = []
        for r in roads:
            c = r['c']
            d = min(seg_dist(px, py, c[i][0] * kx, c[i][1] * ky, c[i + 1][0] * kx, c[i + 1][1] * ky)
                    for i in range(len(c) - 1)) if len(c) > 1 else 1e9
            if d < 80:
                best.append((d, r))
        best.sort(key=lambda t: t[0])
        return [{'d': round(d), 'name': r.get('name'), 'ref': r.get('ref'), 'hw': r.get('hw')} for d, r in best[:4]]

    polys = {8: [], 9: []}
    for line in open(admin_path, encoding='utf-8'):
        line = line.strip().lstrip('\x1e')
        if not line:
            continue
        f = json.loads(line)
        p = f['properties']
        try:
            lvl = int(p.get('admin_level', 0))
        except ValueError:
            continue
        if lvl in polys:
            name = p.get('name:nl') or p.get('name')
            try:
                polys[lvl].append((shape(f['geometry']), name))
            except Exception:
                pass
    trees = {k: STRtree([g for g, _ in v]) for k, v in polys.items()}

    def admin(lat, lon, lvl):
        pt = Point(lon, lat)
        for i in trees[lvl].query(pt):
            g, name = polys[lvl][int(i)]
            if g.contains(pt):
                return name
        return None

    out = {}
    for z, cams in zip(zones, pts):
        out[z['id']] = [{'lat': lat, 'lon': lon, 'municipality': admin(lat, lon, 8),
                         'deelgemeente': admin(lat, lon, 9), 'roads': nearest_roads(lat, lon)}
                        for lat, lon in cams]
    json.dump(out, open(out_path, 'w', encoding='utf-8'), ensure_ascii=False, indent=1, sort_keys=True)


if __name__ == '__main__':
    main(*sys.argv[1:5])

#!/usr/bin/env python3
"""Trajectcontroles listed on flitspalen.be that are not in our sources yet.

flitspalen.be has one page per zone with the same facts as the AWV list: one camera position, the
road, the direction and the section length. This script reads those facts through the site's
WordPress API and keeps the zones whose camera is not near an AWV marker we already know
(awv-missing-in-osm.csv) or a camera of a zone in builtin-zones.csv. Output has the columns of
awv-missing-in-osm.csv, with Status "flitspalen.be", so estimate_candidates.py can read it.

Runs in GitHub Actions (the cloud sandbox cannot reach the site):
  fetch_flitspalen.py awv-missing-in-osm.csv builtin-zones.csv out.csv
"""
import csv
import html
import json
import re
import sys
import urllib.request

sys.path.insert(0, __file__.rsplit("/", 1)[0])
from awv_fill import dist  # noqa: E402

API = "https://flitspalen.be/wp-json/wp/v2/pages?per_page=100&page={}&_fields=link,excerpt&search=navigatie"
KNOWN_M = 500
PATTERN = re.compile(r"richting\W+(\w+)\W.*?navigatie is dat (-?\d+[,.]\d+) en (-?\d+[,.]\d+).*?lengte is ([^K<]*?)\s*KM", re.S)


def fetch():
    pages, n = [], 1
    while True:
        req = urllib.request.Request(API.format(n), headers={"User-Agent": "trajectcontrole-zone-tools"})
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                batch = json.load(r)
        except urllib.error.HTTPError as e:
            if e.code == 400:  # past the last page
                break
            raise
        if not batch:
            break
        pages += batch
        n += 1
    return pages


def main(missing_path, builtin_path, out_path):
    known = [(float(r["Lat"]), float(r["Lon"])) for r in csv.DictReader(open(missing_path, encoding="utf-8"))]
    sys.path.insert(0, __file__.rsplit("/", 2)[0] + "/zone-editor")
    import zone_editor as ze
    known += [tuple(c) for z in ze.parse_csv(open(builtin_path, encoding="utf-8").read())[1] for c in z["cameras"]]
    rows, seen = [], 0
    for p in fetch():
        m = re.search(r"flitspalen\.be/([^/]+)/([a-z]\d+)-trajectcontrole", p["link"])
        text = html.unescape(re.sub(r"<[^>]+>", " ", p["excerpt"]["rendered"]))
        f = PATTERN.search(text)
        if not m or not f:
            continue
        seen += 1
        lat, lon = float(f.group(2).replace(",", ".")), float(f.group(3).replace(",", "."))
        if any(dist((lat, lon), k) < KNOWN_M for k in known):
            continue
        length = f.group(4).strip().replace(".", ",")
        if not re.fullmatch(r"\d+(,\d+)?", length):
            length = ""  # missing or "DYN": no length to estimate the other camera from
        place = m.group(1).replace("-", " ").title().replace(" ", "-") if "-" in m.group(1) else m.group(1).title()
        rows.append({"WegNr": m.group(2).upper(), "Richting": f.group(1).lower(), "TC Lengte(km)": length,
                     "Lat": lat, "Lon": lon, "Gemeente": place, "Status": "flitspalen.be"})
    with open(out_path, "w", encoding="utf-8", newline="") as fo:
        w = csv.DictWriter(fo, ["WegNr", "Richting", "TC Lengte(km)", "Lat", "Lon", "Gemeente", "Status"])
        w.writeheader()
        w.writerows(rows)
    print(f"flitspalen.be zones read: {seen}, not in our sources: {len(rows)}")


if __name__ == "__main__":
    main(*sys.argv[1:4])

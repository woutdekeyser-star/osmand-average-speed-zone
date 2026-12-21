#!/usr/bin/env python3
"""Checks a zone submission: a GitHub issue made with .github/ISSUE_TEMPLATE/zone.yml.

Run by the "Check zone submission" workflow, with the issue text in $ISSUE_BODY. Prints a Markdown
report for the moderator, who adds or changes the zone with tools/zone-editor.

Standard library only, so the workflow needs no setup step.
"""
import csv
import math
import os
import re
import sys
from pathlib import Path

BUILTIN_CSV = Path(__file__).resolve().parent.parent / "app" / "src" / "main" / "assets" / "builtin-zones.csv"
NEARBY_METRES = 150

# Labels as they appear in the issue form (.github/ISSUE_TEMPLATE/zone.yml).
FIELDS = {
    "Report type": "report",
    "Zone id": "zone_id",
    "Name": "name",
    "Speed limit (km/h)": "maxspeed",
    "Cameras": "cameras",
    "Official length (metres)": "length_m",
    "Both directions": "bidirectional",
    "Source or notes": "notes",
    "App evidence": "evidence",
    "Photos": "photos",
}


class Invalid(Exception):
    pass


def parse_issue_body(body):
    """Splits an issue-form body into {field_id: text}."""
    out = {}
    for block in re.split(r"^### ", body.replace("\r\n", "\n"), flags=re.M)[1:]:
        label, _, value = block.partition("\n")
        key = FIELDS.get(label.strip())
        if not key:
            continue
        value = value.strip()
        value = re.sub(r"^```\w*\n(.*?)\n?```$", r"\1", value, flags=re.S).strip()
        out[key] = "" if value == "_No response_" else value
    return out


def number(text, what):
    try:
        return float(text.replace(",", ".").strip())
    except ValueError:
        raise Invalid(f"{what} is not a number: `{text}`")


def parse_cameras(text):
    """One camera per line, `latitude, longitude` (also `lat lon` or `lat;lon`). Order matters:
    for a two-camera zone the first line is the start camera."""
    cams = []
    for n, line in enumerate(text.splitlines(), 1):
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        # "51,07;3,44" (Belgian spreadsheets) uses decimal commas; otherwise commas or spaces separate.
        sep = r"\s*;\s*" if ";" in line else r"\s*,\s*|\s+"
        parts = [p for p in re.split(sep, line) if p]
        if len(parts) != 2:
            raise Invalid(f"camera line {n} should be `latitude, longitude`: `{line}`")
        cams.append({"lat": round(number(parts[0], "latitude"), 6), "lon": round(number(parts[1], "longitude"), 6)})
    return cams


def builtin_zones():
    """The zones in the app, {id: {id, name, cameras}}, so reports can correct or remove them."""
    zones = {}
    with BUILTIN_CSV.open(encoding="utf-8") as f:
        for row in csv.DictReader(f):
            points = [(row["start_lat"], row["start_lon"]), (row["end_lat"], row["end_lon"])]
            points += [c.split() for c in (row.get("extra_cameras") or "").split("|") if c.strip()]
            zones[row["id"]] = {"id": row["id"], "name": row["name"],
                                "cameras": [{"lat": float(lat), "lon": float(lon)} for lat, lon in points]}
    return zones


def validate_zone(z):
    if not z.get("name", "").strip():
        raise Invalid("name is empty")
    if not 5 <= z["maxspeed"] <= 130:
        raise Invalid(f"speed limit {z['maxspeed']} km/h is not plausible")
    cams = z["cameras"]
    if len(cams) < 2:
        raise Invalid("a zone needs at least two cameras")
    if len(cams) > 30:
        raise Invalid("more than 30 cameras")
    for c in cams:
        if not (-90 <= c["lat"] <= 90 and -180 <= c["lon"] <= 180):
            raise Invalid(f"position out of range: {c['lat']}, {c['lon']}")
    if not isinstance(z.get("bidirectional", False), bool):
        raise Invalid("bidirectional must be true or false")
    for i, a in enumerate(cams):
        for b in cams[i + 1:]:
            if distance(a, b) < 20:
                raise Invalid(f"two cameras are less than 20 m apart ({a['lat']}, {a['lon']})")
    if len(cams) > 2:
        mid = {"lat": sum(c["lat"] for c in cams) / len(cams), "lon": sum(c["lon"] for c in cams) / len(cams)}
        if any(distance(c, mid) <= 20 for c in cams):
            raise Invalid("cameras of a village zone must lie around its edge, not in the middle")
    if max(distance(a, b) for a in cams for b in cams) > 50_000:
        raise Invalid("cameras are more than 50 km apart")
    if z.get("length_m") is not None:
        if len(cams) != 2:
            raise Invalid("official length only applies to a zone with two cameras")
        if not 100 <= z["length_m"] <= 50_000:
            raise Invalid(f"length {z['length_m']} m is not plausible")


def distance(a, b):
    r = 6_371_008.8
    p1, p2 = math.radians(a["lat"]), math.radians(b["lat"])
    dp, dl = p2 - p1, math.radians(b["lon"] - a["lon"])
    h = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.asin(math.sqrt(h))


def parse_bool(text):
    """Issue-form checkboxes render as `- [X] label`; also accept yes/no words."""
    t = text.strip().lower()
    return t.startswith("- [x]") or t in ("true", "yes", "ja", "1")


def report_kind(f):
    """`new`, `correction` or `removed`, from the Report type field (the app fills it in)."""
    t = f.get("report", "").strip().lower()
    if "remov" in t or "gone" in t:
        return "removed"
    if f.get("zone_id", "").strip() or "correct" in t:
        return "correction"
    return "new"


def removal_from_fields(f, builtin):
    zone_id = f.get("zone_id", "").strip().lower()
    if not zone_id:
        raise Invalid("a removal needs the id of the zone that is gone")
    if zone_id not in builtin:
        raise Invalid(f"there is no zone with id `{zone_id}` in the app")
    return builtin[zone_id]


def zone_from_fields(f, builtin):
    if not f.get("name"):
        raise Invalid("name is missing")
    if not f.get("maxspeed"):
        raise Invalid("speed limit is missing")
    if not f.get("cameras"):
        raise Invalid("cameras are missing")
    zone_id = f.get("zone_id", "").strip().lower()
    if zone_id and zone_id not in builtin:
        raise Invalid(f"there is no zone with id `{zone_id}` in the app; leave the id empty for a new zone")
    z = {
        "id": zone_id,
        "name": f["name"].strip(),
        "maxspeed": number(f["maxspeed"], "speed limit"),
        "cameras": parse_cameras(f["cameras"]),
    }
    if f.get("length_m"):
        z["length_m"] = number(f["length_m"], "length")
    z["bidirectional"] = parse_bool(f.get("bidirectional", ""))
    if z["maxspeed"] == int(z["maxspeed"]):
        z["maxspeed"] = int(z["maxspeed"])
    validate_zone(z)
    return z


def nearby(z, builtin):
    """Zones in the app (other than the one being corrected) with a camera close to one of z's."""
    return [
        other for other in builtin.values()
        if other["id"] != z["id"]
        and any(distance(a, b) < NEARBY_METRES for a in z["cameras"] for b in other["cameras"])
    ]


def map_link(c):
    return f"[{c['lat']}, {c['lon']}](https://www.openstreetmap.org/?mlat={c['lat']}&mlon={c['lon']}#map=17/{c['lat']}/{c['lon']})"


def describe(z):
    lines = [f"**{z['name']}**, limit {z['maxspeed']} km/h"]
    kind = "area zone, any camera in or out" if len(z["cameras"]) > 2 else (
        "section, both directions" if z.get("bidirectional") else "section, first camera to second")
    lines.append(kind)
    if z.get("length_m"):
        lines.append(f"official length {z['length_m']:g} m")
    for i, c in enumerate(z["cameras"], 1):
        lines.append(f"{i}. {map_link(c)}")
    return "\n".join(lines)


def photo_count(f):
    """Images attached in the Photos box (GitHub turns each into a link or an <img> tag)."""
    return len(re.findall(r"!\[[^\]]*\]\(|<img\s", f.get("photos", "")))


def evidence_notes(f):
    """Lines for the moderator about the photos the app recorded and the ones attached."""
    lines = []
    ev = f.get("evidence", "")
    taken = len(re.findall(r"^Photo ", ev, flags=re.M))
    attached = photo_count(f)
    if ev:
        lines.append(f"📷 The app recorded {taken} photo(s); {attached} attached.")
        if "⚠️" in ev:
            lines.append("⚠️ At least one photo was taken far from the camera it shows, see App evidence.")
    elif attached:
        lines.append(f"📷 {attached} photo(s) attached.")
    if taken and attached < taken:
        lines.append("⚠️ Not all photos the app took are attached yet.")
    if not attached:
        lines.append("ℹ️ No photos attached.")
    return lines


def check(body):
    """Prints the report; returns 0 when the submission is valid."""
    builtin = builtin_zones()
    f = parse_issue_body(body)
    kind = report_kind(f)
    try:
        z = removal_from_fields(f, builtin) if kind == "removed" else zone_from_fields(f, builtin)
    except Invalid as e:
        print(f"❌ This submission can't be used yet: {e}.\n\nPlease edit the issue to fix it; it is checked again automatically.")
        return 1
    if kind == "removed":
        print("✅ Request to remove a zone whose cameras are gone. A moderator will review it.\n")
        print(f"**{z['name']}** (`{z['id']}`)")
        print("\n" + "\n".join(evidence_notes(f)))
        return 0
    print("✅ Submission looks valid. A moderator will review it.\n")
    print(describe(z))
    if z["id"]:
        print(f"\nCorrects `{z['id']}` ({builtin[z['id']]['name']}).")
    print("\n" + "\n".join(evidence_notes(f)))
    close = nearby(z, builtin)
    if close:
        print(f"\n⚠️ Close to {len(close)} zone(s) in the app, possibly a duplicate:")
        for o in close:
            print(f"- `{o['id']}` {o['name']}")
    return 0


if __name__ == "__main__":
    sys.exit(check(os.environ.get("ISSUE_BODY", "")))

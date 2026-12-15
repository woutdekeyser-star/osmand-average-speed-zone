#!/usr/bin/env python3
"""Zone registry tool, run by the GitHub Actions in this repository.

  registry.py check   validate the submission in $ISSUE_BODY, print a Markdown report
  registry.py apply   add or update the submission in zones.json, print a Markdown report
  registry.py lint    validate zones.json itself

Standard library only, so the workflows need no setup step.
"""
import datetime
import json
import math
import os
import re
import sys
from pathlib import Path

ZONES_FILE = Path(__file__).resolve().parent / "zones.json"
NEARBY_METRES = 150

# Labels as they appear in the issue form (.github/ISSUE_TEMPLATE/zone.yml).
FIELDS = {
    "Zone id": "zone_id",
    "Name": "name",
    "Speed limit (km/h)": "maxspeed",
    "Cameras": "cameras",
    "Official length (metres)": "length_m",
    "Both directions": "bidirectional",
    "Source or notes": "notes",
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


def validate_zone(z):
    if not z.get("id") or not re.fullmatch(r"[a-z0-9][a-z0-9._-]{1,79}", z["id"]):
        raise Invalid(f"bad id `{z.get('id')}`")
    if not z["id"].startswith("c-"):
        # osm- and awv- are the app's built-in zones; community ids stay apart from them.
        raise Invalid(f"community zone ids start with `c-`, not `{z['id']}`")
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


def slug(text):
    s = re.sub(r"[^a-z0-9]+", "-", text.lower().encode("ascii", "ignore").decode()).strip("-")
    return s[:50].strip("-") or "zone"


def parse_bool(text):
    """Issue-form checkboxes render as `- [X] label`; also accept yes/no words."""
    t = text.strip().lower()
    return t.startswith("- [x]") or t in ("true", "yes", "ja", "1")


def zone_from_fields(f, registry):
    if not f.get("name"):
        raise Invalid("name is missing")
    if not f.get("maxspeed"):
        raise Invalid("speed limit is missing")
    if not f.get("cameras"):
        raise Invalid("cameras are missing")
    zone_id = f.get("zone_id", "").strip().lower()
    existing = {z["id"] for z in registry["zones"]}
    if zone_id and zone_id not in existing:
        raise Invalid(f"there is no published zone with id `{zone_id}`; leave the id empty for a new zone")
    if not zone_id:
        base = "c-" + slug(f["name"])
        zone_id, n = base, 2
        while zone_id in existing:
            zone_id, n = f"{base}-{n}", n + 1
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


def nearby(z, registry):
    """Published zones (other than the one being corrected) with a camera close to one of z's."""
    hits = []
    for other in registry["zones"]:
        if other["id"] == z["id"]:
            continue
        if any(distance(a, b) < NEARBY_METRES for a in z["cameras"] for b in other["cameras"]):
            hits.append(other)
    return hits


def load():
    return json.loads(ZONES_FILE.read_text(encoding="utf-8"))


def save(registry):
    registry["updated"] = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    registry["zones"].sort(key=lambda z: z["id"])
    ZONES_FILE.write_text(json.dumps(registry, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def map_link(c):
    return f"[{c['lat']}, {c['lon']}](https://www.openstreetmap.org/?mlat={c['lat']}&mlon={c['lon']}#map=17/{c['lat']}/{c['lon']})"


def describe(z):
    lines = [f"**{z['name']}** (`{z['id']}`), limit {z['maxspeed']} km/h"]
    kind = "area zone, any camera in or out" if len(z["cameras"]) > 2 else (
        "section, both directions" if z.get("bidirectional") else "section, first camera to second")
    lines.append(kind)
    if z.get("length_m"):
        lines.append(f"official length {z['length_m']:g} m")
    for i, c in enumerate(z["cameras"], 1):
        lines.append(f"{i}. {map_link(c)}")
    return "\n".join(lines)


def cmd_check():
    registry = load()
    try:
        z = zone_from_fields(parse_issue_body(os.environ.get("ISSUE_BODY", "")), registry)
    except Invalid as e:
        print(f"❌ This submission can't be published yet: {e}.\n\nPlease edit the issue to fix it; it is checked again automatically.")
        return 1
    print("✅ Submission looks valid. A moderator will review it.\n")
    print(describe(z))
    close = nearby(z, registry)
    if close:
        print(f"\n⚠️ Close to {len(close)} published zone(s), possibly a duplicate:")
        for o in close:
            print(f"- `{o['id']}` {o['name']}")
    return 0


def cmd_apply():
    registry = load()
    f = parse_issue_body(os.environ["ISSUE_BODY"])
    z = zone_from_fields(f, registry)
    z["source"] = f"issue #{os.environ.get('ISSUE_NUMBER', '?')}"
    if os.environ.get("SUBMITTER"):
        z["submitted_by"] = os.environ["SUBMITTER"]
    z["approved"] = datetime.date.today().isoformat()
    replaced = any(o["id"] == z["id"] for o in registry["zones"])
    registry["zones"] = [o for o in registry["zones"] if o["id"] != z["id"]] + [z]
    save(registry)
    print(("Updated" if replaced else "Published") + " in the community list:\n")
    print(describe(z))
    return 0


def cmd_lint():
    registry = load()
    assert registry.get("format") == 1, "format must be 1"
    ids = [z["id"] for z in registry["zones"]]
    assert len(ids) == len(set(ids)), "duplicate ids"
    for z in registry["zones"]:
        try:
            validate_zone(z)
        except Invalid as e:
            raise SystemExit(f"{z.get('id')}: {e}")
    print(f"zones.json OK, {len(ids)} zones")
    return 0


if __name__ == "__main__":
    cmd = sys.argv[1] if len(sys.argv) > 1 else ""
    try:
        sys.exit({"check": cmd_check, "apply": cmd_apply, "lint": cmd_lint}[cmd]())
    except KeyError:
        sys.exit(__doc__)
    except Invalid as e:
        print(f"Can't publish: {e}")
        sys.exit(1)

#!/usr/bin/env python3
"""Local editor for the app's built-in zone list (app/src/main/assets/builtin-zones.csv).

Run it from anywhere:

    python3 tools/zone-editor/zone_editor.py [path/to/builtin-zones.csv] [--port 8765] [--no-browser]

It starts a small web server on http://127.0.0.1:8765 (this computer only) and opens it in the
browser. The page lists all zones on an OpenStreetMap map; you can edit, delete and add zones,
place cameras by clicking the map, pasting coordinates or links, or picking a camera that is
already mapped in OpenStreetMap. "Save file" writes the CSV back (the previous version is kept as
builtin-zones.csv.bak).

Only the Python standard library is used. The page loads the map library (Leaflet) and map tiles
from the internet, and asks the Overpass API for cameras mapped in OpenStreetMap.
"""
import argparse
import csv
import io
import json
import math
import os
import re
import shutil
import sys
import threading
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
DEFAULT_CSV = os.path.join(REPO, "app", "src", "main", "assets", "builtin-zones.csv")
HEADER = ["name", "start_lat", "start_lon", "end_lat", "end_lon", "maxspeed", "length_m",
          "enabled", "id", "bidirectional", "extra_cameras", "estimate"]
BUILTIN_PREFIXES = ("osm-", "awv-", "man-")  # must match BuiltinZones.PREFIXES in the app
# ---------- CSV reading and writing (same rules as ZoneCsv.kt in the app) ----------

def _split(line, sep):
    out, cur, quoted, i = [], [], False, 0
    while i < len(line):
        c = line[i]
        if quoted and c == '"' and i + 1 < len(line) and line[i + 1] == '"':
            cur.append('"')
            i += 1
        elif c == '"':
            quoted = not quoted
        elif c == sep and not quoted:
            out.append("".join(cur).strip())
            cur = []
        else:
            cur.append(c)
        i += 1
    out.append("".join(cur).strip())
    return out


def _num(s, what):
    try:
        return float(s.replace(",", "."))
    except ValueError:
        raise ValueError(f"{what} is not a number: '{s}'")


def _bool(s):
    v = s.strip().lower()
    if v in ("true", "1", "yes", "ja", "y", "on"):
        return True
    if v in ("false", "0", "no", "nee", "n", "off"):
        return False
    raise ValueError(f"expected true or false: '{s}'")


def parse_csv(text):
    """Returns (comment_lines, zones, errors). A zone is a dict with cameras as [[lat, lon], ...]."""
    comments, zones, errors = [], [], []
    first = True
    for n, raw in enumerate(text.splitlines(), 1):
        line = raw.strip().lstrip("﻿")
        if not line:
            continue
        if line.startswith("#"):
            if first:
                comments.append(line)
            continue
        f = _split(line, ";" if ";" in line else ",")
        is_header = first and _is_not_number(f[1] if len(f) > 1 else "")
        first = False
        if is_header:
            continue
        try:
            if len(f) < 6:
                raise ValueError(f"expected at least 6 fields, found {len(f)}")
            g = lambda i: f[i] if i < len(f) else ""
            cams = [[_num(f[1], "start_lat"), _num(f[2], "start_lon")],
                    [_num(f[3], "end_lat"), _num(f[4], "end_lon")]]
            for cam in filter(None, (c.strip() for c in g(10).split("|"))):
                parts = cam.split()
                if len(parts) != 2:
                    raise ValueError(f"extra_cameras: expected 'lat lon', found '{cam}'")
                cams.append([_num(parts[0], "extra camera lat"), _num(parts[1], "extra camera lon")])
            zones.append({
                "name": f[0],
                "cameras": cams,
                "maxspeed": _num(f[5], "maxspeed"),
                "length_m": _num(g(6), "length_m") if g(6) else None,
                "enabled": _bool(g(7)) if g(7) else True,
                "id": g(8) or f"zone-{len(zones) + 1}",
                "bidirectional": _bool(g(9)) if g(9) else False,
                "estimate": _bool(g(11)) if g(11) else False,
            })
        except ValueError as e:
            errors.append(f"line {n}: {e}")
    return comments, zones, errors


def _is_not_number(s):
    try:
        float(s.replace(",", "."))
        return False
    except ValueError:
        return True


def _fmt_num(x):
    return str(int(x)) if float(x) == int(x) else str(x)


def _fmt_coord(x):
    return f"{float(x):.6f}"


def validate(zones):
    """Returns a list of problems; empty means the list can be saved."""
    problems, seen = [], set()
    for i, z in enumerate(zones, 1):
        label = f"zone {i} ({z.get('name') or 'no name'})"
        if not str(z.get("name", "")).strip():
            problems.append(f"{label}: name is empty")
        if ";" in str(z.get("name", "")) or "\n" in str(z.get("name", "")):
            problems.append(f"{label}: name may not contain ';' or a line break")
        zid = str(z.get("id", ""))
        if not zid.startswith(BUILTIN_PREFIXES):
            problems.append(f"{label}: id '{zid}' must start with one of {', '.join(BUILTIN_PREFIXES)}")
        if zid in seen:
            problems.append(f"{label}: id '{zid}' is used twice")
        seen.add(zid)
        cams = z.get("cameras") or []
        if len(cams) < 2:
            problems.append(f"{label}: needs at least 2 cameras")
        for c in cams:
            try:
                lat, lon = float(c[0]), float(c[1])
                if not (-90 <= lat <= 90 and -180 <= lon <= 180):
                    raise ValueError
            except (TypeError, ValueError, IndexError):
                problems.append(f"{label}: camera {c} is not a valid coordinate")
        try:
            sp = float(z.get("maxspeed"))
            if not 20 <= sp <= 120:
                problems.append(f"{label}: limit {_fmt_num(sp)} km/h is outside 20 to 120")
        except (TypeError, ValueError):
            problems.append(f"{label}: limit is not a number")
        if z.get("length_m") not in (None, ""):
            try:
                if float(z["length_m"]) <= 0:
                    raise ValueError
            except (TypeError, ValueError):
                problems.append(f"{label}: length is not a positive number")
    return problems


def write_csv(comments, zones):
    out = io.StringIO()
    for c in comments:
        out.write(c + "\n")
    w = csv.writer(out, lineterminator="\n")
    w.writerow(HEADER)
    for z in sorted(zones, key=lambda z: (z["name"].lower(), z["id"])):
        cams = z["cameras"]
        length = z.get("length_m")
        row = [
            z["name"].strip(),
            _fmt_coord(cams[0][0]), _fmt_coord(cams[0][1]), _fmt_coord(cams[1][0]), _fmt_coord(cams[1][1]),
            _fmt_num(float(z["maxspeed"])),
            _fmt_num(round(float(length))) if length not in (None, "") else "",
            "true" if z.get("enabled", True) else "false",
            z["id"],
            "true" if z.get("bidirectional") else "false",
            "|".join(f"{_fmt_coord(c[0])} {_fmt_coord(c[1])}" for c in cams[2:]),
        ]
        # The estimate column is only written when set, so confirmed zones keep their 11 fields.
        if z.get("estimate"):
            row.append("true")
        w.writerow(row)
    return out.getvalue()


# ---------- web server ----------

class Editor:
    def __init__(self, path):
        self.path = path
        self.lock = threading.Lock()

    def load(self):
        with open(self.path, encoding="utf-8") as f:
            comments, zones, errors = parse_csv(f.read())
        return {"path": self.path, "zones": zones, "errors": errors, "comments": comments}

    def save(self, zones):
        problems = validate(zones)
        if problems:
            return {"ok": False, "problems": problems}
        with self.lock:
            if os.path.exists(self.path):
                shutil.copyfile(self.path, self.path + ".bak")
            # No comment lines, so GitHub shows the file as a table (comments read from older files are dropped).
            comments = []
            text = write_csv(comments, zones)
            tmp = self.path + ".tmp"
            with open(tmp, "w", encoding="utf-8", newline="") as f:
                f.write(text)
            os.replace(tmp, self.path)
        return {"ok": True, "count": len(zones)}


def make_handler(editor):
    page = os.path.join(HERE, "index.html")

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, fmt, *args):
            pass

        def _send(self, code, body, ctype="application/json; charset=utf-8"):
            data = body if isinstance(body, bytes) else json.dumps(body).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(data)

        def _same_origin(self):
            # Refuse writes from other web sites open in the same browser.
            origin = self.headers.get("Origin")
            return origin is None or origin == f"http://{self.headers.get('Host')}"

        def do_GET(self):
            if self.path in ("/", "/index.html"):
                with open(page, "rb") as f:
                    self._send(200, f.read(), "text/html; charset=utf-8")
            elif self.path == "/api/zones":
                try:
                    self._send(200, editor.load())
                except OSError as e:
                    self._send(500, {"error": str(e)})
            else:
                self._send(404, {"error": "not found"})

        def do_POST(self):
            if not self._same_origin() or self.headers.get("Content-Type", "").split(";")[0] != "application/json":
                self._send(403, {"error": "refused"})
                return
            body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
            if self.path == "/api/zones":
                self._send(200, editor.save(body.get("zones", [])))
            else:
                self._send(404, {"error": "not found"})

    return Handler


def main():
    ap = argparse.ArgumentParser(description="Edit builtin-zones.csv in the browser.")
    ap.add_argument("csv", nargs="?", default=DEFAULT_CSV, help="zone CSV to edit (default: the app's builtin-zones.csv)")
    ap.add_argument("--port", type=int, default=8765)
    ap.add_argument("--no-browser", action="store_true", help="do not open the browser")
    a = ap.parse_args()
    path = os.path.abspath(a.csv)
    if not os.path.exists(path):
        sys.exit(f"File not found: {path}")
    server = ThreadingHTTPServer(("127.0.0.1", a.port), make_handler(Editor(path)))
    url = f"http://127.0.0.1:{a.port}/"
    print(f"Editing {path}\nOpen {url} (Ctrl+C to stop)")
    if not a.no_browser:
        threading.Timer(0.5, lambda: webbrowser.open(url)).start()
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nStopped.")


if __name__ == "__main__":
    main()

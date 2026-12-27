#!/usr/bin/env python3
"""Local editor for the app's built-in zone list (app/src/main/assets/builtin-zones.csv).

Run it from anywhere:

    python3 tools/zone-editor/zone_editor.py [--local | path/to/zones.csv] [--port 8765] [--no-browser]

It starts a small web server on http://127.0.0.1:8765 (this computer only) and opens it in the
browser. The page lists all zones on an OpenStreetMap map; you can edit, delete and add zones,
place cameras by clicking the map, pasting coordinates or links, or picking a camera that is
already mapped in OpenStreetMap. "Save to GitHub" commits the list to the main branch on GitHub, where
the app's Built-in button downloads it. With --local (or a file path) it edits a CSV on this computer
instead, keeping the previous version as .bak.

Only the Python standard library is used. The page loads the map library (Leaflet) and map tiles
from the internet, and asks the Overpass API for cameras mapped in OpenStreetMap. Saving to GitHub
needs a token: GITHUB_TOKEN or GH_TOKEN, the GitHub CLI (gh auth login), or typed at start.
"""
import argparse
import base64
import copy
import csv
import getpass
import io
import json
import math
import os
import re
import shutil
import subprocess
import sys
import threading
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
DEFAULT_CSV = os.path.join(REPO, "app", "src", "main", "assets", "builtin-zones.csv")
HEADER = ["name", "start_lat", "start_lon", "end_lat", "end_lon", "maxspeed", "length_m",
          "enabled", "id", "bidirectional", "extra_cameras", "estimate"]
BUILTIN_PREFIXES = ("osm-", "awv-", "man-")  # must match BuiltinZones.PREFIXES in the app
# Where the app's "Built-in" button downloads the list from.
GITHUB_REPO = "woutdekeyser-star/osmand-average-speed-zone"
GITHUB_BRANCH = "main"
GITHUB_PATH = "app/src/main/assets/builtin-zones.csv"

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
            "true" if z.get("estimate") else "false",
        ]
        w.writerow(row)  # always all 12 fields, so GitHub shows the file as a table
    return out.getvalue()


# ---------- comparing zone lists ----------

def _key(z):
    """A zone's CSV line, used to tell whether two versions of a zone differ."""
    return write_csv([], [z]).splitlines()[1]


def diff_zones(base, mine):
    """What the editor changed: (added, changed, removed) lists of zones, matched by id."""
    old = {z["id"]: z for z in base}
    new = {z["id"]: z for z in mine}
    added = [z for i, z in new.items() if i not in old]
    changed = [z for i, z in new.items() if i in old and _key(z) != _key(old[i])]
    removed = [z for i, z in old.items() if i not in new]
    return added, changed, removed


def merge_zones(base, mine, theirs):
    """Puts the changes made in the editor (base -> mine) on top of a newer list (theirs).
    Returns (zones, overwritten): overwritten names zones that were also changed elsewhere."""
    added, changed, removed = diff_zones(base, mine)
    old = {z["id"]: z for z in base}
    result = {z["id"]: z for z in theirs}
    overwritten = []
    for z in added + changed:
        other = result.get(z["id"])
        if other is not None and _key(other) != _key(z) and (z["id"] not in old or _key(other) != _key(old[z["id"]])):
            overwritten.append(z["name"])
        result[z["id"]] = z
    for z in removed:
        result.pop(z["id"], None)
    return list(result.values()), overwritten


def commit_message(added, changed, removed):
    parts = []
    for verb, zs in (("Add", added), ("Change", changed), ("Remove", removed)):
        if zs:
            names = ", ".join(z["name"] for z in zs[:3]) + (f" and {len(zs) - 3} more" if len(zs) > 3 else "")
            parts.append(f"{verb} {names}")
    return "Zone editor: " + "; ".join(parts)


# ---------- where the list is kept ----------

class Editor:
    """Edits a zone CSV on this computer (the --local mode)."""

    def __init__(self, path):
        self.path = path
        self.lock = threading.Lock()

    def load(self):
        with open(self.path, encoding="utf-8") as f:
            comments, zones, errors = parse_csv(f.read())
        return {"path": self.path, "where": "file", "zones": zones, "errors": errors, "comments": comments}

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
        return {"ok": True, "count": len(zones), "message": f"Saved {len(zones)} zones. The previous file is kept as .bak."}


class GitHubError(Exception):
    def __init__(self, status, message):
        super().__init__(message)
        self.status = status


class _FollowRename(urllib.request.HTTPRedirectHandler):
    """After a repository rename GitHub answers 307 with the new address. urllib follows that when reading, but
    not when saving, so repeat the same request there. Only on the same server: the request carries the token."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        old, new = urllib.parse.urlsplit(req.full_url), urllib.parse.urlsplit(newurl)
        if (old.scheme, old.netloc) != (new.scheme, new.netloc):
            return None
        if code in (307, 308):
            return urllib.request.Request(newurl, data=req.data, method=req.get_method(),
                                          headers={**req.headers, **req.unredirected_hdrs})
        return super().redirect_request(req, fp, code, msg, headers, newurl)


class GitHub:
    """The GitHub contents API for one file on one branch."""

    def __init__(self, token, repo=GITHUB_REPO, branch=GITHUB_BRANCH, path=GITHUB_PATH, api="https://api.github.com"):
        self.token, self.repo, self.branch, self.path, self.api = token, repo, branch, path, api
        self.opener = urllib.request.build_opener(_FollowRename)

    def _call(self, method, body=None):
        url = f"{self.api}/repos/{self.repo}/contents/{self.path}"
        if method == "GET":
            url += "?ref=" + urllib.parse.quote(self.branch)
        req = urllib.request.Request(url, method=method, data=json.dumps(body).encode() if body else None, headers={
            "Accept": "application/vnd.github+json",
            "Authorization": f"Bearer {self.token}",
            "X-GitHub-Api-Version": "2022-11-28",
            "User-Agent": "average-speed-zone-editor",
            "Content-Type": "application/json",
        })
        try:
            with self.opener.open(req, timeout=30) as r:
                return json.loads(r.read().decode("utf-8"))
        except urllib.error.HTTPError as e:
            try:
                msg = json.loads(e.read().decode("utf-8")).get("message", "")
            except ValueError:
                msg = ""
            raise GitHubError(e.code, f"GitHub answered {e.code} {msg}".strip())
        except urllib.error.URLError as e:
            raise GitHubError(0, f"Could not reach GitHub: {e.reason}")

    def read(self):
        """Returns (text, sha) of the file on the branch."""
        j = self._call("GET")
        return base64.b64decode(j["content"]).decode("utf-8"), j["sha"]

    def write(self, text, sha, message):
        """Commits the new text on the branch, if the file there still has this sha. Returns (commit URL, new sha)."""
        j = self._call("PUT", {"message": message, "content": base64.b64encode(text.encode("utf-8")).decode("ascii"),
                               "sha": sha, "branch": self.branch})
        return j["commit"]["html_url"], j["content"]["sha"]


class GitHubEditor:
    """Edits the zone CSV on the main branch on GitHub: every save is a commit on main."""

    def __init__(self, github):
        self.gh = github
        self.lock = threading.Lock()
        self.base, self.sha = None, None

    def label(self):
        return f"GitHub {self.gh.repo}, branch {self.gh.branch}, {self.gh.path}"

    def load(self):
        try:
            text, sha = self.gh.read()
        except GitHubError as e:
            return {"error": _explain(e)}
        comments, zones, errors = parse_csv(text)
        with self.lock:
            self.base, self.sha = copy.deepcopy(zones), sha
        return {"path": self.label(), "where": "github", "zones": zones, "errors": errors, "comments": comments}

    def save(self, zones):
        problems = validate(zones)
        if problems:
            return {"ok": False, "problems": problems}
        with self.lock:
            if self.base is None:
                return {"ok": False, "error": "Reload from GitHub first."}
            added, changed, removed = diff_zones(self.base, zones)
            if not (added or changed or removed):
                return {"ok": True, "count": len(zones), "message": "Nothing changed, so nothing was saved."}
            message = commit_message(added, changed, removed)
            base, sha, overwritten, merged = self.base, self.sha, [], False
            for attempt in range(3):
                try:
                    url, new_sha = self.gh.write(write_csv([], zones), sha, message)
                    break
                except GitHubError as e:
                    if e.status not in (409, 422) or attempt == 2:
                        return {"ok": False, "error": _explain(e)}
                # Someone changed the file on GitHub since it was loaded: put these changes on top of theirs.
                try:
                    text, sha = self.gh.read()
                except GitHubError as e:
                    return {"ok": False, "error": _explain(e)}
                theirs = parse_csv(text)[1]
                zones, clash = merge_zones(base, zones, theirs)
                base, merged = theirs, True
                overwritten += [n for n in clash if n not in overwritten]
                problems = validate(zones)
                if problems:
                    return {"ok": False, "problems": ["after merging the newer version on GitHub: " + p for p in problems]}
            self.base, self.sha = copy.deepcopy(zones), new_sha
        msg = f"Saved to {self.gh.branch} on GitHub. {message[len('Zone editor: '):]}."
        if merged:
            msg += " The file had changed on GitHub since you loaded it; those changes were kept and the list is refreshed."
        if overwritten:
            msg += " Also changed there, your version kept: " + ", ".join(overwritten) + "."
        result = {"ok": True, "count": len(zones), "message": msg, "commit": url}
        if merged:
            result["zones"] = zones
        return result


def _explain(e):
    if e.status == 401:
        return f"{e} The GitHub token was refused. Make a new one (see the README) and start the editor again."
    if e.status in (403, 404):
        return (f"{e} Check that your GitHub token has 'Contents: read and write' on {GITHUB_REPO} "
                "and that your account may push to it.")
    if e.status == 0 and "CERTIFICATE" in str(e).upper():
        return f"{e} On macOS, run 'Install Certificates.command' from your Python folder once."
    return str(e)


def find_token():
    """A GitHub token from GITHUB_TOKEN / GH_TOKEN, the GitHub CLI (gh auth login), or typed in the terminal."""
    for var in ("GITHUB_TOKEN", "GH_TOKEN"):
        if os.environ.get(var, "").strip():
            return os.environ[var].strip()
    try:
        out = subprocess.run(["gh", "auth", "token"], capture_output=True, text=True, timeout=10)
        if out.returncode == 0 and out.stdout.strip():
            return out.stdout.strip()
    except (OSError, subprocess.SubprocessError):
        pass
    print("The editor saves to GitHub and needs a token with 'Contents: read and write' on " + GITHUB_REPO + ".")
    print("See tools/zone-editor/README.md. The token is only kept in memory until you stop the editor.")
    return getpass.getpass("GitHub token (input is hidden): ").strip()


# ---------- web server ----------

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


def open_browser(url):
    """Open url in the default browser, without the browser's own messages in this terminal."""
    # webbrowser.open() lets some browsers write to our terminal (Chromium prints harmless
    # "zygote ... Broken pipe" errors), so run it in a separate process with its output discarded.
    subprocess.run([sys.executable, "-m", "webbrowser", url], stdin=subprocess.DEVNULL,
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def main():
    ap = argparse.ArgumentParser(description="Edit the app's built-in zone list in the browser. "
                                 "By default every save is a commit on the main branch on GitHub.")
    ap.add_argument("csv", nargs="?", help="edit this CSV file on this computer instead of GitHub")
    ap.add_argument("--local", action="store_true", help="edit the repository's builtin-zones.csv on this computer instead of GitHub")
    ap.add_argument("--branch", default=GITHUB_BRANCH, help="GitHub branch to save to (default: main)")
    ap.add_argument("--port", type=int, default=8765)
    ap.add_argument("--no-browser", action="store_true", help="do not open the browser")
    a = ap.parse_args()
    if a.csv or a.local:
        path = os.path.abspath(a.csv or DEFAULT_CSV)
        if not os.path.exists(path):
            sys.exit(f"File not found: {path}")
        editor, what = Editor(path), path
    else:
        token = find_token()
        if not token:
            sys.exit("No GitHub token given. Use --local to edit the file on this computer instead.")
        editor = GitHubEditor(GitHub(token, branch=a.branch))
        try:
            editor.gh.read()
        except GitHubError as e:
            sys.exit(_explain(e))
        what = editor.label()
    server = ThreadingHTTPServer(("127.0.0.1", a.port), make_handler(editor))
    url = f"http://127.0.0.1:{a.port}/"
    print(f"Editing {what}\nOpen {url} (Ctrl+C to stop)")
    if not a.no_browser:
        threading.Timer(0.5, open_browser, [url]).start()
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nStopped.")


if __name__ == "__main__":
    main()

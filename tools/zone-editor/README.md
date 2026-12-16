# Zone editor

A small editor for the app's built-in zone list, `app/src/main/assets/builtin-zones.csv`. It runs
on your own computer (Linux, macOS or Windows) with nothing but Python 3.8 or newer and a web
browser. It reads the list from the **main branch on GitHub** and every save is a commit on main,
so the app's **Built-in** button (Manage zones) picks the change up right away. You don't need to
clone the repository or keep a local copy up to date: the script file alone is enough.

```sh
python3 tools/zone-editor/zone_editor.py
```

This opens <http://127.0.0.1:8765/> in your browser. The server only listens on your own computer.
Stop it with Ctrl+C in the terminal. Options:

```sh
python3 tools/zone-editor/zone_editor.py --local                   # edit the CSV in this checkout instead of GitHub
python3 tools/zone-editor/zone_editor.py path/to/other-zones.csv   # edit another CSV on this computer
python3 tools/zone-editor/zone_editor.py --branch my-branch        # save to another GitHub branch
python3 tools/zone-editor/zone_editor.py --port 9000 --no-browser
```

### GitHub token

Saving to GitHub needs a token of an account that may push to the repository. The editor looks for
one in this order:

1. the `GITHUB_TOKEN` or `GH_TOKEN` environment variable;
2. the GitHub CLI, if you have run `gh auth login` once;
3. otherwise it asks for it in the terminal (hidden input, only kept until you stop the editor).

To make one: GitHub, Settings, Developer settings, Personal access tokens, **Fine-grained tokens**,
Generate new token. Resource owner: the repository owner; Repository access: *Only select
repositories*, `osmandTrajectoryControl`; Permissions: **Contents: Read and write**. Copy it into a
password manager. To save typing it each time, set it before starting, for example
`set GITHUB_TOKEN=github_pat_...` (Windows) or `export GITHUB_TOKEN=github_pat_...` (macOS, Linux).

Each save makes one commit with a message such as `Zone editor: Add N16 - ...; Change E17 - ...`.
If someone else changed the list on main after you loaded it, the editor puts your changes on top
of theirs (matched by zone id), keeps theirs for zones you didn't touch, and shows the merged list.
When you both changed the same zone, your version is kept and the message names that zone.

## What you can do

- **Browse**: all zones are listed on the left and drawn on the map. Search by name, road or id.
  Click a zone in the list or on the map to edit it.
- **Edit**: name, limit, optional section length, enabled, both directions, and the cameras.
  - Two cameras make a section from start (S, green) to end (E, red); the blue arrow shows the
    driving direction. Three or more cameras make an area (village) zone.
  - Move a camera by dragging its marker, by clicking **Pick** and then the map, or by pasting into
    its field: plain coordinates (`51.186995, 4.415032`, also with decimal commas
    `51,186995 4,415032`), an OpenStreetMap link (`openstreetmap.org/node/123`, `?mlat=..&mlon=..`,
    `#map=18/lat/lon`), an OsmAnd share link (`osmand.net/map?pin=lat,lon`), a Google Maps link or a
    `geo:` link.
  - **Measure along road** asks the public OSRM router for the driving distance between the two
    cameras and fills in the length. Check the teal route it draws.
  - **Reverse direction** swaps the camera order. **Copy for other direction** makes a new zone with
    the cameras reversed.
- **Use cameras that are in OpenStreetMap**: zoom in and click **Show OSM cameras in view**. Speed
  cameras (orange) and number-plate/traffic cameras (purple) mapped in OSM appear as dots; click one
  to use it as start, end or extra camera. While **Pick** is active, clicking an OSM dot places the
  camera exactly there. Existing OSM trajectcontrole relations show as dashed purple lines; click one
  for **New zone from this relation**.
- **Create**: **New zone**, type the name, then click the map at the start camera and at the end
  camera (or paste coordinates).
- **Delete**: **Delete zone**. Nothing is written until you save; **Reload** discards all unsaved
  changes and reads the list again.
- **Save to GitHub** (or Ctrl+S) checks every zone and commits the list to main. Zones are sorted
  by name, like the generator does. With `--local` the button is **Save file**: it writes the CSV
  and keeps the previous version as `builtin-zones.csv.bak`.
- **Estimates**: zones whose second camera is guessed (ids `man-est-`, see below) are drawn as
  orange dashed lines and marked *estimate* in the list. The list filter shows all zones,
  confirmed ones only or estimates only. Tick or untick **Estimate, not confirmed** in a zone to
  change the flag; ` - estimate` is added to or removed from the name with it.
- The layer button at the top right of the map switches to satellite imagery, handy for spotting
  camera poles and gantries.

The page needs internet access for the map library, map tiles, the Overpass API (OSM cameras), the
OpenStreetMap API (node links) and OSRM (road length). The GitHub token stays in the Python
process on your computer; the page in the browser never sees it.

## Ids and rebuilds

New zones get an id starting with `man-` (made from the name). Existing zones keep their id, so phones
that already have the zone keep the rider's on/off choice and recognise it as the same zone.

The **Rebuild built-in zones** workflow (`tools/zones/build_flanders_zones.py`) regenerates all `osm-`
and `awv-` zones from OpenStreetMap and the AWV list, so hand edits to those zones are lost on a
rebuild. Zones with a `man-` id are carried over. For a lasting fix to an `osm-` zone, also correct
it in OpenStreetMap.

Phones get the edited list from main with **Manage zones, Built-in, Update** in the app. New
installs also get it with the next app version (the list is bundled in the APK).

## Estimated zones

`tools/zones/estimate_zones.py` adds zones for the AWV list entries (and zones listed on
flitspalen.be) that could not be placed from OpenStreetMap: one camera is known, the other is put
at the AWV section length along the road, on the side where an OSM camera is, the speed limit
stays the same and the road continues. They carry `estimate=true` (12th CSV column), ` - estimate` at the end of the name and an id starting with `man-est-`, so a rebuild keeps them.
The possible ends come from the *Estimate unplaced zones* workflow
(`tools/zones/estimate-candidates.json`); `tools/zones/estimate-report.csv` lists the choice and a
confidence (good, fair, weak) per zone.

## Tests

```sh
python3 -m unittest tools/zone-editor/test_zone_editor.py
```

## Zone names

Names follow `road - municipality - street - extra info - estimate`, leaving out parts that are
unknown, for example `N16 - Puurs-Sint-Amands - Rijksweg - Oost - richting noordwest` or
`Mechelen - Bankstraat - richting oost`. Motorways use the signposted E number (A14 is `E17`),
municipalities use the names after the 2025 mergers, and one-way zones end with the driving
direction. A rebuild ("Rebuild built-in zones") and `estimate_zones.py` keep the name of every
zone id that is already in the file, so names edited here stay.

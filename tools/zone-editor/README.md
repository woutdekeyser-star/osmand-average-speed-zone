# Zone editor

A small local editor for the app's built-in zone list, `app/src/main/assets/builtin-zones.csv`.
It runs on your own computer (Linux, macOS or Windows) with nothing but Python 3.8 or newer and a
web browser.

```sh
python3 tools/zone-editor/zone_editor.py
```

This opens <http://127.0.0.1:8765/> in your browser. The server only listens on your own computer.
Stop it with Ctrl+C in the terminal. Options:

```sh
python3 tools/zone-editor/zone_editor.py path/to/other-zones.csv   # edit another zone CSV
python3 tools/zone-editor/zone_editor.py --port 9000 --no-browser
```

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
- **Delete**: **Delete zone**. Nothing is written until you save; **Reload file** discards all
  unsaved changes.
- **Save file** (or Ctrl+S) checks every zone, writes the CSV and keeps the previous version as
  `builtin-zones.csv.bak`. Zones are sorted by name, like the generator does.
- **Estimates**: zones whose second camera is guessed (ids `man-est-`, see below) are drawn as
  orange dashed lines and marked *estimate* in the list. The list filter shows all zones,
  confirmed ones only or estimates only. Tick or untick **Estimate, not confirmed** in a zone to
  change the flag; ` - estimate` is added to or removed from the name with it.
- The layer button at the top right of the map switches to satellite imagery, handy for spotting
  camera poles and gantries.

The page needs internet access for the map library, map tiles, the Overpass API (OSM cameras), the
OpenStreetMap API (node links) and OSRM (road length). The file itself never leaves your computer.

## Ids and rebuilds

New zones get an id starting with `man-` (made from the name). Existing zones keep their id, so phones
that already have the zone keep the rider's on/off choice and recognise it as the same zone.

The **Rebuild built-in zones** workflow (`tools/zones/build_flanders_zones.py`) regenerates all `osm-`
and `awv-` zones from OpenStreetMap and the AWV list, so hand edits to those zones are lost on a
rebuild. Zones with a `man-` id are carried over. For a lasting fix to an `osm-` zone, also correct
it in OpenStreetMap.

Phones pick up the edited list with the next app version (the built-in list is merged once per
version), so bump `versionCode` when you ship a changed list.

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

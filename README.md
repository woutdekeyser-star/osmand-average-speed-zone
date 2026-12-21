# Average speed zone

An Android companion app for [OsmAnd](https://osmand.net) that helps you keep your average speed legal in
average speed zones (section control).

While OsmAnd keeps navigating as usual, the app shows one arrow in OsmAnd, on the phone and on
Android Auto, comparing your average speed since the start camera with the zone's limit:

- **red, pointing down**: your average is above the limit, by the number of km/h written inside
- **green, pointing up**: your average is at or below the limit, by the number of km/h written inside

Below 1 km/h the number has one decimal (for example `0,9`). Colour and direction always come from
the same comparison, so they change together.

Zones are a user-editable list of start point, end point and maximum speed.

## How it works

The app talks to OsmAnd through OsmAnd's official [AIDL API](https://www.osmand.net/docs/technical/osmand-api-sdk/),
which lets another app add widgets and map points to OsmAnd. The app reads GPS itself, so it works with
the free OsmAnd, OsmAnd+ and the F-Droid build.

## Project layout

| Module | What it is | Status |
| --- | --- | --- |
| `zone-engine` | Pure Kotlin: zone tracking, display texts, CSV zone lists, parsing shared locations | Unit-tested |
| `app` | Android app: GPS foreground service, OsmAnd widget and map points, zone list editor | Builds in CI |
| `tools/zone-editor` | Local web page to edit the built-in zone list | Unit-tested |
| `community` | Check of zone reports sent as GitHub issues | Unit-tested |

## Building and testing

The engine needs only JDK 17 or newer:

```sh
./gradlew :zone-engine:test
```

The `app` module is included when an Android SDK is configured (Android Studio writes `sdk.dir` to
`local.properties`; GitHub Actions sets `ANDROID_HOME`). Open the project in Android Studio and run
the `app` configuration on a phone with OsmAnd installed, or build an APK:

```sh
./gradlew :app:assembleDebug
```

Every push and pull request is built by GitHub Actions. Each run has two artifacts:

- `average-speed-zone-release-apk`: the APK to install and share, signed with the private release key.
- `average-speed-zone-debug-apk`: signed with the public debug key in the repository, for testing only.
  Anyone can sign an APK with that key, so don't hand debug builds to other people.

The two are signed differently, so Android won't install one over the other: switching between them
needs an uninstall (export your zones first).

### Release signing

The release key lives only in the repository's Actions secrets, never in the code:

| Secret | Contents |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | the keystore file (`.jks`), base64-encoded on one line |
| `RELEASE_KEYSTORE_PASSWORD` | keystore password |
| `RELEASE_KEY_ALIAS` | key alias |
| `RELEASE_KEY_PASSWORD` | key password |

Without them, CI only builds the debug APK. Keep an offline backup of the keystore and passwords:
if the key is lost, installed copies can't be updated any more, only uninstalled and reinstalled.

## Using the app

1. Install OsmAnd (free, OsmAnd+ or the F-Droid build) and this app.
2. The known zones are already in the list. **Manage zones** has **Add or change a
   zone**, **Built-in** (gets the newest built-in list from GitHub), **Import** and **Export** (CSV,
   see below). You can also, in OsmAnd, long-press the start camera, tap **Share** and pick *Add to
   average speed zones*, then do the same for the end camera.
3. Tap **Start monitoring** and allow location access.
4. In OsmAnd, open **Menu, Plugins** and switch on **Average speed zone**. OsmAnd lists every app that
   uses its API there, switched off until you allow it, and ignores the app's widgets until then.
5. In OsmAnd, open **Menu, Configure screen, Left panel**, tap **Add widget** and add
   *Average speed zone, Zone arrow*: the arrow as its icon, the deviation as its number and
   "km/h over" or "km/h under" below it. The zone cameras appear on the map as S and E points.
   (Older versions had six widgets; they are removed automatically.) Once OsmAnd has accepted the
   widget, the app stops showing these instructions.
6. Navigate in OsmAnd as usual. The arrow appears only inside a zone and hides outside it. The
   app's notification shows the same and has a Stop button.

The main screen only shows a message when there is something to do, for example when monitoring is
off or OsmAnd still has to be set up. The question mark at the top right opens **About**: the app's
version, the zone list and its nightly download, the OsmAnd connection and the sources.

### Zone map

**Show map** on the main screen opens all zones on an OpenStreetMap map (osmdroid): drag to move,
pinch or use the + and − buttons to zoom. Section zones are lines from start to end camera, village
zones a ring through their cameras. Orange dashed lines are estimates, grey ones are switched off.
Tap a zone to open its edit zone screen. That screen also has a **Show map** button, which opens
the map zoomed in on that zone. The map is view only: zones are added and changed on the edit zone
screen.

The map downloads tiles from openstreetmap.org only once it is opened, and keeps them in the app's
cache, so areas seen before show without mobile data.

### Adding and changing zones: the edit zone screen

Tap a zone in the list (or on the map) to open its edit zone screen, or use **Manage zones, Add or
change a zone**, which offers two buttons: a new zone (typed in or from photos taken at each
camera), or something changed in a zone near you.

On the edit zone screen, **Save** keeps the zone or the change in your own list only; nothing is
sent. **Send by email** also reports it to the moderator, who checks it before it goes in the
built-in list for everyone.

- **Photos.** On the report screen, take photos of each camera and of the speed sign. They are
  taken with the phone's camera from inside the app (not picked from the gallery), so the app knows
  where and when: it prints position, accuracy and time on the photo, keeps only position and time
  in the file's metadata, and shows how far the photo was taken from the camera. A photo taken at an
  empty camera line fills it in, so you can also report a zone on foot. Photos are saved in the
  gallery under *Pictures/Average speed zone*.
- **A change.** Open a built-in zone (or use *Something changed in a zone near me*) and tap what
  changed: speed limit, a camera in another place, cameras gone, or, for estimated zones, the
  estimate is right. Then save it, send it, or both.
- **Sending** opens the email app with the report written out (zone, camera map links, what the
  app recorded) and the photos attached, to the moderator's address (`ZoneReports.REPORT_EMAIL`).
  The email ends with the prefilled GitHub issue link, so the moderator can also
  handle it there. People with a GitHub account can choose GitHub instead and attach the photos
  there themselves.

### Android Auto

OsmAnd's Android Auto screen shows no panel widgets from any plugin, only its own speedometer
and alerts. It does draw map layers, so inside a zone the app also puts the arrow on the map at
your position, as a marker. That marker shows on the phone and on the car screen.

### Arrow pop-up (phone only)

Optionally, a large arrow can float over OsmAnd on the phone, with the same colour, direction and
number. Drag it where you want it. It needs Android's *Display over other apps* permission: tap
**Allow the arrow pop-up over OsmAnd** in the app. The button disappears once it is allowed.

### Village zones (three or more cameras)

Some zones cover every road into a village centre. Add the extra cameras on the edit zone screen (one
`lat, lon` per line) or share them from OsmAnd as *Extra camera*. The average then counts from the
camera you enter by to whichever other camera you leave by; leaving by the same camera gives no
result.

### Built-in zones

The app comes with a list of known zones (`app/src/main/assets/builtin-zones.csv`), added to the
zone list on first start and refreshed with each app update. Your own zones are never touched; a
built-in zone you delete stays deleted, one you edit stays as you saved it, and switching one off is
remembered.

Every night around three, or as soon after that as the phone is awake and online, the app downloads
the newest list from `main` in this repository, so new zones arrive without an app update. It also
does this the first time you open a newly installed or updated app. You can switch the nightly
download off on the **About** screen. The **Built-in** button under Manage zones shows the latest
download time and downloads by hand: *Update* keeps your edits and deletions; *Update and restore*
brings those zones back too.

The list started from **OpenStreetMap** enforcement relations (ids `osm-`) and the list of the
**Agentschap Wegen en Verkeer** (ids `awv-`). Zones added by hand have ids starting with `man-`.
Zones whose name ends in "- estimate" (ids `man-est-`) have one known camera; the other is put at
the listed section length along the road and is not confirmed. The import scripts are no longer in
the repository; they are in its history, last in commit `1d1caa9` under `tools/zones/`.

To add, fix or remove built-in zones, run the local zone editor:
`python3 tools/zone-editor/zone_editor.py` (map view, OSM cameras, see
[tools/zone-editor/README.md](tools/zone-editor/README.md)).

Camera positions and limits: © OpenStreetMap contributors, [ODbL](https://www.openstreetmap.org/copyright).
Check a zone before relying on it: limits change, and new zones open every year.

### CSV format

```csv
name,start_lat,start_lon,end_lat,end_lon,maxspeed,length_m,enabled,id,bidirectional
E40 Aalter,51.0812,3.4401,51.0905,3.4702,120,,true,,false
```

Only the first six columns are required. Set `bidirectional` to `true` for a zone enforced in both
directions with the cameras at the same places; it then also counts from the end point to the start point. Semicolon-separated files with decimal commas, as Belgian
and Dutch spreadsheets save them, are also read.

## How the zone engine decides

- A zone starts when your track crosses the line through the start camera, square to the start-end
  direction, while heading towards the end camera (within 40 m of the camera). Driving the other way never
  starts a zone.
- It completes when you cross the matching line through the end camera. Crossing times are interpolated
  between GPS fixes, so 1 Hz GPS at motorway speed is enough.
- It ends early if you leave the road (too far sideways), turn back, or stay far longer than the legal
  driving time.
- **Average** is GPS distance driven divided by time since the start camera. At the end, if the zone's
  official length is known, the final average uses that length, as the enforcement system does.

Measurement tolerances used by the authorities are deliberately not applied: the app stays conservative.

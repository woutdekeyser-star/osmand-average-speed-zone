# OsmAnd Trajectory Control

An Android companion app for [OsmAnd](https://osmand.net) that helps you keep your average speed legal in
average-speed zones (trajectcontroles / section control).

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
| `zone-engine` | Pure Kotlin: zone tracking, widget texts, CSV zone lists, parsing shared locations, GPX replay | Unit-tested |
| `app` | Android app: GPS foreground service, OsmAnd widgets and map points, zone list editor | Builds in CI, not yet road-tested |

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

- `trajectcontrole-release-apk`: the APK to install and share, signed with the private release key.
- `trajectcontrole-debug-apk`: signed with the public debug key in the repository, for testing only.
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
2. Add zones: tap **Add zone** and type the start and end camera coordinates and the limit, or in
   OsmAnd long-press the start camera, tap **Share** and pick *Add to trajectcontrole*, then do the
   same for the end camera. **Import** reads a CSV file (see below).
   **Community zones** downloads the shared list of zones checked by a moderator, and can submit
   one of your zones for review (see [community/README.md](community/README.md)).
3. Tap **Start monitoring** and allow location access.
4. In OsmAnd, open **Menu, Plugins** and switch on **Trajectcontrole**. OsmAnd lists every app that
   uses its API there, switched off until you allow it, and ignores the app's widgets until then.
5. In OsmAnd, open **Menu, Configure screen, Left panel**, tap **Add widget** and add
   *Trajectcontrole, Zone arrow*: the arrow as its icon, the deviation as its number and
   "km/h over" or "km/h under" below it. The zone cameras appear on the map as S and E points.
   (Older versions had six widgets; they are removed automatically.)
6. Navigate in OsmAnd as usual. The arrow appears only inside a zone and hides outside it. The
   app's notification shows the same and has a Stop button.

### Zone map

**Show map** on the main screen opens all zones on an OpenStreetMap map (osmdroid): drag to move,
pinch or use the + and − buttons to zoom. Section zones are lines from start to end camera, village
zones a ring through their cameras. Orange dashed lines are estimates, grey ones are switched off.
Tap a zone to open its details. The details of a zone also have a **Show map** button, which opens
the map zoomed in on that zone. The map is view only: zones are added and changed in the details.

The map downloads tiles from openstreetmap.org only once it is opened, and keeps them in the app's
cache, so areas seen before show without mobile data.

### Reporting zones

**Report a new zone or a change** sends what you found to the community list (see
[community/README.md](community/README.md)); a moderator checks it before anyone gets it.

- **While driving, one tap per camera.** Tap **Camera here** as you pass the first camera, and
  again at the last one; a beep confirms each tap. The button is in the app's notification while
  monitoring runs. For a button on OsmAnd's map, add the widget *Trajectcontrole, Report camera*
  (Configure screen, Left panel, Add widget). The app saves both positions and the road driven in
  between; the report waits in the app until you're parked.
- **Photos.** On the report screen, take photos of each camera and of the speed sign. They are
  taken with the phone's camera from inside the app (not picked from the gallery), so the app knows
  where and when: it prints position, accuracy and time on the photo, keeps only position and time
  in the file's metadata, and shows how far the photo was taken from the camera. A photo taken at an
  empty camera line fills it in, so you can also report a zone on foot. Photos are saved in the
  gallery under *Pictures/Trajectcontrole*.
- **A change.** Long-press a zone (or use *Something changed in a zone near me*): speed limit
  changed, a camera in another place, cameras gone, or, for estimated zones, the estimate is right.
- **Sending** opens the email app with the report written out (zone, camera map links, what the
  app recorded) and the photos attached, to the moderator's address (`ZoneReports.REPORT_EMAIL`).
  The email ends with the prefilled GitHub issue link, so the moderator can put it through the
  community registry. People with a GitHub account can choose GitHub instead and attach the photos
  there themselves.

### Android Auto

OsmAnd's Android Auto screen shows no panel widgets from any plugin, only its own speedometer
and alerts. It does draw map layers, so inside a zone the app also puts the arrow on the map at
your position, as a marker. That marker shows on the phone and on the car screen.

### Arrow pop-up (phone only)

Optionally, a large arrow can float over OsmAnd on the phone, with the same colour, direction and
number. Drag it where you want it. It needs Android's *Display over other apps* permission: tap
**Allow the arrow pop-up over OsmAnd** in the app.

### Village zones (three or more cameras)

Some zones cover every road into a village centre. Add the extra cameras in the zone editor (one
`lat, lon` per line) or share them from OsmAnd as *Extra camera*. The average then counts from the
camera you enter by to whichever other camera you leave by; leaving by the same camera gives no
result.

### Built-in zones for Flanders

The app comes with 143 known trajectcontroles in Flanders, added to the zone list on first start
and refreshed with each app update. Your own zones are never touched; a built-in zone you delete
stays deleted, one you edit stays as you saved it, and switching one off is remembered. The
**Built-in** button brings back the ones you deleted or edited.

Where the list comes from (`tools/zones/`, rebuilt by hand with the *Rebuild built-in zones*
GitHub Actions workflow):

- **OpenStreetMap** relations `type=enforcement` + `enforcement=average_speed` give both camera
  positions and the limit (106 zones, 6 of them village zones with three or more cameras).
- The **Agentschap Wegen en Verkeer** list ([wegenenverkeer.be/trajectcontroles](https://wegenenverkeer.be/controles/snelheidscontroles/trajectcontroles))
  has 218 zones on motorways and regional roads, but only one camera, the road number, the direction
  and the official length per zone. For 37 zones OSM lacks, the second camera is found by following
  the road in OSM for that length and checking there is a speed or number-plate camera mapped
  there; the limit is the one OSM has on that road. The rest of the AWV list is in
  `tools/zones/awv-missing-in-osm.csv`: mapping those in OSM is the way to get them in the app.
- Zones run by municipal police and not mapped in OSM are not in the list.

On top of those, 149 **estimated** zones (name ending in "- estimate", ids `man-est-`) cover AWV
entries and zones listed on flitspalen.be that OSM cannot place yet: one camera is the listed
position, the other is put at the listed section length along the road. They are not confirmed;
`tools/zones/estimate-report.csv` gives a confidence per zone.

To add, fix or remove built-in zones by hand, run the local zone editor:
`python3 tools/zone-editor/zone_editor.py` (map view, OSM cameras, see
[tools/zone-editor/README.md](tools/zone-editor/README.md)). Hand-added zones get a `man-` id and
survive a rebuild; edits to `osm-`/`awv-` zones are replaced by the next rebuild.

Camera positions and limits: © OpenStreetMap contributors, [ODbL](https://www.openstreetmap.org/copyright).
Check a zone before relying on it: limits change, and new zones open every year.

### Trying it without driving

Long-press a zone in the app's list and pick **Start to end** (or **End to start** for a
bidirectional zone, or an entry and exit camera for a village zone). The app then replays a made-up drive along the straight line through that
zone: 15% over the limit for the first part, 15% under after that, so the arrow turns from
red and down to green and up. Real GPS is ignored meanwhile. For OsmAnd's map to follow the simulated drive, give
Trajectcontrole the **System** permission in OsmAnd's **Menu, Plugins** screen; without it only the
arrow changes.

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
- **Target speed** is the highest speed you can hold for the rest of the zone so your average lands
  exactly on the limit. By default it is never shown above the limit itself.
- **Advice** compares your current speed with the target: speed up, hold (within 2 km/h), or slow down.

Measurement tolerances used by the authorities are deliberately not applied: the app stays conservative.

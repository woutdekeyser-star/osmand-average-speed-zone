# OsmAnd Trajectory Control

An Android companion app for [OsmAnd](https://osmand.net) that helps you keep your average speed legal in
average-speed zones (trajectcontroles / section control).

While OsmAnd keeps navigating as usual, the app shows in OsmAnd's own map screen:

- the speed limit of the zone you are in
- your current speed
- your average speed since the start camera
- an arrow telling you whether you can speed up or should slow down
- how far your average is above or below the limit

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
5. In OsmAnd, open **Menu, Configure screen**, pick a panel (for example **Right panel**), tap **Add widget** and add the five *Trajectcontrole* widgets:
   zone limit, current speed, zone average, speed advice and deviation. The zone cameras appear on
   the map as S and E points.
   If you'd rather give up less screen space, add only *Zone summary (all in one)*: average / limit,
   with the advice arrow, the speed to hold and the deviation in its small line.
6. Navigate in OsmAnd as usual. The widgets appear only inside a zone and hide outside it. The
   app's notification shows the same numbers and has a Stop button.

### Arrow pop-up

While you are inside a zone, a large arrow floats over OsmAnd: red and pointing up when your zone
average is above the limit, green and pointing down when it is below, with the difference in km/h
inside (one decimal below 2 km/h). Drag it where you want it. It needs Android's *Display over other
apps* permission: tap **Allow the arrow pop-up over OsmAnd** in the app. The OsmAnd widgets remain
available but are optional.

### Village zones (three or more cameras)

Some zones cover every road into a village centre. Add the extra cameras in the zone editor (one
`lat, lon` per line) or share them from OsmAnd as *Extra camera*. The average then counts from the
camera you enter by to whichever other camera you leave by; leaving by the same camera gives no
result.

### Trying it without driving

Long-press a zone in the app's list and pick **Start to end** (or **End to start** for a
bidirectional zone, or an entry and exit camera for a village zone). The app then replays a made-up drive along the straight line through that
zone: 15% over the limit for the first part, 15% under after that, so the widgets show every advice
state. Real GPS is ignored meanwhile. For OsmAnd's map to follow the simulated drive, give
Trajectcontrole the **System** permission in OsmAnd's **Menu, Plugins** screen; without it only the
widgets change.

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

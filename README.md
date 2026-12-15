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
| `zone-engine` | Pure Kotlin zone logic: entering and leaving zones, average, target speed, advice; GPX replay | Done, unit-tested |
| `app` | Android app: GPS service, OsmAnd widgets, zone list editor | Next |

## Building and testing

Requires JDK 17 or newer. Android Studio is only needed once the `app` module exists.

```sh
./gradlew :zone-engine:test
```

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

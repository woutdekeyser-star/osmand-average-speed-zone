# Trajectcontrole for iPhone

The iPhone version of the app: the same zone engine (ported to Swift, with the same tests), the
same zone list and built-in zones, the same edit zone screen with photos and email reports, the
same map, and backups in the same CSV format, so a backup made on Android restores on an iPhone.

## What is different from Android

OsmAnd for iPhone has no API for other apps ([OsmAnd docs](https://www.osmand.net/docs/technical/osmand-api-sdk/):
the API is Android only). So the iPhone app can't put a widget or a marker inside OsmAnd. Instead
the arrow shows:

| Where | How |
| --- | --- |
| Above OsmAnd, at the top of the screen | Dynamic Island (iPhone 14 Pro and newer). Press and hold it for the big arrow and the **Camera here** button. |
| Floating over OsmAnd | **Floating arrow over OsmAnd** switch on the main screen: a picture-in-picture window with the arrow. Drag it anywhere, or push it against the side to tuck it away. |
| Lock Screen | Live Activity with the arrow, the zone, average and limit, and **Camera here**. |
| In the car | CarPlay shows Live Activities on its dashboard from iOS 26. |

| Android | iPhone |
| --- | --- |
| Widget and map marker in OsmAnd, Android Auto | Live Activity (Dynamic Island, Lock Screen, CarPlay dashboard) |
| Arrow pop-up over OsmAnd | Floating picture-in-picture arrow |
| Notification with Camera here | Camera here in the Live Activity and on the main screen |
| Share a point from OsmAnd to the app | In OsmAnd: long-press, Share, Copy. In the app: Manage zones, Add or change a zone, Paste |
| Photos in Pictures/Trajectcontrole | Photos in the photo library |

GPS keeps running while OsmAnd is on screen (the blue pill in the status bar shows that the app
is using your location). Location access "While Using the App" is enough.

## Installing with a free Apple ID (Sideloadly)

The app is not in the App Store. GitHub builds an unsigned `.ipa` file, and you sign it with your
own Apple ID when you install it. With a free Apple ID the app works for 7 days; then it has to be
signed again (Sideloadly can do that automatically). Re-signing or installing a new version over
the old one with the same Apple ID keeps your zones; to be safe, make a backup first (Manage zones,
Create backup).

Once, on the computer (Windows or Mac):

1. Install Sideloadly from [sideloadly.io](https://sideloadly.io). On Windows, also install iTunes
   and iCloud from Apple's website (the versions from apple.com, **not** the Microsoft Store ones;
   uninstall those first). Links are on the Sideloadly page.

Every new version:

1. On GitHub, open **Actions**, the newest green **iOS** run, and download
   **trajectcontrole-ios-unsigned-ipa** under Artifacts. Unzip it: you get
   `Trajectcontrole-unsigned.ipa`.
2. Connect the iPhone with a cable, unlock it and tap **Trust** if it asks.
3. Open Sideloadly, drag the `.ipa` file into it, type your Apple ID email address and click
   **Start**. Sideloadly asks for your Apple ID password (and the code Apple sends, if you use
   two-factor authentication). It signs the app with your Apple ID and installs it.

The first time, on the iPhone:

1. **Settings, Privacy & Security, Developer Mode**: switch it on and restart the iPhone when
   asked.
2. **Settings, General, VPN & Device Management**: tap your Apple ID under Developer App and tap
   **Trust**.
3. Open Trajectcontrole, tap **Start monitoring** and allow location access. Allow Live
   Activities if iOS asks.

Every 7 days: connect the iPhone and click **Start** in Sideloadly again with the same file, or
switch on Sideloadly's automatic refresh (its daemon re-signs the app over Wi-Fi before it
expires).

## Building on a Mac

```sh
brew install xcodegen
cd ios
xcodegen generate
open Trajectcontrole.xcodeproj
```

Select your Apple ID as the team for both targets (app and widget), connect the iPhone and run.

The zone engine is a Swift package in `ZoneEngine/`; its tests run on Linux too:
`cd ios/ZoneEngine && swift test`. The app reads the built-in zone list straight from
`app/src/main/assets/builtin-zones.csv`, the same file the Android app ships.

## Layout

| Folder | What it is |
| --- | --- |
| `ZoneEngine/` | Zone tracking, display texts, CSV, built-in merge, shared locations, reports: Swift port of `zone-engine` |
| `App/Sources/` | SwiftUI app: main screen, Manage zones, edit zone screen, map, GPS tracker, Live Activity and picture-in-picture |
| `Widget/` | The Live Activity (Lock Screen, Dynamic Island, CarPlay) |
| `Shared/` | Code in both the app and the widget: the arrow, the Live Activity data, the Camera here button |
| `project.yml` | XcodeGen project description |

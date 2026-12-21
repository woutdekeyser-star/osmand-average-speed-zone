# Zone submissions

Reports about average speed zones: a new zone, a correction, or a zone whose cameras are gone.

## How a zone gets in the app

1. Someone sends a report from the app, by email or as a GitHub issue, or uses
   **New issue → Submit or correct a zone** here. An issue needs a free GitHub account.
2. For an issue, the **Check zone submission** action comments with errors to fix, map links for
   every camera, how many photos are attached, and a warning when a zone in the app has a camera
   within 150 m (possible duplicate). Editing the issue re-runs the check.
3. A moderator reviews it and adds, changes or removes the zone with the
   [zone editor](../tools/zone-editor/README.md), then closes the issue.
4. Phones get the new list with the nightly download, or with **Manage zones, Built-in**.

## Reports from the app

By default the app sends a report by email (address in `ZoneReports.REPORT_EMAIL`), with the photos
attached. The email ends with a link to the same report as a prefilled issue, for the moderator who
wants the check or wants to keep track of it on GitHub.

The app fills in the form, including **App evidence**: for every photo taken in the app, where and
when it was taken and how far from the camera it shows (⚠️ when more than 150 m). The reporter
attaches the photos in the **Photos** box; each photo also shows its position and time printed along
the bottom, since GitHub strips the files' metadata.

## One-time setup

The repository needs the label `zone-submission` (Issues → Labels): the form sets it, and the check
only runs on issues that have it.

## Tests

`python3 -m unittest discover -s community/tests`

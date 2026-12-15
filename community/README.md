# Community zone list

`zones.json` is the shared list of trajectcontrole zones. The app downloads it from
`https://raw.githubusercontent.com/<owner>/<repo>/main/community/zones.json`
(only works once the repository is public).

## How a zone gets in

1. Someone submits a zone, from the app (it opens a prefilled issue) or with
   **New issue → Submit or correct a zone**. A free GitHub account is needed for this.
2. The **Check zone submission** action validates it and comments: errors to fix, map links
   for every camera, and a warning when a published zone has a camera within 150 m (possible duplicate).
   Editing the issue re-runs the check.
3. A moderator reviews it. To publish, add the label **`approved`**. The **Publish approved zone**
   action adds the zone to `zones.json`, commits, comments and closes the issue.
   To reject, close the issue with a comment.

Only people with triage or write access to the repository can add labels, so only moderators can publish.
Give a trusted helper the *Triage* role to let them moderate too.

To correct a published zone, submit the form with its **Zone id** filled in; approval replaces it.
The same works for the zones built into the app (ids starting with `osm-`, `awv-` or `man-`, checked
against `app/src/main/assets/builtin-zones.csv`): the approved version goes into `zones.json` under
the built-in id, and the app keeps it over the shipped version.

A report with **Report type** `zone removed` and a zone id (published or built-in) asks to delete a
zone whose cameras are gone. Approval moves it to the `removed` list in `zones.json`; the app deletes
it at the next download. You can also delete a zone from `zones.json` in a normal commit.

### Reports from the app

By default the app sends a report by email (address in `ZoneReports.REPORT_EMAIL`), with the photos
attached. The email ends with a prefilled issue link: open it, attach the photos, tap Create and add
`approved` to publish. Reporters with a GitHub account can open the issue themselves instead.

The app fills in the form, including **App evidence**: for every photo taken in the app, where and
when it was taken and how far from the camera it shows (⚠️ when more than 150 m), and for a zone
recorded with the one-tap button, the length and a simplified track of the road driven between the
cameras. The reporter attaches the photos in the **Photos** box; each photo also shows its position
and time printed along the bottom, since GitHub strips the files' metadata. The check comment says
how many photos the app recorded and how many are attached.

## One-time setup

Create two labels in the repository (Issues → Labels): `zone-submission` and `approved`.
Under Settings → Actions → General, set *Workflow permissions* to **Read and write**.

## Format

```json
{
  "format": 1,
  "updated": "2026-12-09T20:00:00Z",
  "zones": [
    {
      "id": "c-n9-aalter-maria-aalter",
      "name": "N9 Aalter - Maria-Aalter",
      "maxspeed": 70,
      "bidirectional": true,
      "cameras": [{"lat": 51.07312, "lon": 3.44201}, {"lat": 51.0899, "lon": 3.39876}],
      "length_m": 2400,
      "source": "issue #3",
      "submitted_by": "github-login",
      "approved": "2026-12-09"
    }
  ],
  "removed": [
    {"id": "osm-123", "name": "N8 Veurne", "source": "issue #12", "approved": "2026-12-15"}
  ]
}
```

Fields match the app's zone model. Two cameras: a section zone from the first to the second
(both ways when `bidirectional`). Three or more: an area zone, entered and left at any camera.
`length_m` is optional and only for two-camera zones. `source`, `submitted_by` and `approved`
are informational. Ids are stable and start with `c-` (the app's built-in zones use `osm-` and `awv-`): the app uses them to update zones it already has.

## Tests

`python3 -m unittest discover -s community/tests` and `python3 community/registry.py lint`.

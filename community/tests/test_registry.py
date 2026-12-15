import json
import os
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import registry  # noqa: E402

BODY = """### Zone id

_No response_

### Name

N9 Aalter - Maria-Aalter

### Speed limit (km/h)

70

### Cameras

```text
51.07312, 3.44201
51.08990, 3.39876
```

### Both directions

yes

### Official length (metres)

_No response_

### Source or notes

I drove it
"""

AREA = BODY.replace("51.08990, 3.39876", "51.08990, 3.39876\n51.0801 3.4302\n51,0755;3,4101").replace("yes", "_No response_")


class RegistryTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.file = Path(self.dir) / "zones.json"
        self.file.write_text(json.dumps({"format": 1, "updated": "", "zones": []}))
        registry.ZONES_FILE = self.file

    def tearDown(self):
        shutil.rmtree(self.dir)

    def test_parse_section_zone(self):
        z = registry.zone_from_fields(registry.parse_issue_body(BODY), registry.load())
        self.assertEqual(z["id"], "c-n9-aalter-maria-aalter")
        self.assertEqual(z["maxspeed"], 70)
        self.assertTrue(z["bidirectional"])
        self.assertEqual(z["cameras"][0], {"lat": 51.07312, "lon": 3.44201})
        self.assertNotIn("length_m", z)

    def test_parse_area_zone_mixed_separators(self):
        z = registry.zone_from_fields(registry.parse_issue_body(AREA), registry.load())
        self.assertEqual(len(z["cameras"]), 4)
        self.assertEqual(z["cameras"][3], {"lat": 51.0755, "lon": 3.4101})
        self.assertFalse(z["bidirectional"])

    def test_rejects_bad_input(self):
        reg = registry.load()
        for body in (
            BODY.replace("70", "300"),
            BODY.replace("51.08990, 3.39876", ""),
            BODY.replace("51.08990, 3.39876", "51.07313, 3.44202"),
            BODY.replace("51.08990, 3.39876", "abc, 3.3"),
            BODY.replace("_No response_\n\n### Name", "unknown-id\n\n### Name", 1),
            BODY.replace("_No response_\n\n### Source", "1200\n\n### Source").replace("51.08990, 3.39876", "51.08990, 3.39876\n51.0801, 3.4302"),
        ):
            with self.assertRaises(registry.Invalid):
                registry.zone_from_fields(registry.parse_issue_body(body), reg)

    def test_apply_then_correct(self):
        os.environ.update(ISSUE_BODY=BODY, ISSUE_NUMBER="3", SUBMITTER="someone")
        registry.cmd_apply()
        zones = registry.load()["zones"]
        self.assertEqual(len(zones), 1)
        self.assertEqual(zones[0]["submitted_by"], "someone")
        # A second, different zone with the same name gets its own id.
        os.environ["ISSUE_BODY"] = AREA
        registry.cmd_apply()
        self.assertEqual([z["id"] for z in registry.load()["zones"]], ["c-n9-aalter-maria-aalter", "c-n9-aalter-maria-aalter-2"])
        # A correction by id replaces in place.
        os.environ["ISSUE_BODY"] = BODY.replace("_No response_\n\n### Name", "c-n9-aalter-maria-aalter\n\n### Name", 1).replace("70", "50")
        registry.cmd_apply()
        zones = registry.load()["zones"]
        self.assertEqual(len(zones), 2)
        self.assertEqual(zones[0]["maxspeed"], 50)
        registry.cmd_lint()

    def test_check_warns_about_nearby_zone(self):
        os.environ.update(ISSUE_BODY=BODY)
        registry.cmd_apply()
        out = Path(self.dir) / "out"
        with open(out, "w") as f:
            old, sys.stdout = sys.stdout, f
            try:
                self.assertEqual(registry.cmd_check(), 0)
            finally:
                sys.stdout = old
        self.assertIn("possibly a duplicate", out.read_text())

    def run_check(self):
        out = Path(self.dir) / "out"
        with open(out, "w") as f:
            old, sys.stdout = sys.stdout, f
            try:
                code = registry.cmd_check()
            finally:
                sys.stdout = old
        return code, out.read_text()

    def use_builtin(self, rows):
        csv_file = Path(self.dir) / "builtin.csv"
        csv_file.write_text("name,start_lat,start_lon,end_lat,end_lon,maxspeed,length_m,enabled,id,bidirectional,extra_cameras\n" + rows)
        old = registry.BUILTIN_CSV
        registry.BUILTIN_CSV = csv_file
        self.addCleanup(setattr, registry, "BUILTIN_CSV", old)

    def test_app_report_corrects_builtin_zone(self):
        self.use_builtin("N9 (estimate),51.07,3.44,51.09,3.40,70,,true,man-est-n9,false,\n")
        body = (
            "### Report type\n\ncorrection\n\n"
            + BODY.replace("_No response_\n\n### Name", "man-est-n9\n\n### Name", 1)
            + "\n### App evidence\n\n```text\nSent from the Trajectcontrole app 0.3.9\n"
            "Photo TC_1_camera1.jpg: camera 1, taken 2026-12-15 13:20:00 UTC at 51.073200, 3.442100 (±5 m), 12 m from camera 1\n```\n"
            "\n### Photos\n\n![TC_1_camera1](https://github.com/user-attachments/assets/abc)\n"
        )
        f = registry.parse_issue_body(body)
        self.assertEqual(registry.report_kind(f), "correction")
        os.environ.update(ISSUE_BODY=body)
        code, text = self.run_check()
        self.assertEqual(code, 0, text)
        self.assertIn("Corrects `man-est-n9` (N9 (estimate))", text)
        self.assertIn("recorded 1 photo(s); 1 attached", text)
        registry.cmd_apply()
        self.assertEqual(registry.load()["zones"][0]["id"], "man-est-n9")
        registry.cmd_lint()

    def test_unknown_builtin_id_is_rejected(self):
        self.use_builtin("")
        body = BODY.replace("_No response_\n\n### Name", "osm-404\n\n### Name", 1)
        with self.assertRaises(registry.Invalid):
            registry.zone_from_fields(registry.parse_issue_body(body), registry.load())

    def test_removal_of_builtin_and_community_zone(self):
        self.use_builtin("Gone,51.0,3.0,51.01,3.0,50,,true,osm-77,false,\n")
        os.environ.update(ISSUE_BODY=BODY, ISSUE_NUMBER="3")
        registry.cmd_apply()
        for zone_id in ("osm-77", "c-n9-aalter-maria-aalter"):
            body = "### Report type\n\nzone removed\n\n" + BODY.replace("_No response_\n\n### Name", zone_id + "\n\n### Name", 1)
            os.environ.update(ISSUE_BODY=body, ISSUE_NUMBER="5")
            code, text = self.run_check()
            self.assertEqual(code, 0, text)
            self.assertIn("Request to remove", text)
            self.assertIn("No photos attached", text)
            registry.cmd_apply()
        reg = registry.load()
        self.assertEqual(reg["zones"], [])
        self.assertEqual([r["id"] for r in reg["removed"]], ["c-n9-aalter-maria-aalter", "osm-77"])
        registry.cmd_lint()
        # Publishing it again takes it off the removed list.
        os.environ.update(ISSUE_BODY=BODY.replace("_No response_\n\n### Name", "osm-77\n\n### Name", 1))
        registry.cmd_apply()
        self.assertEqual([r["id"] for r in registry.load()["removed"]], ["c-n9-aalter-maria-aalter"])
        registry.cmd_lint()

    def test_removal_needs_a_known_id(self):
        self.use_builtin("")
        os.environ.update(ISSUE_BODY="### Report type\n\nzone removed\n\n" + BODY)
        code, text = self.run_check()
        self.assertEqual(code, 1)
        self.assertIn("needs the id", text)


if __name__ == "__main__":
    unittest.main()

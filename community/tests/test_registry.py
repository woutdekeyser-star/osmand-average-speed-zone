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


if __name__ == "__main__":
    unittest.main()

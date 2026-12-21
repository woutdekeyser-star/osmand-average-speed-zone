import contextlib
import io
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import check_submission as cs  # noqa: E402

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


HEADER = "name,start_lat,start_lon,end_lat,end_lon,maxspeed,length_m,enabled,id,bidirectional,extra_cameras,estimate\n"
ESTIMATE = "N9 - estimate,51.07,3.44,51.09,3.40,70,,true,man-est-n9,false,,true\n"


def with_id(body, zone_id):
    return body.replace("_No response_\n\n### Name", zone_id + "\n\n### Name", 1)


class CheckSubmissionTest(unittest.TestCase):
    def use_builtin(self, rows):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        csv_file = Path(folder.name) / "builtin.csv"
        csv_file.write_text(HEADER + rows, encoding="utf-8")
        self.addCleanup(setattr, cs, "BUILTIN_CSV", cs.BUILTIN_CSV)
        cs.BUILTIN_CSV = csv_file

    def setUp(self):
        self.use_builtin("")

    def parse(self, body):
        return cs.zone_from_fields(cs.parse_issue_body(body), cs.builtin_zones())

    def run_check(self, body):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = cs.check(body)
        return code, out.getvalue()

    def test_parse_section_zone(self):
        z = self.parse(BODY)
        self.assertEqual(z["id"], "")
        self.assertEqual(z["maxspeed"], 70)
        self.assertTrue(z["bidirectional"])
        self.assertEqual(z["cameras"][0], {"lat": 51.07312, "lon": 3.44201})
        self.assertNotIn("length_m", z)

    def test_parse_area_zone_mixed_separators(self):
        z = self.parse(AREA)
        self.assertEqual(len(z["cameras"]), 4)
        self.assertEqual(z["cameras"][3], {"lat": 51.0755, "lon": 3.4101})
        self.assertFalse(z["bidirectional"])

    def test_rejects_bad_input(self):
        for body in (
            BODY.replace("70", "300"),
            BODY.replace("51.08990, 3.39876", ""),
            BODY.replace("51.08990, 3.39876", "51.07313, 3.44202"),
            BODY.replace("51.08990, 3.39876", "abc, 3.3"),
            with_id(BODY, "osm-404"),
            BODY.replace("_No response_\n\n### Source", "1200\n\n### Source").replace("51.08990, 3.39876", "51.08990, 3.39876\n51.0801, 3.4302"),
        ):
            with self.assertRaises(cs.Invalid):
                self.parse(body)
            self.assertEqual(self.run_check(body)[0], 1)

    def test_warns_about_nearby_zone_in_the_app(self):
        self.assertNotIn("possibly a duplicate", self.run_check(BODY)[1])
        # The only camera close by is an extra camera of a village zone.
        self.use_builtin("Village,51.0,3.0,51.01,3.0,50,,true,man-v,false,51.0050 3.0100|51.07313 3.44202,false\n")
        code, text = self.run_check(BODY)
        self.assertEqual(code, 0)
        self.assertIn("possibly a duplicate:\n- `man-v` Village", text)

    def test_app_report_corrects_zone(self):
        self.use_builtin(ESTIMATE)
        body = (
            "### Report type\n\ncorrection\n\n" + with_id(BODY, "man-est-n9")
            + "\n### App evidence\n\n```text\nSent from the Average speed zone app 0.4.80\n"
            "Photo TC_1_camera1.jpg: camera 1, taken 2026-12-15 13:20:00 UTC at 51.073200, 3.442100 (±5 m), 12 m from camera 1\n```\n"
            "\n### Photos\n\n![TC_1_camera1](https://github.com/user-attachments/assets/abc)\n"
        )
        code, text = self.run_check(body)
        self.assertEqual(code, 0, text)
        self.assertIn("Corrects `man-est-n9` (N9 - estimate)", text)
        self.assertIn("recorded 1 photo(s); 1 attached", text)
        self.assertNotIn("possibly a duplicate", text)

    def test_removal(self):
        self.use_builtin(ESTIMATE)
        removal = "### Report type\n\nzone removed\n\n"
        code, text = self.run_check(removal + with_id(BODY, "man-est-n9"))
        self.assertEqual(code, 0, text)
        self.assertIn("Request to remove", text)
        self.assertIn("No photos attached", text)
        code, text = self.run_check(removal + BODY)
        self.assertEqual(code, 1)
        self.assertIn("needs the id", text)

    def test_reads_the_real_zone_list(self):
        cs.BUILTIN_CSV = Path(__file__).resolve().parents[2] / "app/src/main/assets/builtin-zones.csv"
        self.assertGreater(len(cs.builtin_zones()), 100)


if __name__ == "__main__":
    unittest.main()

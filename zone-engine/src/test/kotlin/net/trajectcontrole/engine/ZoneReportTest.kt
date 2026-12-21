package net.trajectcontrole.engine

import java.net.URLDecoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ZoneReportTest {
    private val zone = Zone("osm-1", "N9 Aalter", GeoPoint(51.0, 3.4), GeoPoint(51.02, 3.4), 70.0, bidirectional = true)

    private fun params(url: String) = url.substringAfter('?').split('&').associate {
        it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }

    @Test
    fun photoDistanceIsMeasuredToTheCameraItShows() {
        val near = ReportPhoto("a.jpg", 0, GeoPoint(51.0003, 3.4), 5.0, 0L)
        assertEquals(33.0, ZoneReports.photoDistance(near, zone)!!, 1.0)
        val end = ReportPhoto("b.jpg", 1, GeoPoint(51.0, 3.4), 5.0, 0L)
        assertEquals(2224.0, ZoneReports.photoDistance(end, zone)!!, 5.0)
        assertNull(ZoneReports.photoDistance(near.copy(camera = null), zone))
        assertNull(ZoneReports.photoDistance(near.copy(point = null), zone))
    }

    @Test
    fun simplifyKeepsEndsAndCornersAndDropsStraightPoints() {
        val straight = (0..100).map { GeoPoint(51.0 + it * 0.0001, 3.4) }
        assertEquals(listOf(straight.first(), straight.last()), ZoneReports.simplify(straight))
        val corner = (0..50).map { GeoPoint(51.0 + it * 0.0001, 3.4) } + (1..50).map { GeoPoint(51.005, 3.4 + it * 0.0001) }
        val s = ZoneReports.simplify(corner)
        assertEquals(3, s.size)
        assertEquals(GeoPoint(51.005, 3.4), s[1])
        assertEquals(ZoneReports.length(corner), ZoneReports.length(s), 1.0)
    }

    @Test
    fun issueUrlCarriesZoneEvidenceAndKind() {
        val report = ZoneReport(
            kind = ZoneReport.Kind.CORRECTION,
            zone = zone.copy(maxSpeedKmh = 50.0),
            targetId = "osm-1",
            reason = "speed limit changed",
            photos = listOf(
                ReportPhoto("TC_1_sign.jpg", null, GeoPoint(51.001, 3.4), 4.0, 1_765_800_000_000L),
                ReportPhoto("TC_2_cam1.jpg", 0, GeoPoint(51.01, 3.4), 4.0, 1_765_800_060_000L),
            ),
            track = (0..20).map { GeoPoint(51.0 + it * 0.001, 3.4) },
        )
        val url = ZoneReports.issueUrl(report, "0.3.7")
        assertFalse(' ' in url)
        val p = params(url)
        assertEquals("zone.yml", p["template"])
        assertEquals("Correction: N9 Aalter", p["title"])
        assertEquals("correction", p["report"])
        assertEquals("osm-1", p["zone_id"])
        assertEquals("50", p["maxspeed"])
        assertEquals("yes", p["bidirectional"])
        val ev = p["evidence"]!!
        assertTrue("Trajectcontrole app 0.3.7" in ev)
        assertTrue("Reason: speed limit changed" in ev)
        assertTrue("TC_1_sign.jpg: speed sign" in ev)
        assertTrue("1111 m from camera 1 ⚠️ far from the camera" in ev, ev)
        assertTrue("2223 m by GPS" in ev || "2224 m by GPS" in ev, ev)
        assertTrue("Track (2 points)" in ev, ev)
        val photos = p["photos"]!!
        assertTrue("- TC_1_sign.jpg" in photos && "- TC_2_cam1.jpg" in photos, photos)
    }

    @Test
    fun newZoneHasNoIdAndEstimateNamesAreCleaned() {
        val p = params(ZoneReports.issueUrl(ZoneReport(ZoneReport.Kind.NEW, zone), "x"))
        assertFalse("zone_id" in p)
        assertEquals("new zone", p["report"])
        assertTrue("Photos: none" in p["evidence"]!!)
        assertFalse("photos" in p)
        assertEquals("N36 Roeselare", ZoneReports.confirmedName("N36 Roeselare (estimate)"))
        assertTrue(ZoneReports.isEstimate(zone.copy(name = "A (estimate)")))
        assertEquals("A11 - Brugge - richting noordoost", ZoneReports.confirmedName("A11 - Brugge - richting noordoost - estimate"))
        assertTrue(ZoneReports.isEstimate(zone.copy(id = "man-est-a011")))
        assertFalse(ZoneReports.isEstimate(zone))
    }

    @Test
    fun emailExplainsTheReportAndCarriesTheIssueLink() {
        val report = ZoneReport(
            ZoneReport.Kind.CORRECTION, zone.copy(maxSpeedKmh = 50.0), targetId = "osm-1", reason = "speed limit changed",
            notes = "New signs since last week",
            photos = listOf(ReportPhoto("TC_1_sign.jpg", null, GeoPoint(51.001, 3.4), 4.0, 0L)),
        )
        assertEquals("Trajectcontrole report: correction, N9 Aalter", ZoneReports.emailSubject(report))
        val body = ZoneReports.emailBody(report, "0.3.9")
        assertTrue("(speed limit changed)" in body, body)
        assertTrue("Zone id: osm-1\nZone: N9 Aalter\nSpeed limit: 50 km/h\nBoth directions: yes\n" in body, body)
        assertTrue("1. 51.0, 3.4  https://www.openstreetmap.org/?mlat=51.0&mlon=3.4" in body, body)
        assertTrue("Notes: New signs since last week" in body)
        assertTrue("TC_1_sign.jpg: speed sign" in body)
        assertTrue("The 1 photo(s) are attached" in body)
        assertTrue("https://github.com/${CommunityZones.REPO}/issues/new?template=zone.yml" in body)

        val gone = ZoneReports.emailBody(ZoneReport(ZoneReport.Kind.REMOVED, zone, targetId = "osm-1"), "x")
        assertTrue("cameras of a trajectcontrole" in gone)
        assertFalse("Speed limit" in gone)
    }

    @Test
    fun communityRemovalsAreParsedAndDeleted() {
        val json = """{"format": 1, "zones": [], "removed": [{"id": "osm-1", "source": "issue #9"}]}"""
        val r = CommunityZones.parse(json)
        assertEquals(setOf("osm-1"), r.removed)
        val m = CommunityZones.merge(listOf(zone), r.zones, r.removed)
        assertEquals(1, m.removed)
        assertTrue(m.zones.isEmpty())
    }

    @Test
    fun reportAddressIsStoredEncoded() {
        val address = ZoneReports.REPORT_EMAIL
        assertTrue(Regex("^[^@\\s]+@[^@\\s]+\\.[a-z]+$").matches(address), "not an email address")
        assertEquals(address, ZoneReports.decodeAddress(ZoneReports.encodeAddress(address)))
        assertFalse('@' in ZoneReports.encodeAddress(address))
    }
}

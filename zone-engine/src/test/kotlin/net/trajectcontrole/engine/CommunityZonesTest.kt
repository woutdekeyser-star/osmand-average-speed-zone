package net.trajectcontrole.engine

import java.net.URLDecoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CommunityZonesTest {
    private val json = """
        {
          "format": 1,
          "updated": "2026-12-09T20:00:00Z",
          "zones": [
            {"id": "n9-aalter", "name": "N9 Aalter \"centrum\"", "maxspeed": 70, "bidirectional": true,
             "cameras": [{"lat": 51.07312, "lon": 3.44201}, {"lat": 51.0899, "lon": 3.39876}],
             "length_m": 2400, "source": "issue #3", "approved": "2026-12-09"},
            {"id": "village", "name": "Dorp", "maxspeed": 30,
             "cameras": [{"lat": 51.0, "lon": 3.0}, {"lat": 51.01, "lon": 3.0}, {"lat": 51.005, "lon": 3.01}]},
            {"id": "broken", "name": "One camera", "maxspeed": 50, "cameras": [{"lat": 51.0, "lon": 3.0}]}
          ]
        }
    """.trimIndent()

    @Test
    fun parsesSectionAndAreaZonesAndReportsBadOnes() {
        val r = CommunityZones.parse(json)
        assertEquals(listOf("n9-aalter", "village"), r.zones.map { it.id })
        val n9 = r.zones[0]
        assertEquals("N9 Aalter \"centrum\"", n9.name)
        assertEquals(70.0, n9.maxSpeedKmh)
        assertEquals(2400.0, n9.lengthMeters)
        assertTrue(n9.bidirectional)
        assertFalse(n9.isArea)
        assertTrue(r.zones[1].isArea)
        assertEquals(3, r.zones[1].cameras.size)
        assertEquals(1, r.errors.size)
        assertTrue(r.errors[0].startsWith("broken"))
    }

    @Test
    fun rejectsUnknownFormat() {
        assertFailsWith<IllegalArgumentException> { CommunityZones.parse("""{"format": 2, "zones": []}""") }
        assertFailsWith<IllegalArgumentException> { CommunityZones.parse("""{"format": 1, "zones": [""") }
    }

    @Test
    fun mergeAddsNewUpdatesChangedAndKeepsOwnZonesAndSwitches() {
        val community = CommunityZones.parse(json).zones
        val mine = Zone("mine", "Own", GeoPoint(50.0, 4.0), GeoPoint(50.01, 4.0), 50.0)
        val oldN9 = community[0].copy(maxSpeedKmh = 90.0, enabled = false)
        val m = CommunityZones.merge(listOf(mine, oldN9, community[1]), community)
        assertEquals(0, m.added)
        assertEquals(1, m.updated)
        assertEquals(70.0, m.zones[1].maxSpeedKmh)
        assertFalse(m.zones[1].enabled)
        assertEquals(mine, m.zones[0])

        val fresh = CommunityZones.merge(listOf(mine), community)
        assertEquals(2, fresh.added)
        assertEquals(3, fresh.zones.size)
    }

    @Test
    fun submissionUrlPrefillsTheIssueForm() {
        val zone = CommunityZones.parse(json).zones[1]
        val url = CommunityZones.submissionUrl(zone, correctsPublished = false)
        assertTrue(url.startsWith("https://github.com/${CommunityZones.REPO}/issues/new?template=zone.yml&"))
        val params = url.substringAfter('?').split('&').associate {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
        assertEquals("Dorp", params["name"])
        assertEquals("30", params["maxspeed"])
        assertEquals("51.0, 3.0\n51.01, 3.0\n51.005, 3.01", params["cameras"])
        assertEquals("no", params["bidirectional"])
        assertFalse("zone_id" in params)
        assertFalse(' ' in url)

        val correction = CommunityZones.submissionUrl(zone, correctsPublished = true)
        assertTrue("zone_id=village" in correction)
    }
}

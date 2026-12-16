package net.trajectcontrole.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ZoneCsvTest {
    @Test
    fun `a semicolon inside a quoted name survives a write and read`() {
        val z = Zone("z1", "Leest; Mechelen", GeoPoint(51.03, 4.42), GeoPoint(51.04, 4.43), 50.0)
        val r = ZoneCsv.parse(ZoneCsv.write(listOf(z)))
        assertEquals(emptyList(), r.errors)
        assertEquals(listOf(z), r.zones)
    }

    @Test
    fun `parses minimal lines with header, comments and defaults`() {
        val r = ZoneCsv.parse(
            """
            name,start_lat,start_lon,end_lat,end_lon,maxspeed
            # E40 near Ghent
            E40 Wetteren,51.0,3.9,51.01,3.95,120
            "N9, Aalter",51.08,3.44,51.09,3.47,70
            """.trimIndent(),
        )
        assertEquals(emptyList(), r.errors)
        assertEquals(2, r.zones.size)
        val n9 = r.zones[1]
        assertEquals("N9, Aalter", n9.name)
        assertEquals(70.0, n9.maxSpeedKmh)
        assertNull(n9.lengthMeters)
        assertTrue(n9.enabled)
        assertEquals(listOf("zone-1", "zone-2"), r.zones.map { it.id })
    }

    @Test
    fun `parses semicolon files with decimal commas`() {
        val r = ZoneCsv.parse("R4 Gent;51,05;3,72;51,06;3,75;70;2100,5;nee")
        assertEquals(emptyList(), r.errors)
        val z = r.zones.single()
        assertEquals(GeoPoint(51.05, 3.72), z.start)
        assertEquals(2100.5, z.lengthMeters)
        assertEquals(false, z.enabled)
        assertEquals(false, z.bidirectional)
    }

    @Test
    fun `reads the bidirectional column`() {
        val z = ZoneCsv.parse("A,51,4,51.1,4.1,70,,true,a,yes").zones.single()
        assertEquals(true, z.bidirectional)
    }

    @Test
    fun `reports bad lines and keeps the good ones`() {
        val r = ZoneCsv.parse("A,51,4,51.1,4.1,70\nB,abc,4,51,4,70\nC,51,4\nD,51,4,51.1,4.1,0")
        assertEquals(listOf("A"), r.zones.map { it.name })
        assertEquals(3, r.errors.size)
        assertTrue(r.errors[0].startsWith("line 2"), r.errors[0])
    }

    @Test
    fun `write then parse returns the same zones`() {
        val zones = listOf(
            Zone("a", "Plain", GeoPoint(51.0, 4.0), GeoPoint(51.01, 4.02), 70.0),
            Zone("b", "With \"quotes\", comma", GeoPoint(50.5, 5.5), GeoPoint(50.51, 5.52), 90.0, 1234.5, enabled = false, bidirectional = true),
        )
        val back = ZoneCsv.parse(ZoneCsv.write(zones))
        assertEquals(emptyList(), back.errors)
        assertEquals(zones, back.zones)
    }

    @Test
    fun `duplicate ids are made unique`() {
        val r = ZoneCsv.parse("A,51,4,51.1,4.1,70,,true,x\nB,51,4,51.1,4.1,70,,true,x")
        assertEquals(2, r.zones.map { it.id }.toSet().size)
    }

    @Test
    fun headerAfterCommentLinesIsSkipped() {
        val result = ZoneCsv.parse("# a comment\n\n${ZoneCsv.HEADER}\nA,51.0,4.0,51.01,4.0,70\n")
        assertEquals(emptyList(), result.errors)
        assertEquals(1, result.zones.size)
    }

    @Test
    fun estimateColumnIsAccepted() {
        val result = ZoneCsv.parse("${ZoneCsv.HEADER},estimate\nA (estimate),51.0,4.0,51.01,4.0,70,1100,true,man-est-a,true,,true\n")
        assertEquals(emptyList(), result.errors)
        assertEquals("man-est-a", result.zones.single().id)
        assertTrue(result.zones.single().bidirectional)
    }
}

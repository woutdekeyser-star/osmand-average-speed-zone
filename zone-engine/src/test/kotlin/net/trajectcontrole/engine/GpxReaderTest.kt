package net.trajectcontrole.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GpxReaderTest {
    @Test
    fun `reads timed track points in time order with OsmAnd speed extension`() {
        val fixes = javaClass.getResourceAsStream("/sample.gpx")!!.use { GpxReader.readTrack(it) }

        assertEquals(2, fixes.size) // the point without a time is skipped
        assertEquals(GeoPoint(51.0, 4.0), fixes[0].point)
        assertNull(fixes[0].speedMps)
        assertEquals(1000L, fixes[1].timeMillis - fixes[0].timeMillis)
        assertEquals(19.5, fixes[1].speedMps)
    }
}

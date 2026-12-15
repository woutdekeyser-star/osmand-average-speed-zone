package net.trajectcontrole.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SharedLocationTest {
    private val gent = GeoPoint(51.05436, 3.72509)

    @Test
    fun `recognises common share formats`() {
        val samples = listOf(
            "geo:51.05436,3.72509?z=17",
            "Location: https://osmand.net/map?pin=51.05436,3.72509#17/51.05436/3.72509",
            "https://osmand.net/go?lat=51.05436&lon=3.72509&z=17",
            "https://osmand.net/map#17/51.05436/3.72509",
            "https://www.google.com/maps/@51.05436,3.72509,17z",
            "https://maps.google.com/?q=51.05436,3.72509",
            "Korenmarkt\n51.05436, 3.72509",
        )
        for (s in samples) assertEquals(gent, SharedLocation.parse(s), s)
    }

    @Test
    fun `returns null without a coordinate`() {
        assertNull(SharedLocation.parse("Korenmarkt, Gent"))
        assertNull(SharedLocation.parse("geo:0.0,0.0"))
    }
}

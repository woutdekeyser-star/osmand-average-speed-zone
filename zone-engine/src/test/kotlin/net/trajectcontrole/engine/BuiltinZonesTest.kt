package net.trajectcontrole.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BuiltinZonesTest {
    private fun zone(id: String, limit: Double = 70.0, enabled: Boolean = true) =
        Zone(id, "Zone $id", GeoPoint(51.0, 4.0), GeoPoint(51.01, 4.0), limit, enabled = enabled)

    @Test
    fun firstStartAddsAllBuiltinZonesAfterOwnZones() {
        val merged = BuiltinZones.merge(listOf(zone("z1")), listOf(zone("osm-1"), zone("awv-n18")), BuiltinZones.State())
        assertEquals(listOf("z1", "osm-1", "awv-n18"), merged.map { it.id })
    }

    @Test
    fun updateReplacesBuiltinZonesButKeepsOnOffSwitch() {
        val stored = listOf(zone("osm-1", 70.0, enabled = false), zone("z1"))
        val merged = BuiltinZones.merge(stored, listOf(zone("osm-1", 50.0)), BuiltinZones.State())
        val z = merged.single { it.id == "osm-1" }
        assertEquals(50.0, z.maxSpeedKmh)
        assertFalse(z.enabled)
        assertEquals(setOf("z1", "osm-1"), merged.map { it.id }.toSet())
    }

    @Test
    fun deletedBuiltinZoneStaysDeleted() {
        val merged = BuiltinZones.merge(emptyList(), listOf(zone("osm-1"), zone("osm-2")), BuiltinZones.State(deleted = setOf("osm-1")))
        assertEquals(listOf("osm-2"), merged.map { it.id })
    }

    @Test
    fun editedBuiltinZoneIsKeptAsEdited() {
        val stored = listOf(zone("osm-1", 60.0))
        val merged = BuiltinZones.merge(stored, listOf(zone("osm-1", 70.0)), BuiltinZones.State(customized = setOf("osm-1")))
        assertEquals(60.0, merged.single().maxSpeedKmh)
    }

    @Test
    fun builtinZoneNoLongerShippedIsRemovedUnlessEdited() {
        val stored = listOf(zone("osm-old"), zone("awv-mine"))
        val merged = BuiltinZones.merge(stored, emptyList(), BuiltinZones.State(customized = setOf("awv-mine")))
        assertEquals(listOf("awv-mine"), merged.map { it.id })
    }

    @Test
    fun onlyOnOffChangeIsNotACustomization() {
        val z = zone("osm-1")
        assertFalse(BuiltinZones.isCustomized(z, z.copy(enabled = false)))
        assertTrue(BuiltinZones.isCustomized(z, z.copy(maxSpeedKmh = 50.0)))
    }

    @Test
    fun shippedFileParses() {
        val text = javaClass.classLoader.getResource("builtin-zones.csv")?.readText()
            ?: java.io.File("../app/src/main/assets/builtin-zones.csv").readText()
        val result = ZoneCsv.parse(text)
        assertEquals(emptyList(), result.errors)
        assertTrue(result.zones.size > 100, "expected the Flemish list, got ${result.zones.size} zones")
        assertTrue(result.zones.all { BuiltinZones.isBuiltin(it.id) })
        assertEquals(result.zones.size, result.zones.map { it.id }.toSet().size, "ids must be unique")
        assertTrue(result.zones.all { it.maxSpeedKmh in 20.0..120.0 })
    }
}

package net.trajectcontrole.engine

/**
 * Finds a coordinate in text shared from OsmAnd or another map app: `geo:` URIs, OsmAnd links
 * (`pin=lat,lon`, `lat=..&lon=..`, `#zoom/lat/lon`), Google Maps links (`@lat,lon` or `q=lat,lon`),
 * or a bare `lat, lon` pair.
 */
object SharedLocation {
    private const val NUM = """(-?\d{1,3}\.\d+)"""

    private val patterns = listOf(
        Regex("""geo:$NUM\s*,\s*$NUM"""),
        Regex("""[?&]pin=$NUM\s*,\s*$NUM"""),
        Regex("""[?&]lat=$NUM&(?:amp;)?lon=$NUM"""),
        Regex("""[?&]q=$NUM\s*,\s*$NUM"""),
        Regex("""@$NUM,$NUM"""),
        Regex("""#\d{1,2}(?:\.\d+)?/$NUM/$NUM"""),
        Regex("""(?<![\d.])$NUM\s*,\s*$NUM(?![\d.])"""),
    )

    fun parse(text: String): GeoPoint? {
        for (p in patterns) {
            val m = p.find(text) ?: continue
            val lat = m.groupValues[1].toDouble()
            val lon = m.groupValues[2].toDouble()
            if (lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0)) return GeoPoint(lat, lon)
        }
        return null
    }
}

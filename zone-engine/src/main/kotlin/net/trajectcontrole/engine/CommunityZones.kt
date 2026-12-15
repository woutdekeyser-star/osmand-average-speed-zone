package net.trajectcontrole.engine

import java.net.URLEncoder

/**
 * The community zone list: reading `community/zones.json` from the repository, merging it into
 * the user's own list, and building the link that submits a zone as a GitHub issue.
 * See community/README.md for the file format.
 */
object CommunityZones {
    const val REPO = "woutdekeyser-star/osmandTrajectoryControl"
    const val LIST_URL = "https://raw.githubusercontent.com/$REPO/main/community/zones.json"

    /**
     * @property removed ids of zones whose cameras are gone (reported and approved), community
     *   or built-in; the app deletes them from the user's list.
     */
    class ParseResult(val zones: List<Zone>, val errors: List<String>, val removed: Set<String> = emptySet())

    fun parse(json: String): ParseResult {
        val root = Json.parse(json) as? Map<*, *> ?: throw IllegalArgumentException("not a zone list")
        require(root["format"] == 1.0) { "unsupported zone list format ${root["format"]}" }
        val zones = mutableListOf<Zone>()
        val errors = mutableListOf<String>()
        for (item in root["zones"] as? List<*> ?: emptyList<Any>()) {
            val z = item as? Map<*, *> ?: continue
            try {
                val cameras = (z["cameras"] as List<*>).map {
                    val c = it as Map<*, *>
                    GeoPoint(c["lat"] as Double, c["lon"] as Double)
                }
                require(cameras.size >= 2) { "fewer than two cameras" }
                zones += Zone(
                    id = z["id"] as String,
                    name = z["name"] as String,
                    start = cameras[0],
                    end = cameras[1],
                    maxSpeedKmh = z["maxspeed"] as Double,
                    lengthMeters = z["length_m"] as Double?,
                    bidirectional = z["bidirectional"] as Boolean? ?: false,
                    extraCameras = cameras.drop(2),
                )
            } catch (e: RuntimeException) {
                errors += "${z["id"] ?: "zone"}: ${e.message ?: e.javaClass.simpleName}"
            }
        }
        val removed = (root["removed"] as? List<*> ?: emptyList<Any>()).mapNotNull { (it as? Map<*, *>)?.get("id") as? String }
        return ParseResult(zones, errors, removed.toSet())
    }

    class Merge(val zones: List<Zone>, val added: Int, val updated: Int, val removed: Int = 0)

    /**
     * Adds community zones the user doesn't have and updates the ones they have (same id) when
     * the community version differs. The user's own zones and their on/off switch are kept.
     * Zones listed in [removed] are deleted.
     */
    fun merge(local: List<Zone>, community: List<Zone>, removed: Set<String> = emptySet()): Merge {
        val byId = community.associateBy { it.id }
        var updated = 0
        val kept = local.filterNot { it.id in removed }
        val merged = kept.map { mine ->
            val theirs = byId[mine.id] ?: return@map mine
            val next = theirs.copy(enabled = mine.enabled)
            if (next != mine) updated++
            next
        }
        val have = local.map { it.id }.toSet()
        val added = community.filter { it.id !in have && it.id !in removed }
        return Merge(merged + added, added.size, updated, local.size - kept.size)
    }

    /**
     * Link to the "Submit or correct a zone" issue form, filled in with [zone]. Pass
     * [correctsPublished] when the zone came from the community list, so approval replaces it.
     */
    fun submissionUrl(zone: Zone, correctsPublished: Boolean): String {
        fun num(d: Double) = if (d == Math.floor(d)) d.toLong().toString() else d.toString()
        val fields = linkedMapOf(
            "template" to "zone.yml",
            "title" to "Zone: ${zone.name}",
            "zone_id" to if (correctsPublished) zone.baseId else "",
            "name" to zone.name,
            "maxspeed" to num(zone.maxSpeedKmh),
            "cameras" to zone.cameras.joinToString("\n") { "${it.lat}, ${it.lon}" },
            "bidirectional" to if (zone.bidirectional && !zone.isArea) "yes" else "no",
            "length_m" to (zone.lengthMeters?.let { num(it) } ?: ""),
        )
        return "https://github.com/$REPO/issues/new?" + fields.filterValues { it.isNotEmpty() }.entries
            .joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8").replace("+", "%20") }
    }
}

/** A small JSON reader: objects become maps, arrays lists, numbers doubles. */
internal object Json {
    fun parse(text: String): Any? {
        val p = Parser(text)
        val value = try {
            p.value()
        } catch (e: IndexOutOfBoundsException) {
            throw IllegalArgumentException("unexpected end of JSON")
        }
        p.skipSpace()
        require(p.i == text.length) { "unexpected text after JSON at ${p.i}" }
        return value
    }

    private class Parser(val s: String) {
        var i = 0

        fun skipSpace() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun value(): Any? {
            skipSpace()
            require(i < s.length) { "unexpected end of JSON" }
            return when (s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> num()
            }
        }

        private fun literal(word: String, v: Any?): Any? {
            require(s.startsWith(word, i)) { "bad JSON at $i" }
            i += word.length
            return v
        }

        private fun obj(): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>()
            i++
            skipSpace()
            if (s[i] == '}') { i++; return m }
            while (true) {
                skipSpace()
                val k = str()
                skipSpace()
                expect(':')
                m[k] = value()
                skipSpace()
                if (s[i] == ',') { i++; continue }
                expect('}')
                return m
            }
        }

        private fun arr(): List<Any?> {
            val l = ArrayList<Any?>()
            i++
            skipSpace()
            if (s[i] == ']') { i++; return l }
            while (true) {
                l += value()
                skipSpace()
                if (s[i] == ',') { i++; continue }
                expect(']')
                return l
            }
        }

        private fun str(): String {
            expect('"')
            val b = StringBuilder()
            while (true) {
                require(i < s.length) { "unterminated string" }
                val c = s[i++]
                when (c) {
                    '"' -> return b.toString()
                    '\\' -> {
                        when (val e = s[i++]) {
                            'n' -> b.append('\n')
                            't' -> b.append('\t')
                            'r' -> b.append('\r')
                            'b' -> b.append('\b')
                            'f' -> b.append('\u000C')
                            'u' -> { b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                            else -> b.append(e)
                        }
                    }
                    else -> b.append(c)
                }
            }
        }

        private fun num(): Double {
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
            return s.substring(start, i).toDoubleOrNull() ?: throw IllegalArgumentException("bad JSON at $start")
        }

        private fun expect(c: Char) {
            require(i < s.length && s[i] == c) { "expected '$c' at $i" }
            i++
        }
    }
}

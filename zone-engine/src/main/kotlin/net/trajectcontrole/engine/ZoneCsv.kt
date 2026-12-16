package net.trajectcontrole.engine

/**
 * Reads and writes zone lists as CSV, the format used both for the app's own storage and for
 * import and export.
 *
 * Columns: `name,start_lat,start_lon,end_lat,end_lon,maxspeed[,length_m][,enabled][,id][,bidirectional][,extra_cameras]`.
 * `extra_cameras` lists cameras 3 and up of an area (village) zone as `lat lon|lat lon|...`; when it
 * is empty the zone is a section from the start to the end camera.
 * A 12th column `estimate` (true when the end camera is an unconfirmed estimate; in the built-in
 * list) is ignored here; the zone's name says it is an estimate.
 * A header line is optional; lines starting with `#` and blank lines are ignored. Fields may be
 * double-quoted (a quote inside is written twice), so names can contain commas. A line containing a
 * semicolon is split on semicolons instead, with decimal commas allowed, as spreadsheets in Belgium
 * and the Netherlands export it.
 */
object ZoneCsv {
    const val HEADER = "name,start_lat,start_lon,end_lat,end_lon,maxspeed,length_m,enabled,id,bidirectional,extra_cameras"

    class ParseResult(val zones: List<Zone>, val errors: List<String>)

    fun parse(text: String): ParseResult {
        val zones = mutableListOf<Zone>()
        val errors = mutableListOf<String>()
        val usedIds = mutableSetOf<String>()
        var firstRow = true
        text.lineSequence().forEachIndexed { index, raw ->
            val line = raw.trim().removePrefix("﻿")
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
            // A semicolon inside a quoted name does not make it a semicolon file.
            val separator = if (hasUnquoted(line, ';')) ';' else ','
            val f = splitLine(line, separator)
            // The header is the first line that is not blank or a comment.
            val isHeader = firstRow && f.getOrNull(1)?.replace(',', '.')?.toDoubleOrNull() == null
            firstRow = false
            if (isHeader) return@forEachIndexed
            try {
                require(f.size >= 6) { "expected at least 6 fields, found ${f.size}" }
                fun num(i: Int, what: String) =
                    f[i].replace(',', '.').toDoubleOrNull() ?: throw IllegalArgumentException("$what is not a number: '${f[i]}'")
                val length = f.getOrNull(6)?.takeIf { it.isNotBlank() }?.let { num(6, "length_m") }
                val enabled = f.getOrNull(7)?.takeIf { it.isNotBlank() }?.let { parseBool(it) } ?: true
                val extra = f.getOrNull(10)?.takeIf { it.isNotBlank() }?.let { parseCameras(it) } ?: emptyList()
                val bidirectional = f.getOrNull(9)?.takeIf { it.isNotBlank() }?.let { parseBool(it) } ?: false
                var id = f.getOrNull(8)?.takeIf { it.isNotBlank() } ?: "zone-${zones.size + 1}"
                while (!usedIds.add(id)) id += "'"
                zones += Zone(
                    id = id,
                    name = f[0],
                    start = GeoPoint(num(1, "start_lat"), num(2, "start_lon")),
                    end = GeoPoint(num(3, "end_lat"), num(4, "end_lon")),
                    maxSpeedKmh = num(5, "maxspeed"),
                    lengthMeters = length,
                    enabled = enabled,
                    bidirectional = bidirectional,
                    extraCameras = extra,
                )
            } catch (e: IllegalArgumentException) {
                errors += "line ${index + 1}: ${e.message}"
            }
        }
        return ParseResult(zones, errors)
    }

    fun write(zones: List<Zone>): String = buildString {
        appendLine(HEADER)
        for (z in zones) {
            append(listOf(
                quote(z.name),
                z.start.lat.toString(), z.start.lon.toString(),
                z.end.lat.toString(), z.end.lon.toString(),
                fmt(z.maxSpeedKmh),
                z.lengthMeters?.let { fmt(it) } ?: "",
                z.enabled.toString(),
                quote(z.id),
                z.bidirectional.toString(),
                z.extraCameras.joinToString("|") { "${it.lat} ${it.lon}" },
            ).joinToString(","))
            append('\n')
        }
    }

    private fun parseCameras(s: String): List<GeoPoint> = s.split('|').map { cam ->
        val parts = cam.trim().split(Regex("\\s+"))
        require(parts.size == 2) { "extra_cameras: expected 'lat lon', found '$cam'" }
        val lat = parts[0].replace(',', '.').toDoubleOrNull()
        val lon = parts[1].replace(',', '.').toDoubleOrNull()
        require(lat != null && lon != null) { "extra_cameras: not a coordinate: '$cam'" }
        GeoPoint(lat, lon)
    }

    private fun fmt(d: Double) = if (d == Math.floor(d)) d.toLong().toString() else d.toString()

    private fun parseBool(s: String) = when (s.trim().lowercase()) {
        "true", "1", "yes", "ja", "y", "on" -> true
        "false", "0", "no", "nee", "n", "off" -> false
        else -> throw IllegalArgumentException("expected true or false: '$s'")
    }

    private fun quote(s: String) =
        if (s.any { it == ',' || it == ';' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    private fun hasUnquoted(line: String, c: Char): Boolean {
        var inQuotes = false
        for (ch in line) {
            if (ch == '"') inQuotes = !inQuotes else if (ch == c && !inQuotes) return true
        }
        return false
    }

    private fun splitLine(line: String, sep: Char): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                inQuotes && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { cur.append('"'); i++ }
                c == '"' -> inQuotes = !inQuotes
                c == sep && !inQuotes -> { out += cur.toString().trim(); cur.clear() }
                else -> cur.append(c)
            }
            i++
        }
        out += cur.toString().trim()
        return out
    }
}

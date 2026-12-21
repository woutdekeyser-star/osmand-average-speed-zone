package net.trajectcontrole.engine

import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * A report sent from the app about a zone: a new zone, a correction of a known one, or a zone
 * whose cameras are gone. It becomes a prefilled "Submit or correct a zone" GitHub issue (see
 * .github/ISSUE_TEMPLATE/zone.yml and community/registry.py), with the evidence the app collected:
 * where and when each photo was taken and how far that is from the camera it shows, and the GPS
 * track driven between the two cameras of a one-tap report.
 */
data class ZoneReport(
    val kind: Kind,
    /** The zone as the reporter says it is now. For [Kind.REMOVED], the zone that is gone. */
    val zone: Zone,
    /** Id of the published or built-in zone this report corrects or removes; null for a new zone. */
    val targetId: String? = null,
    /** What changed, in a few words, for example "speed limit changed". */
    val reason: String = "",
    val notes: String = "",
    val photos: List<ReportPhoto> = emptyList(),
    /** GPS track from camera 1 to camera 2 of a one-tap report. */
    val track: List<GeoPoint> = emptyList(),
) {
    enum class Kind(val label: String) {
        NEW("new zone"),
        CORRECTION("correction"),
        REMOVED("zone removed"),
    }
}

/**
 * A photo taken in the app. [point] is the phone's GPS position when the photo was taken, or
 * null when there was no fix. [camera] is the camera it shows, counted from 0, or null for the
 * speed sign.
 */
data class ReportPhoto(
    val fileName: String,
    val camera: Int?,
    val point: GeoPoint?,
    val accuracyMeters: Double?,
    val timeMillis: Long,
) {
    val subject: String get() = camera?.let { "camera ${it + 1}" } ?: "speed sign"
}

object ZoneReports {
    /** A photo further than this from the camera it shows is flagged for the moderator. */
    const val PHOTO_NEAR_METERS = 150.0

    /** Distance from the photo to the camera it shows, or null when either is unknown. */
    fun photoDistance(photo: ReportPhoto, zone: Zone?): Double? {
        val p = photo.point ?: return null
        val cam = photo.camera?.let { zone?.cameras?.getOrNull(it) } ?: return null
        return Geo.distance(p, cam)
    }

    /** Length of a GPS track in metres. */
    fun length(track: List<GeoPoint>): Double = track.zipWithNext { a, b -> Geo.distance(a, b) }.sum()

    /**
     * Drops track points that lie within [toleranceMeters] of the line through their neighbours
     * (Douglas-Peucker), so a long drive fits in an issue.
     */
    fun simplify(track: List<GeoPoint>, toleranceMeters: Double = 15.0): List<GeoPoint> {
        if (track.size < 3) return track
        val keep = BooleanArray(track.size)
        keep[0] = true
        keep[track.lastIndex] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to track.lastIndex)
        while (stack.isNotEmpty()) {
            val (from, to) = stack.removeLast()
            var worst = -1
            var worstDist = toleranceMeters
            for (i in from + 1 until to) {
                val d = offLine(track[i], track[from], track[to])
                if (d > worstDist) {
                    worst = i
                    worstDist = d
                }
            }
            if (worst >= 0) {
                keep[worst] = true
                stack.addLast(from to worst)
                stack.addLast(worst to to)
            }
        }
        return track.filterIndexed { i, _ -> keep[i] }
    }

    /** Distance in metres from [p] to the segment [a]-[b], in a local flat frame. */
    private fun offLine(p: GeoPoint, a: GeoPoint, b: GeoPoint): Double {
        val k = Math.cos(Math.toRadians(a.lat)) * 111_320.0
        val bx = (b.lon - a.lon) * k
        val by = (b.lat - a.lat) * 110_540.0
        val px = (p.lon - a.lon) * k
        val py = (p.lat - a.lat) * 110_540.0
        val len2 = bx * bx + by * by
        val t = if (len2 == 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
        val dx = px - t * bx
        val dy = py - t * by
        return Math.sqrt(dx * dx + dy * dy)
    }

    /** The "App evidence" block of the issue: photos, distances and the driven track. */
    fun evidence(report: ZoneReport, appVersion: String): String = buildString {
        append("Sent from the Trajectcontrole app $appVersion\n")
        if (report.reason.isNotBlank()) append("Reason: ${report.reason}\n")
        if (report.photos.isEmpty()) append("Photos: none taken in the app\n")
        for (photo in report.photos) {
            append("Photo ${photo.fileName}: ${photo.subject}, taken ${utc(photo.timeMillis)}")
            val p = photo.point
            if (p == null) {
                append(", no GPS fix")
            } else {
                append(" at ${fmt(p.lat)}, ${fmt(p.lon)}")
                photo.accuracyMeters?.let { append(" (±${it.toInt()} m)") }
                photoDistance(photo, report.zone)?.let { d ->
                    append(", ${d.toInt()} m from ${photo.subject}")
                    if (d > PHOTO_NEAR_METERS) append(" ⚠️ far from the camera")
                }
            }
            append("\n")
        }
        if (report.track.size >= 2) {
            append("Driven from camera 1 to camera 2: ${length(report.track).toInt()} m by GPS\n")
            val simple = simplify(report.track)
            append("Track (${simple.size} points): ")
            append(simple.joinToString(" ") { "${fmt(it.lat)},${fmt(it.lon)}" })
            append("\n")
        }
    }

    /**
     * Link to the "Submit or correct a zone" issue form, filled in with the report. The photos
     * can't travel in a link: the reporter attaches them on GitHub from the phone's gallery.
     */
    fun issueUrl(report: ZoneReport, appVersion: String): String {
        val zone = report.zone
        val title = when (report.kind) {
            ZoneReport.Kind.NEW -> "Zone: ${zone.name}"
            ZoneReport.Kind.CORRECTION -> "Correction: ${zone.name}"
            ZoneReport.Kind.REMOVED -> "Removed: ${zone.name}"
        }
        val notes = report.notes.trim()
        val fields = linkedMapOf(
            "template" to "zone.yml",
            "title" to title,
            "report" to report.kind.label,
            "zone_id" to (report.targetId ?: ""),
            "name" to zone.name,
            "maxspeed" to num(zone.maxSpeedKmh),
            "cameras" to zone.cameras.joinToString("\n") { "${it.lat}, ${it.lon}" },
            "bidirectional" to if (zone.bidirectional && !zone.isArea) "yes" else "no",
            "length_m" to (zone.lengthMeters?.let { num(it) } ?: ""),
            "notes" to notes,
            "evidence" to evidence(report, appVersion),
            "photos" to photoReminder(report),
        )
        return "https://github.com/${CommunityZones.REPO}/issues/new?" + fields.filterValues { it.isNotEmpty() }.entries
            .joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8").replace("+", "%20") }
    }

    /**
     * Text put in the issue form's Photos box. GitHub can't take files through a link, so the user
     * has to attach the photos there by hand; this tells them which ones.
     */
    fun photoReminder(report: ZoneReport): String =
        if (report.photos.isEmpty()) "" else buildString {
            append("Attach these photos from the Trajectcontrole album here (tap this box, then pick the files):")
            report.photos.forEach { append("\n- ").append(it.fileName) }
            append("\n")
        }

    /**
     * Where the app sends reports by email; the moderator puts approved ones in the community list.
     * The address is stored encoded (each character XOR 0x5A, as hex) so it doesn't appear as plain
     * text in the source code or the APK, where address harvesters look. It is not a secret: the
     * email app shows it to everyone who sends a report. The app's own screens don't show it.
     */
    val REPORT_EMAIL: String by lazy { decodeAddress("2d352f2e3e3f313f23293f281a3d373b333674393537") }

    /** Reverses the encoding of [REPORT_EMAIL]. */
    internal fun decodeAddress(hex: String): String =
        hex.chunked(2).map { (it.toInt(16) xor 0x5A).toChar() }.joinToString("")

    /** Encodes an address the way [REPORT_EMAIL] is stored, to change it. */
    internal fun encodeAddress(address: String): String =
        address.map { "%02x".format(it.code xor 0x5A) }.joinToString("")

    fun emailSubject(report: ZoneReport): String = "Trajectcontrole report: ${report.kind.label}, ${report.zone.name}"

    /**
     * The email body: a short explanation for the sender, the zone, the app's evidence, and for
     * the moderator the prefilled issue link that puts the report through the community registry.
     */
    fun emailBody(report: ZoneReport, appVersion: String): String = buildString {
        val z = report.zone
        append("Hello,\n\n")
        append(
            when (report.kind) {
                ZoneReport.Kind.NEW ->
                    "I'd like to report a trajectcontrole (average speed check) that is not yet in the Trajectcontrole app, " +
                        "so it can be added to the shared zone list after a check."
                ZoneReport.Kind.CORRECTION ->
                    "Something has changed in a trajectcontrole in the Trajectcontrole app (${report.reason.ifBlank { "correction" }}). " +
                        "Below is the zone as it is now, so the shared zone list can be corrected after a check."
                ZoneReport.Kind.REMOVED ->
                    "The cameras of a trajectcontrole in the Trajectcontrole app are gone. Could it be removed from the shared zone list after a check?"
            },
        )
        append("\n\n")
        append("Report: ${report.kind.label}\n")
        report.targetId?.let { append("Zone id: $it\n") }
        append("Zone: ${z.name}\n")
        if (report.kind != ZoneReport.Kind.REMOVED) {
            append("Speed limit: ${num(z.maxSpeedKmh)} km/h\n")
            append(if (z.isArea) "Village zone: enter and leave by any camera\n" else "Both directions: ${if (z.bidirectional) "yes" else "no"}\n")
            z.lengthMeters?.let { append("Official length: ${num(it)} m\n") }
        }
        append("Cameras (latitude, longitude, in driving order):\n")
        z.cameras.forEachIndexed { i, c ->
            append("${i + 1}. ${c.lat}, ${c.lon}  https://www.openstreetmap.org/?mlat=${c.lat}&mlon=${c.lon}#map=18/${c.lat}/${c.lon}\n")
        }
        if (report.notes.isNotBlank()) append("\nNotes: ${report.notes.trim()}\n")
        append("\nRecorded by the app:\n")
        append(evidence(report, appVersion))
        if (report.photos.isNotEmpty()) {
            append("\nThe ${report.photos.size} photo(s) are attached; each shows where and when it was taken along the bottom.\n")
        }
        append("\nThank you!\n\n")
        append("---\nFor the moderator: this link opens the report as a prefilled GitHub issue for the community list ")
        append("(attach the photos there, then add the label approved):\n")
        append(issueUrl(report, appVersion))
        append("\n")
    }

    private val ESTIMATE_MARK = Regex("""\s*(\(estimate\)|-\s*estimate)\s*$""")

    /** The name of an estimated built-in zone without its "- estimate" (or older "(estimate)") mark. */
    fun confirmedName(name: String): String = name.replace(ESTIMATE_MARK, "").trim()

    /** Estimated built-in zones have ids starting with man-est- and a name ending in "estimate". */
    fun isEstimate(zone: Zone): Boolean = zone.baseId.startsWith("man-est-") || ESTIMATE_MARK.containsMatchIn(zone.name)

    internal fun num(d: Double) = if (d == Math.floor(d)) d.toLong().toString() else d.toString()

    private fun fmt(d: Double) = String.format(Locale.ROOT, "%.6f", d)

    private fun utc(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(millis))
}

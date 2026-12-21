package net.trajectcontrole.engine

import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * A report sent from the app about a zone: a new zone, a correction of a known one, or a zone
 * whose cameras are gone. It becomes a prefilled "Submit or correct a zone" GitHub issue (see
 * .github/ISSUE_TEMPLATE/zone.yml and community/check_submission.py), with the evidence the app collected:
 * where and when each photo was taken and how far that is from the camera it shows.
 */
data class ZoneReport(
    val kind: Kind,
    /** The zone as the reporter says it is now. For [Kind.REMOVED], the zone that is gone. */
    val zone: Zone,
    /** Id of the built-in zone this report corrects or removes; null for a new zone. */
    val targetId: String? = null,
    /** What changed, in a few words, for example "speed limit changed". */
    val reason: String = "",
    val notes: String = "",
    val photos: List<ReportPhoto> = emptyList(),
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

    /** Distance between two points in metres. */
    fun distance(a: GeoPoint, b: GeoPoint): Double = Geo.distance(a, b)

    /** The "App evidence" block of the issue: photos and distances. */
    fun evidence(report: ZoneReport, appVersion: String): String = buildString {
        append("Sent from the Average speed zone app $appVersion\n")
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
        return "${Repository.URL}/issues/new?" + fields.filterValues { it.isNotEmpty() }.entries
            .joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8").replace("+", "%20") }
    }

    /**
     * Text put in the issue form's Photos box. GitHub can't take files through a link, so the user
     * has to attach the photos there by hand; this tells them which ones.
     */
    fun photoReminder(report: ZoneReport): String =
        if (report.photos.isEmpty()) "" else buildString {
            append("Attach these photos from the Average speed zone album here (tap this box, then pick the files):")
            report.photos.forEach { append("\n- ").append(it.fileName) }
            append("\n")
        }

    /**
     * Where the app sends reports by email; the moderator adds approved ones with the zone editor.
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

    fun emailSubject(report: ZoneReport): String = "Average speed zone report: ${report.kind.label}, ${report.zone.name}"

    /**
     * The email body: a short explanation for the sender, the zone, the app's evidence, and for
     * the moderator the prefilled issue link that files and checks the report on GitHub.
     */
    fun emailBody(report: ZoneReport, appVersion: String): String = buildString {
        val z = report.zone
        append("Hello,\n\n")
        append(
            when (report.kind) {
                ZoneReport.Kind.NEW ->
                    "I'd like to report an average speed zone that is not yet in the Average speed zone app, " +
                        "so it can be added to the built-in zone list after a check."
                ZoneReport.Kind.CORRECTION ->
                    "Something has changed in a zone in the Average speed zone app (${report.reason.ifBlank { "correction" }}). " +
                        "Below is the zone as it is now, so the built-in zone list can be corrected after a check."
                ZoneReport.Kind.REMOVED ->
                    "The cameras of a zone in the Average speed zone app are gone. Could it be removed from the built-in zone list after a check?"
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
        append("---\nFor the moderator: this link opens the report as a prefilled GitHub issue, which checks it ")
        append("(attach the photos there). Add or change the zone itself in the zone editor:\n")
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

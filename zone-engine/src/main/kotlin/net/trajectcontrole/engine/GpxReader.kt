package net.trajectcontrole.engine

import java.io.InputStream
import java.time.Instant
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/**
 * Reads the track points of a GPX file as [Fix]es, for replaying recorded drives through the
 * [ZoneTracker]. Points without a time are skipped. Speed is taken from a `<speed>` element
 * (GPX 1.0, or the `<extensions>` OsmAnd writes) when present.
 */
object GpxReader {
    fun readTrack(input: InputStream): List<Fix> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        }
        val doc = factory.newDocumentBuilder().parse(input)
        val points = doc.getElementsByTagNameNS("*", "trkpt")
        val fixes = ArrayList<Fix>(points.length)
        for (i in 0 until points.length) {
            val el = points.item(i) as Element
            val time = el.childText("time") ?: continue
            val speed = el.childText("speed")?.toDoubleOrNull()
            fixes += Fix(
                timeMillis = Instant.parse(time).toEpochMilli(),
                point = GeoPoint(el.getAttribute("lat").toDouble(), el.getAttribute("lon").toDouble()),
                speedMps = speed,
            )
        }
        return fixes.sortedBy { it.timeMillis }
    }

    private fun Element.childText(localName: String): String? {
        val nodes = getElementsByTagNameNS("*", localName)
        return if (nodes.length > 0) nodes.item(0).textContent.trim().ifEmpty { null } else null
    }
}

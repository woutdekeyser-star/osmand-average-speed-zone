package net.trajectcontrole.engine

import java.util.Calendar
import java.util.TimeZone

/** When the app downloads the built-in zone list by itself. */
object NightlyUpdate {
    private const val HOUR = 3

    /**
     * Milliseconds from [now] until the next night's download: 03:00 local time plus
     * [offsetMinutes], which spreads phones out over the hour.
     */
    fun delayMillis(now: Long, offsetMinutes: Int, zone: TimeZone = TimeZone.getDefault()): Long {
        val next = Calendar.getInstance(zone).apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, HOUR)
            set(Calendar.MINUTE, offsetMinutes)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= now) add(Calendar.DAY_OF_YEAR, 1)
        }
        return next.timeInMillis - now
    }

    /**
     * Whether to download right away instead of waiting for the night: nothing was downloaded
     * since the app was installed or updated, so the list in use is the one the app came with.
     */
    fun isDueNow(lastDownload: Long?, appUpdated: Long): Boolean = lastDownload == null || lastDownload < appUpdated
}

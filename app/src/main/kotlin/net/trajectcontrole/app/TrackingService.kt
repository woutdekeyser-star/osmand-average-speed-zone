package net.trajectcontrole.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import net.trajectcontrole.engine.Display
import net.trajectcontrole.engine.DisplayState
import net.trajectcontrole.engine.DriveSimulator
import net.trajectcontrole.engine.Fix
import net.trajectcontrole.engine.GeoPoint
import net.trajectcontrole.engine.ZoneReports
import net.trajectcontrole.engine.ZoneEvent
import net.trajectcontrole.engine.ZoneTracker

/**
 * Foreground service that reads GPS once a second, runs the zone engine and pushes the result to
 * OsmAnd's widgets and to its own notification.
 *
 * It also records one-tap zone reports: "Camera here" (in the notification, or the Report camera
 * widget on OsmAnd's map) saves the current position as the first camera, a second tap the last
 * camera, with the GPS track in between. The report is finished later in [ReportActivity].
 */
class TrackingService : Service() {
    private lateinit var store: ZoneStore
    private lateinit var tracker: ZoneTracker
    private lateinit var bridge: OsmAndBridge
    private lateinit var overlay: ArrowOverlay
    private lateinit var locationManager: LocationManager
    private var lastFixMillis = 0L
    private var summary: String? = null
    private lateinit var reports: ReportStore
    private var lastLocation: Location? = null
    private var tapWaitingForFix = false
    private val reportTrack = mutableListOf<GeoPoint>()
    private var lastTitle = "Waiting for GPS"
    private var lastText: String? = null

    private val zonesChanged: () -> Unit = {
        val zones = store.load()
        tracker.setZones(zones)
        bridge.showZones(zones)
    }

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) = onLocation(location)

        // Required on Android versions before 10, where these have no default implementation.
        @Deprecated("Deprecated in Android")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        store = ZoneStore(this)
        tracker = ZoneTracker(store.load())
        bridge = OsmAndBridge(this, IconFactory(this))
        overlay = ArrowOverlay(this)
        reports = ReportStore(this)
        reports.recordingStart?.let { reportTrack += it.point }
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val simulateZone = intent?.getStringExtra(EXTRA_SIMULATE_ZONE)
        val entryCamera = intent?.getIntExtra(EXTRA_ENTRY_CAMERA, 0) ?: 0
        val exitCamera = intent?.getIntExtra(EXTRA_EXIT_CAMERA, 1) ?: 1
        if (isRunning) {
            simulateZone?.let { startSimulation(it, entryCamera, exitCamera) }
            handleReportAction(intent?.action)
            return START_STICKY
        }

        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification("Waiting for GPS", null), type)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            stopSelf()
            return START_NOT_STICKY
        }
        locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper())
        ZoneStore.listeners += zonesChanged
        bridge.connect()
        bridge.showZones(store.load())
        bridge.show(Display.idle())
        bridge.showReportWidget(reportStatus())
        isRunning = true
        simulateZone?.let { startSimulation(it, entryCamera, exitCamera) }
        handleReportAction(intent?.action)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        locationManager.removeUpdates(listener)
        ZoneStore.listeners -= zonesChanged
        bridge.disconnect()
        overlay.hide()
        isRunning = false
        super.onDestroy()
    }

    private fun onLocation(location: Location) {
        lastLocation = location
        if (tapWaitingForFix) {
            tapWaitingForFix = false
            cameraHere(location)
        } else if (reports.recordingStart != null) {
            val p = GeoPoint(location.latitude, location.longitude)
            val last = reportTrack.lastOrNull()
            if (last == null || ZoneReports.length(listOf(last, p)) >= TRACK_STEP_METERS) reportTrack += p
        }
        if (simulating) return // a simulated drive is running: ignore the real GPS meanwhile
        // A long gap means the previous fix says nothing about how we got here.
        if (lastFixMillis != 0L && location.time - lastFixMillis > GPS_GAP_MILLIS) tracker.reset()
        lastFixMillis = location.time

        handleFix(
            Fix(
                timeMillis = location.time,
                point = GeoPoint(location.latitude, location.longitude),
                speedMps = if (location.hasSpeed()) location.speed.toDouble() else null,
            ),
        )
    }

    // --- One-tap zone report --------------------------------------------------------------------

    private fun handleReportAction(action: String?) {
        when (action) {
            ACTION_CAMERA_HERE -> {
                val loc = lastLocation
                val ageMillis = loc?.let { (SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos) / 1_000_000 }
                if (loc != null && ageMillis != null && ageMillis < FRESH_FIX_MILLIS) {
                    cameraHere(loc)
                } else {
                    tapWaitingForFix = true
                    feedback("Waiting for GPS: the camera is saved at the next position fix.", ok = false)
                }
            }
            ACTION_CANCEL_REPORT -> {
                reports.recordingStart = null
                reportTrack.clear()
                tapWaitingForFix = false
                feedback("Camera report cancelled.", ok = false)
            }
        }
    }

    private fun cameraHere(location: Location) {
        val tap = ReportStore.Tap(
            GeoPoint(location.latitude, location.longitude),
            if (location.hasAccuracy()) location.accuracy.toDouble() else null,
            System.currentTimeMillis(),
        )
        val start = reports.recordingStart
        if (start == null) {
            reports.recordingStart = tap
            reportTrack.clear()
            reportTrack += tap.point
            feedback("First camera saved. Tap Camera here again at the last camera.", ok = true)
            return
        }
        if (ZoneReports.length(listOf(start.point, tap.point)) < MIN_ZONE_METERS) {
            feedback("Still close to the first camera. Tap again at the last camera, or cancel.", ok = false)
            return
        }
        reportTrack += tap.point
        reports.add(ReportStore.Pending("r" + System.currentTimeMillis().toString(36), start, tap, reportTrack.toList()))
        reports.recordingStart = null
        reportTrack.clear()
        feedback("Zone report saved. When you're parked, finish it in the app: speed limit and photos.", ok = true)
    }

    /** A short beep and a toast, so the driver knows the tap worked without looking. */
    private fun feedback(message: String, ok: Boolean) {
        try {
            ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80).apply {
                startTone(if (ok) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_NACK, 300)
                handler.postDelayed({ release() }, 500)
            }
        } catch (_: RuntimeException) {
            // No audio available: the toast is enough.
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        notify(lastTitle, lastText)
        bridge.showReportWidget(reportStatus())
        reportListeners.forEach { it() }
    }

    /** Short state of the one-tap report, for the notification and the OsmAnd widget. */
    private fun reportStatus(): String? = when {
        tapWaitingForFix -> "waiting for GPS"
        reports.recordingStart != null -> "camera 1 saved"
        else -> null
    }

    // --- Simulated drive ------------------------------------------------------------------------

    private val handler = Handler(Looper.getMainLooper())
    private var simulating = false

    private fun startSimulation(zoneId: String, entryCamera: Int, exitCamera: Int) {
        val zone = store.load().flatMap { if (it.bidirectional) listOf(it, it.reversed()) else listOf(it) }
            .firstOrNull { it.id == zoneId } ?: return
        handler.removeCallbacksAndMessages(null)
        simulating = true
        tracker.reset()
        summary = null
        if (entryCamera !in zone.cameras.indices || exitCamera !in zone.cameras.indices || entryCamera == exitCamera) return
        val fixes = DriveSimulator.drive(zone, System.currentTimeMillis(), entryCamera, exitCamera)
        fixes.forEachIndexed { i, sim ->
            handler.postDelayed({
                val f = sim.fix
                bridge.setOsmAndLocation(f.point.lat, f.point.lon, f.speedMps ?: 0.0, sim.bearingDegrees, f.timeMillis)
                handleFix(f)
                if (i == fixes.lastIndex) {
                    simulating = false
                    tracker.reset()
                    lastFixMillis = 0L
                }
            }, fixes[i].fix.timeMillis - fixes[0].fix.timeMillis)
        }
    }

    private fun handleFix(fix: Fix) {
        var state: DisplayState? = null
        for (event in tracker.onFix(fix)) {
            when (event) {
                is ZoneEvent.Entered -> summary = null
                is ZoneEvent.Update -> state = Display.of(event.status)
                is ZoneEvent.Exited -> {
                    summary = Display.finished(event)
                    state = Display.idle()
                }
            }
        }
        if (state == null && tracker.activeZone == null) state = Display.idle()
        state?.let {
            bridge.show(it, fix.point)
            val over = it.overLimit
            if (over == null) overlay.hide() else overlay.show(over, it.deviationLabel)
            val title = if (tracker.activeZone != null) {
                val glyph = if (it.overLimit == true) Display.ARROW_DOWN else Display.ARROW_UP
                "${tracker.activeZone?.name}: $glyph ${it.arrow.value} ${it.arrow.caption}"
            } else {
                summary ?: "No zone"
            }
            notify(title, if (tracker.activeZone != null) "Average ${it.average.value} km/h, limit ${it.limit.value}" else null)
        }
    }

    private fun notify(title: String, text: String?) {
        lastTitle = title
        lastText = text
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, notification(title, text))
    }

    private fun notification(title: String, text: String?): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Zone monitor", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, TrackingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val camera = PendingIntent.getService(
            this, 2, Intent(this, TrackingService::class.java).setAction(ACTION_CAMERA_HERE), PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .addAction(0, "Camera here", camera)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (::reports.isInitialized) {
            reportStatus()?.let { status ->
                builder.setSubText("Zone report: $status")
                val cancel = PendingIntent.getService(
                    this, 3, Intent(this, TrackingService::class.java).setAction(ACTION_CANCEL_REPORT),
                    PendingIntent.FLAG_IMMUTABLE,
                )
                builder.addAction(0, "Cancel report", cancel)
            }
        }
        return builder.build()
    }

    companion object {
        const val ACTION_STOP = "net.trajectcontrole.app.STOP"
        const val ACTION_CAMERA_HERE = "net.trajectcontrole.app.CAMERA_HERE"
        const val ACTION_CANCEL_REPORT = "net.trajectcontrole.app.CANCEL_REPORT"
        const val EXTRA_SIMULATE_ZONE = "simulate_zone"
        const val EXTRA_ENTRY_CAMERA = "entry_camera"
        const val EXTRA_EXIT_CAMERA = "exit_camera"
        private const val CHANNEL_ID = "monitor"
        private const val NOTIFICATION_ID = 1
        private const val GPS_GAP_MILLIS = 30_000L
        private const val FRESH_FIX_MILLIS = 5_000L
        private const val TRACK_STEP_METERS = 10.0
        private const val MIN_ZONE_METERS = 100.0

        /** Called after a one-tap report changed, so the app screen can show it. Main thread only. */
        val reportListeners = mutableListOf<() -> Unit>()

        @Volatile
        var isRunning = false
            private set

        fun start(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, TrackingService::class.java))

        /** Runs a made-up drive through the zone (starts monitoring first if needed). */
        fun simulate(context: Context, zoneId: String, entryCamera: Int = 0, exitCamera: Int = 1) =
            ContextCompat.startForegroundService(
                context,
                Intent(context, TrackingService::class.java)
                    .putExtra(EXTRA_SIMULATE_ZONE, zoneId)
                    .putExtra(EXTRA_ENTRY_CAMERA, entryCamera)
                    .putExtra(EXTRA_EXIT_CAMERA, exitCamera),
            )

        /** One tap on "Camera here": starts monitoring first if needed. */
        fun cameraHere(context: Context) = ContextCompat.startForegroundService(
            context, Intent(context, TrackingService::class.java).setAction(ACTION_CAMERA_HERE),
        )

        fun stop(context: Context) = context.stopService(Intent(context, TrackingService::class.java))
    }
}

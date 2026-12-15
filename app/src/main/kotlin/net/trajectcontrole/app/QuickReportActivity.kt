package net.trajectcontrole.app

import android.app.Activity
import android.os.Bundle

/**
 * Invisible screen behind the "Report camera" widget on OsmAnd's map: passes the tap to the
 * monitor service (which records the camera position) and closes at once, so OsmAnd stays in front.
 */
class QuickReportActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            TrackingService.cameraHere(this)
        } else {
            startActivity(android.content.Intent(this, MainActivity::class.java))
            android.widget.Toast.makeText(this, "Allow location first: tap Start monitoring.", android.widget.Toast.LENGTH_LONG).show()
        }
        finish()
    }
}

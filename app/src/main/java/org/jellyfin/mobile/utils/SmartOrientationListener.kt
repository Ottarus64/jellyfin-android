package org.jellyfin.mobile.utils

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.OrientationEventListener
import org.jellyfin.mobile.utils.extensions.rsUiOrientation

/**
 * Listener that watches the current device orientation.
 * It makes sure that the orientation sensor can still be used (if enabled)
 * after toggling the orientation manually.
 */
class SmartOrientationListener(
    private val activity: Activity,
    /** Romeserver: Hochformat der Oberfläche (Handy) ist gewollt – nie auf „frei“ zurücksetzen (nur der Player darf drehen) */
    private val keepUiPortrait: Boolean = false,
) : OrientationEventListener(activity) {
    override fun onOrientationChanged(orientation: Int) {
        if (!activity.isAutoRotateOn()) return

        val isAtTarget = when (activity.requestedOrientation) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT ->
                !(keepUiPortrait && activity.rsUiOrientation() == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) &&
                    orientation in Constants.ORIENTATION_PORTRAIT_RANGE
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE -> orientation in Constants.ORIENTATION_LANDSCAPE_RANGE
            else -> false
        }
        if (isAtTarget) {
            // Reset to unspecified orientation
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
}

package org.jellyfin.mobile.romeserver

import android.content.Context
import android.net.Uri
import android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
import androidx.core.content.edit
import org.jellyfin.mobile.app.StorageManager
import org.jellyfin.mobile.romeserver.net.RsBridge
import org.jellyfin.mobile.settings.ExternalPlayerPackage
import org.jellyfin.mobile.utils.Constants
import org.jellyfin.mobile.utils.isPackageInstalled
import org.json.JSONArray
import org.json.JSONObject
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

/**
 * Romeserver: die Einstellungen der App (früher eigener Bildschirm „Client-Einstellungen“) – die Webseite zeigt sie in ihren
 * eigenen Einstellungen, einsortiert in die passenden Bereiche. Hier nur Lesen/Schreiben derselben Werte wie bisher.
 */
object RsAppPrefs : KoinComponent {
    private val BOOLS = mapOf(
        Constants.PREF_MUSIC_NOTIFICATION_ALWAYS_DISMISSIBLE to false,
        Constants.PREF_EXOPLAYER_START_LANDSCAPE_VIDEO_IN_LANDSCAPE to false,
        Constants.PREF_EXOPLAYER_ALLOW_SWIPE_GESTURES to true,
        Constants.PREF_EXOPLAYER_REMEMBER_BRIGHTNESS to false,
        Constants.PREF_EXOPLAYER_ALLOW_PRESS_SPEED_UP to true,
        Constants.PREF_EXOPLAYER_ALLOW_BACKGROUND_AUDIO to false,
        Constants.PREF_EXOPLAYER_ALLOW_HORIZONTAL_GESTURE to true,
        Constants.PREF_EXOPLAYER_DIRECT_PLAY_ASS to false,
    )
    private val STRINGS = mapOf(
        Constants.PREF_VIDEO_PLAYER_TYPE to "exoplayer",
        Constants.PREF_EXOPLAYER_NETWORK_BUFFER to Constants.NETWORK_BUFFER_AUTO,
        Constants.PREF_EXTERNAL_PLAYER_APP to ExternalPlayerPackage.SYSTEM_DEFAULT,
    )
    private val PLAYERS = listOf(
        ExternalPlayerPackage.MPV_PLAYER to "mpv",
        ExternalPlayerPackage.MX_PLAYER_FREE to "MX Player",
        ExternalPlayerPackage.MX_PLAYER_PRO to "MX Player Pro",
        ExternalPlayerPackage.VLC_PLAYER to "VLC",
        ExternalPlayerPackage.MPVKT_PLAYER to "mpvKt",
    )

    private fun prefs(context: Context) =
        context.getSharedPreferences("${context.packageName}_preferences", Context.MODE_PRIVATE)

    fun json(context: Context): String {
        val p = prefs(context)
        val o = JSONObject()
        BOOLS.forEach { (k, d) -> o.put(k, p.getBoolean(k, d)) }
        STRINGS.forEach { (k, d) -> o.put(k, p.getString(k, d) ?: d) }
        o.put(Constants.PREF_DOWNLOAD_METHOD, p.getInt(Constants.PREF_DOWNLOAD_METHOD, 0).coerceIn(0, 2))
        val pm = context.packageManager
        val players = JSONArray()
        PLAYERS.forEach { (pkg, name) -> if (pm.isPackageInstalled(pkg)) players.put(JSONObject().put("id", pkg).put("t", name)) }
        o.put("players", players)
        // gewählter Player nicht (mehr) installiert → Systemstandard (wie im alten Bildschirm)
        val ext = o.optString(Constants.PREF_EXTERNAL_PLAYER_APP)
        if (ext != ExternalPlayerPackage.SYSTEM_DEFAULT && !pm.isPackageInstalled(ext)) o.put(Constants.PREF_EXTERNAL_PLAYER_APP, ExternalPlayerPackage.SYSTEM_DEFAULT)
        try {
            val sm: StorageManager = get()
            o.put("storage", sm.getStorageLocation()?.name ?: "")
        } catch (_: Exception) {
            o.put("storage", "")
        }
        return o.toString()
    }

    fun set(context: Context, key: String?, value: String?): Boolean {
        if (key == null || value == null) return false
        val p = prefs(context)
        when {
            BOOLS.containsKey(key) -> {
                val on = value == "true" || value == "1"
                p.edit {
                    putBoolean(key, on)
                    if (key == Constants.PREF_EXOPLAYER_REMEMBER_BRIGHTNESS && !on) putFloat(Constants.PREF_EXOPLAYER_BRIGHTNESS, BRIGHTNESS_OVERRIDE_NONE)
                }
            }
            STRINGS.containsKey(key) -> p.edit { putString(key, value) }
            key == Constants.PREF_DOWNLOAD_METHOD -> {
                val n = value.toIntOrNull()?.takeIf { it in 0..2 } ?: return false
                p.edit { putInt(key, n) }
            }
            else -> return false
        }
        return true
    }

    /** Speicherort gewählt (Ordnerwahl der App) – übernehmen und der Webseite melden */
    fun storagePicked(uri: Uri?) {
        if (uri != null) {
            try {
                val sm: StorageManager = get()
                sm.changeStorageLocation(uri)
            } catch (_: Exception) {
            }
        }
        RsBridge.pushAppPrefs()
    }
}

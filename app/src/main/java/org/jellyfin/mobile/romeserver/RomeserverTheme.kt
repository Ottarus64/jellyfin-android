package org.jellyfin.mobile.romeserver

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import org.jellyfin.mobile.databinding.ExoPlayerControlViewBinding
import org.jellyfin.mobile.databinding.FragmentPlayerBinding
import org.jellyfin.mobile.utils.dip

/**
 * Romeserver: Theme-Farbe der Webseite (Terrakotta, Salbei, Stahlblau, Pflaume, Ocker) auch im Player.
 * Die Webseite meldet sie bei jedem Start und beim Umstellen (NativeInterface.romeserverTheme); gemerkt wird sie
 * dauerhaft, damit der Player sie auch ohne geladene Webseite (z. B. aus einer Benachrichtigung) kennt.
 */
object RomeserverTheme {
    private const val PREFS = "romeserver_theme"
    private const val KEY_ACCENT = "accent"
    private const val KEY_FILL = "fill"
    private const val DEFAULT_ACCENT = "#D97757"
    private const val DEFAULT_FILL = "#BD5D3A"
    private const val RIPPLE = 0x33FFFFFF
    private const val PILL_RADIUS_DP = 24

    private lateinit var appContext: Context

    @Volatile private var accent: Int = Color.parseColor(DEFAULT_ACCENT)

    @Volatile private var fill: Int = Color.parseColor(DEFAULT_FILL)

    fun init(context: Context) {
        appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        accent = parse(prefs.getString(KEY_ACCENT, null)) ?: accent
        fill = parse(prefs.getString(KEY_FILL, null)) ?: fill
    }

    /** Von der Webseite: Akzent (Linien, Balken) und gefüllte Variante (Knöpfe), jeweils #RRGGBB */
    fun update(accentHex: String?, fillHex: String?) {
        val a = parse(accentHex) ?: return
        val f = parse(fillHex) ?: a
        if (a == accent && f == fill) return
        accent = a
        fill = f
        if (::appContext.isInitialized) {
            appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_ACCENT, accentHex)
                .putString(KEY_FILL, fillHex ?: accentHex)
                .apply()
        }
    }

    fun accent(): Int = accent

    /** gefüllte Variante (Knöpfe) */
    fun fill(): Int = fill

    /** Farben im Player setzen (Zeitleiste, Ladeanzeige, Gesten-Balken, „Überspringen“) */
    fun applyToPlayer(player: FragmentPlayerBinding, controls: ExoPlayerControlViewBinding) {
        val accentList = ColorStateList.valueOf(accent)
        controls.exoProgress.setPlayedColor(accent)
        player.loadingIndicator.indeterminateTintList = accentList
        player.gestureOverlayProgress.progressTintList = accentList
        player.seekOverlayProgress.progressTintList = accentList
        val pill = GradientDrawable().apply {
            cornerRadius = player.root.resources.dip(PILL_RADIUS_DP).toFloat()
            setColor(fill)
        }
        player.skipSegmentButton.background = RippleDrawable(ColorStateList.valueOf(RIPPLE), pill, null)
    }

    private fun parse(hex: String?): Int? = try {
        if (hex != null && Regex("^#[0-9A-Fa-f]{6}$").matches(hex)) Color.parseColor(hex) else null
    } catch (e: IllegalArgumentException) {
        null
    }
}

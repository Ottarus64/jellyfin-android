package org.jellyfin.mobile.romeserver

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import androidx.core.content.edit
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import org.json.JSONObject
import timber.log.Timber

/**
 * Romeserver: Untertitel-Stil aus den Einstellungen (Webseite → NativeInterface.romeserverSubStyle).
 * Größe als Anteil der Bildhöhe wie in der Vorschau, Schrift, Stärke, Farbe, Rand, Hintergrund und Abstand unten.
 * Leer = zurückgesetzt: wieder der Stil des Systems (Bedienungshilfen → Untertitel). Untertitel mit eigenem Aussehen
 * (ASS/SSA über libass) zeichnet eine eigene Ansicht – die bleibt unberührt.
 */
object RsSubStyle {
    private const val PREFS = "romeserver_sub"
    private const val KEY = "style"
    private val FAMILIES = setOf("sans-serif", "sans-serif-condensed", "serif", "monospace")

    fun save(context: Context, json: String?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            if (json.isNullOrBlank()) remove(KEY) else putString(KEY, json)
        }
    }

    fun apply(view: SubtitleView) {
        val raw = view.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        if (raw.isNullOrBlank()) {
            view.setUserDefaultStyle()
            view.setUserDefaultTextSize()
            view.setApplyEmbeddedStyles(true)
            view.setApplyEmbeddedFontSizes(true)
            view.setBottomPaddingFraction(SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION)
            return
        }
        try {
            val o = JSONObject(raw)
            val size = o.optInt("size", 100).coerceIn(60, 200)
            val family = o.optString("family", "sans-serif").takeIf { it in FAMILIES } ?: "sans-serif"
            val bold = o.optBoolean("bold", false)
            val color = runCatching { Color.parseColor(o.optString("color", "#FFFFFF")) }.getOrDefault(Color.WHITE)
            val edge = when (o.optString("edge", "shadow")) {
                "none" -> CaptionStyleCompat.EDGE_TYPE_NONE
                "outline" -> CaptionStyleCompat.EDGE_TYPE_OUTLINE
                else -> CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
            }
            val bgAlpha = (o.optInt("bg", 0).coerceIn(0, 100) * 255) / 100
            val pos = o.optInt("pos", 8).coerceIn(0, 30)
            val typeface = Typeface.create(family, if (bold) Typeface.BOLD else Typeface.NORMAL)
            view.setStyle(CaptionStyleCompat(color, Color.argb(bgAlpha, 0, 0, 0), Color.TRANSPARENT, edge, Color.BLACK, typeface))
            view.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * size / 100f)
            view.setBottomPaddingFraction(pos / 100f)
            view.setApplyEmbeddedStyles(false)
            view.setApplyEmbeddedFontSizes(false)
        } catch (e: org.json.JSONException) {
            Timber.w(e, "Romeserver: Untertitel-Stil unlesbar")
        }
    }
}

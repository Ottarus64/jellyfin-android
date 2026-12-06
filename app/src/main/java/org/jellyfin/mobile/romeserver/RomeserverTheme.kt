package org.jellyfin.mobile.romeserver

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import org.jellyfin.mobile.databinding.ExoPlayerControlViewBinding
import org.jellyfin.mobile.databinding.FragmentPlayerBinding
import org.jellyfin.mobile.utils.dip
import org.jellyfin.sdk.model.api.BaseItemDto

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
    private const val SKIP_GLASS = 0xD9282A30.toInt()

    private lateinit var appContext: Context

    @Volatile private var accent: Int = Color.parseColor(DEFAULT_ACCENT)

    @Volatile private var fill: Int = Color.parseColor(DEFAULT_FILL)

    // Romeserver: Farbe nur für den Player – „auto“ (Theme der Webseite), „dyn“ (aus dem Titel) oder eine feste Theme-Farbe
    private const val KEY_PLAYER_MODE = "player_mode"
    private const val KEY_PLAYER_ACCENT = "player_accent"
    private const val KEY_PLAYER_FILL = "player_fill"
    @Volatile private var playerMode: String = "auto"
    @Volatile private var playerFixed: Pair<Int, Int>? = null

    /** im Player gerade verwendete Farben (je nach Einstellung und Titel) */
    @Volatile private var curAccent: Int? = null
    @Volatile private var curFill: Int? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        accent = parse(prefs.getString(KEY_ACCENT, null)) ?: accent
        fill = parse(prefs.getString(KEY_FILL, null)) ?: fill
        playerMode = prefs.getString(KEY_PLAYER_MODE, null) ?: "auto"
        val pa = parse(prefs.getString(KEY_PLAYER_ACCENT, null))
        val pf = parse(prefs.getString(KEY_PLAYER_FILL, null))
        playerFixed = if (pa != null) pa to (pf ?: pa) else null
    }

    /** Von der Webseite (Einstellungen → Player-Farbe): mode = auto | dyn | fix (dann mit Farben #RRGGBB) */
    fun updatePlayer(mode: String?, accentHex: String?, fillHex: String?) {
        val m = when (mode) { "dyn", "fix" -> mode; else -> "auto" }
        val a = parse(accentHex)
        if (m == "fix" && a == null) return
        playerMode = m
        playerFixed = if (m == "fix" && a != null) a to (parse(fillHex) ?: a) else null
        if (::appContext.isInitialized) {
            appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_PLAYER_MODE, m)
                .putString(KEY_PLAYER_ACCENT, if (m == "fix") accentHex else null)
                .putString(KEY_PLAYER_FILL, if (m == "fix") fillHex ?: accentHex else null)
                .apply()
        }
    }

    /** Akzent im Player (Zeitleiste, Kapitel, Menüs) */
    fun playerAccent(): Int = curAccent ?: accent

    /** gefüllte Variante im Player (Überspringen) */
    fun playerFill(): Int = curFill ?: fill

    /** Farbstimmung der Webseite je Titel (dieselbe Farbe wie auf der Detailseite) – Schlüssel: Id ohne Striche, klein */
    private val webMood = object : LinkedHashMap<String, Pair<Int, Int>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Int, Int>>?) = size > 300
    }
    private val NO_MOOD = 0 to 0 // Titel ist farblos → Theme-Farbe

    /** Von der Webseite: ids (durch Komma), Akzent und gefüllte Variante (#RRGGBB; leer = farblos) */
    fun moodFromWeb(ids: String?, accentHex: String?, fillHex: String?) {
        val a = parse(accentHex)
        val v = a?.let { it to (parse(fillHex) ?: it) } ?: NO_MOOD
        synchronized(webMood) { ids.orEmpty().split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.forEach { webMood[it] = v } }
    }

    /** bekannt: Farbe (oder NO_MOOD); unbekannt: null */
    private fun webMoodFor(item: BaseItemDto?): Pair<Int, Int>? {
        item ?: return null
        // (Serie zuerst: Folgen haben immer die Farbe ihrer Serie)
        val keys = listOfNotNull(item.seriesId, item.id).map { it.toString().replace("-", "").lowercase() }
        synchronized(webMood) { for (k in keys) webMood[k]?.let { return it } }
        return null
    }

    /** Farben für einen Titel auflösen (Dynamisch: Farbe der Webseite, sonst aus seinen Bildern; sonst wie eingestellt) */
    fun resolvePlayer(item: BaseItemDto?) {
        val c = when (playerMode) {
            "fix" -> playerFixed
            "dyn" -> when (val known = webMoodFor(item)) {
                null -> RsDynColor.forItem(item)
                NO_MOOD -> null
                else -> known
            }
            else -> null
        }
        curAccent = c?.first
        curFill = c?.second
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

    /** Farben im Player setzen (Zeitleiste, Ladeanzeige, Gesten-Balken, „Überspringen“) – für den gerade gespielten Titel */
    fun applyToPlayer(player: FragmentPlayerBinding, controls: ExoPlayerControlViewBinding, item: BaseItemDto? = null) {
        resolvePlayer(item)
        val a = playerAccent()
        val accentList = ColorStateList.valueOf(a)
        controls.exoProgress.setPlayedColor(a)
        player.loadingIndicator.indeterminateTintList = accentList
        player.gestureOverlayProgress.progressTintList = accentList
        player.seekOverlayProgress.progressTintList = accentList
        player.skipSegmentButton.background = skipBackground(player.root.resources, playerFill())
    }

    /**
     * „Überspringen“: neutrales dunkles Glas, das sich beim Ablaufen von links nach rechts mit der Farbe füllt
     * (keine zweite Farbe, kein anderer Ton derselben Farbe)
     */
    private fun skipBackground(res: android.content.res.Resources, fillColor: Int): RippleDrawable {
        val r = res.dip(PILL_RADIUS_DP).toFloat()
        val base = GradientDrawable().apply { cornerRadius = r; setColor(SKIP_GLASS) }
        val top = GradientDrawable().apply { cornerRadius = r; setColor(fillColor) }
        val clip = android.graphics.drawable.ClipDrawable(top, android.view.Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL).apply { level = 10000 }
        val layers = android.graphics.drawable.LayerDrawable(arrayOf(base, clip)).apply { setId(1, org.jellyfin.mobile.R.id.rs_skip_progress) }
        return RippleDrawable(ColorStateList.valueOf(RIPPLE), layers, null)
    }

    private fun parse(hex: String?): Int? = try {
        if (hex != null && Regex("^#[0-9A-Fa-f]{6}$").matches(hex)) Color.parseColor(hex) else null
    } catch (e: IllegalArgumentException) {
        null
    }
}

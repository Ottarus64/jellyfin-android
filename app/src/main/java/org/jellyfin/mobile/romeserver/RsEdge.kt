package org.jellyfin.mobile.romeserver

import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.WebView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import java.lang.ref.WeakReference
import java.util.Locale

/**
 * Romeserver: Webseite bis unter die Statusleiste (wie bei Affinity – das Bild oben reicht bis zum Rand).
 *
 * Standard wie bisher: die WebView liegt zwischen Status- und Navigationsleiste. Erst wenn die geladene Webseite meldet, dass sie
 * selbst Abstand hält (NativeInterface.romeserverEdge), zieht die WebView nach oben bis unter die Statusleiste; die Höhe der
 * Leiste bekommt die Seite in CSS-Pixeln (als Antwort und bei jeder Änderung über window.__rsSat). Lädt die Seite neu (anderer
 * Server, ältere Webseite), geht es zurück auf den alten Stand – nichts kann unter der Uhr verschwinden.
 */
object RsEdge {
    private const val RACE_MS = 2_500L
    @Volatile var on = false
        private set

    @Volatile private var topPx = 0
    @Volatile private var enabledAt = 0L

    /** Seit wann die Webseite unter den Leisten liegt (0 = nicht) – SplashHandoff wartet darauf */
    val onSince: Long get() = if (on) enabledAt else 0L
    private var webRef: WeakReference<WebView>? = null

    fun install(webView: WebView) {
        on = false                                   // neue WebView (z. B. nach Neustart des Inhalts): erst wieder auf Meldung der Seite
        webRef = WeakReference(webView)
        ViewCompat.setOnApplyWindowInsetsListener(webView) { v, wi ->
            val ins = wi.getInsets(WindowInsetsCompat.Type.systemBars())
            val changed = ins.top != topPx
            topPx = ins.top
            v.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                setMargins(ins.left, if (on) 0 else ins.top, ins.right, ins.bottom)
            }
            if (on && changed) push(v as WebView)
            wi
        }
    }

    private fun cssTop(v: WebView): String {
        val d = v.resources.displayMetrics.density
        return String.format(Locale.ROOT, "%.2f", if (d > 0f) topPx / d else 0f)
    }

    private fun push(v: WebView) {
        val css = cssTop(v)
        v.post { v.evaluateJavascript("window.__rsSat&&window.__rsSat($css)", null) }
    }

    /** Von der Webseite (JS-Thread): an/aus. Antwort: Höhe der Statusleiste in CSS-Pixeln */
    fun enable(want: Boolean): String {
        val v = webRef?.get() ?: return "0"
        if (want) enabledAt = SystemClock.uptimeMillis()
        if (on != want) {
            on = want
            v.post { ViewCompat.requestApplyInsets(v) }
        }
        return cssTop(v)
    }

    /** Neue Seite lädt: zurück auf „zwischen den Leisten“, bis sie sich wieder meldet */
    fun reset(v: WebView, url: String? = null) {
        if (!on) return
        // Die Meldung der neuen Seite kann vor diesem Rückruf ankommen (er läuft verzögert) – dann nicht wieder zurücksetzen
        if (SystemClock.uptimeMillis() - enabledAt < RACE_MS) return
        // (rs-1.0.50) eigene Seite über den Vermittler der App (Neuladen, zurück aus „offline“, nach einem Absturz): sie meldet sich
        // gleich wieder – vorher rutschte die Seite kurz unter die Statusleiste und wieder hinauf, das Startlogo hüpfte. Meldet sie
        // sich nicht (Erweiterung fehlt), geht es nach ein paar Sekunden doch zurück.
        if (url != null && url.startsWith("http://127.0.0.1:")) {
            val since = SystemClock.uptimeMillis()
            v.postDelayed({ if (on && enabledAt < since) { on = false; ViewCompat.requestApplyInsets(v) } }, LATE_MS)
            return
        }
        on = false
        v.post { ViewCompat.requestApplyInsets(v) }
    }

    private const val LATE_MS = 5_000L
}

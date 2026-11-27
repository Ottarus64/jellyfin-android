package org.jellyfin.mobile.romeserver

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreenViewProvider
import org.jellyfin.mobile.R
import timber.log.Timber
import java.lang.ref.WeakReference

/**
 * Romeserver: ein einziges Startbild vom Antippen des App-Symbols bis zur fertigen Startseite.
 *
 * Ablauf:
 *  1. Android zeigt sein Startbild: nur der ruhige Hintergrund, noch kein Zeichen.
 *  2. Sobald die App ihr erstes Bild hat, legt [takeOver] eine gleiche Fläche darüber und nimmt das System-Startbild weg –
 *     sichtbar ändert sich nichts. (Das System-Startbild länger festzuhalten ginge nur, indem die App gar nicht zeichnet –
 *     dann liefe in der Webseite aber auch keine Animation, und sie würde nie „fertig“.)
 *  3. Die Webseite (romeserver-extras) erfährt über [rect], dass die App sie mit leerem Hintergrund übergibt, legt ihr
 *     Startbild auf denselben Hintergrund und meldet sich mit [webShown]. Dann verschwindet die Fläche ohne Übergang, und
 *     die Startbild-Animation (Ring, Dreieck, Schriftzug) läuft von Anfang an. Sie bleibt, bis die Startseite fertig ist,
 *     und fliegt dann zum Logo in der Leiste.
 *  4. Meldet sich die Webseite nicht (ältere Skripte, Anmeldung, Fehler), blendet die Fläche weich aus.
 */
object SplashHandoff {
    private const val MAX_HOLD_MS = 12_000L // Notbremse
    private const val CONNECT_GRACE_MS = 4_000L // so lange ohne Verbindung → Ebene weg (Ladeanzeige/„Anderer Server“ sichtbar)
    private const val WEB_GRACE_MS = 6_000L // so lange nach dem Verbinden ohne Meldung der Webseite → weich ausblenden
    private const val FADE_OUT_MS = 220L

    private val main = Handler(Looper.getMainLooper())
    private var overlay: View? = null

    @Volatile private var active = false

    private var connectedAt = 0L
    private var webRef: WeakReference<WebView>? = null

    /** Android-Startbild geht – gleiche Fläche übernimmt. */
    fun takeOver(activity: Activity, provider: SplashScreenViewProvider) {
        try {
            val decor = activity.window.decorView as ViewGroup
            val layer = View(activity).apply {
                setBackgroundColor(ContextCompat.getColor(activity, R.color.theme_background))
                isClickable = true // nichts antippen, was man nicht sieht
                elevation = 1000f
            }
            decor.addView(layer, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            provider.remove()
            overlay = layer
            active = true
            main.postDelayed({ release(fade = true) }, MAX_HOLD_MS)
            main.postDelayed({ if (connectedAt == 0L) release(fade = true) }, CONNECT_GRACE_MS)
        } catch (e: RuntimeException) {
            Timber.e(e, "Splash handoff failed")
            provider.remove()
            release(fade = false)
        }
    }

    /** WebView merken (für spätere Erweiterungen; die Übergabe braucht keine Lage mehr). */
    fun attachWebView(webView: WebView) {
        webRef = WeakReference(webView)
    }

    /** Webseite ist geladen (Hauptskript angefordert); die WebView blendet jetzt ein. */
    fun onConnected() = main.post {
        if (connectedAt != 0L) return@post
        connectedAt = SystemClock.uptimeMillis()
        if (active) main.postDelayed({ release(fade = true) }, WEB_GRACE_MS)
    }

    /**
     * Für die Webseite: übergibt die App gerade ein leeres Startbild? Dann "{\"plain\":1}" (die Webseite spielt ihre
     * Startbild-Animation auf demselben Hintergrund ab), sonst "". (Aus dem JavaScript-Thread – nur Merker lesen.)
     */
    fun rect(): String = if (active) "{\"plain\":1}" else ""

    /**
     * Die Webseite zeigt ihr Startbild. seamless = auf demselben Hintergrund → Fläche ohne Übergang weg;
     * sonst (kein eigenes Startbild) weich ausblenden.
     */
    fun webShown(seamless: Boolean) = main.post {
        // (blendet die WebView beim Verbinden noch ein, sieht man das nicht: ihr Startbild beginnt auf demselben leeren Grund)
        if (active) release(fade = !seamless)
    }

    /** Ebene weg – sofort oder weich. */
    fun release(fade: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { release(fade) }
            return
        }
        val layer = overlay ?: return
        overlay = null
        active = false
        main.removeCallbacksAndMessages(null)
        if (fade) {
            layer.animate().alpha(0f).setDuration(FADE_OUT_MS).withEndAction { (layer.parent as? ViewGroup)?.removeView(layer) }.start()
        } else {
            (layer.parent as? ViewGroup)?.removeView(layer)
        }
    }
}

package org.jellyfin.mobile.romeserver

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreenViewProvider
import org.jellyfin.mobile.R
import timber.log.Timber
import java.lang.ref.WeakReference
import java.util.Locale

/**
 * Romeserver: ein einziges Startbild vom Antippen des App-Symbols bis zur fertigen Startseite.
 *
 * Ablauf:
 *  1. Android zeigt sein Startbild (Hintergrund + Zeichen).
 *  2. Sobald die App ihr erstes Bild hat, legt [takeOver] eine identische Ebene darüber und nimmt das System-Startbild weg –
 *     sichtbar ändert sich nichts. (Das System-Startbild länger festzuhalten ginge nur, indem die App gar nicht zeichnet –
 *     dann liefe in der Webseite aber auch keine Animation, und sie würde nie „fertig“.)
 *  3. Die Webseite (romeserver-extras) fragt mit [rect] nach, wo das Zeichen liegt, zeigt ihr Startbild an genau derselben
 *     Stelle und meldet sich mit [webShown]. Dann verschwindet die Ebene ohne Übergang – darunter steht dasselbe Bild.
 *     Das Startbild der Webseite bleibt, bis die Startseite fertig ist, und fliegt dann zum Logo in der Leiste.
 *  4. Meldet sich die Webseite nicht (ältere Skripte, Anmeldung, Fehler), blendet die Ebene weich aus.
 */
object SplashHandoff {
    // Lage des Zeichens in ic_splash.xml (Zeichenfläche 1024): Gruppe verschoben um LOGO_TX/LOGO_TY, verkleinert um LOGO_SCALE.
    // Die Webseite zeichnet das Logo im Ausschnitt 10…502 (viewBox="10 10 492 492") – genau diesen Ausschnitt geben wir weiter.
    private const val VIEWPORT = 1024f
    private const val LOGO_SCALE = 0.82f
    private const val LOGO_TX = 302.08f
    private const val LOGO_TY = 291.08f
    private const val BOX_START = 10f
    private const val BOX_END = 502f

    private const val MAX_HOLD_MS = 12_000L // Notbremse
    private const val CONNECT_GRACE_MS = 4_000L // so lange ohne Verbindung → Ebene weg (Ladeanzeige/„Anderer Server“ sichtbar)
    private const val WEB_GRACE_MS = 6_000L // so lange nach dem Verbinden ohne Meldung der Webseite → weich ausblenden
    private const val WEB_FADE_IN_MS = 360L // WebView blendet beim Verbinden 300 ms ein (View.fadeIn)
    private const val FADE_OUT_MS = 220L

    private val main = Handler(Looper.getMainLooper())
    private var overlay: View? = null
    private var holdStart = 0L

    // Zeichen auf dem Bildschirm (Pixel) und Lage der WebView – für die Umrechnung in Webseiten-Pixel
    @Volatile private var logoLeft = 0f
    @Volatile private var logoTop = 0f
    @Volatile private var logoSize = 0f
    @Volatile private var webX = 0
    @Volatile private var webY = 0
    @Volatile private var webLaidOut = false
    @Volatile private var density = 1f
    @Volatile private var active = false

    private var connectedAt = 0L
    private var webRef: WeakReference<WebView>? = null

    /** Android-Startbild geht – identische Ebene übernimmt. */
    fun takeOver(activity: Activity, provider: SplashScreenViewProvider) {
        try {
            val decor = activity.window.decorView as ViewGroup
            val icon = provider.iconView
            val iconLoc = IntArray(2).also(icon::getLocationOnScreen)
            val decorLoc = IntArray(2).also(decor::getLocationOnScreen)
            val w = icon.width
            val h = icon.height
            if (w <= 0 || h <= 0) {
                provider.remove()
                return
            }
            val layer = FrameLayout(activity).apply {
                setBackgroundColor(ContextCompat.getColor(activity, R.color.theme_background))
                isClickable = true // nichts antippen, was man nicht sieht
                elevation = 1000f
            }
            val image = ImageView(activity).apply {
                setImageResource(R.drawable.ic_splash)
                scaleType = ImageView.ScaleType.FIT_XY
            }
            layer.addView(
                image,
                FrameLayout.LayoutParams(w, h).apply {
                    leftMargin = iconLoc[0] - decorLoc[0]
                    topMargin = iconLoc[1] - decorLoc[1]
                },
            )
            decor.addView(layer, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            provider.remove()

            val k = w / VIEWPORT
            density = activity.resources.displayMetrics.density
            logoLeft = iconLoc[0] + (LOGO_TX + LOGO_SCALE * BOX_START) * k
            logoTop = iconLoc[1] + (LOGO_TY + LOGO_SCALE * BOX_START) * (h / VIEWPORT)
            logoSize = LOGO_SCALE * (BOX_END - BOX_START) * k
            overlay = layer
            active = true
            holdStart = SystemClock.uptimeMillis()
            main.postDelayed({ release(fade = true) }, MAX_HOLD_MS)
            main.postDelayed({ if (connectedAt == 0L) release(fade = true) }, CONNECT_GRACE_MS)
        } catch (e: RuntimeException) {
            Timber.e(e, "Splash handoff failed")
            provider.remove()
            release(fade = false)
        }
    }

    /** WebView merken (Lage auf dem Bildschirm, für [rect]). */
    fun attachWebView(webView: WebView) {
        webRef = WeakReference(webView)
        val update = {
            val loc = IntArray(2).also(webView::getLocationOnScreen)
            webX = loc[0]
            webY = loc[1]
            webLaidOut = webView.width > 0
        }
        webView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> update() }
        webView.post { update() }
    }

    /** Webseite ist geladen (Hauptskript angefordert); die WebView blendet jetzt ein. */
    fun onConnected() = main.post {
        if (connectedAt != 0L) return@post
        connectedAt = SystemClock.uptimeMillis()
        if (active) main.postDelayed({ release(fade = true) }, WEB_GRACE_MS)
    }

    /**
     * Für die Webseite: wo liegt das Zeichen? JSON in Webseiten-Pixeln relativ zur WebView, oder "" ohne Startbild.
     * (Wird aus dem JavaScript-Thread aufgerufen – nur gemerkte Werte lesen.)
     */
    fun rect(): String {
        if (!active || !webLaidOut || logoSize <= 0f) return ""
        val d = density
        return String.format(
            Locale.ROOT,
            "{\"x\":%.2f,\"y\":%.2f,\"w\":%.2f}",
            (logoLeft - webX) / d,
            (logoTop - webY) / d,
            logoSize / d,
        )
    }

    /**
     * Die Webseite zeigt ihr Startbild. seamless = an derselben Stelle wie unseres → Ebene ohne Übergang weg;
     * sonst (kein eigenes Startbild) weich ausblenden.
     */
    fun webShown(seamless: Boolean) = main.post {
        if (!active) return@post
        // Die WebView blendet beim Verbinden noch ein – erst danach steht ihr Bild wirklich da
        val wait = if (connectedAt == 0L) WEB_FADE_IN_MS else connectedAt + WEB_FADE_IN_MS - SystemClock.uptimeMillis()
        if (wait > 0) main.postDelayed({ release(fade = !seamless) }, wait) else release(fade = !seamless)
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

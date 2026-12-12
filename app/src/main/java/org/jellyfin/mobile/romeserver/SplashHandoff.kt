package org.jellyfin.mobile.romeserver

import android.app.Activity
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import android.view.ViewTreeObserver
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreenViewProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import org.jellyfin.mobile.R
import org.jellyfin.mobile.romeserver.net.RsBridge
import timber.log.Timber
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit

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

    // ---- Zurück nach längerer Pause ----
    // Nach einer Pause (Handy: 3 min – romeserver-extras, idleLimit) zeigt die Webseite beim Zurückkommen wieder ihr
    // Startbild und setzt die Startseite dahinter zurück. Früher sah man beim Zurückkommen zuerst noch die alte Seite
    // aufblitzen. Jetzt liegt der ruhige Grund schon im Hintergrund über der App, sobald die Pause lang genug ist (ab
    // Android 13 zeigt dann auch das System beim Zurückwechseln kein Foto der alten Seite mehr); kam der Zeitgeber nicht
    // dran (App eingefroren), legt [onForeground] ihn noch vor dem ersten Bild. Die Webseite meldet sich mit [resumeDone],
    // sobald ihr Startbild darauf steht (dann ohne Übergang weg).
    private const val IDLE_MS = 3 * 60_000L + 5_000L // (ein paar Sekunden nach der Webseite – sie entscheidet)
    private const val RESUME_HOLD_MS = 3_000L // Notbremse, falls die Webseite sich nicht meldet (ältere Skripte)
    private var backgroundAt = 0L
    private var idleTarget: WeakReference<Activity>? = null
    private val idleHandler = Handler(Looper.getMainLooper())
    private var resumeCover = false

    /** Darf die Webseite nach der Pause ihr Startbild zeigen? (Sie meldet es beim Verlassen; ältere Skripte: ja) */
    @Volatile var idleOk = true

    // ---- (rs-1.0.36) Nach langer Pause: die Seite im Hintergrund ganz schließen ----
    // Ein Grund über der App reicht nicht: beim Zurückwechseln zeigt Android zuerst sein eigenes Foto der App, wie man sie verlassen
    // hat (die alte Startseite), und erst danach das erste Bild der App. Dieses Foto lässt sich nachträglich nicht mehr ändern.
    // Ist die Seite dagegen geschlossen, zeigt Android beim Öffnen sein Startbild (derselbe ruhige Grund) – und die App startet
    // frisch mit ihrem Startbild: genau wie beim normalen Start, die Startseite steht danach am Anfang. Nicht, wenn gerade etwas
    // läuft (Musik über die Webseite) oder die Webseite „nicht jetzt“ gesagt hat (offener Dialog …) – dann wie bisher der Grund.
    // Der Zeitgeber läuft zweimal: in der App und über Android (WorkManager) – eine eingefrorene App weckt Android dafür auf.
    private const val IDLE_WORK = "rs-idle-reset"
    private const val IDLE_SETTLE_MS = 400L     // (gleich danach doch zurückgekommen? dann nicht schließen)
    private var idleFinished = false

    /** Läuft gerade etwas, das nicht abbrechen darf? (setzt MainActivity: Wiedergabe über die Webseite) */
    @Volatile var busyCheck: (() -> Boolean)? = null

    private val idleRun = Runnable { idleFire() }

    /** Pause ist lang genug (App-Zeitgeber oder [RsIdleWorker]) – kurz abwarten, ob die App nicht gerade zurückkommt */
    fun idleFire() {
        idleHandler.removeCallbacks(idleFinishRun)
        if (idleTarget?.get() != null) idleHandler.postDelayed(idleFinishRun, IDLE_SETTLE_MS)
    }

    private val idleFinishRun = Runnable {
        val activity = idleTarget?.get() ?: return@Runnable
        if (backgroundAt == 0L || activity.isFinishing || activity.isDestroyed) return@Runnable
        if (ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@Runnable
        if (SystemClock.elapsedRealtime() - backgroundAt < IDLE_MS - 1_000L) return@Runnable
        val busy = runCatching { busyCheck?.invoke() == true }.getOrDefault(true)
        if (!idleOk || busy) {
            if (!busy) return@Runnable
            placeResumeCover(activity)
            return@Runnable
        }
        Timber.i("Romeserver: lange Pause – Seite geschlossen, nächstes Öffnen startet frisch")
        idleFinished = true
        idleTarget = null
        cancelIdleWork(activity)
        activity.finish()
    }

    private fun scheduleIdleWork(activity: Activity) = runCatching {
        val req = OneTimeWorkRequestBuilder<RsIdleWorker>().setInitialDelay(IDLE_MS + 5_000L, TimeUnit.MILLISECONDS).build()
        WorkManager.getInstance(activity.applicationContext).enqueueUniqueWork(IDLE_WORK, ExistingWorkPolicy.REPLACE, req)
    }.onFailure { Timber.d(it, "Romeserver: Pausen-Zeitgeber über Android nicht möglich") }

    private fun cancelIdleWork(activity: Activity) = runCatching {
        WorkManager.getInstance(activity.applicationContext).cancelUniqueWork(IDLE_WORK)
    }

    private fun placeResumeCover(activity: Activity) {
        if (active || !idleOk || activity.isFinishing || RsBridge.offlinePageVisible) return
        try {
            val decor = activity.window.decorView as ViewGroup
            val layer = View(activity).apply {
                setBackgroundColor(ContextCompat.getColor(activity, R.color.rs_splash_bg))
                isClickable = true
                elevation = 1000f
            }
            decor.addView(layer, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            overlay = layer
            active = true
            resumeCover = true
            connectedAt = SystemClock.uptimeMillis()
            previewShots(activity, enabled = false)
        } catch (e: RuntimeException) {
            Timber.e(e, "Resume cover failed")
        }
    }

    /** Foto der App für „Zuletzt verwendet“ / das Zurückwechseln: während der Grund liegt, keins von der alten Seite */
    private fun previewShots(activity: Activity, enabled: Boolean) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) activity.setRecentsScreenshotEnabled(enabled)
        } catch (e: RuntimeException) {
            Timber.d(e, "Romeserver: Vorschaubild nicht umschaltbar")
        }
    }

    /**
     * (rs-1.0.54) Gleich beim Anlegen der Seite: die ruhige Fläche liegt schon, bevor die App ihr erstes Bild zeigt.
     * Zeigt Android beim Öffnen kein eigenes Startbild – etwa nach einem Update (die App läuft in ihrer alten Aufgabe neu an,
     * Android zeigt dann sein Foto statt des Startbilds) –, kam [takeOver] nie: man sah die Webseite leer und ungestylt
     * aufblitzen, bis ihr Startbild stand. Mit Startbild ändert sich nichts (gleiche Fläche, [takeOver] nimmt es nur weg).
     */
    private var startCovered = false

    fun coverAtStart(activity: Activity) {
        if (active || activity.isFinishing) return
        startCovered = true
        try {
            val decor = activity.window.decorView as ViewGroup
            val layer = View(activity).apply {
                setBackgroundColor(ContextCompat.getColor(activity, R.color.rs_splash_bg))
                isClickable = true
                elevation = 1000f
            }
            decor.addView(layer, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            overlay = layer
            active = true
            connectedAt = 0L
            webGraceMs = WEB_GRACE_MS
            main.postDelayed({ if (overlay === layer) release(fade = true) }, MAX_HOLD_MS)
            main.postDelayed({ if (overlay === layer && connectedAt == 0L) release(fade = true) }, CONNECT_GRACE_MS)
        } catch (e: RuntimeException) {
            Timber.e(e, "Start cover failed")
            startCovered = false
        }
        previewShots(activity, enabled = true)      // (nach einem Update wieder Vorschaubilder – siehe [beforeUpdate])
    }

    /**
     * (rs-1.0.54) Update wird installiert: Android beendet die App gleich. Kein Foto der jetzigen Seite mehr für das
     * nächste Öffnen (ab Android 13) – sonst blitzte die alte Seite auf, bevor das Startbild kam.
     */
    fun beforeUpdate(activity: Activity) = main.post { previewShots(activity, enabled = false) }

    /** Installation abgebrochen/gescheitert: Vorschaubilder wieder an. */
    fun updateAborted(activity: Activity) = main.post { if (!resumeCover) previewShots(activity, enabled = true) }

    // ---- (rs-1.0.54) Zurückkommen: das erste Bild erst, wenn die WebView ihren Inhalt hat ----
    // Nach einer Weile im Hintergrund wirft die WebView ihr fertiges Bild weg. Beim Zurückwechseln zeichnete die App sofort –
    // die WebView aber noch leer (dunkler Grund): Android blendete sein Foto der App in diesen Grund über, dann sprang der Inhalt
    // herein (kurzes dunkles Blitzen). Jetzt wartet das erste Bild, bis die WebView meldet, dass ihr Inhalt fertig ist –
    // so lange bleibt Androids Foto stehen, und es geht nahtlos weiter. Höchstens [GATE_MAX_MS].
    private const val GATE_MAX_MS = 450L
    private val gateHandler = Handler(Looper.getMainLooper())

    fun holdFirstFrame(activity: Activity) {
        if (active) return
        val wv = webRef?.get() ?: return
        if (!wv.isAttachedToWindow || wv.visibility != View.VISIBLE) return
        val decor = activity.window.decorView
        val gate = object : ViewTreeObserver.OnPreDrawListener {
            var open = false
            override fun onPreDraw(): Boolean = open
        }
        decor.viewTreeObserver.addOnPreDrawListener(gate)
        val finish = Runnable {
            if (gate.open) return@Runnable
            gate.open = true
            gateHandler.removeCallbacksAndMessages(null)
            decor.viewTreeObserver.removeOnPreDrawListener(gate)
            decor.invalidate()
        }
        gateHandler.postDelayed(finish, GATE_MAX_MS)
        try {
            wv.postVisualStateCallback(
                SystemClock.uptimeMillis(),
                object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        gateHandler.post(finish)
                    }
                },
            )
        } catch (e: RuntimeException) {
            Timber.d(e, "Romeserver: WebView-Bild nicht abzuwarten")
            finish.run()
        }
        gateOpen = finish
    }

    private var gateOpen: Runnable? = null

    /** Seite geht wieder weg, bevor das Bild kam: Sperre auf jeden Fall lösen. */
    fun releaseFirstFrame() {
        gateOpen?.run()
        gateOpen = null
    }

    /** Android-Startbild geht – gleiche Fläche übernimmt. */
    fun takeOver(activity: Activity, provider: SplashScreenViewProvider) {
        if (startCovered) {
            // (rs-1.0.54) die Fläche liegt schon seit [coverAtStart] (oder ist schon an die Webseite übergeben) – nur das
            // System-Startbild wegnehmen
            startCovered = false
            provider.remove()
            return
        }
        try {
            val decor = activity.window.decorView as ViewGroup
            val layer = View(activity).apply {
                setBackgroundColor(ContextCompat.getColor(activity, R.color.rs_splash_bg))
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

    // ---- Nach der Serverwahl / vor einem Neuladen ----
    // Die Webseite lädt dann zum ersten Mal (nichts im Zwischenspeicher): ohne Fläche sah man die Anmeldeseite erst
    // ungestylt und ein paar Sekunden später sprang alles (Logo, Plakatwand) hinein. Jetzt liegt derselbe ruhige Grund
    // darüber, bis die Webseite ihr Startbild zeigt ([webShown]) – das baut sich darauf auf und gibt die fertige Seite frei.
    private const val COVER_CONNECT_MS = 9_000L // erstes Laden über das Netz darf länger dauern
    private const val COVER_WEB_GRACE_MS = 9_000L
    private var webGraceMs = WEB_GRACE_MS

    /** Ruhige Fläche über die App legen (ohne Übergang – der Inhalt darunter ist schon ausgeblendet oder gleich dunkel). */
    fun cover(activity: Activity) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { cover(activity) }
            return
        }
        if (active || activity.isFinishing) return
        try {
            val decor = activity.window.decorView as ViewGroup
            val layer = View(activity).apply {
                setBackgroundColor(ContextCompat.getColor(activity, R.color.rs_splash_bg))
                isClickable = true
                elevation = 1000f
            }
            decor.addView(layer, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            overlay = layer
            active = true
            connectedAt = 0L
            webGraceMs = COVER_WEB_GRACE_MS
            main.postDelayed({ if (overlay === layer) release(fade = true) }, MAX_HOLD_MS)
            main.postDelayed({ if (overlay === layer && connectedAt == 0L) release(fade = true) }, COVER_CONNECT_MS)
        } catch (e: RuntimeException) {
            Timber.e(e, "Cover failed")
        }
    }

    /** Neu laden steht an (z. B. Erweiterung fehlte nach der Anmeldung): Fläche, bis das Startbild der Webseite steht. */
    fun coverForReload(activity: Activity) = main.post {
        cover(activity)
        // die Seite ist schon verbunden – ab jetzt zählt die Wartezeit auf ihr Startbild
        if (active) {
            connectedAt = SystemClock.uptimeMillis()
            val layer = overlay
            main.postDelayed({ if (overlay === layer) release(fade = true) }, COVER_WEB_GRACE_MS)
        }
    }

    // ---- Bild vom Verlassen ----
    // Android beendet im Hintergrund manchmal den Inhalt der WebView (Speicher knapp). Beim Zurückkommen zeigt Android
    // zuerst sein Foto der Seite vom Verlassen, dann lud die Seite neu: kurz leer, dann die Startanimation – die alte Seite
    // blitzte auf. Jetzt merkt sich die App beim Verlassen selbst dieses Bild (halbe Auflösung) und legt es nach dem Neustart
    // der WebView genau so wieder hin; sobald die Startanimation darunter steht, blendet es weich in sie über.
    private const val SHOT_FADE_MS = 320L
    private const val SHOT_MAX_AGE_MS = 6 * 60 * 60_000L
    private var lastShot: Bitmap? = null
    private var lastShotAt = 0L
    private var shotCover = false

    /** Beim Verlassen (onPause, Webseite sichtbar): Bild des Fensters merken. */
    fun captureOnLeave(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || active) return
        val window = activity.window
        val decor = window.decorView
        val w = decor.width / 2
        val h = decor.height / 2
        if (w <= 0 || h <= 0) return
        val bmp = try {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        } catch (e: OutOfMemoryError) {
            return
        }
        try {
            PixelCopy.request(
                window,
                bmp,
                { result ->
                    if (result == PixelCopy.SUCCESS) {
                        lastShot = bmp
                        lastShotAt = SystemClock.elapsedRealtime()
                    }
                },
                main,
            )
        } catch (e: IllegalArgumentException) {
            Timber.d(e, "Romeserver: Bild vom Verlassen nicht möglich")
        }
    }

    /** WebView startet neu: das gemerkte Bild genau so wieder hinlegen (sonst ruhige Fläche). */
    fun coverWithShot(activity: Activity) {
        val shot = lastShot?.takeIf { SystemClock.elapsedRealtime() - lastShotAt < SHOT_MAX_AGE_MS }
        if (shot == null || active || activity.isFinishing) {
            cover(activity)
            return
        }
        try {
            val decor = activity.window.decorView as ViewGroup
            val layer = FrameLayout(activity).apply {
                setBackgroundColor(ContextCompat.getColor(activity, R.color.rs_splash_bg))
                isClickable = true
                elevation = 1000f
            }
            layer.addView(
                ImageView(activity).apply {
                    setImageBitmap(shot)
                    scaleType = ImageView.ScaleType.FIT_XY
                },
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
            decor.addView(layer, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            overlay = layer
            active = true
            shotCover = true
            connectedAt = 0L
            webGraceMs = COVER_WEB_GRACE_MS
            main.postDelayed({ if (overlay === layer) release(fade = true) }, MAX_HOLD_MS)
            main.postDelayed({ if (overlay === layer && connectedAt == 0L) release(fade = true) }, COVER_CONNECT_MS)
        } catch (e: RuntimeException) {
            Timber.e(e, "Shot cover failed")
            cover(activity)
        }
    }

    /** App wieder im Vordergrund: lag das Bild vom Verlassen schon im Hintergrund, zählen die Notbremsen ab jetzt. */
    fun onStart() {
        if (!active || !shotCover) return
        val layer = overlay ?: return
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ if (overlay === layer) release(fade = true) }, MAX_HOLD_MS)
        main.postDelayed({ if (overlay === layer) release(fade = true) }, COVER_WEB_GRACE_MS)
    }

    /** App geht in den Hintergrund (webVisible: die Webseite ist zu sehen, nicht Player/Verbinden). */
    fun onBackground(activity: Activity, webVisible: Boolean) {
        if (activity.isFinishing) return
        backgroundAt = SystemClock.elapsedRealtime()
        idleHandler.removeCallbacks(idleRun)
        idleHandler.removeCallbacks(idleFinishRun)
        idleTarget = null
        if (!webVisible) { cancelIdleWork(activity); return }
        idleTarget = WeakReference(activity)
        idleHandler.postDelayed(idleRun, IDLE_MS)
        scheduleIdleWork(activity)
    }

    /** App kommt zurück (onStart, vor dem ersten Bild): nach langer Pause liegt der Grund – oder kommt jetzt noch. */
    fun onForeground(activity: Activity, webVisible: Boolean) {
        val away = if (backgroundAt == 0L) 0L else SystemClock.elapsedRealtime() - backgroundAt
        backgroundAt = 0L
        idleHandler.removeCallbacks(idleRun)
        idleHandler.removeCallbacks(idleFinishRun)
        idleTarget = null
        cancelIdleWork(activity)
        if (idleFinished) { idleFinished = false; return }        // frisch gestartet: normales Startbild, kein Grund extra
        if (!resumeCover && webVisible && away >= IDLE_MS) placeResumeCover(activity)
        if (!resumeCover) return
        val layer = overlay
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ if (overlay === layer) release(fade = true) }, RESUME_HOLD_MS)
    }

    /** Webseite nach dem Zurückkommen: ihr Startbild steht (booted) → Fläche sofort weg; kein Startbild → weich weg. */
    fun resumeDone(booted: Boolean) = main.post {
        // (meldet sich die Webseite noch aus dem Hintergrund, bleibt der Grund liegen)
        if (active && (resumeCover || booted)) release(fade = !booted)
    }

    /** WebView merken (für spätere Erweiterungen; die Übergabe braucht keine Lage mehr). */
    fun attachWebView(webView: WebView) {
        webRef = WeakReference(webView)
    }

    /** Webseite ist geladen (Hauptskript angefordert); die WebView blendet jetzt ein. */
    fun onConnected() = main.post {
        if (connectedAt != 0L) return@post
        connectedAt = SystemClock.uptimeMillis()
        val layer = overlay
        if (active) main.postDelayed({ if (overlay === layer) release(fade = true) }, webGraceMs)
    }

    /**
     * Für die Webseite: übergibt die App gerade ein leeres Startbild? Dann "{\"plain\":1}" (die Webseite spielt ihre
     * Startbild-Animation auf demselben Hintergrund ab), sonst "". (Aus dem JavaScript-Thread – nur Merker lesen.)
     */
    fun rect(): String = if (active) "{\"plain\":1,\"bg\":\"$SPLASH_BG\"}" else ""

    /** Ton des Startbilds (für alle Startbilder der Webseite in der App – auch beim Zurückkommen nach langer Pause) */
    const val SPLASH_BG = "#0B0C0E"

    /**
     * Die Webseite zeigt ihr Startbild. seamless = auf demselben Hintergrund → Fläche ohne Übergang weg;
     * sonst (kein eigenes Startbild) weich ausblenden.
     */
    fun webShown(seamless: Boolean) = main.post {
        // (blendet die WebView beim Verbinden noch ein, sieht man das nicht: ihr Startbild beginnt auf demselben leeren Grund)
        // Liegt das Bild vom Verlassen darüber: weich in die Startanimation überblenden
        if (!active) return@post
        val fade = !seamless || shotCover
        // (rs-1.0.44) erst weg, wenn die Webseite auch unter Status- und Navigationsleiste liegt (RsEdge) – vorher stand dort
        // noch der hellere Grund der App, und die Leisten blitzten einen Moment lang auf
        whenEdgeReady(SystemClock.uptimeMillis() + EDGE_WAIT_MS) { if (active) release(fade) }
    }

    private const val EDGE_WAIT_MS = 700L
    private const val EDGE_SETTLE_MS = 60L

    private fun whenEdgeReady(deadline: Long, go: () -> Unit) {
        val v = webRef?.get()
        val now = SystemClock.uptimeMillis()
        val since = RsEdge.onSince
        if (v == null || now >= deadline || (since > 0L && now - since >= EDGE_SETTLE_MS)) {
            // (ein Bild abwarten, damit die neue Lage der WebView auch gezeichnet ist)
            if (v != null && since > 0L) v.postOnAnimation { go() } else go()
            return
        }
        main.postDelayed({ whenEdgeReady(deadline, go) }, 16L)
    }

    /** Ebene weg – sofort oder weich. */
    fun release(fade: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { release(fade) }
            return
        }
        val layer = overlay ?: return
        val fadeMs = if (shotCover) SHOT_FADE_MS else FADE_OUT_MS
        overlay = null
        active = false
        shotCover = false
        if (resumeCover) {
            resumeCover = false
            (layer.context as? Activity)?.let { previewShots(it, enabled = true) }
        }
        webGraceMs = WEB_GRACE_MS
        main.removeCallbacksAndMessages(null)
        if (fade) {
            layer.animate().alpha(0f).setDuration(fadeMs).withEndAction { (layer.parent as? ViewGroup)?.removeView(layer) }.start()
        } else {
            (layer.parent as? ViewGroup)?.removeView(layer)
        }
    }
}

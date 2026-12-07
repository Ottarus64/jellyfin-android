package org.jellyfin.mobile.romeserver

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import org.jellyfin.mobile.R
import java.lang.ref.WeakReference

/**
 * Romeserver: Grundfarbe der Webseite (Theme bzw. „Überall farbig“) auch hinter Status- und Navigationsleiste.
 * Die Webseite liegt zwischen den Leisten; dahinter steht die Fläche des Fragments – die bekommt dieselbe Farbe,
 * weich überblendet (wie die Seite selbst).
 */
object RsBarBg {
    private const val FADE_MS = 320L
    private var anim: ValueAnimator? = null
    private var target: Int? = null
    private var viewRef: WeakReference<View>? = null

    fun set(activity: Activity, hex: String?) {
        if (hex.isNullOrBlank()) return
        val c = try { Color.parseColor(hex) } catch (e: IllegalArgumentException) { return }
        activity.runOnUiThread {
            val root = (activity.findViewById<ViewGroup>(R.id.fragment_container)?.getChildAt(0)) ?: return@runOnUiThread
            if (target == c && viewRef?.get() === root) return@runOnUiThread
            target = c
            viewRef = WeakReference(root)
            val from = (root.background as? ColorDrawable)?.color ?: c
            anim?.cancel()
            if (from == c) { root.setBackgroundColor(c); return@runOnUiThread }
            anim = ValueAnimator.ofObject(ArgbEvaluator(), from, c).apply {
                duration = FADE_MS
                addUpdateListener { a -> (a.animatedValue as? Int)?.let { root.setBackgroundColor(it) } }
                start()
            }
        }
    }
}

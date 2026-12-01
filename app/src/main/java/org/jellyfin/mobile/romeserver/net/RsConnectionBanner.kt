package org.jellyfin.mobile.romeserver.net

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleCoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jellyfin.mobile.utils.dip

/**
 * Romeserver: kleine Pille oben in der Mitte.
 *  – Offline: bleibt stehen („Offline · Server nicht erreichbar“), Antippen prüft sofort neu. Auf der Offline-Seite selbst
 *    nicht (die sagt es schon).
 *  – Wechsel des Weges: kurz „Jetzt über Tailscale“ / „Wieder im Heimnetz“ (auch nach offline, wenn der Weg ein anderer ist).
 *  – Wieder online auf demselben Weg: der Offline-Hinweis geht einfach weg (keine eigene Meldung).
 * Beim Start der App (erste Verbindung) erscheint nichts – nur Änderungen werden gemeldet.
 */
class RsConnectionBanner(private val activity: Activity, private val scope: LifecycleCoroutineScope) {
    private val res = activity.resources
    private val pill = LinearLayout(activity)
    private val dot = View(activity)
    private val label = TextView(activity)
    private var hideJob: Job? = null
    private var offlineJob: Job? = null
    private var last: RsConnection.State? = null
    private var shown = false
    private val ease = PathInterpolator(0.2f, 0f, 0f, 1f)

    init {
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        pill.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(res.dip(14), res.dip(8), res.dip(16), res.dip(8))
            background = GradientDrawable().apply {
                cornerRadius = res.dip(100).toFloat()
                setColor(Color.parseColor("#EB18191C"))
                setStroke(res.dip(1), Color.parseColor("#26FFFFFF"))
            }
            elevation = res.dip(6).toFloat()
            translationZ = 0f
            isVisible = false
            alpha = 0f
            setOnClickListener {
                if (RsConnection.state.value is RsConnection.State.Offline) {
                    setContent(RsConnection.State.Probing, "Suche Verbindung …")
                    RsConnection.refreshAsync("Antippen")
                }
            }
        }
        dot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
        pill.addView(dot, LinearLayout.LayoutParams(res.dip(8), res.dip(8)).apply { marginEnd = res.dip(9) })
        label.apply {
            setTextColor(Color.parseColor("#F0FFFFFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
        }
        pill.addView(label)
        val holder = FrameLayout(activity).apply {
            clipChildren = false
            clipToPadding = false
            elevation = res.dip(30).toFloat() // über Webseite und Player, unter dem Startbild
            isClickable = false
        }
        holder.addView(pill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        content.addView(holder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        ViewCompat.setOnApplyWindowInsetsListener(holder) { v, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()).top
            (pill.layoutParams as FrameLayout.LayoutParams).topMargin = top + res.dip(10)
            pill.requestLayout()
            insets
        }
        holder.post { ViewCompat.requestApplyInsets(holder) }
        RsBridge.onOfflinePageBanner = { if (RsConnection.state.value !is RsConnection.State.Online) hide() }

        scope.launch {
            RsConnection.state.collect {
                onState(it)
                RsBridge.pushState() // Zeichen am Profilbild der Webseite
            }
        }
    }

    private fun onState(state: RsConnection.State) {
        val prev = last
        last = state
        when (state) {
            RsConnection.State.Off -> hide()
            RsConnection.State.Probing -> Unit // kurz prüfen zeigt nichts (meist geht's gleich weiter)
            RsConnection.State.Offline -> {
                // erst nach kurzer Zeit melden – ein Wechsel dauert oft nur einen Moment
                offlineJob?.cancel()
                offlineJob = scope.launch {
                    delay(OFFLINE_DELAY_MS)
                    if (RsConnection.state.value is RsConnection.State.Offline && !RsBridge.offlinePageVisible) {
                        hideJob?.cancel()
                        setContent(state, "Offline · Server nicht erreichbar")
                        show()
                    }
                }
            }
            is RsConnection.State.Online -> {
                offlineJob?.cancel()
                val prevOnline = prevOnline
                this.prevOnline = state
                // Meldung nur bei einem Wechsel des Weges (Heimnetz ↔ Tailscale), nicht beim bloßen Wiederverbinden
                val text = when {
                    prevOnline != null && prevOnline.kind != state.kind ->
                        if (state.kind == RsConnection.Kind.LOCAL) "Wieder im Heimnetz" else "Jetzt über Tailscale"
                    else -> null
                }
                if (text != null) {
                    setContent(state, text)
                    show()
                    hideJob?.cancel()
                    hideJob = scope.launch {
                        delay(SWITCH_SHOW_MS)
                        hide()
                    }
                } else if (shown && prev !is RsConnection.State.Online) {
                    hide()
                }
            }
        }
    }

    private var prevOnline: RsConnection.State.Online? = null

    private fun setContent(state: RsConnection.State, text: String) {
        val color = when (state) {
            // gleiche Farben wie der Punkt am Profilbild der Webseite: grün = Heimnetz, blau = Tailscale
            is RsConnection.State.Online -> if (state.kind == RsConnection.Kind.LOCAL) Color.parseColor("#3DCB8A") else Color.parseColor("#6E9CF5")
            RsConnection.State.Probing -> Color.parseColor("#A9ABB4")
            else -> Color.parseColor("#E5484D")
        }
        (dot.background as GradientDrawable).setColor(color)
        label.text = text
    }

    private fun show() {
        if (shown && pill.isVisible) return
        shown = true
        pill.animate().cancel()
        if (!pill.isVisible) {
            pill.isVisible = true
            pill.alpha = 0f
            pill.translationY = -res.dip(14).toFloat()
        }
        pill.animate().alpha(1f).translationY(0f).setDuration(320).setInterpolator(ease).start()
    }

    private fun hide() {
        if (!shown) return
        shown = false
        pill.animate().cancel()
        pill.animate().alpha(0f).translationY(-res.dip(10).toFloat()).setDuration(240).setInterpolator(ease)
            .withEndAction { if (!shown) pill.isVisible = false }.start()
    }

    private companion object {
        const val OFFLINE_DELAY_MS = 1_500L
        const val SWITCH_SHOW_MS = 2_600L
    }
}

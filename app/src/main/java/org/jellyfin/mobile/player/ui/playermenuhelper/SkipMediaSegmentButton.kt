package org.jellyfin.mobile.player.ui.playermenuhelper

import android.animation.ValueAnimator
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.LayerDrawable
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.Button
import androidx.core.view.isVisible
import org.jellyfin.mobile.R
import org.jellyfin.mobile.utils.dip
import org.jellyfin.sdk.model.api.MediaSegmentDto

/**
 * „Überspringen“-Knopf für Intro, Rückblick, Abspann.
 *
 * Romeserver: Der Knopf erscheint zu Beginn des Abschnitts und läuft sichtbar ab – die helle Fläche im Knopf schrumpft
 * in ein paar Sekunden von links nach rechts (darunter dunkles Glas), dann blendet er sich aus (wie bei Streaming-Apps). Sind die Steuerelemente
 * sichtbar (einmal antippen), ist er wieder da – dann ruhig, ohne Ablaufen, über der Zeitleiste. Ohne Steuerelemente
 * sitzt er tiefer, näher am Bildrand (dort ist dann nichts anderes).
 */
class SkipMediaSegmentButton(private val skipMediaSegmentButton: Button, callback: (mediaSegment: MediaSegmentDto?) -> Unit) {
    private var mediaSegment: MediaSegmentDto? = null
    private var timedOut = false
    private var controllerVisible = false
    private var countdown: ValueAnimator? = null

    private val timeoutAction = Runnable {
        timedOut = true
        update()
    }

    init {
        skipMediaSegmentButton.setOnClickListener {
            callback(mediaSegment)
        }
        skipMediaSegmentButton.translationY = lowShift()
    }

    fun showSkipSegmentButton(mediaSegmentDto: MediaSegmentDto) {
        if (mediaSegment?.id != mediaSegmentDto.id) {
            // neuer Abschnitt: zeigen, ablaufen lassen, dann ausblenden
            mediaSegment = mediaSegmentDto
            timedOut = false
            skipMediaSegmentButton.removeCallbacks(timeoutAction)
            skipMediaSegmentButton.postDelayed(timeoutAction, AUTO_HIDE_MS)
            startCountdown()
        }
        update()
    }

    fun hideSkipSegmentButton() {
        mediaSegment = null
        skipMediaSegmentButton.removeCallbacks(timeoutAction)
        stopCountdown(full = true)
        update()
    }

    /** Steuerelemente sichtbar? Dann ist der Knopf (im Abschnitt) auch nach dem Ablaufen wieder da – über der Zeitleiste. */
    fun setControllerVisible(visible: Boolean) {
        if (controllerVisible == visible) return
        controllerVisible = visible
        // mit sichtbarer Steuerung: voll und ruhig (kein Ablaufen mehr nötig – man sieht ihn ja bewusst)
        if (visible && timedOut) stopCountdown(full = true)
        moveTo(visible)
        update()
    }

    private var shown = false

    private fun update() {
        val show = mediaSegment != null && (!timedOut || controllerVisible)
        if (show == shown) return // nur bei Wechsel animieren (update kommt mehrmals pro Sekunde)
        shown = show
        val button = skipMediaSegmentButton
        button.animate().cancel()
        if (show) {
            if (!button.isVisible) {
                button.alpha = 0f
                button.scaleX = 0.94f
                button.scaleY = 0.94f
                button.isVisible = true
            }
            button.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(FADE_MS).setInterpolator(EASE).start()
        } else {
            button.animate().alpha(0f).scaleX(0.96f).scaleY(0.96f).setDuration(FADE_MS).withEndAction {
                if (!shown) {
                    button.isVisible = false
                    stopCountdown(full = true)
                }
            }.start()
        }
    }

    /** ohne Steuerelemente tiefer (Layout-Lage gilt für sichtbare Steuerelemente über der Zeitleiste) */
    private fun lowShift(): Float = skipMediaSegmentButton.resources.dip(LOW_SHIFT_DP).toFloat()

    private fun moveTo(controls: Boolean) {
        val target = if (controls) 0f else lowShift()
        val b = skipMediaSegmentButton
        if (!b.isVisible || b.alpha == 0f) { b.translationY = target; return }
        b.animate().translationY(target).setDuration(MOVE_MS).setInterpolator(EASE).start()
    }

    private fun progressLayer(): ClipDrawable? =
        ((skipMediaSegmentButton.background as? LayerDrawable)?.findDrawableByLayerId(R.id.rs_skip_progress)
            ?: findNested()) as? ClipDrawable

    private fun findNested(): android.graphics.drawable.Drawable? {
        val outer = skipMediaSegmentButton.background as? LayerDrawable ?: return null
        for (i in 0 until outer.numberOfLayers) {
            val inner = outer.getDrawable(i) as? LayerDrawable ?: continue
            inner.findDrawableByLayerId(R.id.rs_skip_progress)?.let { return it }
        }
        return null
    }

    private fun startCountdown() {
        countdown?.cancel()
        val clip = progressLayer() ?: return
        clip.level = FULL
        countdown = ValueAnimator.ofInt(FULL, 0).apply {
            duration = AUTO_HIDE_MS
            interpolator = LinearInterpolator()
            addUpdateListener { clip.level = it.animatedValue as Int }
            start()
        }
    }

    private fun stopCountdown(full: Boolean) {
        countdown?.cancel()
        countdown = null
        if (full) progressLayer()?.level = FULL
    }

    private companion object {
        const val AUTO_HIDE_MS = 7000L
        const val FADE_MS = 260L
        const val MOVE_MS = 240L
        const val LOW_SHIFT_DP = 58
        const val FULL = 10000
        val EASE = PathInterpolator(0.2f, 0.8f, 0.2f, 1f)
    }
}

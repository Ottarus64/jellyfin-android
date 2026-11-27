package org.jellyfin.mobile.player.ui.playermenuhelper

import android.widget.Button
import androidx.core.view.isVisible
import org.jellyfin.sdk.model.api.MediaSegmentDto

/**
 * „Überspringen“-Knopf für Intro, Rückblick, Abspann.
 *
 * Romeserver: Der Knopf erscheint zu Beginn des Abschnitts und blendet nach ein paar Sekunden von selbst aus
 * (wie bei Streaming-Apps). Solange die Steuerelemente sichtbar sind (einmal antippen), ist er wieder da.
 */
class SkipMediaSegmentButton(private val skipMediaSegmentButton: Button, callback: (mediaSegment: MediaSegmentDto?) -> Unit) {
    private var mediaSegment: MediaSegmentDto? = null
    private var timedOut = false
    private var controllerVisible = false

    private val timeoutAction = Runnable {
        timedOut = true
        update()
    }

    init {
        skipMediaSegmentButton.setOnClickListener {
            callback(mediaSegment)
        }
    }

    fun showSkipSegmentButton(mediaSegmentDto: MediaSegmentDto) {
        if (mediaSegment?.id != mediaSegmentDto.id) {
            // neuer Abschnitt: zeigen und nach ein paar Sekunden ausblenden
            mediaSegment = mediaSegmentDto
            timedOut = false
            skipMediaSegmentButton.removeCallbacks(timeoutAction)
            skipMediaSegmentButton.postDelayed(timeoutAction, AUTO_HIDE_MS)
        }
        update()
    }

    fun hideSkipSegmentButton() {
        mediaSegment = null
        skipMediaSegmentButton.removeCallbacks(timeoutAction)
        update()
    }

    /** Steuerelemente sichtbar? Dann ist der Knopf (im Abschnitt) auch nach dem Ausblenden wieder da. */
    fun setControllerVisible(visible: Boolean) {
        controllerVisible = visible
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
                button.isVisible = true
            }
            button.animate().alpha(1f).setDuration(FADE_MS).start()
        } else {
            button.animate().alpha(0f).setDuration(FADE_MS).withEndAction {
                if (!shown) button.isVisible = false
            }.start()
        }
    }

    private companion object {
        const val AUTO_HIDE_MS = 6000L
        const val FADE_MS = 250L
    }
}

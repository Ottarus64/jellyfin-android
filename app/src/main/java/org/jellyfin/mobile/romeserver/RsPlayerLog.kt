package org.jellyfin.mobile.romeserver

import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Romeserver: kurze Aufzeichnung, was der Player beim Start tut (Anfrage beim Server, gewählte Spuren, Direkt/Umwandeln,
 * Puffern, erstes Bild, Fehler, Rückfall auf Umwandeln). Liegt nur im Speicher (letzte 160 Zeilen); die „Diagnose“ der
 * Webseite hängt sie an ihren Text an – so lässt sich sehen, wo beim Start Zeit verloren geht.
 */
object RsPlayerLog {
    private const val MAX = 160
    private val lines = ArrayDeque<String>()
    private var t0 = 0L
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)

    /** Neuer Abschnitt (z. B. eine Wiedergabe beginnt): Zeiten zählen ab hier */
    @Synchronized
    fun mark(what: String) {
        t0 = SystemClock.elapsedRealtime()
        add("── $what")
    }

    @Synchronized
    fun add(what: String) {
        val now = SystemClock.elapsedRealtime()
        val rel = if (t0 > 0L) String.format(Locale.ROOT, "+%.2f", (now - t0) / 1000.0) else ""
        lines.addLast(fmt.format(Date()) + " " + rel + " " + what)
        while (lines.size > MAX) lines.removeFirst()
    }

    @Synchronized
    fun text(): String = lines.joinToString("\n")
}

package org.jellyfin.mobile.player.ui

import android.content.Context
import org.jellyfin.mobile.R
import org.jellyfin.sdk.model.api.MediaStream
import java.util.Locale

/**
 * Romeserver: lesbare Zeilen für Ton- und Untertitelspuren.
 * Statt „GER - AC3 - German - Dolby Digital 5.1 - Default“ steht oben die Sprache („Deutsch“), darunter die
 * Einzelheiten („Dolby Digital · 5.1 · Standard“); ein eigener Titel der Spur (z. B. „Kommentar“) kommt dazu,
 * wenn er nicht nur Technik wiederholt.
 */
object StreamLabels {
    // ISO 639-2/B → 639-1 (Java kennt die B-Formen nicht)
    private val B_CODES = mapOf(
        "ger" to "de", "fre" to "fr", "dut" to "nl", "chi" to "zh", "cze" to "cs", "gre" to "el", "per" to "fa",
        "rum" to "ro", "slo" to "sk", "alb" to "sq", "arm" to "hy", "baq" to "eu", "bur" to "my", "geo" to "ka",
        "ice" to "is", "mac" to "mk", "mao" to "mi", "may" to "ms", "tib" to "bo", "wel" to "cy",
    )
    private val TECH = Regex(
        "(?i)\\b(e-?ac-?3|ac-?3|dts(-?hd)?|truehd|atmos|aac|flac|opus|mp3|pcm|dolby|dd\\+?|ddp|\\d\\.\\d|stereo|mono|surround|" +
            "subrip|srt|pgs|ass|ssa|vobsub|webvtt|forced|default|sdh|full|complete)\\b",
    )

    fun item(context: Context, stream: MediaStream, audio: Boolean): RsPlayerMenu.Item {
        val lang = languageName(stream.language)
        val own = stream.title?.trim()?.takeIf { it.isNotEmpty() }
        val primary = lang ?: own ?: stream.displayTitle?.takeIf { it.isNotBlank() }
            ?: context.getString(R.string.playback_info_stream_unknown_title)
        val parts = ArrayList<String>(5)
        if (lang != null && own != null && !own.equals(lang, ignoreCase = true) && !TECH.containsMatchIn(own)) parts += own
        codecName(stream.codec, audio)?.let(parts::add)
        if (audio) channelsName(stream)?.let(parts::add)
        if (stream.isForced) parts += "Erzwungen"
        if (stream.isExternal) parts += "Extern"
        if (stream.isDefault) parts += "Standard"
        return RsPlayerMenu.Item(stream.index, primary, parts.joinToString(" · ").ifEmpty { null })
    }

    private fun languageName(code: String?): String? {
        val c = code?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() && it != "und" && it != "unk" && it != "mis" } ?: return null
        val norm = B_CODES[c] ?: c
        val name = runCatching { Locale(norm).getDisplayLanguage(Locale.getDefault()) }.getOrNull()
        if (name.isNullOrBlank() || name.equals(norm, ignoreCase = true)) return null
        return name.replaceFirstChar { it.titlecase(Locale.getDefault()) }
    }

    private fun codecName(codec: String?, audio: Boolean): String? {
        val c = codec?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() } ?: return null
        return if (audio) {
            when (c) {
                "ac3" -> "Dolby Digital"
                "eac3" -> "Dolby Digital Plus"
                "truehd" -> "Dolby TrueHD"
                "dts" -> "DTS"
                "aac" -> "AAC"
                "flac" -> "FLAC"
                "opus" -> "Opus"
                "mp3" -> "MP3"
                "vorbis" -> "Vorbis"
                else -> if (c.startsWith("pcm")) "PCM" else c.uppercase(Locale.ROOT)
            }
        } else {
            when (c) {
                "subrip", "srt" -> "SRT"
                "ass", "ssa" -> "ASS"
                "pgssub", "pgs" -> "PGS"
                "dvdsub", "dvd_subtitle", "vobsub" -> "VobSub"
                "webvtt", "vtt" -> "WebVTT"
                "mov_text" -> "Text"
                else -> c.uppercase(Locale.ROOT)
            }
        }
    }

    @Suppress("MagicNumber")
    private fun channelsName(stream: MediaStream): String? {
        val layout = stream.channelLayout?.lowercase(Locale.ROOT)?.substringBefore('(')?.trim()
        when (layout) {
            "mono" -> return "Mono"
            "stereo" -> return "Stereo"
            null, "" -> Unit
            else -> if (Regex("\\d\\.\\d").matches(layout)) return layout
        }
        return when (stream.channels) {
            1 -> "Mono"
            2 -> "Stereo"
            6 -> "5.1"
            8 -> "7.1"
            null -> null
            else -> "${stream.channels} Kanäle"
        }
    }
}

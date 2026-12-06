package org.jellyfin.mobile.romeserver

import android.graphics.Color
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.ImageType
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Romeserver: „Dynamisch“ – die prägende Farbe eines Titels für den Player (wie die Farbstimmung der Webseite).
 * Quelle sind die unscharfen Vorschaubilder (Blurhash), die Jellyfin ohnehin mitliefert: Poster/Standbild, Hintergrund, Thumb.
 * Ergebnis: Akzent (hell genug für dunklen Grund) und gefüllte Variante (Knöpfe) – oder null bei farblosen Bildern.
 */
object RsDynColor {
    private const val B83 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz#$%*+,-.:;=?@[]^_{|}~"
    private const val W = 12
    private const val H = 7
    private const val BINS = 24

    private val cache = HashMap<String, Pair<Int, Int>?>()

    fun forItem(item: BaseItemDto?): Pair<Int, Int>? {
        val maps = item?.imageBlurHashes ?: return null
        val hashes = listOf(ImageType.PRIMARY, ImageType.BACKDROP, ImageType.THUMB)
            .flatMap { type -> maps[type]?.values.orEmpty().take(2) }
            .distinct()
        if (hashes.isEmpty()) return null
        val key = hashes.joinToString("|")
        synchronized(cache) { if (cache.containsKey(key)) return cache[key] }
        val pixels = hashes.flatMap { decode(it).orEmpty() }
        val result = pick(pixels)
        synchronized(cache) {
            if (cache.size > 64) cache.clear()
            cache[key] = result
        }
        return result
    }

    private fun d83(s: String, from: Int, to: Int): Int {
        var v = 0
        for (i in from until to) {
            val k = B83.indexOf(s[i])
            if (k < 0) return -1
            v = v * 83 + k
        }
        return v
    }

    private fun lin(v: Int): Double = (v / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }

    private fun srgb(v: Double): Int {
        val c = v.coerceIn(0.0, 1.0)
        return ((if (c <= 0.0031308) c * 12.92 else 1.055 * c.pow(1 / 2.4) - 0.055) * 255).roundToInt()
    }

    /** Standard-Dekodierung auf ein kleines Raster (12 × 7) – sRGB-Pixel */
    @Suppress("ReturnCount")
    fun decode(hash: String): List<Int>? {
        if (hash.length < 6) return null
        val size = d83(hash, 0, 1)
        if (size < 0) return null
        val nx = size % 9 + 1
        val ny = size / 9 + 1
        if (hash.length != 4 + 2 * nx * ny) return null
        val maxAc = (d83(hash, 1, 2) + 1) / 166.0
        val dc = d83(hash, 2, 6)
        if (dc < 0) return null
        val colors = ArrayList<DoubleArray>(nx * ny)
        colors += doubleArrayOf(lin(dc shr 16), lin((dc shr 8) and 255), lin(dc and 255))
        fun sq(v: Int): Double { val q = (v - 9) / 9.0; return q.sign * q * q * maxAc }
        for (i in 1 until nx * ny) {
            val v = d83(hash, 4 + i * 2, 6 + i * 2)
            if (v < 0) return null
            colors += doubleArrayOf(sq(v / 361), sq((v / 19) % 19), sq(v % 19))
        }
        val out = ArrayList<Int>(W * H)
        for (y in 0 until H) for (x in 0 until W) {
            var r = 0.0; var g = 0.0; var b = 0.0
            for (j in 0 until ny) for (i in 0 until nx) {
                val f = cos(PI * x * i / W) * cos(PI * y * j / H)
                val c = colors[i + j * nx]
                r += c[0] * f; g += c[1] * f; b += c[2] * f
            }
            out += Color.rgb(srgb(r), srgb(g), srgb(b))
        }
        return out
    }

    /** Farbfamilie mit dem meisten (farbigen) Anteil → Akzent und gefüllte Variante */
    @Suppress("MagicNumber", "ReturnCount")
    private fun pick(pixels: List<Int>): Pair<Int, Int>? {
        if (pixels.isEmpty()) return null
        val w = DoubleArray(BINS)
        val sx = DoubleArray(BINS)
        val sy = DoubleArray(BINS)
        val hsv = FloatArray(3)
        for (p in pixels) {
            Color.colorToHSV(p, hsv)
            val s = hsv[1].toDouble()
            val v = hsv[2].toDouble()
            if (v < 0.18 || s < 0.16) continue
            // Hauttöne/Braun (warm, wenig gesättigt) zählen weniger – sie stecken in fast jedem Poster
            val skin = hsv[0] in 10f..40f && s < 0.55
            val weight = s * (0.4 + v) * (if (skin) 0.45 else 1.0)
            val bin = ((hsv[0] / 360f) * BINS).toInt().coerceIn(0, BINS - 1)
            w[bin] += weight
            val rad = hsv[0] / 180.0 * PI
            sx[bin] += cos(rad) * weight
            sy[bin] += kotlin.math.sin(rad) * weight
        }
        // Nachbarfächer zusammen betrachten (eine Farbe liegt oft auf der Grenze)
        var best = -1
        var bestW = 0.0
        for (i in 0 until BINS) {
            val sum = w[i] + 0.5 * (w[(i + 1) % BINS] + w[(i + BINS - 1) % BINS])
            if (sum > bestW) { bestW = sum; best = i }
        }
        val total = w.sum()
        if (best < 0 || total <= 0.0 || bestW < 0.6) return null
        var hue = Math.toDegrees(kotlin.math.atan2(sy[best], sx[best]))
        if (hue < 0) hue += 360.0
        if (abs(hue) > 360) hue = (best + 0.5) * 360.0 / BINS
        val accent = Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.52f, 0.86f))
        val fill = Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.62f, 0.68f))
        return accent to fill
    }
}

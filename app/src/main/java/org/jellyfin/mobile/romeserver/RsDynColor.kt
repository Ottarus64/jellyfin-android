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

    private val cache = HashMap<String, Pair<Int, Int>?>()

    fun forItem(item: BaseItemDto?): Pair<Int, Int>? {
        val maps = item?.imageBlurHashes ?: return null
        // Folgen: immer die Farbe der Serie (Serien-Poster und -Hintergrund), nicht die des Standbilds
        val series = if (item.seriesId != null) {
            listOfNotNull(
                item.seriesPrimaryImageTag?.let { maps[ImageType.PRIMARY]?.get(it) },
                item.parentBackdropImageTags?.firstOrNull()?.let { maps[ImageType.BACKDROP]?.get(it) },
            )
        } else {
            emptyList()
        }
        val hashes = series.ifEmpty {
            listOf(ImageType.PRIMARY, ImageType.BACKDROP, ImageType.THUMB)
                .flatMap { type -> maps[type]?.values.orEmpty().take(2) }
        }.distinct()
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

    // ---- Farberkennung v2 (wie die Webseite, romeserver-extras 0.18.49): OKLab, Gruppen (k-means), Bewertung nach Fläche und Farbigkeit ----

    private class Pt(val l: Double, val a: Double, val b: Double, val c: Double, val w: Double)

    private fun lab(color: Int): DoubleArray {
        val r = lin(Color.red(color)); val g = lin(Color.green(color)); val bl = lin(Color.blue(color))
        val l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * bl)
        val m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * bl)
        val s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * bl)
        return doubleArrayOf(
            0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
            1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
            0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
        )
    }

    /** OKLCH → sRGB, Chroma so weit zurückgenommen, bis die Farbe darstellbar ist */
    private fun fromOklch(lightness: Double, chroma: Double, hue: Double): Int {
        var c = chroma
        repeat(24) {
            val a = c * cos(hue * PI / 180); val b = c * kotlin.math.sin(hue * PI / 180)
            val l = (lightness + 0.3963377774 * a + 0.2158037573 * b).pow(3)
            val m = (lightness - 0.1055613458 * a - 0.0638541728 * b).pow(3)
            val s = (lightness - 0.0894841775 * a - 1.2914855480 * b).pow(3)
            val r = 4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s
            val g = -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s
            val bb = -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s
            val ok = r in -0.001..1.001 && g in -0.001..1.001 && bb in -0.001..1.001
            if (ok || c < 0.005) return Color.rgb(srgb(r), srgb(g), srgb(bb))
            c *= 0.9
        }
        return Color.GRAY
    }

    private fun dist(q: Pt, c: DoubleArray): Double {
        val dl = (q.l - c[0]) * 0.55; val da = q.a - c[1]; val db = q.b - c[2]
        return dl * dl + da * da + db * db
    }

    @Suppress("MagicNumber", "ReturnCount", "CyclomaticComplexMethod", "LongMethod")
    private fun pick(pixels: List<Int>): Pair<Int, Int>? {
        if (pixels.isEmpty()) return null
        val pts = ArrayList<Pt>()
        var tot = 0.0
        for (p in pixels) {
            val o = lab(p)
            val c = kotlin.math.hypot(o[1], o[2])
            if (o[0] < 0.14 || o[0] > 0.97 || c < 0.028) continue
            val w = minOf(1.0, (c - 0.028) / 0.09) * (1 - minOf(0.7, abs(o[0] - 0.62) * 1.1))
            if (w <= 0) continue
            pts += Pt(o[0], o[1], o[2], c, w)
            tot += w
        }
        if (pts.isEmpty() || tot / pixels.size < 0.018) return null
        val k = minOf(5, pts.size)
        val cen = ArrayList<DoubleArray>()
        val top = pts.maxBy { it.w * it.c }
        cen += doubleArrayOf(top.l, top.a, top.b)
        while (cen.size < k) {
            var far: Pt? = null
            var fd = 0.0
            for (q in pts) {
                val d = cen.minOf { dist(q, it) } * q.w
                if (d > fd) { fd = d; far = q }
            }
            val f = far ?: break
            cen += doubleArrayOf(f.l, f.a, f.b)
        }
        val asg = IntArray(pts.size) { -1 }
        for (iter in 0 until 10) {
            var moved = false
            pts.forEachIndexed { i, q ->
                var bi = 0
                var bd = Double.MAX_VALUE
                cen.forEachIndexed { j, c -> val d = dist(q, c); if (d < bd) { bd = d; bi = j } }
                if (asg[i] != bi) { asg[i] = bi; moved = true }
            }
            if (!moved && iter > 0) break
            val acc = Array(cen.size) { DoubleArray(4) }
            pts.forEachIndexed { i, q -> val s = acc[asg[i]]; s[0] += q.l * q.w; s[1] += q.a * q.w; s[2] += q.b * q.w; s[3] += q.w }
            for (j in cen.indices) if (acc[j][3] > 0) cen[j] = doubleArrayOf(acc[j][0] / acc[j][3], acc[j][1] / acc[j][3], acc[j][2] / acc[j][3])
        }
        val gw = DoubleArray(cen.size)
        val gc = DoubleArray(cen.size)
        pts.forEachIndexed { i, q -> gw[asg[i]] += q.w; gc[asg[i]] += q.c * q.w }
        val groups = ArrayList<Grp>()
        for (j in cen.indices) {
            if (gw[j] <= 0) continue
            val c = gc[j] / gw[j]
            var h = Math.toDegrees(kotlin.math.atan2(cen[j][2], cen[j][1]))
            if (h < 0) h += 360.0
            val skin = if (h > 30 && h < 85 && c < 0.12) 0.4 else 1.0
            val s = (gw[j] / tot).pow(0.75) * (c / 0.1).pow(1.15) * (1 - minOf(0.8, abs(cen[j][0] - 0.6) * 1.2)) * skin
            groups += Grp(h, c, cen[j][0], s)
        }
        groups.sortByDescending { it.s }
        val best = groups.firstOrNull() ?: return null
        if (best.s < 0.05) return null
        val want = chooseHue(best, groups)
        val e = CUR.minBy { hueDist(it[0], want) }
        val c = e[2]
        val fh = if (e.size > 4) e[4] else e[0]
        return fromOklch(e[1], c, e[0]) to fromOklch(e[3], c, fh)
    }

    // ---- Nur schöne Farben (wie die Webseite, romeserver-extras 0.18.52): zwölf abgestimmte Akzentfarben ----
    private class Grp(val h: Double, val c: Double, val l: Double, val s: Double)

    // Ton, Helligkeit, Chroma, Knopf-Helligkeit, (Knopf-Ton)
    private val CUR = listOf(
        doubleArrayOf(12.0, 0.66, 0.175, 0.56), doubleArrayOf(32.0, 0.70, 0.16, 0.58), doubleArrayOf(55.0, 0.75, 0.14, 0.62),
        doubleArrayOf(82.0, 0.82, 0.135, 0.655, 70.0), doubleArrayOf(152.0, 0.76, 0.15, 0.60), doubleArrayOf(188.0, 0.77, 0.115, 0.60),
        doubleArrayOf(225.0, 0.76, 0.12, 0.60), doubleArrayOf(255.0, 0.70, 0.15, 0.58), doubleArrayOf(280.0, 0.68, 0.15, 0.56),
        doubleArrayOf(305.0, 0.68, 0.17, 0.56), doubleArrayOf(335.0, 0.70, 0.175, 0.58), doubleArrayOf(358.0, 0.74, 0.14, 0.60),
    )

    private fun ugly(g: Grp) = (g.h >= 88 && g.h < 130) || (g.h >= 25 && g.h < 88 && (g.c < 0.13 || g.l < 0.45)) ||
        ((g.h < 25 || g.h >= 345) && (g.c < 0.11 || g.l < 0.42))

    private fun chooseHue(best: Grp, groups: List<Grp>): Double {
        if (!ugly(best)) return best.h
        groups.firstOrNull { it !== best && !ugly(it) && it.c >= 0.05 && it.s >= best.s * 0.3 }?.let { return it.h }
        if (best.h >= 88 && best.h < 130) return if (best.h < 105) 82.0 else 152.0
        return if (best.h < 25 || best.h >= 345) 255.0 else 188.0
    }

    private fun hueDist(a: Double, b: Double): Double { val d = abs(a - b) % 360; return if (d > 180) 360 - d else d }
}

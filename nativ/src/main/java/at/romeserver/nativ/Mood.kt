package at.romeserver.nativ

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** Farbstimmung eines Titels: Akzent, Knopf-Füllung, Akzent-Text, runde Knöpfe (ARGB) */
data class Mood(val accent: Int, val fill: Int, val text: Int, val btn: Int) {
    fun enc() = "$accent,$fill,$text,$btn"

    companion object {
        /** "0" = farblos (normale Akzentfarbe) */
        fun dec(s: String?): Mood? {
            val v = s?.split(',')?.mapNotNull { it.toIntOrNull() } ?: return null
            return if (v.size == 4) Mood(v[0], v[1], v[2], v[3]) else null
        }
    }
}

/**
 * Genau wie im Web (Abschnitt 14 „Farbstimmung“): Bildpunkte in OKLab, die Farbe, die man beim Titel „sieht“ (k-means,
 * Fläche × Farbigkeit × Helligkeit, Haut/Braun/Oliv abgewertet), dann einer von zwölf abgestimmten Akzentfarben zugeordnet.
 */
object MoodCalc {
    private const val B83 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz#\$%*+,-.:;=?@[]^_{|}~"

    class Px(val r: Double, val g: Double, val b: Double, val w: Double = 1.0)
    private class Pt(val L: Double, val a: Double, val b: Double, val C: Double, val w: Double)
    class Grp(var L: Double, var a: Double, var b: Double) {
        var w = 0.0; var cw = 0.0; var h = 0.0; var C = 0.0; var s = -1.0
    }
    class Pick(val h: Double, val c: Double, val L: Double, val alts: List<Grp>)

    private fun d83(s: String, a: Int, b: Int): Int {
        var v = 0
        for (i in a until b) {
            val d = B83.indexOf(s[i])
            if (d < 0) throw IllegalArgumentException("blurhash")
            v = v * 83 + d
        }
        return v
    }
    private fun lin(v0: Double): Double { val v = v0 / 255.0; return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4) }
    private fun gam(v: Double): Double = if (v <= 0.0031308) v * 12.92 else 1.055 * v.pow(1.0 / 2.4) - 0.055
    private fun srgb(v0: Double): Double = Math.round(gam(v0.coerceIn(0.0, 1.0)) * 255).toDouble()

    /** Blurhash → kleines Raster (12×7) – Standard-Dekodierung */
    fun decode(h: String?): List<Px> {
        if (h == null || h.length < 6) return emptyList()
        return try {
            val sz = d83(h, 0, 1); val nx = sz % 9 + 1; val ny = sz / 9 + 1
            if (h.length != 4 + 2 * nx * ny) return emptyList()
            val mx = (d83(h, 1, 2) + 1) / 166.0
            val cs = ArrayList<DoubleArray>()
            val dc = d83(h, 2, 6)
            cs.add(doubleArrayOf(lin((dc shr 16).toDouble()), lin(((dc shr 8) and 255).toDouble()), lin((dc and 255).toDouble())))
            fun sq(v: Int): Double { val q = (v - 9) / 9.0; return (if (q < 0) -1.0 else 1.0) * q * q * mx }
            for (i in 1 until nx * ny) {
                val v = d83(h, 4 + i * 2, 6 + i * 2)
                cs.add(doubleArrayOf(sq(v / 361), sq((v / 19) % 19), sq(v % 19)))
            }
            val w = 12; val hh = 7
            val out = ArrayList<Px>(w * hh)
            for (y in 0 until hh) for (x in 0 until w) {
                var r = 0.0; var g = 0.0; var b = 0.0
                for (j in 0 until ny) for (i in 0 until nx) {
                    val f = cos(PI * x * i / w) * cos(PI * y * j / hh)
                    val c = cs[i + j * nx]
                    r += c[0] * f; g += c[1] * f; b += c[2] * f
                }
                out.add(Px(srgb(r), srgb(g), srgb(b)))
            }
            out
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun oklab(p: Px): DoubleArray {
        val r = lin(p.r); val g = lin(p.g); val b = lin(p.b)
        val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        return doubleArrayOf(
            0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
            1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
            0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
        )
    }

    private fun fromOklch(L: Double, C0: Double, h: Double): Int {
        var C = C0
        var last = intArrayOf(128, 128, 128)
        for (k in 0 until 24) {
            val a = C * cos(h * PI / 180); val b = C * sin(h * PI / 180)
            val l = (L + 0.3963377774 * a + 0.2158037573 * b).pow(3)
            val m = (L - 0.1055613458 * a - 0.0638541728 * b).pow(3)
            val s = (L - 0.0894841775 * a - 1.2914855480 * b).pow(3)
            val r = 4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s
            val g = -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s
            val bb = -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s
            last = doubleArrayOf(r, g, bb).map { v -> Math.round(gam(max(0.0, v)).coerceIn(0.0, 1.0) * 255).toInt() }.toIntArray()
            if ((r >= -0.001 && r <= 1.001 && g >= -0.001 && g <= 1.001 && bb >= -0.001 && bb <= 1.001) || C < 0.005) break
            C *= 0.9
        }
        return (0xFF shl 24) or (last[0] shl 16) or (last[1] shl 8) or last[2]
    }

    private fun okDist(q: Pt, c: DoubleArray): Double {
        val dl = (q.L - c[0]) * 0.55; val da = q.a - c[1]; val db = q.b - c[2]
        return dl * dl + da * da + db * db
    }

    /** null = farblos */
    fun pick(px: List<Px>): Pick? {
        if (px.isEmpty()) return null
        val pts = ArrayList<Pt>()
        var tot = 0.0; var n = 0.0
        for (p in px) {
            val o = oklab(p); val L = o[0]; val C = hypot(o[1], o[2])
            n += p.w
            if (L < 0.14 || L > 0.97 || C < 0.028) continue
            val w = p.w * min(1.0, (C - 0.028) / 0.09) * (1 - min(0.7, abs(L - 0.62) * 1.1))
            if (w <= 0) continue
            pts.add(Pt(L, o[1], o[2], C, w))
            tot += w
        }
        val share = if (n > 0) tot / n else 0.0
        if (pts.isEmpty() || share < 0.018) return null
        val k = min(5, pts.size)
        var top = pts[0]
        for (q in pts) if (q.w * q.C > top.w * top.C) top = q
        var cen = ArrayList<DoubleArray>().apply { add(doubleArrayOf(top.L, top.a, top.b)) }
        while (cen.size < k) {
            var far: Pt? = null; var fd = 0.0
            for (q in pts) {
                var d = Double.MAX_VALUE
                for (c in cen) d = min(d, okDist(q, c))
                d *= q.w
                if (d > fd) { fd = d; far = q }
            }
            val f = far ?: break
            cen.add(doubleArrayOf(f.L, f.a, f.b))
        }
        val asg = IntArray(pts.size) { -1 }
        for (it in 0 until 10) {
            var moved = false
            for (i in pts.indices) {
                var bi = 0; var bd = Double.MAX_VALUE
                for (j in cen.indices) { val d = okDist(pts[i], cen[j]); if (d < bd) { bd = d; bi = j } }
                if (asg[i] != bi) { asg[i] = bi; moved = true }
            }
            if (!moved && it > 0) break
            val acc = Array(cen.size) { DoubleArray(4) }
            for (i in pts.indices) { val q = pts[i]; val s = acc[asg[i]]; s[0] += q.L * q.w; s[1] += q.a * q.w; s[2] += q.b * q.w; s[3] += q.w }
            cen = ArrayList(cen.indices.map { j -> val s = acc[j]; if (s[3] > 0) doubleArrayOf(s[0] / s[3], s[1] / s[3], s[2] / s[3]) else cen[j] })
        }
        val grp = cen.map { Grp(it[0], it[1], it[2]) }
        for (i in pts.indices) { val g = grp[asg[i]]; g.w += pts[i].w; g.cw += pts[i].C * pts[i].w }
        var best: Grp? = null
        for (g in grp) {
            if (g.w <= 0) continue
            val C = g.cw / g.w
            val h = (atan2(g.b, g.a) * 180 / PI + 360) % 360
            val skin = if (h > 30 && h < 85 && C < 0.12) 0.4 else 1.0
            g.h = h; g.C = C
            g.s = (g.w / tot).pow(0.75) * (C / 0.1).pow(1.15) * (1 - min(0.8, abs(g.L - 0.6) * 1.2)) * skin
            if (best == null || g.s > best.s) best = g
        }
        val b = best ?: return null
        if (b.s < 0.05) return null
        val alts = grp.filter { it.w > 0 && it.s >= 0 }.sortedByDescending { it.s }
        return Pick(b.h, b.C, b.L, alts)
    }

    //          Ton   Hell  Chroma Knopf-Hell Knopf-Ton
    private val CUR = arrayOf(
        doubleArrayOf(12.0, 0.66, 0.175, 0.56), doubleArrayOf(32.0, 0.70, 0.16, 0.58), doubleArrayOf(55.0, 0.75, 0.14, 0.62),
        doubleArrayOf(82.0, 0.82, 0.135, 0.655, 70.0), doubleArrayOf(152.0, 0.76, 0.15, 0.60), doubleArrayOf(188.0, 0.77, 0.115, 0.60),
        doubleArrayOf(225.0, 0.76, 0.12, 0.60), doubleArrayOf(255.0, 0.70, 0.15, 0.58), doubleArrayOf(280.0, 0.68, 0.15, 0.56),
        doubleArrayOf(305.0, 0.68, 0.17, 0.56), doubleArrayOf(335.0, 0.70, 0.175, 0.58), doubleArrayOf(358.0, 0.74, 0.14, 0.60),
    )

    private fun ugly(h: Double, C: Double, L: Double): Boolean =
        (h >= 88 && h < 130) || (h >= 25 && h < 88 && (C < 0.13 || L < 0.45)) || ((h < 25 || h >= 345) && (C < 0.11 || L < 0.42))

    private fun hueDist(a: Double, b: Double): Double { val d = abs(a - b) % 360; return if (d > 180) 360 - d else d }

    private fun chooseHue(c: Pick): Double {
        val best = c.alts.firstOrNull()
        val bh = best?.h ?: c.h; val bC = best?.C ?: c.c; val bL = best?.L ?: c.L; val bs = best?.s ?: 1.0
        if (!ugly(bh, bC, bL)) return bh
        val alt = c.alts.firstOrNull { it !== best && !ugly(it.h, it.C, it.L) && it.C >= 0.05 && it.s >= bs * 0.3 }
        if (alt != null) return alt.h
        if (bh >= 88 && bh < 130) return if (bh < 105) 82.0 else 152.0
        return if (bh < 25 || bh >= 345) 255.0 else 188.0
    }

    fun palette(c: Pick): Mood {
        val want = chooseHue(c)
        var e = CUR[0]
        for (x in CUR) if (hueDist(x[0], want) < hueDist(e[0], want)) e = x
        val h = e[0]; val L = e[1]; val C = e[2]; val fl = e[3]; val fh = if (e.size > 4) e[4] else h
        return Mood(
            accent = fromOklch(L, C, h),
            fill = fromOklch(fl, C, fh),
            text = fromOklch(max(0.8, L + 0.1), min(C, 0.13), h),
            btn = fromOklch(0.31, min(0.075, C * 0.45), h),
        )
    }

    /** Stimmung aus den Blurhashes (Hintergrund + Poster, bei Folgen die der Serie) – sofort, ohne Netz; "0" = farblos */
    fun fromHashes(it: Item): String {
        val bh = it.blurHashes
        val hs = ArrayList<String>()
        val serieOf = (it.isEpisode || it.type == "Season") && it.seriesId != null
        val bt = if (serieOf) it.parentBackdropTags.firstOrNull() else (it.backdropTags.firstOrNull() ?: it.parentBackdropTags.firstOrNull())
        bt?.let { t -> bh["Backdrop"]?.get(t)?.let { hs.add(it) } }
        val tags = if (serieOf) listOf(it.seriesPrimaryTag) else listOf(it.primaryTag, it.seriesPrimaryTag, it.thumbTag)
        for (tg in tags) {
            if (tg == null) continue
            val h = bh["Primary"]?.get(tg) ?: bh["Thumb"]?.get(tg)
            if (h != null) hs.add(h)
        }
        val px = hs.flatMap { decode(it) }
        if (px.isEmpty()) return "0"
        return pick(px)?.let { palette(it).enc() } ?: "0"
    }
}

/** Palette eines Titels; Farben gleiten weich in die genauere Farbe, sobald sie aus den echten (winzigen) Bildern bestimmt ist */
@Composable
fun rememberMoodPal(st: AppState, it: Item): Pal {
    val key = st.moodKey(it)
    var code by remember(key) { mutableStateOf(st.moodCode(it)) }
    LaunchedEffect(key) { st.moodRefine(it)?.let { c -> code = c } }
    val m = Mood.dec(code)
    val base = RsPal
    val spec = tween<Color>(450)
    val a by animateColorAsState(m?.let { Color(it.accent) } ?: base.accent, spec, label = "ma")
    val f by animateColorAsState(m?.let { Color(it.fill) } ?: base.accentFill, spec, label = "mf")
    val t by animateColorAsState(m?.let { Color(it.text) } ?: base.accentText, spec, label = "mt")
    val b by animateColorAsState(m?.let { Color(it.btn) } ?: base.btn, spec, label = "mb")
    return base.copy(accent = a, accentFill = f, accentText = t, btn = b)
}

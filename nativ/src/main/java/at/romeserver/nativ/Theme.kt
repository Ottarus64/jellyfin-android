package at.romeserver.nativ

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Farben wie im Web-Design „Romeserver“ (gleiche Werte) – Akzent je nach Titel anpassbar */
@Immutable
data class Pal(
    val bg: Color = Color(0xFF18191C),
    val surface: Color = Color(0xFF232429),
    val surface2: Color = Color(0xFF2C2E34),
    val text: Color = Color(0xFFEDEDEF),
    val dim: Color = Color(0xFFA3A6AE),
    val faint: Color = Color(0xFF6E717A),
    val accent: Color = Color(0xFFD97757),
    val accentFill: Color = Color(0xFFBD5D3A),
    val accentText: Color = Color(0xFFEBA085),
    /** runde Aktionsknöpfe (in der Farbstimmung des Titels getönt) */
    val btn: Color = Color(0xFF34363D),
    val border: Color = Color(0xFF3C3E46),
    val played: Color = Color(0xFF1FA374),
    val star: Color = Color(0xFFF5C518),
)

val RsPal = Pal()
val LocalPal = staticCompositionLocalOf { RsPal }

object Ts {
    val hero = TextStyle(fontSize = 30.sp, fontWeight = FontWeight.Bold, lineHeight = 34.sp, letterSpacing = (-0.3).sp)
    val title = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, lineHeight = 27.sp)
    val section = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.Bold, lineHeight = 24.sp)
    val body = TextStyle(fontSize = 15.sp, lineHeight = 22.sp)
    val meta = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, lineHeight = 18.sp)
    val small = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 16.sp)
    val button = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp)
}

/** Farbstimmung eines Titels aus seiner Bildfarbe: Farbton übernehmen, Sättigung/Helligkeit so, dass es auf dunklem Grund gut aussieht */
fun moodPal(base: Pal, argb: Int?): Pal {
    if (argb == null) return base
    val r = ((argb shr 16) and 0xFF) / 255f
    val g = ((argb shr 8) and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f
    val mx = max(r, max(g, b)); val mn = min(r, min(g, b)); val d = mx - mn
    if (d < 0.06f) return base                                   // fast grau: Design-Akzent behalten
    var h = when (mx) {
        r -> ((g - b) / d) % 6f
        g -> (b - r) / d + 2f
        else -> (r - g) / d + 4f
    } * 60f
    if (h < 0) h += 360f
    val s = (d / (1f - abs(mx + mn - 1f))).coerceIn(0f, 1f)
    val sat = max(0.42f, min(0.72f, s * 1.1f))
    return base.copy(
        accent = hsl(h, sat, 0.60f),
        accentFill = hsl(h, sat * 0.95f, 0.46f),
        accentText = hsl(h, sat * 0.9f, 0.74f),
    )
}

fun hsl(h: Float, s: Float, l: Float): Color {
    val c = (1f - abs(2f * l - 1f)) * s
    val x = c * (1f - abs((h / 60f) % 2f - 1f))
    val m = l - c / 2f
    val (r, g, b) = when {
        h < 60 -> Triple(c, x, 0f)
        h < 120 -> Triple(x, c, 0f)
        h < 180 -> Triple(0f, c, x)
        h < 240 -> Triple(0f, x, c)
        h < 300 -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Color(r + m, g + m, b + m)
}

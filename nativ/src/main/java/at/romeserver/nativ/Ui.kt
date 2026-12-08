package at.romeserver.nativ

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import kotlin.math.roundToInt

/** Bild aus dem Netz; kommt es aus dem Speicher, erscheint es ohne Einblenden (sofort) */
@Composable
fun Img(url: String?, modifier: Modifier = Modifier, scale: ContentScale = ContentScale.Crop, alignment: Alignment = Alignment.Center, fade: Int = 180) {
    if (url == null) return
    val ctx = LocalContext.current
    val req = remember(url) { ImageRequest.Builder(ctx).data(url).crossfade(fade).build() }
    AsyncImage(model = req, contentDescription = null, modifier = modifier, contentScale = scale, alignment = alignment)
}

/** Antippen: leicht kleiner werden (wie iOS), ohne Material-Welle */
@Composable
fun Modifier.press(onClick: () -> Unit, scaleTo: Float = 0.96f): Modifier {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) scaleTo else 1f, tween(if (pressed) 90 else 180), label = "press")
    return this.graphicsLayer { scaleX = s; scaleY = s }.clickable(interactionSource = src, indication = null, onClick = onClick)
}

/** Runder Glas-Knopf (Kopf über Bildern) */
@Composable
fun Glass(size: Dp = 44.dp, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier.size(size).press(onClick).clip(CircleShape)
            .background(Color(0x73101114)).border(1.dp, Color(0x24FFFFFF), CircleShape),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
fun Dots(n: Int, i: Int, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        for (k in 0 until n) {
            val on = k == i
            val w by animateFloatAsState(if (on) 18f else 6f, tween(260), label = "dot")
            Box(Modifier.height(6.dp).width(w.dp).clip(CircleShape).background(if (on) Color.White else Color(0x66FFFFFF)))
        }
    }
}

fun runtime(ticks: Long?): String? {
    if (ticks == null || ticks <= 0) return null
    val min = (ticks / 600_000_000L).toInt()
    return if (min >= 60) "${min / 60} Std. ${min % 60} Min." else "$min Min."
}

fun yearSpan(it: Item): String? {
    val y = it.year ?: return null
    if (!it.isSeries) return y.toString()
    val end = it.endDate?.take(4)?.toIntOrNull()
    return when {
        it.status == "Continuing" -> "$y – heute"
        end != null && end != y -> "$y – $end"
        else -> y.toString()
    }
}

/** Infozeile: ★ 8,4 · 2021 · FSK 12 · 2 Std. 3 Min. (bzw. Staffeln) */
private class Part(val text: String, val color: Color?, val chip: Boolean = false)

@Composable
fun MetaRow(it: Item, color: Color, modifier: Modifier = Modifier) {
    val parts = ArrayList<Part>()
    it.communityRating?.let { r -> parts.add(Part("★ " + String.format(java.util.Locale.GERMAN, "%.1f", r), Color(0xFFF5C542))) }
    it.criticRating?.let { c -> parts.add(Part((if (c >= 60) "🍅 " else "🤢 ") + c.roundToInt() + " %", null)) }
    yearSpan(it)?.let { y -> parts.add(Part(y, null)) }
    it.officialRating?.let { o -> parts.add(Part(o, null, chip = true)) }
    (if (it.isSeries) it.childCount?.let { c -> if (c == 1) "1 Staffel" else "$c Staffeln" } else runtime(it.runTimeTicks))?.let { e -> parts.add(Part(e, null)) }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        parts.forEachIndexed { k, p ->
            if (k > 0) Text("  ·  ", style = Ts.meta, color = color.copy(alpha = 0.55f))
            if (p.chip) Text(p.text, style = Ts.small.copy(fontWeight = FontWeight.SemiBold), color = color,
                modifier = Modifier.border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp))
            else Text(p.text, style = Ts.meta, color = p.color ?: color, maxLines = 1)
        }
    }
}

@Composable
fun SectionTitle(t: String, modifier: Modifier = Modifier) {
    Text(t, style = Ts.section, color = LocalPal.current.text, modifier = modifier.padding(start = 20.dp, end = 20.dp, top = 26.dp, bottom = 12.dp),
        maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 19.sp)
}

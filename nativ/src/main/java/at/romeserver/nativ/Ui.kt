package at.romeserver.nativ

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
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

// ---------------- Gemeinsame Bilder beim Seitenwechsel (Poster, Hintergrund, Folgenbild „wachsen“ in die neue Seite) ----------------

@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSts = staticCompositionLocalOf<SharedTransitionScope?> { null }
val LocalAvs = staticCompositionLocalOf<AnimatedVisibilityScope?> { null }

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.shared(key: String): Modifier {
    val sts = LocalSts.current ?: return this
    val avs = LocalAvs.current ?: return this
    return with(sts) { this@shared.sharedElement(rememberSharedContentState(key = key), animatedVisibilityScope = avs) }
}

// ---------------- Blatt von unten (Staffelwahl, Spuren, Mehr) – wie im Web: dunkle Fläche, Griff, gleitet weich herein ----------------

class SheetState {
    var content by mutableStateOf<(@Composable ColumnScope.() -> Unit)?>(null)
        private set
    var title by mutableStateOf("")
        private set
    internal var last: (@Composable ColumnScope.() -> Unit)? = null
    val open get() = content != null
    fun show(t: String, c: @Composable ColumnScope.() -> Unit) { title = t; last = c; content = c }
    fun hide() { content = null }
}

private val SheetEase = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)

@Composable
fun BoxScope.SheetHost(state: SheetState) {
    val pal = LocalPal.current
    val open = state.open
    BackHandler(enabled = open) { state.hide() }
    AnimatedVisibility(open, Modifier.matchParentSize(), enter = fadeIn(tween(250)), exit = fadeOut(tween(220))) {
        Box(Modifier.fillMaxSize().background(Color(0x80000000)).press({ state.hide() }, 1f))
    }
    val maxH = (LocalConfiguration.current.screenHeightDp * 0.78f).dp
    AnimatedVisibility(
        open, Modifier.align(Alignment.BottomCenter),
        enter = slideInVertically(tween(340, easing = SheetEase)) { it },
        exit = slideOutVertically(tween(240, easing = SheetEase)) { it },
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = maxH)
                .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                .background(pal.surface).press({}, 1f).navigationBarsPadding(),
        ) {
            Box(Modifier.fillMaxWidth().height(22.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.width(38.dp).height(4.dp).clip(CircleShape).background(Color(0x47FFFFFF)))
            }
            if (state.title.isNotEmpty()) Text(state.title, style = Ts.title.copy(fontSize = 18.sp), color = pal.text, modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp))
            Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 8.dp, end = 8.dp, bottom = 12.dp)) {
                (state.content ?: state.last)?.invoke(this)
            }
        }
    }
}

/** Eine Zeile im Blatt: Symbol/Bild links, Text, Häkchen rechts wenn gewählt */
@Composable
fun SheetRow(text: String, sub: String? = null, selected: Boolean = false, lead: (@Composable () -> Unit)? = null, color: Color? = null, onClick: () -> Unit) {
    val pal = LocalPal.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).press(onClick, 0.98f).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (lead != null) { lead(); Spacer(Modifier.width(14.dp)) }
        Column(Modifier.weight(1f)) {
            Text(text, style = Ts.button, color = color ?: if (selected) pal.accentText else pal.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!sub.isNullOrEmpty()) Text(sub, style = Ts.small.copy(fontSize = 13.sp, fontWeight = FontWeight.Normal), color = pal.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (selected) Text("✓", style = Ts.button, color = pal.accentText)
    }
}

// ---------------- Kopf über allen Seiten: Zurück, Zeichen, Profil (wie im Web) ----------------

@Composable
fun TopBar(st: AppState, back: Boolean, onLogo: () -> Unit) {
    val pal = LocalPal.current
    var menu by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (back) {
                Glass(onClick = { st.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = Color.White, modifier = Modifier.size(22.dp)) }
                Spacer(Modifier.width(8.dp))
            }
            Glass(onClick = onLogo) { Image(painterResource(R.drawable.rs_logo_mark), null, Modifier.size(24.dp)) }
            Spacer(Modifier.weight(1f))
            Glass(onClick = { menu = !menu }) {
                val u = st.api.userImage()
                if (u != null) Img(u, Modifier.fillMaxSize().clip(CircleShape))
                else Text((st.session.userName ?: "?").take(1).uppercase(), style = Ts.button, color = pal.text)
            }
        }
        if (menu) {
            Box(Modifier.fillMaxSize().press({ menu = false }, 1f)) {
                Column(
                    Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 60.dp, end = 14.dp).widthIn(min = 210.dp)
                        .clip(RoundedCornerShape(16.dp)).background(RsPal.surface2).padding(vertical = 6.dp),
                ) {
                    Text(st.session.userName ?: "", style = Ts.meta, color = pal.dim, modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp))
                    Text("Startseite", style = Ts.button, color = pal.text, modifier = Modifier.fillMaxWidth().press({ menu = false; st.goHome() }, 0.98f).padding(horizontal = 18.dp, vertical = 12.dp))
                    Text("Neu laden", style = Ts.button, color = pal.text, modifier = Modifier.fillMaxWidth().press({ menu = false; st.goHome(); st.loadHome(force = true) }, 0.98f).padding(horizontal = 18.dp, vertical = 12.dp))
                    Text("Abmelden", style = Ts.button, color = Color(0xFFF08A8D), modifier = Modifier.fillMaxWidth().press({ menu = false; st.logout() }, 0.98f).padding(horizontal = 18.dp, vertical = 12.dp))
                }
            }
        }
    }
}

// ---------------- kleine Formate (wie im Web) ----------------

/** 1 h 23 min → „1h 23m“ / „45 min“ */
fun durShort(ticks: Long?): String? {
    if (ticks == null || ticks <= 0) return null
    val m = Math.round(ticks / 600_000_000.0).toInt()
    if (m <= 0) return null
    return if (m >= 60) "${m / 60}h ${m % 60}m" else "$m min"
}

/** Bytes → „26.11 GB“ (wie Jellyfin Enhanced) */
fun fmtSize(b: Long?): String? {
    if (b == null || b <= 0) return null
    val u = arrayOf("Bytes", "KB", "MB", "GB", "TB", "PB")
    val i = (Math.log(b.toDouble()) / Math.log(1024.0)).toInt().coerceIn(0, u.size - 1)
    val v = String.format(java.util.Locale.US, "%.2f", b / Math.pow(1024.0, i.toDouble())).trimEnd('0').trimEnd('.')
    return "$v ${u[i]}"
}

fun fmtDate(iso: String?): String? {
    val d = iso?.take(10)?.split('-') ?: return null
    if (d.size != 3) return null
    return "${d[2]}.${d[1]}.${d[0]}"
}

fun rating1(r: Double): String = String.format(java.util.Locale.US, "%.1f", r)

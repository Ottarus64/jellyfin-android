package at.romeserver.nativ

import android.content.Context
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun DetailScreen(st: AppState, s: Screen.Detail, sts: SharedTransitionScope, avs: AnimatedVisibilityScope) {
    val it = st.full[s.item.id] ?: s.item
    // Farbstimmung aus der Bildfarbe des Titels – sofort (aus dem BlurHash), kein Umspringen
    val pal = remember(it.id) { moodPal(RsPal, it.blurColor() ?: it.blurColor("Primary")) }
    val ctx = LocalContext.current
    val list = rememberLazyListState()
    val seriesId = if (it.isSeries) it.id else null
    LaunchedEffect(seriesId) { if (seriesId != null) st.loadSeasons(seriesId) }

    CompositionLocalProvider(LocalPal provides pal) {
        BoxWithConstraints(Modifier.fillMaxSize().background(pal.bg)) {
            val heroH = (maxHeight * 0.62f).coerceAtLeast(400.dp)
            val heroPx = with(LocalDensity.current) { heroH.toPx() }
            LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
                item(key = "hero") { Hero(st, it, heroH, sts, avs) }
                item(key = "act") { Actions(st, it, ctx) }
                item(key = "ov") { Overview(it) }
                if (seriesId != null) {
                    val ss = st.seasons[seriesId].orEmpty()
                    if (ss.isNotEmpty()) {
                        item(key = "seasons") { SeasonsAndEpisodes(st, seriesId, ss, ctx) }
                    }
                }
                item(key = "end") { Column { Spacer(Modifier.height(36.dp)); Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars)) } }
            }
            val sbH = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this).toFloat() }
            val sbAlpha by remember(heroPx, sbH) {
                derivedStateOf {
                    if (list.firstVisibleItemIndex > 0) 1f else ((list.firstVisibleItemScrollOffset - (heroPx - sbH - 120f)) / 70f).coerceIn(0f, 1f)
                }
            }
            Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).graphicsLayer { alpha = sbAlpha }.background(pal.bg))
            Box(Modifier.statusBarsPadding().padding(horizontal = 16.dp, vertical = 6.dp)) {
                Glass(onClick = { st.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = Color.White, modifier = Modifier.size(24.dp)) }
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun Hero(st: AppState, it: Item, h: Dp, sts: SharedTransitionScope, avs: AnimatedVisibilityScope) {
    val pal = LocalPal.current
    Box(Modifier.fillMaxWidth().height(h)) {
        val blur = it.blurColor()?.let { c -> Color(c) } ?: pal.surface
        Box(Modifier.fillMaxSize().background(blur)) {
            val bd = with(sts) { Modifier.sharedElement(rememberSharedContentState(key = "bd-" + it.id), animatedVisibilityScope = avs) }
            Img(st.api.backdrop(it), bd.fillMaxSize(), alignment = Alignment.TopCenter)
        }
        Box(Modifier.fillMaxWidth().height(140.dp).background(Brush.verticalGradient(0f to Color(0x8C000000), 1f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 0.42f to Color.Transparent, 0.8f to pal.bg.copy(alpha = 0.86f), 1f to pal.bg)))
        Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 22.dp).padding(bottom = 4.dp)) {
            val logo = st.api.logo(it)
            if (logo != null && !it.isEpisode) {
                val lm = with(sts) { Modifier.sharedElement(rememberSharedContentState(key = "lg-" + it.id), animatedVisibilityScope = avs) }
                Img(logo, lm.heightIn(max = 96.dp).widthIn(max = 300.dp).fillMaxWidth(0.75f), scale = ContentScale.Fit, alignment = Alignment.BottomStart, fade = 0)
            } else {
                if (it.isEpisode && it.seriesName != null) {
                    Text(it.seriesName, style = Ts.meta, color = pal.accentText, maxLines = 1)
                    Spacer(Modifier.height(4.dp))
                }
                Text(it.name, style = Ts.hero, color = Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            if (!it.originalTitle.isNullOrBlank() && it.originalTitle != it.name && !it.isEpisode) {
                Spacer(Modifier.height(6.dp))
                Text(it.originalTitle, style = Ts.meta, color = pal.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(12.dp))
            if (it.isEpisode) Text("Staffel ${it.parentIndex ?: 0} · Folge ${it.index ?: 0}", style = Ts.meta, color = Color(0xE6FFFFFF))
            MetaRow(it, Color(0xE6FFFFFF))
            if (it.genres.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(it.genres.take(4).joinToString("  •  "), style = Ts.meta, color = pal.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun Actions(st: AppState, it: Item, ctx: Context) {
    val pal = LocalPal.current
    val ud = it.userData
    val resumeTicks = ud?.positionTicks ?: 0L
    Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            Modifier.weight(1f).height(52.dp).press({ st.play(ctx, it) }).clip(RoundedCornerShape(16.dp)).background(pal.accentFill).padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(6.dp))
            val label = when {
                resumeTicks > 0 && it.runTimeTicks != null -> "Fortsetzen · noch " + (runtime(it.runTimeTicks - resumeTicks) ?: "")
                resumeTicks > 0 -> "Fortsetzen"
                it.isSeries -> "Abspielen"
                else -> "Abspielen"
            }
            Text(label, style = Ts.button, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        RoundBtn(on = ud?.played == true, onClick = { st.togglePlayed(it) }) {
            Icon(Icons.Filled.Check, null, tint = if (ud?.played == true) Color.White else pal.text, modifier = Modifier.size(24.dp))
        }
        RoundBtn(on = ud?.isFavorite == true, onClick = { st.toggleFavorite(it) }) {
            Icon(if (ud?.isFavorite == true) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, null, tint = if (ud?.isFavorite == true) Color.White else pal.text, modifier = Modifier.size(22.dp))
        }
    }
    val pct = ud?.playedPercentage
    if (pct != null && pct > 0 && !it.isSeries) {
        Box(Modifier.padding(start = 22.dp, end = 22.dp, top = 12.dp).fillMaxWidth().height(4.dp).clip(CircleShape).background(Color(0x2EFFFFFF))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth((pct / 100.0).toFloat().coerceIn(0.02f, 1f)).background(pal.accent))
        }
    }
}

@Composable
private fun RoundBtn(on: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    val pal = LocalPal.current
    Box(Modifier.size(52.dp).press(onClick).clip(CircleShape).background(if (on) pal.accentFill else pal.surface2), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun Overview(it: Item) {
    val pal = LocalPal.current
    var open by remember(it.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 22.dp).animateContentSize(tween(220))) {
        it.taglines.firstOrNull()?.let { t ->
            Text(t, style = Ts.body.copy(fontStyle = FontStyle.Italic), color = pal.accentText)
            Spacer(Modifier.height(8.dp))
        }
        val ov = it.overview
        if (!ov.isNullOrBlank()) {
            Text(ov, style = Ts.body, color = pal.text.copy(alpha = 0.9f), maxLines = if (open) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.press({ open = !open }, 1f))
            if (!open && ov.length > 220) {
                Spacer(Modifier.height(6.dp))
                Text("Mehr anzeigen", style = Ts.meta, color = pal.accentText, modifier = Modifier.press({ open = true }))
            }
        }
    }
}

@Composable
private fun SeasonsAndEpisodes(st: AppState, seriesId: String, seasons: List<Item>, ctx: Context) {
    val pal = LocalPal.current
    var sel by remember(seriesId) { mutableStateOf(seasons.firstOrNull { (it.userData?.unplayedCount ?: 0) > 0 }?.id ?: seasons.first().id) }
    LaunchedEffect(sel) { st.loadEpisodes(seriesId, sel) }
    Column(Modifier.fillMaxWidth().padding(top = 26.dp)) {
        LazyRow(contentPadding = PaddingValues(horizontal = 22.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(seasons, key = { it.id }) { s ->
                val on = s.id == sel
                Text(s.name, style = Ts.meta, color = if (on) Color.White else pal.dim, maxLines = 1,
                    modifier = Modifier.press({ sel = s.id }).clip(RoundedCornerShape(12.dp)).background(if (on) pal.accentFill else pal.surface).padding(horizontal = 16.dp, vertical = 10.dp))
            }
        }
        Spacer(Modifier.height(14.dp))
        val eps = st.episodes[sel]
        if (eps == null) {
            Box(Modifier.fillMaxWidth().height(120.dp))
        } else {
            eps.forEach { e -> EpisodeRow(st, e, ctx) }
        }
    }
}

@Composable
private fun EpisodeRow(st: AppState, e: Item, ctx: Context) {
    val pal = LocalPal.current
    Row(Modifier.fillMaxWidth().press({ st.play(ctx, e) }, 0.98f).padding(horizontal = 22.dp, vertical = 9.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.width(150.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(e.blurColor("Primary")?.let { c -> Color(c) } ?: pal.surface)) {
            Img(st.api.landscape(e, 400), Modifier.fillMaxSize())
            val pct = e.userData?.playedPercentage
            if (pct != null && pct > 0) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(7.dp).height(3.dp).clip(CircleShape).background(Color(0x59FFFFFF))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth((pct / 100.0).toFloat().coerceIn(0.03f, 1f)).background(pal.accent))
                }
            }
            if (e.userData?.played == true) {
                Box(Modifier.align(Alignment.TopEnd).padding(5.dp).size(18.dp).clip(CircleShape).background(pal.accentFill), contentAlignment = Alignment.Center) {
                    Text("✓", style = Ts.small, color = Color.White)
                }
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("${e.index ?: ""}. ${e.name}", style = Ts.meta, color = pal.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            runtime(e.runTimeTicks)?.let { r -> Text(r, style = Ts.small, color = pal.faint) }
            e.overview?.let { o ->
                Spacer(Modifier.height(4.dp))
                Text(o, style = Ts.small, color = pal.dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

package at.romeserver.nativ

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Info
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun HomeScreen(st: AppState, sts: SharedTransitionScope, avs: AnimatedVisibilityScope) {
    val pal = LocalPal.current
    val list = st.homeList
    var menu by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize().background(pal.bg)) {
        val spotH = (maxHeight * 0.66f).coerceAtLeast(420.dp)
        val spotPx = with(LocalDensity.current) { spotH.toPx() }
        LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
            item(key = "spot", contentType = "spot") { Spotlight(st, spotH, sts, avs) }
            if (st.homeError != null && st.spot.isEmpty()) item(key = "err") {
                Text(st.homeError ?: "", style = Ts.body, color = pal.dim, modifier = Modifier.padding(24.dp).press({ st.loadHome(force = true) }))
            }
            if (st.resume.isNotEmpty()) item(key = "resume", contentType = "rowL") { LandRow("Weiterschauen", st.resume, st) }
            if (st.nextUp.isNotEmpty()) item(key = "next", contentType = "rowL") { LandRow("Nächste Folgen", st.nextUp, st) }
            if (st.movies.isNotEmpty()) item(key = "movies", contentType = "rowP") { PosterRow("Neue Filme", st.movies, st) }
            if (st.shows.isNotEmpty()) item(key = "shows", contentType = "rowP") { PosterRow("Neue Serien", st.shows, st) }
            item(key = "end") { Column { Spacer(Modifier.height(32.dp)); Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars)) } }
        }
        // Statusleiste: Fläche in der Grundfarbe blendet ein, sobald das Spotlight-Bild nach oben weg ist
        val sbH = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this).toFloat() }
        val sbAlpha by remember(spotPx, sbH) {
            derivedStateOf {
                if (list.firstVisibleItemIndex > 0) 1f
                else ((list.firstVisibleItemScrollOffset - (spotPx - sbH - 120f)) / 70f).coerceIn(0f, 1f)
            }
        }
        Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).graphicsLayer { alpha = sbAlpha }.background(pal.bg))
        // Kopf: Zeichen links, Profilbild rechts (Glas)
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Glass(onClick = { st.scope.launch { list.animateScrollToItem(0) } }) { Image(painterResource(R.drawable.rs_logo_mark), null, Modifier.size(26.dp)) }
            Glass(onClick = { menu = !menu }) {
                val u = st.api.userImage()
                if (u != null) Img(u, Modifier.fillMaxSize().clip(CircleShape))
                else Text((st.session.userName ?: "?").take(1).uppercase(), style = Ts.button, color = pal.text)
            }
        }
        if (menu) {
            Box(Modifier.fillMaxSize().press({ menu = false }, 1f)) {
                Column(
                    Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 60.dp, end = 16.dp).widthIn(min = 200.dp)
                        .clip(RoundedCornerShape(16.dp)).background(pal.surface2).padding(vertical = 6.dp),
                ) {
                    Text(st.session.userName ?: "", style = Ts.meta, color = pal.dim, modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp))
                    Text("Neu laden", style = Ts.button, color = pal.text, modifier = Modifier.fillMaxWidth().press({ menu = false; st.loadHome(force = true) }, 0.98f).padding(horizontal = 18.dp, vertical = 12.dp))
                    Text("Abmelden", style = Ts.button, color = Color(0xFFF08A8D), modifier = Modifier.fillMaxWidth().press({ menu = false; st.logout() }, 0.98f).padding(horizontal = 18.dp, vertical = 12.dp))
                }
            }
        }
    }
}

// ---------------- Spotlight (wie Affinity) ----------------

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun Spotlight(st: AppState, h: Dp, sts: SharedTransitionScope, avs: AnimatedVisibilityScope) {
    val pal = LocalPal.current
    val items = st.spot
    if (items.isEmpty()) {
        Box(Modifier.fillMaxWidth().height(h).background(Brush.verticalGradient(0f to pal.surface, 1f to pal.bg)))
        return
    }
    val n = items.size
    // „endlos“: sehr viele Seiten, Start in der Mitte – nach dem letzten kommt nahtlos das erste
    val pager = rememberPagerState(initialPage = if (st.spotPage >= 0) st.spotPage else n * 500, pageCount = { n * 1000 })
    LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect { st.spotPage = it } }
    // von selbst weiter, solange niemand wischt
    LaunchedEffect(pager, n) {
        while (true) {
            delay(8000)
            if (!pager.isScrollInProgress && st.top is Screen.Home) pager.animateScrollToPage(pager.currentPage + 1, animationSpec = tween(650))
        }
    }
    val ctx = LocalContext.current
    Box(Modifier.fillMaxWidth().height(h)) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), beyondViewportPageCount = 1, key = { it }) { p ->
            val it = items[p % n]
            SpotSlide(st, it, h, p == pager.currentPage, sts, avs)
        }
        val cur = items[pager.currentPage % n]
        // Leiste unten: Info links, Punkte Mitte, Abspielen rechts
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 6.dp).height(52.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glass(48.dp, onClick = { st.open(cur, fromSpot = true) }) { Icon(Icons.Outlined.Info, null, tint = Color.White, modifier = Modifier.size(24.dp)) }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Dots(n, pager.currentPage % n) }
            Box(
                Modifier.size(52.dp).press({ st.play(ctx, cur) }).clip(CircleShape).background(pal.accentFill),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(30.dp)) }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun SpotSlide(st: AppState, it: Item, h: Dp, current: Boolean, sts: SharedTransitionScope, avs: AnimatedVisibilityScope) {
    val pal = LocalPal.current
    val blur = it.blurColor()?.let { c -> Color(c) } ?: pal.surface
    Box(Modifier.fillMaxSize().press({ st.open(it, fromSpot = true) }, 1f)) {
        val bdMod = if (current) with(sts) { Modifier.sharedElement(rememberSharedContentState(key = "bd-" + it.id), animatedVisibilityScope = avs) } else Modifier
        Box(Modifier.fillMaxSize().background(blur)) {
            Img(st.api.backdrop(it), bdMod.fillMaxSize(), alignment = Alignment.TopCenter)
        }
        // oben leicht dunkler (Kopf lesbar), unten in den Grund
        Box(Modifier.fillMaxWidth().height(140.dp).background(Brush.verticalGradient(0f to Color(0x8C000000), 1f to Color.Transparent)))
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0f to Color.Transparent, 0.45f to Color.Transparent, 0.78f to pal.bg.copy(alpha = 0.82f), 1f to pal.bg),
            ),
        )
        Column(Modifier.align(Alignment.BottomStart).padding(start = 22.dp, end = 22.dp, bottom = 70.dp)) {
            val logo = st.api.logo(it)
            if (logo != null) {
                val lm = if (current) with(sts) { Modifier.sharedElement(rememberSharedContentState(key = "lg-" + it.id), animatedVisibilityScope = avs) } else Modifier
                Img(logo, lm.heightIn(max = 92.dp).widthIn(max = 280.dp).fillMaxWidth(0.72f), scale = ContentScale.Fit, alignment = Alignment.BottomStart, fade = 0)
            } else {
                Text(it.name, style = Ts.hero, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(14.dp))
            MetaRow(it, Color(0xE6FFFFFF))
            if (it.genres.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(it.genres.take(3).joinToString("  •  "), style = Ts.meta, color = Color(0xB3FFFFFF), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

// ---------------- Reihen ----------------

@Composable
private fun LandRow(title: String, items: List<Item>, st: AppState) {
    val pal = LocalPal.current
    Column {
        SectionTitle(title)
        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(items, key = { it.id }) { it ->
                Column(Modifier.width(250.dp).press({ st.open(it) })) {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp)).background(it.blurColor("Primary")?.let { c -> Color(c) } ?: pal.surface)) {
                        Img(st.api.landscape(it), Modifier.fillMaxSize())
                        val pct = it.userData?.playedPercentage
                        if (pct != null && pct > 0) {
                            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(10.dp).height(4.dp).clip(CircleShape).background(Color(0x59FFFFFF))) {
                                Box(Modifier.fillMaxHeight().fillMaxWidth((pct / 100.0).toFloat().coerceIn(0.03f, 1f)).background(pal.accent))
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(if (it.isEpisode) it.seriesName ?: it.name else it.name, style = Ts.meta, color = pal.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (it.isEpisode) Text("S${it.parentIndex ?: 0} · F${it.index ?: 0} · ${it.name}", style = Ts.small, color = pal.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun PosterRow(title: String, items: List<Item>, st: AppState) {
    val pal = LocalPal.current
    Column {
        SectionTitle(title)
        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(items, key = { it.id }) { it ->
                Column(Modifier.width(122.dp).press({ st.open(it) })) {
                    Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)).background(it.blurColor("Primary")?.let { c -> Color(c) } ?: pal.surface)) {
                        Img(st.api.poster(it), Modifier.fillMaxSize())
                        if (it.userData?.played == true) {
                            Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(20.dp).clip(CircleShape).background(pal.accentFill), contentAlignment = Alignment.Center) {
                                Text("✓", style = Ts.small, color = Color.White)
                            }
                        }
                    }
                    Spacer(Modifier.height(7.dp))
                    Text(it.name, style = Ts.small, color = pal.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

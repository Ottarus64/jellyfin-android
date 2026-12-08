package at.romeserver.nativ

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Theaters
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale

// ---------------- Schrift der Detailseiten (Werte aus dem Web-Design) ----------------
private object Ds {
    val title = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, lineHeight = 27.sp, letterSpacing = (-0.2).sp)
    val epTitle = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold, lineHeight = 30.sp, letterSpacing = (-0.5).sp)
    val orig = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium, lineHeight = 19.sp)
    val meta = TextStyle(fontSize = 15.sp, lineHeight = 20.sp)
    val body = TextStyle(fontSize = 16.sp, lineHeight = 25.sp)
    val section = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, lineHeight = 25.sp, letterSpacing = (-0.2).sp)
    val label = TextStyle(fontSize = 15.sp, lineHeight = 20.sp)
    val chip = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 17.sp)
    val epCardT = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp)
    val epCardM = TextStyle(fontSize = 13.sp, lineHeight = 17.sp)
    val epCardO = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
}
private val MetaText = Color(0xFFE8E9EC)
private val BodyText = Color(0xFFE3E4E8)

@Composable
fun DetailScreen(st: AppState, s: Screen.Detail) {
    val it = st.full[s.item.id] ?: s.item
    val pal = rememberMoodPal(st, it)
    val sheet = remember { SheetState() }
    val list = rememberLazyListState()
    LaunchedEffect(it.id) {
        st.loadExtras(it)
        if (it.isSeries) st.loadSeries(it.id)
        it.seriesId?.let { sid -> if (it.isEpisode) st.loadSeries(sid) }
    }
    CompositionLocalProvider(LocalPal provides pal) {
        BoxWithConstraints(Modifier.fillMaxSize().background(pal.bg)) {
            val screenH = maxHeight
            val screenW = maxWidth
            val bdH = screenH * 0.5f
            if (it.isEpisode) EpisodePage(st, it, list, sheet, screenW) else TitlePage(st, it, list, sheet, bdH, screenH * 0.44f, screenW)
            // Statusleiste: Fläche in der Grundfarbe, sobald das Bild darunter weggescrollt ist (Folgenseite: immer)
            val density = LocalDensity.current
            val sbH = with(density) { WindowInsets.statusBars.getTop(this).toFloat() }
            val bdPx = with(density) { bdH.toPx() }
            val ep = it.isEpisode
            val sbAlpha by remember(bdPx, sbH, ep) {
                derivedStateOf {
                    when {
                        ep -> if (list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 4) 1f else 0f
                        list.firstVisibleItemIndex > 0 -> 1f
                        else -> ((list.firstVisibleItemScrollOffset - (bdPx - sbH - 150f)) / 80f).coerceIn(0f, 1f)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).graphicsLayer { alpha = sbAlpha }.background(pal.bg))
            TopBar(st, back = true, onLogo = { st.goHome() })
            SheetHost(sheet)
        }
    }
}

// =====================================================================================================
// Film- und Serienseite: Hintergrund, Poster links darüber, Titel daneben, runde Knöpfe, Text, Links, Folgen
// =====================================================================================================

@Composable
private fun TitlePage(st: AppState, it: Item, list: LazyListState, sheet: SheetState, bdH: Dp, posterTop: Dp, screenW: Dp) {
    val ctx = LocalContext.current
    LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
        item(key = "head") { Head(st, it, bdH, posterTop) }
        item(key = "acts") { ActionRow(st, it, ctx, sheet, screenW, Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp)) }
        item(key = "text") { TextBlock(it, moreAtEnd = it.isSeries, Modifier.padding(start = 20.dp, end = 20.dp, top = 26.dp)) }
        item(key = "facts") { Facts(st, it) }
        if (it.isMovie) {
            item(key = "tracks") { Tracks(st, it, sheet) }
            item(key = "tech") { Tech(it) }
        }
        if (it.isSeries) item(key = "shelf") { Shelf(st, it.id, it.name, null, sheet, screenW) }
        val cast = it.people.filter { p -> p.type == "Actor" || p.type == "GuestStar" }.take(30)
        if (cast.isNotEmpty()) item(key = "cast") { CastRow(st, cast) }
        val sim = st.similar[it.id].orEmpty()
        if (sim.isNotEmpty()) item(key = "sim") { SimilarRow(st, sim) }
        item(key = "end") { Column { Spacer(Modifier.height(40.dp)); Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars)) } }
    }
}

@Composable
private fun Head(st: AppState, it: Item, bdH: Dp, posterTop: Dp) {
    val pal = LocalPal.current
    Box(Modifier.fillMaxWidth()) {
        val blur = it.blurColor()?.let { c -> Color(c) } ?: pal.surface
        Box(Modifier.fillMaxWidth().height(bdH).background(blur)) {
            Img(st.api.backdrop(it), Modifier.shared("bd-" + it.id).fillMaxSize(), alignment = Alignment.TopCenter)
        }
        // oben leicht dunkler (Kopf lesbar), unten weich in den Grund
        Box(Modifier.fillMaxWidth().height(130.dp).background(Brush.verticalGradient(0f to Color(0x80000000), 1f to Color.Transparent)))
        Box(Modifier.fillMaxWidth().height(bdH).background(Brush.verticalGradient(0f to Color.Transparent, 0.5f to Color.Transparent, 0.8f to pal.bg.copy(alpha = 0.82f), 1f to pal.bg)))
        Row(Modifier.fillMaxWidth().padding(top = posterTop, start = 16.dp, end = 18.dp), verticalAlignment = Alignment.Bottom) {
            Poster(st, it, 120.dp)
            Spacer(Modifier.width(18.dp))
            Column(Modifier.weight(1f).padding(bottom = 4.dp)) {
                Text(it.name, style = Ds.title, color = Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis)
                val ot = it.originalTitle
                if (!ot.isNullOrBlank() && ot != it.name) {
                    Spacer(Modifier.height(3.dp))
                    Text(ot, style = Ds.orig, color = pal.dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(10.dp))
                MetaLines(st, it)
            }
        }
    }
}

@Composable
private fun Poster(st: AppState, it: Item, w: Dp) {
    val pal = LocalPal.current
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier.width(w).aspectRatio(2f / 3f).shadow(16.dp, shape, ambientColor = Color.Black, spotColor = Color.Black)
            .shared("ps-" + it.id).clip(shape).background(it.blurColor("Primary")?.let { c -> Color(c) } ?: pal.surface),
    ) {
        Img(st.api.poster(it, 420), Modifier.fillMaxSize())
        it.communityRating?.let { r ->
            Text(
                rating1(r), style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Bold, lineHeight = 12.sp), color = Color(0xFF0E2A12),
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFF45C562)).padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
    }
}

/** zwei Infozeilen: „1994  2h 23m  [R]  ★ 9.3“ und „🍅 89  💾 26.11 GB“ */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MetaLines(st: AppState, it: Item) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        yearSpan(it)?.let { y -> Text(y.replace(" – ", " - "), style = Ds.meta, color = MetaText, maxLines = 1) }
        if (!it.isSeries) durShort(it.runTimeTicks)?.let { d -> Text(d, style = Ds.meta, color = MetaText, maxLines = 1) }
        it.officialRating?.let { o -> RatingChip(o) }
        it.communityRating?.let { r -> Star(r) }
    }
    val size = st.sizes[it.id] ?: if (it.isSeries) null else it.mediaSources.firstOrNull()?.size
    val crit = it.criticRating
    if (crit != null || size != null) {
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (crit != null) Text((if (crit >= 60) "🍅 " else "🤢 ") + Math.round(crit), style = Ds.meta, color = MetaText, maxLines = 1)
            fmtSize(size)?.let { z ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Save, null, tint = MetaText, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(z, style = Ds.meta, color = MetaText, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun RatingChip(o: String) {
    Text(
        o, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, lineHeight = 17.sp), color = MetaText, maxLines = 1,
        modifier = Modifier.border(1.dp, Color(0x99FFFFFF), RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

@Composable
private fun Star(r: Double, style: TextStyle = Ds.meta) {
    val pal = LocalPal.current
    Text(buildAnnotatedString {
        withStyle(SpanStyle(color = pal.star)) { append("★ ") }
        append(rating1(r))
    }, style = style, color = MetaText, maxLines = 1)
}

// ---------------- Knopfreihe: ▶ groß in der Stimmungsfarbe, daneben runde getönte Knöpfe ----------------

@Composable
private fun ActionRow(st: AppState, it: Item, ctx: Context, sheet: SheetState, screenW: Dp, modifier: Modifier) {
    val pal = LocalPal.current
    val ud = it.userData
    val hasTrailer = !it.isEpisode && ((it.localTrailerCount ?: 0) > 0 || it.remoteTrailers.isNotEmpty())
    val n = 5 + (if (hasTrailer) 1 else 0) + (if (it.isSeries) 1 else 0)
    val gap = 10.dp
    val avail = screenW - 32.dp
    val small = min(44.dp, (avail - 50.dp - gap * (n - 1)) / (n - 1))
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
            Box(Modifier.size(50.dp).press({ st.play(ctx, it) }).clip(CircleShape).background(pal.accentFill), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(28.dp))
            }
            if (hasTrailer) RoundBtn(small, Icons.Filled.Theaters, onClick = { st.trailer(ctx, it) })
            if (it.isSeries) RoundBtn(small, Icons.Filled.Shuffle, onClick = { st.shuffle(ctx, it.id) })
            val played = ud?.played == true
            RoundBtn(small, Icons.Filled.Check, bg = if (played) pal.played else null, onClick = { st.togglePlayed(it) })
            val fav = ud?.isFavorite == true
            RoundBtn(small, if (fav) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder, tint = if (fav) Color(0xFFFF5C72) else Color.White, onClick = { st.toggleFavorite(it) })
            val wl = ud?.likes == true
            RoundBtn(small, if (wl) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder, bg = if (wl) pal.played else null, onClick = { st.toggleLikes(it) })
            RoundBtn(small, Icons.Filled.MoreVert, onClick = { sheet.show(it.name) { MoreMenu(st, it, ctx, sheet) } })
        }
        // angefangen: wie weit, und wie lange noch
        val pos = ud?.positionTicks ?: 0L
        val rt = it.runTimeTicks
        if (!it.isSeries && pos > 0 && rt != null && rt > 0 && ud?.played != true) {
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(120.dp).height(4.dp).clip(CircleShape).background(Color(0x2EFFFFFF))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth((pos.toFloat() / rt).coerceIn(0.03f, 1f)).background(pal.accent))
                }
                Spacer(Modifier.width(10.dp))
                Text("noch " + (runtime(rt - pos) ?: ""), style = Ts.small.copy(fontSize = 13.sp), color = pal.dim)
            }
        }
    }
}

@Composable
private fun RoundBtn(size: Dp, icon: ImageVector, bg: Color? = null, tint: Color = Color.White, onClick: () -> Unit) {
    val pal = LocalPal.current
    Box(Modifier.size(size).press(onClick).clip(CircleShape).background(bg ?: pal.btn), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(size * 0.5f))
    }
}

@Composable
private fun MoreMenu(st: AppState, it: Item, ctx: Context, sheet: SheetState) {
    val pal = LocalPal.current
    val cur = st.full[it.id] ?: it
    val ud = cur.userData
    fun lead(icon: ImageVector): @Composable () -> Unit = {
        Box(Modifier.size(36.dp).clip(CircleShape).background(pal.btn), contentAlignment = Alignment.Center) { Icon(icon, null, tint = Color.White, modifier = Modifier.size(19.dp)) }
    }
    if ((ud?.positionTicks ?: 0L) > 0 && !cur.isSeries) SheetRow("Von vorne abspielen", lead = lead(Icons.Filled.Replay)) { sheet.hide(); st.play(ctx, cur, fromStart = true) }
    cur.seriesId?.let { sid -> if (cur.isEpisode) SheetRow("Zur Serie", cur.seriesName, lead = lead(Icons.Outlined.Tv)) { sheet.hide(); st.openSeries(sid, cur.seriesName) } }
    SheetRow(if (ud?.played == true) "Als ungesehen markieren" else "Als gesehen markieren", lead = lead(Icons.Filled.Check)) { sheet.hide(); st.togglePlayed(cur) }
    SheetRow(if (ud?.isFavorite == true) "Aus den Favoriten nehmen" else "Zu den Favoriten", lead = lead(Icons.Filled.Favorite)) { sheet.hide(); st.toggleFavorite(cur) }
    SheetRow(if (ud?.likes == true) "Von der Merkliste nehmen" else "Auf die Merkliste", lead = lead(Icons.Filled.Bookmark)) { sheet.hide(); st.toggleLikes(cur) }
    if (cur.isSeries) SheetRow("Zufällige Folge", lead = lead(Icons.Filled.Shuffle)) { sheet.hide(); st.shuffle(ctx, cur.id) }
}

// ---------------- Text: Leitsatz, Beschreibung (aufklappbar), „Mehr anzeigen“ in der Akzentfarbe ----------------

@Composable
private fun TextBlock(it: Item, moreAtEnd: Boolean, modifier: Modifier, tagline: Boolean = true) {
    val pal = LocalPal.current
    val ov = it.overview
    val tl = if (tagline) it.taglines.firstOrNull() else null
    if (ov.isNullOrBlank() && tl.isNullOrBlank()) return
    var open by remember(it.id) { mutableStateOf(false) }
    var can by remember(it.id) { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().animateContentSize(tween(240))) {
        if (!tl.isNullOrBlank()) {
            Text(tl, style = Ds.label.copy(fontStyle = FontStyle.Italic, lineHeight = 21.sp), color = pal.dim)
            Spacer(Modifier.height(6.dp))
        }
        if (!ov.isNullOrBlank()) {
            Text(
                ov.trim(), style = Ds.body, color = BodyText, maxLines = if (open) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
                onTextLayout = { r -> if (r.hasVisualOverflow) can = true },
                modifier = Modifier.press({ if (can) open = !open }, 1f),
            )
            if (can) {
                Text(
                    if (open) "Weniger anzeigen" else "Mehr anzeigen", style = Ds.chip.copy(fontSize = 14.5.sp), color = pal.accentText,
                    modifier = Modifier.align(if (moreAtEnd) Alignment.End else Alignment.Start).press({ open = !open }).padding(vertical = 6.dp),
                )
            }
        }
    }
}

// ---------------- Fakten: Sendezeit, Links (IMDb …), Genres / Regie / Studios ----------------

private val DAYS = mapOf("Monday" to "montags", "Tuesday" to "dienstags", "Wednesday" to "mittwochs", "Thursday" to "donnerstags",
    "Friday" to "freitags", "Saturday" to "samstags", "Sunday" to "sonntags")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Facts(st: AppState, it: Item) {
    val pal = LocalPal.current
    val ctx = LocalContext.current
    val links = ArrayList<Pair<String, String>>()
    val pid = it.providerIds
    val tv = it.isSeries
    pid["Imdb"]?.let { links.add("IMDb" to "https://www.imdb.com/title/$it/") }
    pid["Tvdb"]?.let { links.add("TheTVDB" to (if (tv) "https://thetvdb.com/dereferrer/series/$it" else "https://thetvdb.com/dereferrer/movie/$it")) }
    pid["Tmdb"]?.let { links.add("TMDB" to (if (tv) "https://www.themoviedb.org/tv/$it" else "https://www.themoviedb.org/movie/$it")) }
    val rows = ArrayList<Pair<String, String>>()
    if (it.genres.isNotEmpty()) rows.add("Genres" to it.genres.joinToString(", "))
    val dir = it.people.filter { p -> p.type == "Director" }.map { p -> p.name }.distinct()
    if (dir.isNotEmpty()) rows.add("Regie" to dir.take(3).joinToString(", "))
    val wr = it.people.filter { p -> p.type == "Writer" }.map { p -> p.name }.distinct()
    if (wr.isNotEmpty() && it.isMovie) rows.add("Drehbuch" to wr.take(3).joinToString(", "))
    if (it.studios.isNotEmpty()) rows.add("Studios" to it.studios.take(4).joinToString(", ") { s -> s.name })
    val aired = if (tv && it.airDays.isNotEmpty()) {
        val d = it.airDays.mapNotNull { a -> DAYS[a] }.joinToString(", ")
        val t = it.airTime?.let { a -> " um $a" } ?: ""
        if (d.isEmpty()) null else (if (it.status == "Continuing") "Läuft $d$t" else "Lief $d$t")
    } else null
    if (aired == null && links.isEmpty() && rows.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 20.dp)) {
        if (aired != null) {
            Text(aired, style = Ds.label, color = pal.dim)
            Spacer(Modifier.height(16.dp))
        }
        if (links.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                links.forEach { (name, url) ->
                    Row(
                        Modifier.press({ runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }).clip(RoundedCornerShape(9.dp))
                            .background(RsPal.surface2).padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(name, style = Ds.chip, color = Color(0xFFD6D8DD))
                        Text("  ↗", style = Ds.chip.copy(fontSize = 11.sp), color = pal.dim)
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
        }
        rows.forEach { (k, v) ->
            Row(Modifier.padding(bottom = 10.dp)) {
                Text(k, style = Ds.label, color = pal.dim, modifier = Modifier.width(92.dp))
                Text(v, style = Ds.label.copy(fontWeight = FontWeight.SemiBold), color = pal.accentText, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun SectionHead(t: String, modifier: Modifier = Modifier) {
    Text(t, style = Ds.section, color = LocalPal.current.text, modifier = modifier.padding(start = 20.dp, end = 20.dp, top = 30.dp, bottom = 12.dp), maxLines = 1)
}

// ---------------- Ton & Untertitel (Auswahl im Blatt, gilt beim Abspielen) ----------------

private val LANG = mapOf("ger" to "Deutsch", "deu" to "Deutsch", "de" to "Deutsch", "eng" to "Englisch", "en" to "Englisch", "fre" to "Französisch", "fra" to "Französisch",
    "spa" to "Spanisch", "ita" to "Italienisch", "jpn" to "Japanisch", "kor" to "Koreanisch", "chi" to "Chinesisch", "zho" to "Chinesisch", "rus" to "Russisch",
    "por" to "Portugiesisch", "tur" to "Türkisch", "dut" to "Niederländisch", "nld" to "Niederländisch", "pol" to "Polnisch", "swe" to "Schwedisch",
    "dan" to "Dänisch", "nor" to "Norwegisch", "fin" to "Finnisch", "und" to "Unbekannt")

private fun langName(s: Stream): String? = s.language?.lowercase()?.let { l -> LANG[l] ?: l.uppercase() }

private fun streamsOf(it: Item): List<Stream> = it.mediaSources.firstOrNull()?.streams?.takeIf { s -> s.isNotEmpty() } ?: it.mediaStreams

private fun audioLabel(s: Stream): String {
    val codec = when (s.codec?.lowercase()) { "eac3" -> "DD+"; "ac3" -> "DD"; "truehd" -> "TrueHD"; "dts" -> "DTS"; "aac" -> "AAC"; "flac" -> "FLAC"; "opus" -> "Opus"; "mp3" -> "MP3"; else -> s.codec?.uppercase() }
    val ch = s.channels?.let { c -> if (c >= 8) "7.1" else if (c >= 6) "5.1" else if (c == 2) "Stereo" else if (c == 1) "Mono" else "$c Kan." }
    val name = langName(s) ?: s.displayTitle ?: "Spur ${s.index}"
    return listOfNotNull(name, codec, ch).joinToString(" · ") + (if (!s.title.isNullOrBlank() && s.title != s.displayTitle) " – ${s.title}" else "")
}

private fun subLabel(s: Stream): String {
    val name = langName(s) ?: s.displayTitle ?: "Spur ${s.index}"
    val extra = listOfNotNull(if (s.isForced) "Erzwungen" else null, s.codec?.uppercase()?.replace("SUBRIP", "SRT")?.replace("PGSSUB", "PGS"), if (s.isExternal) "Extern" else null)
    return name + if (extra.isNotEmpty()) " · " + extra.joinToString(" · ") else ""
}

@Composable
private fun Tracks(st: AppState, it: Item, sheet: SheetState) {
    val ss = streamsOf(it)
    val auds = ss.filter { s -> s.type == "Audio" }
    val subs = ss.filter { s -> s.type == "Subtitle" }
    if (auds.isEmpty()) return
    val pick = st.tracks[it.id]
    val defA = it.mediaSources.firstOrNull()?.defaultAudio
    val aSel = pick?.first ?: auds.firstOrNull { s -> s.index == defA }?.index ?: auds.firstOrNull { s -> s.isDefault }?.index ?: auds.first().index
    val sSel = pick?.second ?: subs.firstOrNull { s -> s.isForced && s.isDefault }?.index ?: -1
    Column {
        SectionHead("Ton & Untertitel")
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TrackRow("Ton", auds.firstOrNull { s -> s.index == aSel }?.let { s -> audioLabel(s) } ?: "–") {
                sheet.show("Ton") {
                    auds.forEach { s -> SheetRow(audioLabel(s), selected = s.index == aSel) { st.tracks[it.id] = s.index to sSel; sheet.hide() } }
                }
            }
            TrackRow("Untertitel", if (sSel == -1) "Aus" else subs.firstOrNull { s -> s.index == sSel }?.let { s -> subLabel(s) } ?: "Aus") {
                sheet.show("Untertitel") {
                    SheetRow("Aus", selected = sSel == -1) { st.tracks[it.id] = aSel to -1; sheet.hide() }
                    subs.forEach { s -> SheetRow(subLabel(s), selected = s.index == sSel) { st.tracks[it.id] = aSel to s.index; sheet.hide() } }
                }
            }
        }
    }
}

@Composable
private fun TrackRow(label: String, value: String, onClick: () -> Unit) {
    val pal = LocalPal.current
    Row(
        Modifier.fillMaxWidth().height(48.dp).press(onClick, 0.98f).clip(RoundedCornerShape(12.dp)).background(RsPal.btn).padding(start = 14.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = Ds.label.copy(fontSize = 14.sp), color = pal.dim, modifier = Modifier.width(96.dp))
        Text(value, style = Ds.label, color = pal.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Icon(Icons.Filled.KeyboardArrowDown, null, tint = pal.dim, modifier = Modifier.size(22.dp))
    }
}

// ---------------- Technik: Kurzform als Chips, darunter Video / Ton / Untertitel / Datei ----------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Tech(it: Item) {
    val pal = LocalPal.current
    val ss = streamsOf(it)
    val src = it.mediaSources.firstOrNull()
    val v = ss.firstOrNull { s -> s.type == "Video" }
    val auds = ss.filter { s -> s.type == "Audio" }
    val subs = ss.filter { s -> s.type == "Subtitle" }
    val defA = src?.defaultAudio
    val a = auds.firstOrNull { s -> s.index == defA } ?: auds.firstOrNull { s -> s.isDefault } ?: auds.firstOrNull()
    val chips = ArrayList<String>()
    if (v != null) {
        val w = v.width ?: 0
        chips.add(if (w >= 3800) "4K" else if (w >= 1900) "1080p" else if (w >= 1260) "720p" else "SD")
        if (v.videoRange != null && v.videoRange != "SDR") chips.add(if (v.videoRangeType?.startsWith("DOVI") == true) "Dolby Vision" else "HDR")
        v.codec?.let { c -> chips.add(c.uppercase().replace("H264", "H.264").replace("H265", "H.265")) }
    }
    if (a != null) {
        val ac = a.codec?.lowercase() ?: ""
        chips.add(mapOf("eac3" to "DD+", "ac3" to "DD", "truehd" to "TrueHD", "dts" to "DTS", "aac" to "AAC", "flac" to "FLAC", "opus" to "Opus", "mp3" to "MP3")[ac] ?: ac.uppercase())
        a.channels?.let { ch -> chips.add(if (ch >= 8) "7.1" else if (ch >= 6) "5.1" else if (ch == 2) "Stereo" else if (ch == 1) "Mono" else "$ch Kan.") }
    }
    src?.bitrate?.let { b -> chips.add(String.format(Locale.GERMAN, "%.1f Mbps", b / 1e6)) }
    if (subs.isNotEmpty()) chips.add("UT")
    val rows = ArrayList<Pair<String, String>>()
    if (v != null) rows.add("Video" to listOfNotNull(if (v.width != null && v.height != null) "${v.width}×${v.height}" else null, v.codec?.uppercase(), v.profile,
        v.frameRate?.let { f -> (Math.round(f * 100) / 100.0).toString().removeSuffix(".0") + " fps" }, v.videoRangeType ?: v.videoRange).joinToString(" · "))
    if (auds.isNotEmpty()) rows.add("Tonspuren" to auds.mapNotNull { s -> langName(s) }.distinct().joinToString(", ").ifEmpty { auds.size.toString() })
    if (subs.isNotEmpty()) rows.add("Untertitel" to subs.mapNotNull { s -> langName(s) }.distinct().joinToString(", ").ifEmpty { subs.size.toString() })
    if (src != null && (src.container != null || src.size != null)) rows.add("Datei" to listOfNotNull(src.container?.uppercase(), fmtSize(src.size)).joinToString(" · "))
    val shown = chips.filter { c -> c.isNotBlank() }
    if (shown.isEmpty() && rows.isEmpty()) return
    Column {
        SectionHead("Technik")
        Column(Modifier.padding(horizontal = 20.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                shown.forEach { c ->
                    Text(c, style = Ds.chip.copy(fontSize = 14.sp), color = pal.text, modifier = Modifier.clip(RoundedCornerShape(9.dp)).background(RsPal.btn).padding(horizontal = 12.dp, vertical = 5.dp))
                }
            }
            Spacer(Modifier.height(16.dp))
            rows.forEach { (k, vv) ->
                Row(Modifier.padding(bottom = 9.dp)) {
                    Text(k, style = Ds.label, color = pal.dim, modifier = Modifier.width(100.dp))
                    Text(vv, style = Ds.label, color = pal.text, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

// =====================================================================================================
// Folgen-Reihe wie bei Apple TV: EINE Reihe mit allen Folgen aller Staffeln, darüber „Staffel 2 ⌄“
// (Start bei der nächsten ungesehenen Folge; Folgenseite: bei dieser Folge). Beim Wischen zeigt der Kopf die Staffel im Bild.
// =====================================================================================================

@Composable
private fun Shelf(st: AppState, seriesId: String, seriesName: String?, curEp: Item?, sheet: SheetState, screenW: Dp) {
    val pal = LocalPal.current
    val ctx = LocalContext.current
    val eps = st.allEps[seriesId]
    val seasons = st.seasons[seriesId].orEmpty()
    val cardW = min(screenW * 0.70f, 320.dp)
    if (eps == null) {
        // Platzhalter in Kartengröße (die Seite springt nicht, wenn die Folgen kommen)
        Column(Modifier.padding(top = if (curEp == null) 30.dp else 26.dp)) {
            if (curEp == null) Box(Modifier.padding(horizontal = 20.dp).fillMaxWidth().height(1.dp).background(pal.border))
            Spacer(Modifier.height(if (curEp == null) 20.dp else 4.dp))
            Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                repeat(2) { Box(Modifier.width(cardW).aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(pal.surface)) }
            }
        }
        return
    }
    if (eps.isEmpty()) return
    val start = remember(seriesId, curEp?.id) {
        if (curEp != null) eps.indexOfFirst { e -> e.id == curEp.id }.coerceAtLeast(0)
        else {
            val prog = eps.indexOfFirst { e -> (e.userData?.playedPercentage ?: 0.0) > 0 && e.userData?.played != true }
            if (prog >= 0) prog else {
                val last = eps.indexOfLast { e -> e.userData?.played == true }
                if (last < 0 || last >= eps.lastIndex) 0 else last + 1
            }
        }
    }
    val row = rememberLazyListState(initialFirstVisibleItemIndex = start)
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val halfPx = with(density) { (cardW / 2).toPx() }
    // Staffel der Karte, die gerade vorne steht
    val curSeasonId by remember(eps) {
        derivedStateOf {
            val i = row.firstVisibleItemIndex + (if (row.firstVisibleItemScrollOffset > halfPx) 1 else 0)
            eps.getOrNull(i.coerceIn(0, eps.lastIndex))?.seasonId
        }
    }
    fun jump(seasonId: String) {
        val i = eps.indexOfFirst { e -> e.seasonId == seasonId }
        if (i >= 0) scope.launch { row.animateScrollToItem(i) }
    }
    fun openSeasons() {
        sheet.show("Staffeln") {
            seasons.forEach { s ->
                val n = s.childCount ?: eps.count { e -> e.seasonId == s.id }
                val y = s.year ?: eps.firstOrNull { e -> e.seasonId == s.id }?.premiereDate?.take(4)?.toIntOrNull()
                SheetRow(
                    s.name, listOfNotNull(if (n == 1) "1 Folge" else "$n Folgen", y?.toString()).joinToString(" · "), selected = s.id == curSeasonId,
                    lead = { SeasonPoster(st, s, seriesId, eps, 40.dp, small = true) },
                ) { sheet.hide(); jump(s.id) }
            }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        if (curEp == null) {
            // Serienseite: Linie, Staffel-Cover, „Staffel 2 ⌄“, Infos, kurze Beschreibung
            Box(Modifier.padding(start = 20.dp, end = 20.dp, top = 30.dp).fillMaxWidth().height(1.dp).background(pal.border))
            val season = seasons.firstOrNull { s -> s.id == curSeasonId }
            Crossfade(season, animationSpec = tween(160), modifier = Modifier.animateContentSize(tween(200)), label = "season") { s ->
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 20.dp)) {
                    if (s != null) SeasonPoster(st, s, seriesId, eps, 108.dp, small = false)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Box(Modifier.fillMaxWidth()) {
                            Row(
                                Modifier.padding(end = 46.dp).clip(RoundedCornerShape(8.dp)).press({ if (seasons.isNotEmpty()) openSeasons() }, 0.95f).padding(start = 2.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(s?.name ?: (seriesName ?: ""), style = Ds.section.copy(fontSize = 18.sp), color = pal.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                Icon(Icons.Filled.KeyboardArrowDown, null, tint = pal.accentText, modifier = Modifier.size(22.dp))
                            }
                            // Staffel zufällig abspielen: rundes Symbol am rechten Rand der Titelzeile
                            if (s != null) Box(Modifier.align(Alignment.TopEnd).size(36.dp).press({ st.shuffle(ctx, s.id) }).clip(CircleShape).background(RsPal.btn), contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Shuffle, null, tint = pal.accentText, modifier = Modifier.size(18.dp))
                            }
                        }
                        if (s != null) {
                            val se = eps.filter { e -> e.seasonId == s.id }
                            val rs = se.mapNotNull { e -> e.communityRating }
                            val n = s.childCount ?: se.size
                            val y = s.year ?: se.firstOrNull()?.premiereDate?.take(4)?.toIntOrNull()
                            Spacer(Modifier.height(3.dp))
                            Text(buildAnnotatedString {
                                if (rs.isNotEmpty()) { withStyle(SpanStyle(color = pal.star)) { append("★ ") }; append(rating1(rs.average()) + "  ·  ") }
                                if (y != null) append("$y  ·  ")
                                append(if (n == 1) "1 Folge" else "$n Folgen")
                            }, style = TextStyle(fontSize = 14.sp, lineHeight = 19.sp), color = pal.dim, maxLines = 1)
                            val so = s.overview
                            if (!so.isNullOrBlank()) {
                                Spacer(Modifier.height(6.dp))
                                Text(so.trim(), style = TextStyle(fontSize = 14.sp, lineHeight = 20.sp), color = pal.dim, maxLines = 4, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        } else {
            // Folgenseite: schlichter Kopf „Staffel 3 · 13 Folgen … Alle Staffeln ›“
            val sid = curEp.seasonId
            val n = eps.count { e -> e.seasonId == sid }
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 30.dp, bottom = 12.dp), verticalAlignment = Alignment.Bottom) {
                Text(curEp.seasonName ?: seasons.firstOrNull { s -> s.id == sid }?.name ?: "Folgen", style = Ds.section, color = pal.text, maxLines = 1)
                Spacer(Modifier.width(10.dp))
                Text(if (n == 1) "1 Folge" else "$n Folgen", style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp), color = pal.dim, maxLines = 1)
                Spacer(Modifier.weight(1f))
                Text("Alle Staffeln ›", style = Ds.chip.copy(fontSize = 15.sp, lineHeight = 22.sp), color = pal.accentText, maxLines = 1,
                    modifier = Modifier.press({ st.openSeries(seriesId, seriesName) }))
            }
        }
        LazyRow(state = row, contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(eps, key = { _, e -> e.id }) { _, e ->
                val isCur = curEp != null && e.id == curEp.id
                EpCard(st, e, cardW, isCur, onOpen = { if (!isCur) st.open(e) }, onPlay = { st.play(ctx, e) })
            }
        }
    }
}

@Composable
private fun SeasonPoster(st: AppState, s: Item, seriesId: String, eps: List<Item>, w: Dp, small: Boolean) {
    val pal = LocalPal.current
    val se = eps.filter { e -> e.seasonId == s.id }
    val total = s.childCount ?: se.size
    val unplayed = s.userData?.unplayedCount ?: se.count { e -> e.userData?.played != true }
    val done = total > 0 && unplayed == 0
    val frac = if (total > 0) ((total - unplayed).toFloat() / total).coerceIn(0f, 1f) else 0f
    val url = s.primaryTag?.let { t -> st.api.image(s.id, "Primary", t, if (small) 120 else 300) } ?: st.full[seriesId]?.let { f -> st.api.poster(f, 300) }
    Box(
        Modifier.width(w).aspectRatio(2f / 3f).then(if (small) Modifier else Modifier.shadow(10.dp, RoundedCornerShape(10.dp)))
            .clip(RoundedCornerShape(if (small) 5.dp else 10.dp)).background(s.blurColor("Primary")?.let { c -> Color(c) } ?: pal.surface),
    ) {
        Img(url, Modifier.fillMaxSize())
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(if (small) 3.dp else 4.dp).background(Color(0x80000000))) {
            if (frac > 0f) Box(Modifier.fillMaxHeight().fillMaxWidth(frac).background(pal.accent))
        }
        val bs = if (small) 17.dp else 24.dp
        val m = if (small) 3.dp else 6.dp
        if (done) {
            Box(Modifier.align(Alignment.TopEnd).padding(m).size(bs).clip(CircleShape).background(pal.played), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(if (small) 12.dp else 16.dp))
            }
        } else if (unplayed > 0) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(m).height(bs).widthIn(min = bs).clip(CircleShape).background(pal.accentFill).padding(horizontal = if (small) 4.dp else 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(unplayed.toString(), style = TextStyle(fontSize = if (small) 10.sp else 12.5.sp, fontWeight = FontWeight.Bold, lineHeight = 14.sp), color = Color.White, maxLines = 1)
            }
        }
    }
}

@Composable
private fun EpCard(st: AppState, e: Item, w: Dp, isCur: Boolean, onOpen: () -> Unit, onPlay: () -> Unit) {
    val pal = LocalPal.current
    val ud = e.userData
    val pct = if (ud?.played == true) 0.0 else ud?.playedPercentage ?: 0.0
    Column(Modifier.width(w).press(onOpen, 0.97f)) {
        // (die aktuelle Folge auf ihrer eigenen Seite teilt ihr Bild nicht – das ist schon oben das große)
        val sm = if (isCur) Modifier else Modifier.shared("ep-" + e.id)
        Box(sm.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(e.blurColor("Primary")?.let { c -> Color(c) } ?: pal.surface)) {
            Img(st.api.still(e, 600), Modifier.fillMaxSize())
            e.communityRating?.let { r ->
                Text(buildAnnotatedString {
                    withStyle(SpanStyle(color = pal.star)) { append("★ ") }
                    append(rating1(r))
                }, style = TextStyle(fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, lineHeight = 17.sp), color = Color.White,
                    modifier = Modifier.align(Alignment.BottomStart).padding(start = 7.dp, bottom = 8.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xB80A0B0E)).padding(horizontal = 6.dp))
            }
            if (pct > 0) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color(0x73000000))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth((pct / 100.0).toFloat().coerceIn(0.03f, 1f)).background(pal.accent))
                }
            }
            if (ud?.played == true) {
                Box(Modifier.align(Alignment.TopEnd).padding(7.dp).size(21.dp).clip(CircleShape).background(pal.played), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(15.dp))
                }
            }
            Box(
                Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = if (pct > 0) 11.dp else 8.dp).size(32.dp)
                    .shadow(6.dp, CircleShape).press(onPlay, 0.9f).clip(CircleShape).background(pal.accentFill),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(20.dp)) }
        }
        Spacer(Modifier.height(9.dp))
        Text(e.name, style = Ds.epCardT, color = pal.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(2.dp))
        val no = if (e.parentIndex == null || e.parentIndex == 0) "Special" else "Folge ${e.index ?: ""}"
        val mins = e.runTimeTicks?.let { t -> Math.round(t / 600_000_000.0).toInt() } ?: 0
        Text(buildAnnotatedString {
            append(no)
            when {
                isCur -> { append(" · "); withStyle(SpanStyle(color = pal.accentText, fontWeight = FontWeight.SemiBold)) { append("Diese Folge") } }
                pct > 0 && mins > 0 -> append(" · noch ${maxOf(1, Math.round(mins * (100 - pct) / 100).toInt())} Min.")
                mins > 0 -> append(" · $mins Min.")
            }
        }, style = Ds.epCardM, color = pal.dim, maxLines = 1)
        Spacer(Modifier.height(5.dp))
        Text(e.overview?.trim() ?: "", style = Ds.epCardO, color = pal.dim, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

// ---------------- Besetzung, Ähnliche Titel ----------------

@Composable
private fun CastRow(st: AppState, cast: List<Person>) {
    val pal = LocalPal.current
    Column {
        SectionHead("Besetzung")
        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(cast, key = { p -> p.id + (p.role ?: "") }) { p ->
                Column(Modifier.width(92.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(84.dp).clip(CircleShape).background(pal.surface), contentAlignment = Alignment.Center) {
                        val u = st.api.personImage(p)
                        if (u != null) Img(u, Modifier.fillMaxSize())
                        else Text(p.name.split(' ').mapNotNull { w -> w.firstOrNull()?.uppercase() }.take(2).joinToString(""), style = Ts.button, color = pal.dim)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(p.name, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 16.sp, textAlign = TextAlign.Center), color = pal.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (!p.role.isNullOrBlank()) Text(p.role, style = TextStyle(fontSize = 12.sp, lineHeight = 15.sp, textAlign = TextAlign.Center), color = pal.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun SimilarRow(st: AppState, items: List<Item>) {
    val pal = LocalPal.current
    Column {
        SectionHead("Ähnliche Titel")
        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(items, key = { x -> x.id }) { x ->
                Column(Modifier.width(118.dp).press({ st.open(x) })) {
                    Box(Modifier.shared("ps-" + x.id).fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)).background(x.blurColor("Primary")?.let { c -> Color(c) } ?: pal.surface)) {
                        Img(st.api.poster(x), Modifier.fillMaxSize())
                    }
                    Spacer(Modifier.height(7.dp))
                    Text(x.name, style = Ts.small, color = pal.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    x.year?.let { y -> Text(y.toString(), style = Ts.small.copy(fontWeight = FontWeight.Normal), color = pal.faint, maxLines = 1) }
                }
            }
        }
    }
}

// =====================================================================================================
// Folgenseite: großes Standbild, „Serie › Staffel“, Titel, Infos, Knöpfe, Beschreibung, Spuren, Technik, Folgen
// =====================================================================================================

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EpisodePage(st: AppState, e: Item, list: LazyListState, sheet: SheetState, screenW: Dp) {
    val pal = LocalPal.current
    val ctx = LocalContext.current
    val topPad = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this).toDp() } + 62.dp
    LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = topPad)) {
        item(key = "hero") {
            Box(Modifier.padding(horizontal = 18.dp)) {
                Box(Modifier.shared("ep-" + e.id).fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp)).background(e.blurColor("Primary")?.let { c -> Color(c) } ?: pal.surface)) {
                    Img(st.api.still(e, 1080), Modifier.fillMaxSize(), fade = 0)
                    Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().fillMaxHeight(0.45f).background(Brush.verticalGradient(0f to Color.Transparent, 1f to Color(0x99000000))))
                    val code = if (e.parentIndex != null && e.index != null) "S%02dE%02d".format(e.parentIndex, e.index) else ""
                    val tag = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp, lineHeight = 16.sp)
                    if (code.isNotEmpty()) Text(code, style = tag, color = pal.accentText, modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 10.dp))
                    e.runTimeTicks?.let { t ->
                        val sec = t / 10_000_000L
                        val h = sec / 3600; val m = (sec % 3600) / 60; val s2 = sec % 60
                        val clock = if (h > 0) "%d:%02d:%02d".format(h, m, s2) else "%d:%02d".format(m, s2)
                        Text(clock, style = tag, color = Color.White, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 10.dp))
                    }
                    val pct = if (e.userData?.played == true) 0.0 else e.userData?.playedPercentage ?: 0.0
                    if (pct > 0) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth((pct / 100).toFloat().coerceIn(0.02f, 1f)).height(3.dp).background(pal.accent))
                }
            }
        }
        item(key = "title") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                // Brotkrumen „Serie › Staffel“ in der Akzentfarbe
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val crumb = Ds.label.copy(fontWeight = FontWeight.SemiBold)
                    e.seriesName?.let { n ->
                        Text(n, style = crumb, color = pal.accentText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false).press({ e.seriesId?.let { sid -> st.openSeries(sid, n) } }).padding(vertical = 6.dp))
                    }
                    e.seasonName?.let { sn ->
                        Text("  ›  ", style = crumb, color = pal.dim)
                        Text(sn, style = crumb, color = pal.accentText, maxLines = 1, modifier = Modifier.press({ e.seriesId?.let { sid -> st.openSeries(sid, e.seriesName) } }).padding(vertical = 6.dp))
                    }
                }
                Text(e.name, style = Ds.epTitle, color = Color.White, modifier = Modifier.padding(top = 2.dp))
                Spacer(Modifier.height(12.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val ms = TextStyle(fontSize = 16.sp, lineHeight = 21.sp)
                    fmtDate(e.premiereDate)?.let { d -> Text(d, style = ms, color = MetaText) }
                    durShort(e.runTimeTicks)?.let { d -> Text(d, style = ms, color = MetaText) }
                    e.communityRating?.let { r -> Star(r, ms) }
                    val v = streamsOf(e).firstOrNull { s -> s.type == "Video" }
                    v?.width?.let { w -> RatingChip(if (w >= 3800) "4K" else if (w >= 1900) "1080p" else if (w >= 1260) "720p" else "SD") }
                    e.runTimeTicks?.let { t ->
                        val left = (t - (e.userData?.positionTicks ?: 0L)) / 10_000L
                        val c = Calendar.getInstance().apply { timeInMillis = System.currentTimeMillis() + left }
                        Text("bis %02d:%02d".format(c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE)), style = ms, color = MetaText)
                    }
                }
            }
        }
        item(key = "acts") { ActionRow(st, e, ctx, sheet, screenW, Modifier.padding(start = 18.dp, end = 18.dp, top = 18.dp)) }
        item(key = "text") { TextBlock(e, moreAtEnd = false, Modifier.padding(start = 18.dp, end = 18.dp, top = 22.dp), tagline = false) }
        item(key = "tracks") { Tracks(st, e, sheet) }
        item(key = "tech") { Tech(e) }
        e.seriesId?.let { sid -> item(key = "shelf") { Shelf(st, sid, e.seriesName, e, sheet, screenW) } }
        val cast = e.people.filter { p -> p.type == "GuestStar" || p.type == "Actor" }.take(30)
        if (cast.isNotEmpty()) item(key = "cast") { CastRow(st, cast) }
        item(key = "end") { Column { Spacer(Modifier.height(40.dp)); Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars)) } }
    }
}

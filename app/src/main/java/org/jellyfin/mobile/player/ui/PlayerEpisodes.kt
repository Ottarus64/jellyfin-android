package org.jellyfin.mobile.player.ui

import android.content.res.Configuration
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.CircularProgressIndicator
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.imageApi
import org.jellyfin.sdk.api.client.extensions.tvShowsApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.LocationType
import org.jellyfin.mobile.romeserver.RomeserverTheme
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import timber.log.Timber
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds

/**
 * Romeserver: Folgenliste im Player.
 *
 * Zeigt alle Folgen der Staffel, in der die laufende Folge steckt (die laufende hervorgehoben, die Liste steht gleich bei ihr).
 * Querformat: Fläche rechts über dem Bild; Hochformat: von unten. Antippen spielt die Folge – begonnene an der gemerkten Stelle,
 * die Staffel wird die Warteschlange (weiter/zurück gehen durch sie). Antippen daneben, Schließen-Knopf oder Zurück schließt;
 * die Wiedergabe läuft währenddessen weiter.
 */
class PlayerEpisodes(private val fragment: PlayerFragment) : KoinComponent {
    private val apiClient: ApiClient by inject()

    private var open by mutableStateOf(false)
    private var loading by mutableStateOf(false)
    private var episodes by mutableStateOf<List<BaseItemDto>>(emptyList())
    private var currentId by mutableStateOf<UUID?>(null)
    private var heading by mutableStateOf("")
    private var subHeading by mutableStateOf("")
    private var loadedSeason: UUID? = null

    val isOpen: Boolean get() = open

    fun attach(root: FrameLayout) {
        val view = ComposeView(root.context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { Panel() }
        }
        root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** Gibt es zur laufenden Wiedergabe eine Folgenliste? (nur Folgen einer Serie, nicht aus den Downloads) */
    fun availableFor(item: BaseItemDto?, remote: Boolean): Boolean =
        remote && item != null && item.type == BaseItemKind.EPISODE && item.seriesId != null

    fun show(item: BaseItemDto) {
        val seriesId = item.seriesId ?: return
        currentId = item.id
        heading = item.seasonName?.takeIf { it.isNotBlank() } ?: item.parentIndexNumber?.let { "Staffel $it" } ?: "Folgen"
        subHeading = item.seriesName.orEmpty()
        open = true
        val seasonId = item.seasonId
        if (seasonId != null && seasonId == loadedSeason && episodes.isNotEmpty()) return
        loading = episodes.isEmpty() || seasonId != loadedSeason
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) {
                runCatching {
                    apiClient.tvShowsApi.getEpisodes(
                        seriesId = seriesId,
                        seasonId = seasonId,
                        season = if (seasonId == null) item.parentIndexNumber else null,
                        fields = listOf(ItemFields.OVERVIEW),
                        enableImages = true,
                        imageTypeLimit = 1,
                        enableImageTypes = listOf(ImageType.PRIMARY, ImageType.THUMB),
                        enableUserData = true,
                    ).content.items
                }.onFailure { Timber.w(it, "Romeserver: Folgen der Staffel nicht geladen") }.getOrNull()
            }
            loading = false
            if (list != null) {
                episodes = list.filter { it.locationType != LocationType.VIRTUAL }
                loadedSeason = seasonId
            }
        }
    }

    /** Neue Folge läuft (auch durch „weiter“) → Hervorhebung nachziehen */
    fun onItemChanged(item: BaseItemDto?) {
        if (item == null) return
        currentId = item.id
        if (item.seasonId != null && item.seasonId != loadedSeason) { episodes = emptyList(); loadedSeason = null }
    }

    fun hide() {
        if (!open) return
        open = false
        fragment.onEpisodesClosed()
    }

    private fun pick(index: Int) {
        val list = episodes
        val ep = list.getOrNull(index) ?: return
        if (ep.id == currentId) { hide(); return }
        val ud = ep.userData
        val resume = ud?.playbackPositionTicks?.takeIf { it > 0 && ud.played != true }?.let { (it / TICKS_PER_MS).milliseconds }
        open = false
        currentId = ep.id
        fragment.playEpisodeFromList(list.map { it.id }, index, resume)
    }

    private fun imageUrl(ep: BaseItemDto, widthPx: Int): String? {
        val tag = ep.imageTags?.get(ImageType.PRIMARY) ?: return ep.seriesId?.let { sid ->
            ep.seriesThumbImageTag?.let { apiClient.imageApi.getItemImageUrl(itemId = sid, imageType = ImageType.THUMB, maxWidth = widthPx, tag = it, quality = 90) }
        }
        return apiClient.imageApi.getItemImageUrl(itemId = ep.id, imageType = ImageType.PRIMARY, maxWidth = widthPx, tag = tag, quality = 90)
    }

    @Composable
    private fun Panel() {
        val conf = LocalConfiguration.current
        val land = conf.orientation == Configuration.ORIENTATION_LANDSCAPE
        val sheetW = (conf.screenWidthDp * 0.46f).dp.coerceIn(360.dp, 560.dp)
        val sheetH = (conf.screenHeightDp * 0.72f).dp
        val accent = Color(RomeserverTheme.playerAccent())
        Box(Modifier.fillMaxSize()) {
            // Abdunkeln daneben (Antippen schließt)
            AnimatedVisibility(visible = open, enter = fadeIn(tween(FADE_MS)), exit = fadeOut(tween(FADE_MS))) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f))
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { hide() },
                )
            }
            if (land) {
                AnimatedVisibility(
                    visible = open,
                    modifier = Modifier.align(Alignment.CenterEnd),
                    enter = slideInHorizontally(tween(SLIDE_MS)) { it / 3 } + fadeIn(tween(SLIDE_MS)),
                    exit = slideOutHorizontally(tween(FADE_MS)) { it / 3 } + fadeOut(tween(FADE_MS)),
                ) {
                    Sheet(
                        modifier = Modifier
                            .fillMaxHeight()
                            .navigationBarsPadding()
                            .statusBarsPadding()
                            .padding(top = 16.dp, bottom = 16.dp, end = 16.dp)
                            .width(sheetW),
                        shape = RoundedCornerShape(28.dp),
                        accent = accent,
                        thumbW = 150.dp,
                    )
                }
            } else {
                AnimatedVisibility(
                    visible = open,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    enter = slideInVertically(tween(SLIDE_MS)) { it / 2 } + fadeIn(tween(SLIDE_MS)),
                    exit = slideOutVertically(tween(FADE_MS)) { it / 2 } + fadeOut(tween(FADE_MS)),
                ) {
                    Sheet(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(sheetH),
                        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                        accent = accent,
                        thumbW = 132.dp,
                        bottomInset = true,
                    )
                }
            }
        }
    }

    @Composable
    private fun Sheet(modifier: Modifier, shape: RoundedCornerShape, accent: Color, thumbW: androidx.compose.ui.unit.Dp, bottomInset: Boolean = false) {
        Column(
            modifier
                .clip(shape)
                .background(SHEET_BG)
                .border(1.dp, Color.White.copy(alpha = 0.06f), shape)
                // (Antippen auf der Fläche selbst schließt nicht)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        ) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 14.dp, top = 20.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(heading, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (subHeading.isNotEmpty()) {
                        Text(subHeading, color = TEXT_DIM, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.08f))
                        .clickable { hide() },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Close, contentDescription = "Schließen", tint = Color.White, modifier = Modifier.size(22.dp)) }
            }
            Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp).height(1.dp).background(Color.White.copy(alpha = 0.07f)))
            when {
                loading && episodes.isEmpty() -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = accent, strokeWidth = 3.dp, modifier = Modifier.size(32.dp))
                }
                episodes.isEmpty() -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text("Keine Folgen gefunden", color = TEXT_DIM, fontSize = 15.sp)
                }
                else -> {
                    val state = rememberLazyListState()
                    val cur = episodes.indexOfFirst { it.id == currentId }
                    LaunchedEffect(open, episodes) { if (open && cur > 0) state.scrollToItem((cur).coerceAtLeast(0)) }
                    LazyColumn(
                        state = state,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentPadding = PaddingValues(top = 10.dp, bottom = if (bottomInset) 28.dp else 14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        itemsIndexed(episodes, key = { _, e -> e.id }) { i, ep -> EpisodeRow(ep, i, ep.id == currentId, accent, thumbW) }
                    }
                }
            }
            if (bottomInset) Spacer(Modifier.navigationBarsPadding())
        }
    }

    @Composable
    private fun EpisodeRow(ep: BaseItemDto, index: Int, current: Boolean, accent: Color, thumbW: androidx.compose.ui.unit.Dp) {
        val ud = ep.userData
        val played = ud?.played == true
        val pct = if (!played) ud?.playedPercentage?.takeIf { it > 0.5 } else null
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp)
                .clip(RoundedCornerShape(18.dp))
                .then(if (current) Modifier.background(Color.White.copy(alpha = 0.07f)).border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(18.dp)) else Modifier)
                .clickable { pick(index) }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(thumbW).aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.06f))) {
                AsyncImage(
                    model = imageUrl(ep, (thumbW.value * 3).toInt()),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                runtimeLabel(ep.runTimeTicks)?.let { rt ->
                    Text(
                        rt,
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.62f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                if (played) {
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.62f)),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.Check, contentDescription = "Gesehen", tint = Color.White, modifier = Modifier.size(15.dp)) }
                }
                if (pct != null) {
                    Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.25f))) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth((pct / 100.0).toFloat().coerceIn(0.02f, 1f)).background(accent))
                    }
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val no = ep.indexNumber?.let { n -> ep.indexNumberEnd?.let { "Folge $n–$it" } ?: "Folge $n" } ?: ""
                    Text(if (current) "Läuft gerade" else no, color = if (current) accent else TEXT_DIM, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    if (current && no.isNotEmpty()) Text("  ·  $no", color = TEXT_DIM, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    ep.communityRating?.takeIf { it > 0f }?.let { r ->
                        Text("  ·  ", color = TEXT_DIM, fontSize = 13.sp)
                        Icon(Icons.Rounded.Star, contentDescription = null, tint = STAR, modifier = Modifier.size(15.dp))
                        Text(" " + String.format(java.util.Locale.GERMANY, "%.1f", r), color = TEXT_DIM, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Text(
                    ep.name.orEmpty(),
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                ep.overview?.takeIf { it.isNotBlank() }?.let { ov ->
                    Text(ov, color = TEXT_DIM, fontSize = 14.sp, lineHeight = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                }
            }
        }
    }

    private fun runtimeLabel(ticks: Long?): String? {
        val min = ((ticks ?: return null) / TICKS_PER_MS / 60_000L).toInt()
        if (min <= 0) return null
        return if (min >= 60) "${min / 60} h ${min % 60} min".replace(" 0 min", "") else "$min min"
    }

    private companion object {
        const val TICKS_PER_MS = 10_000L
        const val FADE_MS = 180
        const val SLIDE_MS = 260
        val SHEET_BG = Color(0xF5141518)
        val TEXT_DIM = Color(0xFFA3A6AE)
        val STAR = Color(0xFFF7B62E)
    }
}

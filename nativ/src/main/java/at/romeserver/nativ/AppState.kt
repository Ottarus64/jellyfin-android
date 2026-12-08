package at.romeserver.nativ

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

sealed interface Screen {
    val key: String
    data object Login : Screen { override val key = "login" }
    data object Home : Screen { override val key = "home" }
    data class Detail(val item: Item, val fromSpot: Boolean = false) : Screen { override val key = "d-" + item.id }
}

/** Alles, was die App weiß – einmal geladen, im Speicher gehalten (zurück ist sofort wieder da, nichts lädt nach) */
class AppState(private val context: Context) {
    val session = Session(context)
    val api = Api(session)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    val stack = mutableStateListOf<Screen>(if (session.loggedIn) Screen.Home else Screen.Login)
    val top: Screen get() = stack.last()

    var spot by mutableStateOf<List<Item>>(emptyList())
    var resume by mutableStateOf<List<Item>>(emptyList())
    var nextUp by mutableStateOf<List<Item>>(emptyList())
    var movies by mutableStateOf<List<Item>>(emptyList())
    var shows by mutableStateOf<List<Item>>(emptyList())
    var homeError by mutableStateOf<String?>(null)
    var homeLoaded by mutableStateOf(false)
    val homeList = LazyListState()
    var spotPage = -1

    val full = mutableStateMapOf<String, Item>()
    val seasons = mutableStateMapOf<String, List<Item>>()
    val episodes = mutableStateMapOf<String, List<Item>>()
    private val seasonOf = HashMap<String, String>()

    var forward = true
    fun push(s: Screen) { forward = true; stack.add(s) }
    fun pop(): Boolean { if (stack.size <= 1) return false; forward = false; stack.removeAt(stack.lastIndex); return true }
    fun open(it: Item, fromSpot: Boolean = false) {
        push(Screen.Detail(full[it.id] ?: it, fromSpot))
        loadFull(it.id)
    }

    fun loggedIn() { stack.clear(); stack.add(Screen.Home); homeLoaded = false; loadHome() }
    fun logout() { session.clear(); spot = emptyList(); resume = emptyList(); nextUp = emptyList(); movies = emptyList(); shows = emptyList(); full.clear(); homeLoaded = false; stack.clear(); stack.add(Screen.Login) }

    fun loadHome(force: Boolean = false) {
        if (homeLoaded && !force) return
        homeLoaded = true
        scope.launch {
            try {
                val a = async { runCatching { api.spotlight() }.getOrDefault(emptyList()) }
                val b = async { runCatching { api.resume() }.getOrDefault(emptyList()) }
                val c = async { runCatching { api.nextUp() }.getOrDefault(emptyList()) }
                val d = async { runCatching { api.latest("Movie") }.getOrDefault(emptyList()) }
                val e = async { runCatching { api.latest("Series") }.getOrDefault(emptyList()) }
                spot = a.await(); resume = b.await(); nextUp = c.await(); movies = d.await(); shows = e.await()
                homeError = if (spot.isEmpty() && movies.isEmpty() && shows.isEmpty()) "Keine Verbindung zum Server" else null
                warm()
            } catch (x: ApiException) {
                if (x.code == 401) logout() else homeError = "Server antwortet nicht (${x.code})"
            } catch (x: Exception) {
                homeError = "Keine Verbindung zum Server"
                homeLoaded = false
            }
        }
    }

    /** Bilder der Detailseiten schon vorab holen – Öffnen zeigt dann sofort das scharfe Bild */
    private fun warm() {
        val loader = SingletonImageLoader.get(context)
        val urls = (spot.mapNotNull { api.backdrop(it) } + spot.mapNotNull { api.logo(it) } +
            (resume + nextUp).take(8).mapNotNull { api.backdrop(it) } +
            movies.take(8).mapNotNull { api.backdrop(it) } + shows.take(8).mapNotNull { api.backdrop(it) } +
            (movies.take(8) + shows.take(8)).mapNotNull { api.logo(it) }).distinct()
        urls.forEach { loader.enqueue(ImageRequest.Builder(context).data(it).build()) }
        spot.forEach { loadFull(it.id) }
    }

    /** nach dem Abspielen: Weiterschauen/Nächste Folgen und gesehene Titel neu (still, ohne Neuaufbau) */
    fun refreshAfterPlay() {
        if (!session.loggedIn) return
        scope.launch {
            runCatching { api.resume() }.onSuccess { resume = it }
            runCatching { api.nextUp() }.onSuccess { nextUp = it }
            full.keys.toList().forEach { id -> runCatching { api.item(id) }.onSuccess { full[id] = it } }
            seasonOf.toMap().forEach { (season, series) -> runCatching { api.episodes(series, season) }.onSuccess { episodes[season] = it } }
        }
    }

    fun loadFull(id: String) {
        scope.launch { runCatching { api.item(id) }.onSuccess { full[id] = it } }
    }

    fun loadSeasons(seriesId: String) {
        if (seasons.containsKey(seriesId)) return
        scope.launch { runCatching { api.seasons(seriesId) }.onSuccess { seasons[seriesId] = it } }
    }

    fun loadEpisodes(seriesId: String, seasonId: String) {
        seasonOf[seasonId] = seriesId
        if (episodes.containsKey(seasonId)) return
        scope.launch { runCatching { api.episodes(seriesId, seasonId) }.onSuccess { episodes[seasonId] = it } }
    }

    fun toggleFavorite(it: Item) {
        val cur = full[it.id] ?: it
        val fav = !(cur.userData?.isFavorite ?: false)
        full[it.id] = cur.copy(userData = (cur.userData ?: UserData()).copy(isFavorite = fav))
        scope.launch { runCatching { api.setFavorite(it.id, fav) } }
    }

    fun togglePlayed(it: Item) {
        val cur = full[it.id] ?: it
        val played = !(cur.userData?.played ?: false)
        full[it.id] = cur.copy(userData = (cur.userData ?: UserData()).copy(played = played, positionTicks = 0))
        scope.launch { runCatching { api.setPlayed(it.id, played) } }
    }

    /** Abspielen: Film/Folge direkt; Serie → nächste Folge (sonst die erste) */
    fun play(ctx: Context, it: Item) {
        if (!it.isSeries) { startPlayer(ctx, it); return }
        scope.launch {
            val ep = runCatching { api.nextUpFor(it.id) }.getOrNull()
                ?: runCatching { api.seasons(it.id).firstOrNull()?.let { s -> api.episodes(it.id, s.id).firstOrNull() } }.getOrNull()
            if (ep != null) startPlayer(ctx, ep)
        }
    }

    private fun startPlayer(ctx: Context, it: Item) {
        ctx.startActivity(Intent(ctx, PlayerActivity::class.java)
            .putExtra("id", it.id)
            .putExtra("ticks", it.userData?.positionTicks ?: 0L)
            .putExtra("title", if (it.isEpisode) "${it.seriesName ?: ""} · ${it.name}" else it.name))
    }
}

package at.romeserver.nativ

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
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
import kotlinx.coroutines.withContext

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
    /** alle Folgen einer Serie (Serien-ID → Folgen in Reihenfolge) */
    val allEps = mutableStateMapOf<String, List<Item>>()
    val similar = mutableStateMapOf<String, List<Item>>()
    val sizes = mutableStateMapOf<String, Long>()
    /** gewählte Spuren je Titel: Ton-Index, Untertitel-Index (-1 = aus) */
    val tracks = mutableStateMapOf<String, Pair<Int?, Int?>>()

    var forward = true
    fun push(s: Screen) { forward = true; stack.add(s) }
    fun pop(): Boolean { if (stack.size <= 1) return false; forward = false; stack.removeAt(stack.lastIndex); return true }
    fun open(it: Item, fromSpot: Boolean = false) {
        push(Screen.Detail(full[it.id] ?: it, fromSpot))
        loadFull(it.id)
    }
    fun openSeries(seriesId: String, name: String?) {
        // schon offen (Serie → Folge → zurück zur Serie): einfach zurück statt doppelt
        val i = stack.indexOfLast { s -> s is Screen.Detail && s.item.id == seriesId }
        if (i >= 0 && i == stack.lastIndex - 1) { pop(); return }
        open(full[seriesId] ?: Item(id = seriesId, name = name ?: "", type = "Series"))
    }
    fun goHome() {
        if (stack.size <= 1) return
        forward = false
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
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
        // Farbstimmung der ersten Titel schon bestimmen → Detailseite öffnet gleich in der richtigen Farbe
        (spot + movies.take(10) + shows.take(10) + (resume + nextUp).take(8)).forEach { scope.launch { runCatching { moodRefine(it) } } }
    }

    /** nach dem Abspielen: Weiterschauen/Nächste Folgen und gesehene Titel neu (still, ohne Neuaufbau) */
    fun refreshAfterPlay() {
        if (!session.loggedIn) return
        scope.launch {
            runCatching { api.resume() }.onSuccess { resume = it }
            runCatching { api.nextUp() }.onSuccess { nextUp = it }
            full.keys.toList().forEach { id -> runCatching { api.item(id) }.onSuccess { full[id] = it } }
            seasonOf.toMap().forEach { (season, series) -> runCatching { api.episodes(series, season) }.onSuccess { episodes[season] = it } }
            allEps.keys.toList().forEach { sid ->
                runCatching { api.allEpisodes(sid) }.onSuccess { allEps[sid] = it }
                runCatching { api.seasons(sid) }.onSuccess { seasons[sid] = it }
            }
        }
    }

    fun loadFull(id: String) {
        scope.launch { runCatching { api.item(id) }.onSuccess { full[id] = it } }
    }

    fun loadSeasons(seriesId: String) {
        if (seasons.containsKey(seriesId)) return
        scope.launch { runCatching { api.seasons(seriesId) }.onSuccess { seasons[seriesId] = it } }
    }

    /** Serie: Staffeln und alle Folgen (einmal; danach aus dem Speicher) */
    fun loadSeries(seriesId: String) {
        loadSeasons(seriesId)
        if (allEps.containsKey(seriesId)) return
        scope.launch { runCatching { api.allEpisodes(seriesId) }.onSuccess { allEps[seriesId] = it } }
    }

    fun loadExtras(it: Item) {
        val id = it.id
        if (!it.isEpisode && !similar.containsKey(id)) scope.launch { runCatching { api.similar(id) }.onSuccess { l -> similar[id] = l.filter { x -> x.id != id } } }
        if (!sizes.containsKey(id) && !it.isEpisode) scope.launch { runCatching { api.itemSize(id) }.onSuccess { b -> if (b > 0) sizes[id] = b } }
    }

    fun loadEpisodes(seriesId: String, seasonId: String) {
        seasonOf[seasonId] = seriesId
        if (episodes.containsKey(seasonId)) return
        scope.launch { runCatching { api.episodes(seriesId, seasonId) }.onSuccess { episodes[seasonId] = it } }
    }

    /** Benutzerdaten sofort überall ändern (Seite, Folgen-Reihe), dann im Hintergrund an den Server */
    private fun patch(it: Item, f: (UserData) -> UserData) {
        val cur = full[it.id] ?: it
        full[it.id] = cur.copy(userData = f(cur.userData ?: UserData()))
        it.seriesId?.let { sid ->
            allEps[sid]?.let { l -> allEps[sid] = l.map { e -> if (e.id == it.id) e.copy(userData = f(e.userData ?: UserData())) else e } }
        }
    }

    fun toggleFavorite(it: Item) {
        val fav = !((full[it.id] ?: it).userData?.isFavorite ?: false)
        patch(it) { u -> u.copy(isFavorite = fav) }
        scope.launch { runCatching { api.setFavorite(it.id, fav) } }
    }

    fun toggleLikes(it: Item) {
        val on = (full[it.id] ?: it).userData?.likes != true
        patch(it) { u -> u.copy(likes = if (on) true else null) }
        scope.launch { runCatching { api.setLikes(it.id, on) } }
    }

    fun togglePlayed(it: Item) {
        val played = !((full[it.id] ?: it).userData?.played ?: false)
        patch(it) { u -> u.copy(played = played, positionTicks = 0, playedPercentage = null) }
        scope.launch {
            runCatching { api.setPlayed(it.id, played) }
            // Serie/Staffel: Folgen und Staffel-Zähler neu (Server rechnet sie)
            val sid = if (it.isSeries) it.id else it.seriesId
            if (sid != null && allEps.containsKey(sid)) {
                runCatching { api.allEpisodes(sid) }.onSuccess { l -> allEps[sid] = l }
                runCatching { api.seasons(sid) }.onSuccess { l -> seasons[sid] = l }
            }
        }
    }

    fun shuffle(ctx: Context, parentId: String) {
        scope.launch { runCatching { api.randomEpisode(parentId) }.getOrNull()?.let { e -> startPlayer(ctx, e.copy(userData = null)) } }
    }

    fun trailer(ctx: Context, it: Item) {
        scope.launch {
            val local = if ((it.localTrailerCount ?: 0) > 0) runCatching { api.localTrailers(it.id) }.getOrNull()?.firstOrNull() else null
            if (local != null) { startPlayer(ctx, local.copy(name = "Trailer · " + it.name, userData = null)); return@launch }
            val url = it.remoteTrailers.firstOrNull()?.url ?: return@launch
            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    // ---------- Farbstimmung (wie im Web: sofort aus dem Blurhash, dann genauer aus winzigen Bildern, im Gerät gemerkt) ----------
    private val moodPrefs = context.getSharedPreferences("rs_mood_v4", Context.MODE_PRIVATE)
    private val moodMem = HashMap<String, String>()
    private val moodDone = HashSet<String>()

    fun moodKey(it: Item): String = when {
        (it.isEpisode || it.type == "Season") && it.seriesId != null -> "s:" + it.seriesId.lowercase()
        it.isSeries -> "s:" + it.id.lowercase()
        else -> it.id.lowercase() + "|" + (it.backdropTags.firstOrNull() ?: "") + "|" + (it.primaryTag ?: "")
    }

    fun moodCode(it: Item): String {
        val k = moodKey(it)
        moodPrefs.getString(k, null)?.let { return it }
        moodMem[k]?.let { return it }
        val c = MoodCalc.fromHashes(it)
        moodMem[k] = c
        return c
    }

    /** genauer aus echten Bildern (Hintergrund 32×18, Poster 16×24); liefert den neuen Wert, wenn er sich geändert hat */
    suspend fun moodRefine(it: Item): String? {
        val k = moodKey(it)
        if (moodPrefs.contains(k) || !moodDone.add(k)) return null
        val serieOf = (it.isEpisode || it.type == "Season") && it.seriesId != null
        class Src(val url: String, val w: Int, val h: Int, val wt: Double)
        val srcs = ArrayList<Src>()
        if (!serieOf && it.backdropTags.isNotEmpty()) srcs.add(Src(api.image(it.id, "Backdrop", it.backdropTags.first(), 48, 70), 32, 18, 1.0))
        else if (it.parentBackdropItemId != null && it.parentBackdropTags.isNotEmpty()) srcs.add(Src(api.image(it.parentBackdropItemId, "Backdrop", it.parentBackdropTags.first(), 48, 70), 32, 18, 1.0))
        val pt = if (serieOf) null else it.primaryTag
        if (pt != null) srcs.add(Src(api.image(it.id, "Primary", pt, 32, 70), 16, 24, 1.15))
        else if (it.seriesId != null && it.seriesPrimaryTag != null) srcs.add(Src(api.image(it.seriesId, "Primary", it.seriesPrimaryTag, 32, 70), 16, 24, 1.15))
        if (srcs.isEmpty()) return null
        val code = withContext(Dispatchers.IO) {
            val px = ArrayList<MoodCalc.Px>()
            for (s in srcs) {
                val bytes = api.tinyBitmapBytes(s.url) ?: continue
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
                val sc = android.graphics.Bitmap.createScaledBitmap(bmp, s.w, s.h, true)
                val arr = IntArray(s.w * s.h)
                sc.getPixels(arr, 0, s.w, 0, 0, s.w, s.h)
                val per = s.wt * 84.0 / (s.w * s.h)
                for (c in arr) px.add(MoodCalc.Px(((c shr 16) and 255).toDouble(), ((c shr 8) and 255).toDouble(), (c and 255).toDouble(), per))
            }
            if (px.isEmpty()) null else (MoodCalc.pick(px)?.let { p -> MoodCalc.palette(p).enc() } ?: "0")
        } ?: run { moodDone.remove(k); return null }
        moodPrefs.edit().putString(k, code).apply()
        val old = moodMem[k]
        moodMem[k] = code
        return if (old != code) code else null
    }

    /** Abspielen: Film/Folge direkt; Serie → nächste Folge (sonst die erste) */
    fun play(ctx: Context, it: Item, fromStart: Boolean = false) {
        if (!it.isSeries) { startPlayer(ctx, if (fromStart) it.copy(userData = null) else it); return }
        scope.launch {
            val ep = runCatching { api.nextUpFor(it.id) }.getOrNull()
                ?: runCatching { api.seasons(it.id).firstOrNull()?.let { s -> api.episodes(it.id, s.id).firstOrNull() } }.getOrNull()
            if (ep != null) startPlayer(ctx, ep)
        }
    }

    private fun startPlayer(ctx: Context, it: Item) {
        val i = Intent(ctx, PlayerActivity::class.java)
            .putExtra("id", it.id)
            .putExtra("ticks", it.userData?.positionTicks ?: 0L)
            .putExtra("title", if (it.isEpisode) "${it.seriesName ?: ""} · ${it.name}" else it.name)
        // gewählte Spuren (Ton & Untertitel) → Sprache an den Player
        val f = full[it.id] ?: it
        val ss = f.mediaSources.firstOrNull()?.streams ?: f.mediaStreams
        tracks[it.id]?.let { (a, s) ->
            ss.firstOrNull { x -> x.type == "Audio" && x.index == a }?.language?.let { l -> i.putExtra("aLang", l) }
            if (s == -1) i.putExtra("sOff", true)
            else ss.firstOrNull { x -> x.type == "Subtitle" && x.index == s }?.language?.let { l -> i.putExtra("sLang", l) }
        }
        ctx.startActivity(i)
    }
}

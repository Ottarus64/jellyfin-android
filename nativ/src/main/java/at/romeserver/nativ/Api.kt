package at.romeserver.nativ

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

// ---------- Daten (nur die Felder, die die Oberfläche braucht; der Rest wird ignoriert) ----------

@Serializable
data class UserDto(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String = "",
    @SerialName("PrimaryImageTag") val primaryImageTag: String? = null,
)

@Serializable
data class AuthResult(
    @SerialName("AccessToken") val accessToken: String,
    @SerialName("User") val user: UserDto,
)

@Serializable
data class UserData(
    @SerialName("PlaybackPositionTicks") val positionTicks: Long = 0,
    @SerialName("PlayedPercentage") val playedPercentage: Double? = null,
    @SerialName("Played") val played: Boolean = false,
    @SerialName("IsFavorite") val isFavorite: Boolean = false,
    @SerialName("UnplayedItemCount") val unplayedCount: Int? = null,
    /** Merkliste (wie im Web/KefinTweaks: „Gefällt mir“) */
    @SerialName("Likes") val likes: Boolean? = null,
)

@Serializable
data class NameId(@SerialName("Name") val name: String = "", @SerialName("Id") val id: String? = null)

@Serializable
data class UrlDto(@SerialName("Url") val url: String = "", @SerialName("Name") val name: String? = null)

@Serializable
data class Person(
    @SerialName("Name") val name: String = "",
    @SerialName("Id") val id: String = "",
    @SerialName("Role") val role: String? = null,
    @SerialName("Type") val type: String? = null,
    @SerialName("PrimaryImageTag") val imageTag: String? = null,
)

@Serializable
data class Stream(
    @SerialName("Type") val type: String = "",
    @SerialName("Index") val index: Int = -1,
    @SerialName("Language") val language: String? = null,
    @SerialName("DisplayTitle") val displayTitle: String? = null,
    @SerialName("Title") val title: String? = null,
    @SerialName("Codec") val codec: String? = null,
    @SerialName("Channels") val channels: Int? = null,
    @SerialName("Width") val width: Int? = null,
    @SerialName("Height") val height: Int? = null,
    @SerialName("Profile") val profile: String? = null,
    @SerialName("RealFrameRate") val frameRate: Double? = null,
    @SerialName("VideoRange") val videoRange: String? = null,
    @SerialName("VideoRangeType") val videoRangeType: String? = null,
    @SerialName("IsDefault") val isDefault: Boolean = false,
    @SerialName("IsForced") val isForced: Boolean = false,
    @SerialName("IsExternal") val isExternal: Boolean = false,
)

@Serializable
data class StatsDto(@SerialName("size") val size: Long = 0)

@Serializable
data class MediaSource(
    @SerialName("Id") val id: String,
    @SerialName("Container") val container: String? = null,
    @SerialName("Size") val size: Long? = null,
    @SerialName("SupportsDirectPlay") val supportsDirectPlay: Boolean = false,
    @SerialName("SupportsDirectStream") val supportsDirectStream: Boolean = false,
    @SerialName("TranscodingUrl") val transcodingUrl: String? = null,
    @SerialName("Bitrate") val bitrate: Long? = null,
    @SerialName("DefaultAudioStreamIndex") val defaultAudio: Int? = null,
    @SerialName("MediaStreams") val streams: List<Stream> = emptyList(),
)

@Serializable
data class Item(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String = "",
    @SerialName("Type") val type: String = "",
    @SerialName("OriginalTitle") val originalTitle: String? = null,
    @SerialName("Overview") val overview: String? = null,
    @SerialName("Taglines") val taglines: List<String> = emptyList(),
    @SerialName("ProductionYear") val year: Int? = null,
    @SerialName("EndDate") val endDate: String? = null,
    @SerialName("Status") val status: String? = null,
    @SerialName("OfficialRating") val officialRating: String? = null,
    @SerialName("CommunityRating") val communityRating: Double? = null,
    @SerialName("CriticRating") val criticRating: Double? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("Genres") val genres: List<String> = emptyList(),
    @SerialName("SeriesId") val seriesId: String? = null,
    @SerialName("SeriesName") val seriesName: String? = null,
    @SerialName("SeasonId") val seasonId: String? = null,
    @SerialName("IndexNumber") val index: Int? = null,
    @SerialName("ParentIndexNumber") val parentIndex: Int? = null,
    @SerialName("ChildCount") val childCount: Int? = null,
    @SerialName("ImageTags") val imageTags: Map<String, String> = emptyMap(),
    @SerialName("BackdropImageTags") val backdropTags: List<String> = emptyList(),
    @SerialName("ParentBackdropItemId") val parentBackdropItemId: String? = null,
    @SerialName("ParentBackdropImageTags") val parentBackdropTags: List<String> = emptyList(),
    @SerialName("ParentLogoItemId") val parentLogoItemId: String? = null,
    @SerialName("ParentLogoImageTag") val parentLogoTag: String? = null,
    @SerialName("ParentThumbItemId") val parentThumbItemId: String? = null,
    @SerialName("ParentThumbImageTag") val parentThumbTag: String? = null,
    @SerialName("SeriesPrimaryImageTag") val seriesPrimaryTag: String? = null,
    @SerialName("ImageBlurHashes") val blurHashes: Map<String, Map<String, String>> = emptyMap(),
    @SerialName("UserData") val userData: UserData? = null,
    @SerialName("MediaSources") val mediaSources: List<MediaSource> = emptyList(),
    @SerialName("MediaStreams") val mediaStreams: List<Stream> = emptyList(),
    @SerialName("SeasonName") val seasonName: String? = null,
    @SerialName("PremiereDate") val premiereDate: String? = null,
    @SerialName("ProviderIds") val providerIds: Map<String, String> = emptyMap(),
    @SerialName("Studios") val studios: List<NameId> = emptyList(),
    @SerialName("People") val people: List<Person> = emptyList(),
    @SerialName("AirDays") val airDays: List<String> = emptyList(),
    @SerialName("AirTime") val airTime: String? = null,
    @SerialName("LocalTrailerCount") val localTrailerCount: Int? = null,
    @SerialName("RemoteTrailers") val remoteTrailers: List<UrlDto> = emptyList(),
) {
    val isSeries get() = type == "Series"
    val isEpisode get() = type == "Episode"
    val isMovie get() = type == "Movie"
    val logoTag get() = imageTags["Logo"]
    val primaryTag get() = imageTags["Primary"]
    val thumbTag get() = imageTags["Thumb"]

    /** Hintergrundbild: eigenes, sonst das der Serie */
    fun backdropSource(): Pair<String, String>? = when {
        backdropTags.isNotEmpty() -> id to backdropTags.first()
        parentBackdropItemId != null && parentBackdropTags.isNotEmpty() -> parentBackdropItemId to parentBackdropTags.first()
        else -> null
    }

    /** Logo: eigenes, sonst das der Serie */
    fun logoSource(): Pair<String, String>? = when {
        logoTag != null -> id to logoTag!!
        parentLogoItemId != null && parentLogoTag != null -> parentLogoItemId to parentLogoTag
        else -> null
    }

    /** Mittlere Farbe des Bilds (aus dem BlurHash – sofort da, ohne das Bild zu laden) */
    fun blurColor(type: String = "Backdrop"): Int? {
        val map = blurHashes[type] ?: return null
        val tag = if (type == "Backdrop") backdropTags.firstOrNull() else imageTags[type]
        val hash = (tag?.let { map[it] }) ?: map.values.firstOrNull() ?: return null
        return BlurHash.averageColor(hash)
    }
}

@Serializable
data class ItemsResult(@SerialName("Items") val items: List<Item> = emptyList())

@Serializable
private data class AuthBody(@SerialName("Username") val username: String, @SerialName("Pw") val pw: String)

@Serializable
private data class PlayReport(
    @SerialName("ItemId") val itemId: String,
    @SerialName("MediaSourceId") val mediaSourceId: String? = null,
    @SerialName("PositionTicks") val positionTicks: Long = 0,
    @SerialName("IsPaused") val isPaused: Boolean = false,
    @SerialName("PlayMethod") val playMethod: String = "DirectPlay",
    @SerialName("PlaySessionId") val playSessionId: String? = null,
    @SerialName("CanSeek") val canSeek: Boolean = true,
)

class ApiException(val code: Int, message: String) : IOException(message)

// ---------- Anmeldung (gespeichert in den App-Einstellungen) ----------

class Session(context: Context) {
    private val prefs = context.getSharedPreferences("rs_nativ", Context.MODE_PRIVATE)
    var server: String?
        get() = prefs.getString("server", null)
        set(v) { prefs.edit().putString("server", v).apply() }
    var token: String?
        get() = prefs.getString("token", null)
        set(v) { prefs.edit().putString("token", v).apply() }
    var userId: String?
        get() = prefs.getString("user", null)
        set(v) { prefs.edit().putString("user", v).apply() }
    var userName: String?
        get() = prefs.getString("userName", null)
        set(v) { prefs.edit().putString("userName", v).apply() }
    var userImageTag: String?
        get() = prefs.getString("userImg", null)
        set(v) { prefs.edit().putString("userImg", v).apply() }
    val deviceId: String = prefs.getString("device", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("device", it).apply() }
    val loggedIn get() = server != null && token != null && userId != null
    fun clear() { prefs.edit().remove("token").remove("user").remove("userName").remove("userImg").apply() }
}

// ---------- Jellyfin-API (schlicht über HTTP, JSON) ----------

class Api(val session: Session) {
    companion object {
        const val CLIENT = "Romeserver Nativ"
        const val VERSION = "0.1"
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true; isLenient = true }

        /** Felder für Listen – genug, um die Detailseite sofort vollständig zu zeichnen */
        const val FIELDS = "Overview,Genres,Taglines,OriginalTitle,ProductionYear,EndDate,Status,OfficialRating," +
            "CommunityRating,CriticRating,RunTimeTicks,ChildCount,PrimaryImageAspectRatio,BackdropImageTags,ImageTags,ParentId"
        const val IMG = "Primary,Backdrop,Thumb,Logo"

        fun normalize(url: String): String {
            var u = url.trim().trimEnd('/')
            val noScheme = !u.startsWith("http://") && !u.startsWith("https://")
            if (noScheme) u = "http://$u"
            val host = u.substringAfter("://").substringBefore('/')
            // nur Adresse ohne Anschluss eingegeben → Jellyfins üblicher (8096)
            if (noScheme && !host.contains(':')) u = u.replaceFirst(host, "$host:8096")
            return u
        }
    }

    val server get() = session.server ?: ""
    private val uid get() = session.userId ?: ""

    private fun auth(): String {
        val dev = (Build.MODEL ?: "Android").replace("\"", "")
        val t = session.token
        return "MediaBrowser Client=\"$CLIENT\", Device=\"$dev\", DeviceId=\"${session.deviceId}\", Version=\"$VERSION\"" + (if (t != null) ", Token=\"$t\"" else "")
    }

    private fun q(params: Map<String, Any?>): String = params.filterValues { it != null }.entries.joinToString("&") {
        it.key + "=" + URLEncoder.encode(it.value.toString(), "UTF-8")
    }

    private suspend fun call(method: String, path: String, params: Map<String, Any?> = emptyMap(), body: String? = null, base: String = server): String =
        withContext(Dispatchers.IO) {
            val qs = q(params)
            val conn = URL(base + path + (if (qs.isNotEmpty()) "?$qs" else "")).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = method
                conn.connectTimeout = 8000
                conn.readTimeout = 20000
                conn.setRequestProperty("Authorization", auth())
                conn.setRequestProperty("Accept", "application/json")
                if (body != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.outputStream.use { it.write(body.toByteArray()) }
                }
                val code = conn.responseCode
                if (code !in 200..299) throw ApiException(code, "HTTP $code")
                if (code == 204) "" else conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }

    suspend fun login(serverUrl: String, user: String, pw: String): AuthResult {
        val base = normalize(serverUrl)
        val res = json.decodeFromString(AuthResult.serializer(), call("POST", "/Users/AuthenticateByName", body = json.encodeToString(AuthBody.serializer(), AuthBody(user, pw)), base = base))
        session.server = base
        session.token = res.accessToken
        session.userId = res.user.id
        session.userName = res.user.name
        session.userImageTag = res.user.primaryImageTag
        return res
    }

    private suspend fun items(path: String, params: Map<String, Any?>): List<Item> {
        val txt = call("GET", path, params)
        return if (txt.trimStart().startsWith("[")) json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(Item.serializer()), txt)
        else json.decodeFromString(ItemsResult.serializer(), txt).items
    }

    suspend fun spotlight(): List<Item> {
        // wie im Web: ein bisschen Neues, ein bisschen gut Bewertetes – nur mit Hintergrundbild, nicht gesehen
        val fresh = items("/Users/$uid/Items", mapOf("IncludeItemTypes" to "Movie,Series", "Recursive" to true, "SortBy" to "DateCreated", "SortOrder" to "Descending",
            "Limit" to 12, "ImageTypes" to "Backdrop", "IsPlayed" to false, "Fields" to FIELDS, "EnableImageTypes" to IMG, "ImageTypeLimit" to 1))
        val top = items("/Users/$uid/Items", mapOf("IncludeItemTypes" to "Movie,Series", "Recursive" to true, "SortBy" to "Random", "MinCommunityRating" to 7.5,
            "Limit" to 10, "ImageTypes" to "Backdrop", "IsPlayed" to false, "Fields" to FIELDS, "EnableImageTypes" to IMG, "ImageTypeLimit" to 1))
        val out = LinkedHashMap<String, Item>()
        (fresh.take(3) + top + fresh.drop(3)).filter { it.backdropTags.isNotEmpty() }.forEach { if (out.size < 6) out.putIfAbsent(it.id, it) }
        return out.values.toList()
    }

    suspend fun resume() = items("/Users/$uid/Items/Resume", mapOf("Limit" to 16, "MediaTypes" to "Video", "Fields" to FIELDS, "EnableImageTypes" to IMG, "ImageTypeLimit" to 1))
    suspend fun nextUp() = items("/Shows/NextUp", mapOf("UserId" to uid, "Limit" to 16, "Fields" to FIELDS, "EnableImageTypes" to IMG, "ImageTypeLimit" to 1))
    suspend fun latest(type: String) = items("/Users/$uid/Items", mapOf("IncludeItemTypes" to type, "Recursive" to true, "SortBy" to "DateCreated", "SortOrder" to "Descending",
        "Limit" to 20, "Fields" to FIELDS, "EnableImageTypes" to IMG, "ImageTypeLimit" to 1))

    suspend fun nextUpFor(seriesId: String): Item? = items("/Shows/NextUp", mapOf("UserId" to uid, "SeriesId" to seriesId, "Limit" to 1, "Fields" to FIELDS)).firstOrNull()
    suspend fun item(id: String): Item = json.decodeFromString(Item.serializer(), call("GET", "/Users/$uid/Items/$id"))
    suspend fun seasons(seriesId: String) = items("/Shows/$seriesId/Seasons", mapOf("UserId" to uid, "Fields" to FIELDS, "EnableImageTypes" to IMG))
    suspend fun episodes(seriesId: String, seasonId: String) = items("/Shows/$seriesId/Episodes", mapOf("UserId" to uid, "SeasonId" to seasonId,
        "Fields" to "$FIELDS,MediaSources", "EnableImageTypes" to IMG))

    /** alle Folgen aller Staffeln in einem Zug (für die Folgen-Reihe) */
    suspend fun allEpisodes(seriesId: String) = items("/Shows/$seriesId/Episodes", mapOf("UserId" to uid, "Fields" to FIELDS, "EnableImageTypes" to IMG, "ImageTypeLimit" to 1))
    suspend fun similar(id: String) = items("/Items/$id/Similar", mapOf("UserId" to uid, "Limit" to 14, "Fields" to FIELDS, "EnableImageTypes" to IMG, "ImageTypeLimit" to 1))
    suspend fun localTrailers(id: String) = items("/Users/$uid/Items/$id/LocalTrailers", emptyMap())
    suspend fun randomEpisode(parentId: String): Item? = items("/Users/$uid/Items", mapOf("ParentId" to parentId, "Recursive" to true, "IncludeItemTypes" to "Episode",
        "SortBy" to "Random", "Limit" to 1, "Fields" to FIELDS)).firstOrNull()
    /** Größe auf dem Server (Jellyfin Enhanced, wie im Web) – bei Serien die aller Folgen */
    suspend fun itemSize(id: String): Long = json.decodeFromString(StatsDto.serializer(), call("GET", "/JellyfinEnhanced/item-stats/$uid/$id")).size

    suspend fun setPlayed(id: String, played: Boolean) { call(if (played) "POST" else "DELETE", "/Users/$uid/PlayedItems/$id") }
    suspend fun setLikes(id: String, on: Boolean) {
        if (on) call("POST", "/Users/$uid/Items/$id/Rating", mapOf("likes" to true)) else call("DELETE", "/Users/$uid/Items/$id/Rating")
    }
    suspend fun setFavorite(id: String, fav: Boolean) { call(if (fav) "POST" else "DELETE", "/Users/$uid/FavoriteItems/$id") }

    suspend fun reportStart(itemId: String, src: String?, ticks: Long, session: String) =
        runCatching { call("POST", "/Sessions/Playing", body = json.encodeToString(PlayReport.serializer(), PlayReport(itemId, src, ticks, playSessionId = session))) }
    suspend fun reportProgress(itemId: String, src: String?, ticks: Long, paused: Boolean, session: String) =
        runCatching { call("POST", "/Sessions/Playing/Progress", body = json.encodeToString(PlayReport.serializer(), PlayReport(itemId, src, ticks, paused, playSessionId = session))) }
    suspend fun reportStop(itemId: String, src: String?, ticks: Long, session: String) =
        runCatching { call("POST", "/Sessions/Playing/Stopped", body = json.encodeToString(PlayReport.serializer(), PlayReport(itemId, src, ticks, playSessionId = session))) }

    // ---------- Bildadressen ----------
    fun image(id: String, type: String, tag: String?, maxWidth: Int, quality: Int = 90): String =
        "$server/Items/$id/Images/$type?maxWidth=$maxWidth&quality=$quality" + (tag?.let { "&tag=$it" } ?: "")

    fun backdrop(it: Item, w: Int = 1280): String? = it.backdropSource()?.let { (id, tag) -> image(id, "Backdrop", tag, w) }
    fun logo(it: Item, w: Int = 600): String? = it.logoSource()?.let { (id, tag) -> image(id, "Logo", tag, w) }
    /** winziges Bild für die Farbstimmung */
    fun tinyBitmapBytes(url: String): ByteArray? = runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        try { c.connectTimeout = 5000; c.readTimeout = 8000; c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
    }.getOrNull()

    fun poster(it: Item, w: Int = 360): String? = when {
        it.primaryTag != null && !it.isEpisode -> image(it.id, "Primary", it.primaryTag, w)
        it.isEpisode && it.seriesId != null && it.seriesPrimaryTag != null -> image(it.seriesId, "Primary", it.seriesPrimaryTag, w)
        it.primaryTag != null -> image(it.id, "Primary", it.primaryTag, w)
        else -> null
    }
    /** Querformat (Weiterschauen, Folgen): Bild der Folge, sonst Thumb/Backdrop */
    fun landscape(it: Item, w: Int = 640): String? = when {
        it.isEpisode && it.primaryTag != null -> image(it.id, "Primary", it.primaryTag, w)
        it.thumbTag != null -> image(it.id, "Thumb", it.thumbTag, w)
        it.parentThumbItemId != null && it.parentThumbTag != null -> image(it.parentThumbItemId, "Thumb", it.parentThumbTag, w)
        else -> backdrop(it, w)
    }
    fun personImage(p: Person, w: Int = 240): String? = p.imageTag?.let { image(p.id, "Primary", it, w) }
    /** Bild der Folge (sonst Serien-Thumb/-Hintergrund) */
    fun still(it: Item, w: Int = 640): String? = when {
        it.primaryTag != null -> image(it.id, "Primary", it.primaryTag, w)
        it.parentThumbItemId != null && it.parentThumbTag != null -> image(it.parentThumbItemId, "Thumb", it.parentThumbTag, w)
        else -> backdrop(it, w)
    }
    fun userImage(): String? = session.userImageTag?.let { "$server/Users/${session.userId}/Images/Primary?maxHeight=160&quality=90&tag=$it" }

    /** Direkt abspielen (die Datei, wie sie ist; Ton, den das Gerät nicht kann, übernimmt FFmpeg in der App) */
    fun streamUrl(itemId: String, sourceId: String?): String =
        "$server/Videos/$itemId/stream?static=true&api_key=${session.token}" + (sourceId?.let { "&MediaSourceId=$it" } ?: "")
}

// ---------- BlurHash: nur die Durchschnittsfarbe (Zeichen 2–5) ----------
object BlurHash {
    private const val CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz#$%*+,-.:;=?@[]^_{|}~"
    fun averageColor(hash: String): Int? {
        if (hash.length < 6) return null
        var v = 0
        for (c in hash.substring(2, 6)) {
            val d = CHARS.indexOf(c)
            if (d < 0) return null
            v = v * 83 + d
        }
        return (0xFF shl 24) or v
    }
}

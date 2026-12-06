package org.jellyfin.mobile.romeserver

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType
import timber.log.Timber

/**
 * Romeserver: Sprach-Dirigent – wählt beim Start Tonspur und Untertitel selbst.
 *
 *  1. Gelerntes je Serie: Wechselt man in einer Folge Ton oder Untertitel, starten die nächsten Folgen dieser Serie genauso
 *     (solange es die Sprache dort gibt).
 *  2. Sonst die eigenen Regeln von oben nach unten (Einstellungen → Sprache), z. B. „Englisch + Untertitel Englisch“, dann
 *     „Deutsch, ohne Untertitel“: die erste Regel, deren Tonsprache der Titel hat, gewinnt.
 *  3. Passt nichts: wie bisher (Vorgabe des Servers).
 * Hat man auf der Detailseite selbst eine Spur gewählt, gilt die – und wird für die Serie gemerkt.
 */
object RsLangConductor {
    private const val PREFS = "romeserver_lang"
    private const val KEY_RULES = "rules"
    private const val KEY_LEARN = "learn"
    private const val KEY_LEARNED = "learned"
    private const val MAX_LEARNED = 400
    private const val EXPLICIT_MS = 30 * 60_000L

    const val SUB_NONE = "none"
    const val SUB_FORCED = "forced"

    data class Rule(val audio: String, val sub: String)

    /** Ergebnis: Index der Tonspur (oder null = nicht ändern) und des Untertitels (-1 = aus) */
    data class Pick(val audio: Int?, val sub: Int)

    /** Spur in einfacher Form (aus Jellyfin-Daten oder von der Webseite) */
    class Track(
        val index: Int,
        val audio: Boolean,
        val lang: String?,
        val forced: Boolean,
        val default: Boolean,
        val title: String,
        val text: Boolean,
        val channels: Int,
    )

    private var prefs: SharedPreferences? = null
    @Volatile private var rules: List<Rule> = emptyList()
    @Volatile private var learnOn = true
    private val learned = LinkedHashMap<String, Pair<String, String>>(64, 0.75f, true)
    private var explicitId: String? = null
    private var explicitAt = 0L

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        runCatching {
            rules = parseRules(Json.parseToJsonElement(p.getString(KEY_RULES, "[]") ?: "[]").jsonArray)
            learnOn = p.getBoolean(KEY_LEARN, true)
            val o = Json.parseToJsonElement(p.getString(KEY_LEARNED, "{}") ?: "{}").jsonObject
            synchronized(learned) {
                o.forEach { (k, v) ->
                    val a = v.jsonObject["a"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val s = v.jsonObject["s"]?.jsonPrimitive?.contentOrNull ?: SUB_NONE
                    learned[k] = a to s
                }
            }
        }.onFailure { Timber.w(it, "Romeserver: Spracheinstellungen nicht lesbar") }
    }

    private fun parseRules(arr: JsonArray): List<Rule> = arr.mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        val a = norm(o["a"]?.jsonPrimitive?.contentOrNull) ?: return@mapNotNull null
        val s = o["s"]?.jsonPrimitive?.contentOrNull?.let { if (it == SUB_NONE || it == SUB_FORCED) it else norm(it) } ?: SUB_NONE
        Rule(a, s)
    }.take(8)

    // ---- Einstellungen (von der Webseite) ----

    fun stateJson(): String = buildJsonObject {
        put("rules", buildJsonArray { rules.forEach { r -> add(buildJsonObject { put("a", r.audio); put("s", r.sub) }) } })
        put("learn", learnOn)
        put("learned", synchronized(learned) { learned.size })
    }.toString()

    fun setFromJson(json: String?) {
        val o = runCatching { Json.parseToJsonElement(json ?: return).jsonObject }.getOrNull() ?: return
        o["rules"]?.let { rules = parseRules(it.jsonArray) }
        o["learn"]?.jsonPrimitive?.booleanOrNull?.let { learnOn = it }
        prefs?.edit()
            ?.putString(KEY_RULES, buildJsonArray { rules.forEach { r -> add(buildJsonObject { put("a", r.audio); put("s", r.sub) }) } }.toString())
            ?.putBoolean(KEY_LEARN, learnOn)
            ?.apply()
    }

    fun forget() {
        synchronized(learned) { learned.clear() }
        saveLearned()
    }

    /** Auf der Detailseite selbst gewählt → beim nächsten Start dieses Titels gilt genau das */
    fun markExplicit(itemId: String?) {
        explicitId = key(itemId)
        explicitAt = System.currentTimeMillis()
    }

    fun takeExplicit(itemId: Any?): Boolean {
        val hit = explicitId != null && explicitId == key(itemId?.toString()) && System.currentTimeMillis() - explicitAt < EXPLICIT_MS
        if (hit) explicitId = null
        return hit
    }

    // ---- Lernen ----

    /** Ton/Untertitel wurden von Hand gewählt (im Player oder auf der Detailseite) → für die Serie merken */
    fun learn(item: BaseItemDto?, audio: MediaStream?, sub: MediaStream?) {
        if (!learnOn) return
        val series = key(item?.seriesId?.toString()) ?: return
        val a = norm(audio?.language) ?: return
        val s = when {
            sub == null -> SUB_NONE
            sub.isForced -> SUB_FORCED
            else -> norm(sub.language) ?: return
        }
        synchronized(learned) {
            learned[series] = a to s
            while (learned.size > MAX_LEARNED) learned.remove(learned.keys.first())
        }
        saveLearned()
        Timber.i("Romeserver: Sprache für Serie gemerkt: %s / %s", a, s)
    }

    private fun saveLearned() {
        val json = synchronized(learned) {
            buildJsonObject { learned.forEach { (k, v) -> put(k, buildJsonObject { put("a", v.first); put("s", v.second) }) } }.toString()
        }
        prefs?.edit()?.putString(KEY_LEARNED, json)?.apply()
    }

    // ---- Wählen ----

    fun tracksOf(streams: List<MediaStream>): List<Track> = streams.mapNotNull { m ->
        when (m.type) {
            MediaStreamType.AUDIO, MediaStreamType.SUBTITLE -> Track(
                index = m.index,
                audio = m.type == MediaStreamType.AUDIO,
                lang = norm(m.language),
                forced = m.isForced,
                default = m.isDefault,
                title = listOfNotNull(m.title, m.displayTitle).joinToString(" "),
                text = m.isTextSubtitleStream,
                channels = m.channels ?: 0,
            )
            else -> null
        }
    }

    /** Wahl für einen Titel – null, wenn weder Gelerntes noch eine Regel passt */
    fun pick(seriesId: String?, tracks: List<Track>): Pick? {
        val audios = tracks.filter { it.audio }
        if (audios.isEmpty()) return null
        val subs = tracks.filter { !it.audio }
        val wishes = ArrayList<Rule>()
        if (learnOn) key(seriesId)?.let { k -> synchronized(learned) { learned[k] }?.let { (a, s) -> wishes += Rule(a, s) } }
        wishes += rules
        for (w in wishes) {
            val audio = bestAudio(audios, w.audio) ?: continue
            val sub = when (w.sub) {
                SUB_NONE -> null
                SUB_FORCED -> subs.filter { it.forced && it.lang == w.audio }.maxByOrNull(::subScore)
                    ?: subs.filter { it.forced && it.lang == null }.maxByOrNull(::subScore)
                else -> subs.filter { it.lang == w.sub && !it.forced }.maxByOrNull(::subScore)
                    ?: subs.filter { it.lang == w.sub }.maxByOrNull(::subScore)
            }
            return Pick(audio.index, sub?.index ?: -1)
        }
        return null
    }

    private fun bestAudio(audios: List<Track>, lang: String): Track? = audios.filter { it.lang == lang }.maxByOrNull { t ->
        val commentary = COMMENTARY.containsMatchIn(t.title)
        (if (commentary) 0 else 1000) + (if (t.default) 100 else 0) + t.channels
    }

    private fun subScore(t: Track): Int =
        (if (t.text) 4 else 0) + (if (t.default) 2 else 0) + (if (SDH.containsMatchIn(t.title)) 0 else 1)

    private val COMMENTARY = Regex("(?i)comment|kommentar")
    private val SDH = Regex("(?i)\\bSDH\\b|\\bCC\\b|hörgeschädigt|hearing")

    // ---- Webseite: Wahl für die Detailseite (dieselbe Logik, damit „Ton & Untertitel“ gleich richtig steht) ----

    fun pickJson(json: String?): String {
        val o = runCatching { Json.parseToJsonElement(json ?: return "").jsonObject }.getOrNull() ?: return ""
        val tracks = o["st"]?.jsonArray?.mapNotNull { e ->
            val t = e as? JsonObject ?: return@mapNotNull null
            val i = t["i"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
            Track(
                index = i,
                audio = t["t"]?.jsonPrimitive?.contentOrNull == "Audio",
                lang = norm(t["l"]?.jsonPrimitive?.contentOrNull),
                forced = t["f"]?.jsonPrimitive?.booleanOrNull == true,
                default = t["d"]?.jsonPrimitive?.booleanOrNull == true,
                title = t["ti"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                text = t["tx"]?.jsonPrimitive?.booleanOrNull == true,
                channels = t["ch"]?.jsonPrimitive?.intOrNull ?: 0,
            )
        }.orEmpty()
        val p = pick(o["sid"]?.jsonPrimitive?.contentOrNull, tracks) ?: return ""
        return buildJsonObject { p.audio?.let { put("a", it) }; put("s", p.sub) }.toString()
    }

    private fun key(id: String?): String? = id?.replace("-", "")?.lowercase()?.takeIf { it.isNotBlank() }

    /** Sprachkürzel vereinheitlichen (de/deu/ger → deu, en/eng → eng …) */
    fun norm(code: String?): String? {
        val c = code?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "und" && it != "unk" && it != "mis" } ?: return null
        return ALIAS[c] ?: c
    }

    private val ALIAS = mapOf(
        "de" to "deu", "ger" to "deu", "gsw" to "deu", "en" to "eng", "fr" to "fra", "fre" to "fra", "es" to "spa", "it" to "ita",
        "ja" to "jpn", "ko" to "kor", "zh" to "zho", "chi" to "zho", "cmn" to "zho", "yue" to "zho", "nl" to "nld", "dut" to "nld",
        "pt" to "por", "ru" to "rus", "pl" to "pol", "tr" to "tur", "sv" to "swe", "da" to "dan", "no" to "nor", "nb" to "nor",
        "nob" to "nor", "nn" to "nor", "nno" to "nor", "fi" to "fin", "cs" to "ces", "cze" to "ces", "hu" to "hun", "ar" to "ara",
        "hi" to "hin", "el" to "ell", "gre" to "ell", "he" to "heb", "uk" to "ukr", "ro" to "ron", "rum" to "ron", "hr" to "hrv",
        "sr" to "srp", "sk" to "slk", "slo" to "slk", "sl" to "slv", "bg" to "bul", "th" to "tha", "vi" to "vie", "id" to "ind",
    )
}

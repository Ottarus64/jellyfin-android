package org.jellyfin.mobile.romeserver.net

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import timber.log.Timber
import java.util.concurrent.TimeUnit

/**
 * Romeserver: automatischer Wechsel zwischen Heimnetz und Tailscale – wie bei Afinity.
 *
 * Die App spricht nie direkt mit einer der beiden Adressen, sondern immer mit dem kleinen Vermittler in der App
 * ([RsProxy], http://127.0.0.1:48096). Der leitet alles an die Adresse weiter, die gerade erreichbar ist –
 * zu Hause die lokale (schneller), unterwegs die Tailscale-Adresse. Für die Webseite bleibt die Adresse immer
 * gleich: kein Neuladen, keine neue Anmeldung, Wiedergaben laufen weiter (der Player lädt einfach beim neuen Weg nach).
 *
 * Welche Adresse gilt, entscheidet [refresh]: beide werden gleichzeitig gefragt (/System/Info/Public), die lokale
 * gewinnt, wenn sie antwortet – und nur, wenn dort wirklich derselbe Server läuft (Server-Id), nicht irgendein Gerät
 * mit derselben Adresse in einem fremden WLAN. Neu geprüft wird bei jedem Netzwechsel, wenn eine Anfrage scheitert,
 * offline alle paar Sekunden und über Tailscale regelmäßig (vielleicht ist man wieder zu Hause).
 */
object RsConnection {
    const val PROXY_PORT = 48096
    const val PROXY_URL = "http://127.0.0.1:$PROXY_PORT"

    enum class Kind { LOCAL, TAILSCALE }

    sealed class State {
        /** Nicht eingerichtet / ausgeschaltet */
        object Off : State()

        object Probing : State()
        data class Online(val base: String, val kind: Kind, val latencyMs: Long) : State()
        object Offline : State()
    }

    private const val PREFS = "romeserver_connection"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_LOCAL = "local"
    private const val KEY_TAILSCALE = "tailscale"
    private const val KEY_SERVER_ID = "server_id"
    private const val KEY_SEED = "storage_seed"
    private const val KEY_API_LOCAL = "api_local"
    private const val KEY_API_TAILSCALE = "api_tailscale"

    /** Romeserver-Vermittler (rs-api: Anfragen über Seerr, Downloads) – Standard: derselbe Rechner, dieser Port */
    const val API_PORT = 8099
    const val API_PREFIX = "/__rsapi"

    private const val LOCAL_TIMEOUT_MS = 1_800L
    private const val TAILSCALE_TIMEOUT_MS = 3_000L // (war 5 s: so lange stand die App bei ausgeschaltetem Server, bis „offline“ kam)
    private const val NETWORK_DEBOUNCE_MS = 450L
    private const val OFFLINE_RETRY_MS = 4_000L
    private const val OFFLINE_RETRY_MAX_MS = 15_000L
    private const val TAILSCALE_RECHECK_MS = 30_000L
    private const val MIN_PROBE_GAP_MS = 1_500L
    private const val LOCAL_AFTER_TAILSCALE_MS = 250L
    private const val PICK_POLL_MS = 20L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val probeLock = Mutex()
    private lateinit var prefs: SharedPreferences

    private val _state = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> get() = _state

    /** Wird bei jedem Wechsel des Weges aufgerufen (Vermittler: offene Verbindungen schließen) */
    @Volatile var onUpstreamChanged: ((String?) -> Unit)? = null

    /** MainActivity: Server wechseln (z. B. beim Ein- und Ausschalten) */
    @Volatile var switchServerHook: ((String) -> Unit)? = null

    // Prüfen immer über eine frische Verbindung: eine alte aus dem Vorrat (z. B. noch aus dem WLAN) wäre nach einem
    // Netzwechsel tot und ließe einen erreichbaren Server wie offline aussehen
    private val probeClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .retryOnConnectionFailure(false)
            .followRedirects(true)
            .build()
    }

    private var lastProbeAt = 0L
    private const val FOREGROUND_RECHECK_MS = 20_000L
    private var loopJob: Job? = null
    private var debounceJob: Job? = null
    private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val app = context.applicationContext
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        registerNetworkCallback(app)
        if (enabled) {
            RsProxy.start()
            refreshAsync("Start")
            startLoop()
        }
    }

    /** Für den Test des Vermittlers (ohne Android): Einstellungen von außen, keine Netz-Beobachtung */
    internal fun initForTest(testPrefs: SharedPreferences) {
        prefs = testPrefs
        initialized = true
    }

    // ---- Einstellungen ----
    // Automatisch wechseln ist immer an, sobald mindestens ein Weg eingetragen ist (kein Schalter mehr)
    val enabled: Boolean get() = initialized && addresses().isNotEmpty()
    val localAddress: String? get() = prefs.getString(KEY_LOCAL, null)?.takeIf { it.isNotBlank() }
    val tailscaleAddress: String? get() = prefs.getString(KEY_TAILSCALE, null)?.takeIf { it.isNotBlank() }

    /** Eigene Adressen des Vermittlers (leer = automatisch: derselbe Rechner wie Jellyfin, Port [API_PORT]) */
    val apiLocalAddress: String? get() = prefs.getString(KEY_API_LOCAL, null)?.takeIf { it.isNotBlank() }
    val apiTailscaleAddress: String? get() = prefs.getString(KEY_API_TAILSCALE, null)?.takeIf { it.isNotBlank() }

    fun saveApi(local: String?, tailscale: String?) {
        prefs.edit().putString(KEY_API_LOCAL, normalize(local)).putString(KEY_API_TAILSCALE, normalize(tailscale)).apply()
    }

    /** Vermittler zu einer Jellyfin-Adresse: eingetragen, sonst gleicher Rechner (gleiches Schema), Port [API_PORT] */
    fun apiFor(base: String, kind: Kind): String? {
        val own = if (kind == Kind.LOCAL) apiLocalAddress else apiTailscaleAddress
        return own ?: autoApi(base)
    }

    private fun autoApi(base: String): String? {
        val url = base.toHttpUrlOrNull() ?: return null
        val host = if (url.host.contains(':')) "[${url.host}]" else url.host
        return "${url.scheme}://$host:$API_PORT"
    }

    /** Vermittler auf dem gerade gültigen Weg (null: offline/aus) */
    fun apiUpstream(timeoutMs: Long): String? {
        val base = awaitUpstream(timeoutMs) ?: return null
        val s = _state.value as? State.Online ?: return null
        return if (s.base == base) apiFor(base, s.kind) else null
    }

    fun isProxy(hostname: String?): Boolean = hostname?.trimEnd('/')?.equals(PROXY_URL, ignoreCase = true) == true

    private fun addresses(): List<Pair<String, Kind>> = buildList {
        localAddress?.let { add(it to Kind.LOCAL) }
        tailscaleAddress?.let { add(it to Kind.TAILSCALE) }
    }

    /** Adresse vereinheitlichen: Schema ergänzen, Schrägstrich am Ende weg. "" → null */
    fun normalize(raw: String?): String? {
        var s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null
        if (!s.contains("://")) s = "http://$s"
        s = s.trimEnd('/')
        return s.takeIf { it.toHttpUrlOrNull() != null }
    }

    fun save(local: String?, tailscale: String?, enable: Boolean) {
        val l = normalize(local)
        val t = normalize(tailscale)
        val changed = l != localAddress || t != tailscaleAddress
        prefs.edit()
            .putString(KEY_LOCAL, l)
            .putString(KEY_TAILSCALE, t)
            .putBoolean(KEY_ENABLED, enable)
            .apply {
                if (changed) remove(KEY_SERVER_ID) // neue Adressen → Server-Id neu lernen
            }
            .apply()
        if (enabled) {
            RsProxy.start()
            startLoop()
            refreshAsync("Einstellungen")
        } else {
            _state.value = State.Off
        }
    }

    // ---- Neue Serveradresse: Wege selbst einrichten ----
    // Auf der Seite „Mit Server verbinden“ wird eine Adresse eingegeben. Liegt sie im Heimnetz, ist sie der Weg „zu Hause“;
    // sonst (Tailscale, eigene Internet-Adresse) der Weg „unterwegs“. Den Heimweg nennt der Server selbst
    // (System/Info/Public → LocalAddress; Docker-interne 172er-Adressen zählen nicht). Danach läuft alles über den Vermittler
    // der App – zu Hause direkt, unterwegs über den anderen Weg, ohne Einstellung.
    private val LAN_HOST = Regex("^(10\\.|192\\.168\\.|172\\.(1[6-9]|2\\d|3[01])\\.|169\\.254\\.)|\\.local$|^localhost$", RegexOption.IGNORE_CASE)
    private val DOCKER_HOST = Regex("^172\\.(1[7-9]|2\\d|3[01])\\.")

    fun isLanHost(host: String): Boolean = LAN_HOST.containsMatchIn(host)

    /** Rückgabe: Adresse für die WebView – der Vermittler, sobald ein Weg steht, sonst [hostname] unverändert. Netz: nicht im Hauptthread. */
    fun autoSetup(hostname: String): String {
        if (!initialized || isProxy(hostname)) return hostname
        val h = normalize(hostname) ?: return hostname
        val url = h.toHttpUrlOrNull() ?: return hostname
        var local: String? = null
        var remote: String? = null
        if (isLanHost(url.host)) local = h else remote = h
        if (local == null) local = serverLocalAddress(h)
        return try {
            save(local, remote, true)
            if (enabled) PROXY_URL else hostname
        } catch (e: RuntimeException) {
            Timber.e(e, "Romeserver: Wege einrichten")
            hostname
        }
    }

    private fun serverLocalAddress(base: String): String? = try {
        val client = probeClient.newBuilder().callTimeout(TAILSCALE_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
        val request = Request.Builder().url("$base/System/Info/Public").header("Accept", "application/json").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val la = normalize(JSONObject(response.body?.string().orEmpty()).optString("LocalAddress"))
            val host = la?.toHttpUrlOrNull()?.host
            la?.takeIf { host != null && isLanHost(host) && !DOCKER_HOST.containsMatchIn(host) }
        }
    } catch (e: Exception) {
        Timber.d("Romeserver: Heimadresse nicht ermittelt (%s)", e.javaClass.simpleName)
        null
    }

    fun setEnabled(enable: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, enable).apply()
        if (enabled) {
            RsProxy.start()
            startLoop()
            refreshAsync("Eingeschaltet")
        } else {
            _state.value = State.Off
        }
    }

    // ---- Anmeldung mitnehmen (Speicher der Webseite beim Wechsel der Adresse) ----
    fun putStorageSeed(json: String?) {
        prefs.edit().putString(KEY_SEED, json).apply()
    }

    /** Einmalig: gemerkter Speicher für die neue Adresse (danach gelöscht) */
    fun takeStorageSeed(): String? {
        val s = prefs.getString(KEY_SEED, null) ?: return null
        prefs.edit().remove(KEY_SEED).apply()
        return s
    }

    fun peekStorageSeed(): Boolean = initialized && prefs.contains(KEY_SEED)

    // ---- Weg bestimmen ----
    /** Aktuelle Zieladresse oder null (offline/aus). Wartet kurz, wenn gerade geprüft wird. */
    fun awaitUpstream(timeoutMs: Long): String? {
        when (val s = _state.value) {
            is State.Online -> return s.base
            State.Off -> return null
            else -> Unit
        }
        if (_state.value is State.Offline && SystemClock.elapsedRealtime() - lastProbeAt > MIN_PROBE_GAP_MS) refreshAsync("Anfrage")
        return runBlocking {
            withTimeoutOrNull(timeoutMs) {
                state.first { it !is State.Probing && !(it is State.Offline && probeLock.isLocked) }
            } as? State.Online
        }?.base
    }

    /** Eine Anfrage über [base] ist gescheitert → sofort neu prüfen */
    fun reportFailure(base: String) {
        val s = _state.value
        if (s is State.Online && s.base == base) {
            Timber.i("Romeserver: Weg %s gescheitert – neu prüfen", base)
            _state.value = State.Probing
            refreshAsync("Fehler")
        }
    }

    /**
     * App kommt wieder in den Vordergrund: nach einer Pause sofort neu prüfen (das Handy kann inzwischen im anderen Netz sein,
     * die Netz-Rückmeldung von Android kommt nach dem Schlafen nicht immer). Die Webseite wartet darauf, bevor sie neu aufbaut.
     */
    fun onForeground() {
        if (!enabled) return
        if (SystemClock.elapsedRealtime() - lastProbeAt > FOREGROUND_RECHECK_MS) refreshAsync("Vordergrund")
    }

    fun refreshAsync(reason: String) {
        if (!enabled) return
        scope.launch { refresh(reason) }
    }

    private suspend fun refresh(reason: String) {
        if (!enabled) return
        if (probeLock.isLocked) return // läuft schon
        probeLock.withLock {
            lastProbeAt = SystemClock.elapsedRealtime()
            val before = _state.value
            if (before !is State.Online) _state.value = State.Probing
            val knownId = prefs.getString(KEY_SERVER_ID, null)
            val local = localAddress
            val tailscale = tailscaleAddress
            // beide gleichzeitig; die lokale gewinnt, wenn sie (rechtzeitig) antwortet
            val localJob = local?.let { scope.async { probe(it, LOCAL_TIMEOUT_MS) } }
            val tsJob = tailscale?.let { scope.async { probe(it, TAILSCALE_TIMEOUT_MS) } }
            // auf die lokale warten – hat Tailscale aber schon geantwortet, nur noch kurz (unterwegs läuft die lokale
            // Anfrage sonst bis zur Zeitgrenze ins Leere und der Start würde spürbar langsamer)
            var localResult: ProbeResult? = null
            if (localJob != null) {
                val deadline = SystemClock.elapsedRealtime() + LOCAL_TIMEOUT_MS + 200
                while (true) {
                    if (localJob.isCompleted) {
                        localResult = localJob.await()
                        break
                    }
                    if (tsJob != null && tsJob.isCompleted && tsJob.await() != null) {
                        localResult = withTimeoutOrNull(LOCAL_AFTER_TAILSCALE_MS) { localJob.await() }
                        break
                    }
                    if (SystemClock.elapsedRealtime() > deadline) break
                    delay(PICK_POLL_MS)
                }
            }
            if (localResult == null) localJob?.cancel()
            val next: State = if (local != null && localResult != null && (knownId == null || localResult.id == knownId)) {
                tsJob?.cancel()
                learnId(localResult.id)
                State.Online(local, Kind.LOCAL, localResult.ms)
            } else {
                val tsResult = tsJob?.await()
                if (tsResult != null && tailscale != null && (knownId == null || tsResult.id == knownId)) {
                    learnId(tsResult.id)
                    State.Online(tailscale, Kind.TAILSCALE, tsResult.ms)
                } else {
                    State.Offline
                }
            }
            Timber.i("Romeserver: Verbindung (%s): %s → %s", reason, before, next)
            val oldBase = (before as? State.Online)?.base
            val newBase = (next as? State.Online)?.base
            _state.value = next
            if (oldBase != newBase) onUpstreamChanged?.invoke(newBase)
        }
    }

    private fun learnId(id: String) {
        if (prefs.getString(KEY_SERVER_ID, null) == null && id.isNotEmpty()) prefs.edit().putString(KEY_SERVER_ID, id).apply()
    }

    class ProbeResult(val id: String, val ms: Long, val name: String)

    /** Ist unter [base] ein Jellyfin-Server erreichbar? */
    fun probe(base: String, timeoutMs: Long): ProbeResult? {
        val t0 = SystemClock.elapsedRealtime()
        return try {
            val client = probeClient.newBuilder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs + 500, TimeUnit.MILLISECONDS)
                .build()
            val request = Request.Builder().url("$base/System/Info/Public").header("Accept", "application/json").header("Connection", "close").build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val json = JSONObject(response.body?.string().orEmpty())
                val id = json.optString("Id")
                if (id.isEmpty()) return null
                ProbeResult(id, SystemClock.elapsedRealtime() - t0, json.optString("ServerName"))
            }
        } catch (e: Exception) {
            Timber.d("Romeserver: %s nicht erreichbar (%s)", base, e.javaClass.simpleName)
            null
        }
    }

    /** Antwortet unter [base] der Romeserver-Vermittler (/ping)? Rückgabe: Antwortzeit oder null */
    fun probeApi(base: String, timeoutMs: Long): Long? {
        val t0 = SystemClock.elapsedRealtime()
        return try {
            val client = probeClient.newBuilder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs + 500, TimeUnit.MILLISECONDS)
                .build()
            val request = Request.Builder().url("$base/ping").header("Accept", "application/json").header("Connection", "close").build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                if (!JSONObject(response.body?.string().orEmpty()).optBoolean("ok")) return null
                SystemClock.elapsedRealtime() - t0
            }
        } catch (e: Exception) {
            Timber.d("Romeserver: Vermittler %s nicht erreichbar (%s)", base, e.javaClass.simpleName)
            null
        }
    }

    /** Für die Einstellungen: beide Adressen prüfen (ohne den aktuellen Weg zu ändern) */
    fun testAsync(
        local: String?,
        tailscale: String?,
        apiLocal: String? = null,
        apiTailscale: String? = null,
        withApi: Boolean = false,
        callback: (JSONObject) -> Unit,
    ) {
        scope.launch {
            val l = normalize(local)
            val t = normalize(tailscale)
            val lr = l?.let { scope.async { probe(it, LOCAL_TIMEOUT_MS + 1000) } }
            val tr = t?.let { scope.async { probe(it, TAILSCALE_TIMEOUT_MS) } }
            // Vermittler: eingetragen oder automatisch (gleicher Rechner, Port 8099)
            val al = if (withApi) normalize(apiLocal) ?: l?.let(::autoApi) else null
            val at = if (withApi) normalize(apiTailscale) ?: t?.let(::autoApi) else null
            val alr = al?.let { scope.async { probeApi(it, LOCAL_TIMEOUT_MS + 1000) } }
            val atr = at?.let { scope.async { probeApi(it, TAILSCALE_TIMEOUT_MS) } }
            val out = JSONObject()
            fun putResult(key: String, addr: String?, r: ProbeResult?) {
                out.put(
                    key,
                    JSONObject().apply {
                        put("address", addr ?: "")
                        put("ok", r != null)
                        if (r != null) {
                            put("ms", r.ms)
                            put("id", r.id)
                            put("name", r.name)
                        }
                    },
                )
            }
            putResult("local", l, lr?.await())
            putResult("tailscale", t, tr?.await())
            if (withApi) {
                fun putApi(key: String, addr: String?, ms: Long?) {
                    out.put(
                        key,
                        JSONObject().apply {
                            put("address", addr ?: "")
                            put("ok", ms != null)
                            if (ms != null) put("ms", ms)
                        },
                    )
                }
                putApi("apiLocal", al, alr?.await())
                putApi("apiTailscale", at, atr?.await())
            }
            callback(out)
        }
    }

    // ---- Netzwechsel und regelmäßige Prüfung ----
    private fun registerNetworkCallback(context: Context) {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = onNetworkChanged("Netz da")
            override fun onLost(network: Network) = onNetworkChanged("Netz weg")
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val sig = transportSignature(caps)
                if (sig != lastTransport) {
                    lastTransport = sig
                    onNetworkChanged("Netz geändert ($sig)")
                }
            }
        }
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                cm.registerDefaultNetworkCallback(callback)
            } else {
                cm.registerNetworkCallback(NetworkRequest.Builder().build(), callback)
            }
        } catch (e: RuntimeException) {
            Timber.e(e, "Romeserver: Netzwerk-Beobachtung nicht möglich")
        }
    }

    @Volatile private var lastTransport = ""

    private fun transportSignature(caps: NetworkCapabilities): String = buildString {
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) append("wlan ")
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) append("mobil ")
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) append("lan ")
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) append("vpn ")
    }.trim()

    private fun onNetworkChanged(reason: String) {
        if (!enabled) return
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(NETWORK_DEBOUNCE_MS)
            refresh(reason)
        }
    }

    private fun startLoop() {
        if (loopJob?.isActive == true) return
        loopJob = scope.launch {
            var offlineWait = OFFLINE_RETRY_MS
            while (true) {
                when (val s = _state.value) {
                    State.Offline -> {
                        delay(offlineWait)
                        offlineWait = (offlineWait * 3 / 2).coerceAtMost(OFFLINE_RETRY_MAX_MS)
                        if (_state.value == State.Offline) refresh("Offline, erneut")
                    }
                    is State.Online -> {
                        offlineWait = OFFLINE_RETRY_MS
                        delay(TAILSCALE_RECHECK_MS)
                        // über Tailscale: vielleicht wieder zu Hause? (die lokale Adresse kurz fragen)
                        if (s.kind == Kind.TAILSCALE && RsProxy.recentlyUsed() && _state.value == s) refresh("Zu Hause?")
                    }
                    State.Off -> return@launch
                    State.Probing -> delay(500)
                }
            }
        }
    }
}

package org.jellyfin.mobile.romeserver.net

import android.os.SystemClock
import okhttp3.ConnectionPool
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import timber.log.Timber
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Romeserver: kleiner Vermittler in der App (nur auf diesem Gerät erreichbar, 127.0.0.1:48096).
 *
 * Die Webseite, der Player und Downloads sprechen immer mit dieser festen Adresse; der Vermittler reicht jede Anfrage
 * an den Weg weiter, den [RsConnection] gerade für den besten hält (Heimnetz oder Tailscale) – samt Inhalt, Teilbereichen
 * (Spulen in Videos), Weiterleitungen und WebSocket (Live-Ereignisse, SyncPlay). Scheitert ein Weg mitten in einer Anfrage,
 * wird neu geprüft und – wenn möglich – auf dem neuen Weg wiederholt. Ist gar kein Weg da, zeigt er eine ruhige
 * Offline-Seite, die sich von selbst neu lädt, sobald der Server wieder erreichbar ist.
 */
object RsProxy {
    private const val MAX_HEADER_BYTES = 64 * 1024
    private const val MAX_REPLAY_BODY = 8L * 1024 * 1024 // größere Uploads werden durchgereicht (ohne Wiederholung)
    private const val CLIENT_IDLE_TIMEOUT_MS = 120_000
    private const val UPSTREAM_WAIT_MS = 7_000L
    private const val COPY_BUFFER = 64 * 1024
    private const val RECENT_USE_MS = 5 * 60_000L

    private val hopByHop = setOf(
        "connection", "keep-alive", "proxy-authenticate", "proxy-authorization", "proxy-connection",
        "te", "trailer", "transfer-encoding", "upgrade", "host", "content-length",
    )

    @Volatile private var server: ServerSocket? = null
    @Volatile private var lastUse = 0L
    private val tunnels: MutableSet<Socket> = Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())

    private val threads = Executors.newCachedThreadPool(object : ThreadFactory {
        private val n = AtomicInteger()
        override fun newThread(r: Runnable) = Thread(r, "rs-proxy-${n.incrementAndGet()}").apply { isDaemon = true }
    })

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(8, 2, TimeUnit.MINUTES))
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .connectTimeout(4, TimeUnit.SECONDS) // (war 6 s – Server weg: schneller neu prüfen und offline zeigen)
            .readTimeout(2, TimeUnit.MINUTES)
            .writeTimeout(2, TimeUnit.MINUTES)
            .build()
    }

    fun recentlyUsed(): Boolean = SystemClock.elapsedRealtime() - lastUse < RECENT_USE_MS

    @Synchronized
    fun start() {
        if (server != null) return
        try {
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), RsConnection.PROXY_PORT), 64)
            server = socket
            RsConnection.onUpstreamChanged = { onUpstreamChanged() }
            threads.execute { acceptLoop(socket) }
            Timber.i("Romeserver: Vermittler läuft auf %s", RsConnection.PROXY_URL)
        } catch (e: IOException) {
            Timber.e(e, "Romeserver: Vermittler konnte nicht starten")
        }
    }

    private fun onUpstreamChanged() {
        // offene WebSockets schließen – die Webseite verbindet sich von selbst neu (dann über den neuen Weg)
        tunnels.toList().forEach { runCatching { it.close() } }
        tunnels.clear()
        client.connectionPool.evictAll()
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            try {
                val s = socket.accept()
                threads.execute { handleClient(s) }
            } catch (e: IOException) {
                if (!socket.isClosed) Timber.e(e, "Romeserver: accept")
            }
        }
    }

    // ------------------------------------------------------------------------------------------------
    private class Req(
        val method: String,
        val target: String,
        val headers: List<Pair<String, String>>,
    ) {
        fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, true) }?.second
        val wantsClose get() = header("Connection")?.contains("close", true) == true
        val isUpgrade get() = header("Upgrade")?.equals("websocket", true) == true
        val acceptsHtml get() = header("Accept")?.contains("text/html", true) == true
    }

    private fun handleClient(socket: Socket) {
        socket.tcpNoDelay = true
        socket.soTimeout = CLIENT_IDLE_TIMEOUT_MS
        try {
            val input = BufferedInputStream(socket.getInputStream(), 32 * 1024)
            val output = BufferedOutputStream(socket.getOutputStream(), COPY_BUFFER)
            while (true) {
                val req = readRequest(input) ?: break
                lastUse = SystemClock.elapsedRealtime()
                if (req.isUpgrade) {
                    tunnelWebSocket(req, input, output, socket)
                    return
                }
                val keepAlive = serve(req, input, output)
                output.flush()
                if (!keepAlive) break
            }
        } catch (e: SocketException) {
            // Gegenseite hat geschlossen – normal
        } catch (e: IOException) {
            Timber.d("Romeserver: Verbindung beendet (%s)", e.javaClass.simpleName)
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun readLine(input: InputStream, budget: IntArray): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (--budget[0] < 0) throw IOException("Kopfzeilen zu groß")
            if (c == '\n'.code) {
                if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') sb.setLength(sb.length - 1)
                return sb.toString()
            }
            sb.append(c.toChar())
        }
    }

    private fun readRequest(input: InputStream): Req? {
        val budget = intArrayOf(MAX_HEADER_BYTES)
        var line = readLine(input, budget) ?: return null
        while (line.isEmpty()) line = readLine(input, budget) ?: return null // Leerzeilen zwischen Anfragen
        val parts = line.split(' ')
        if (parts.size < 3) throw IOException("Ungültige Anfrage")
        val headers = ArrayList<Pair<String, String>>()
        while (true) {
            val h = readLine(input, budget) ?: throw IOException("Abgebrochen")
            if (h.isEmpty()) break
            val i = h.indexOf(':')
            if (i > 0) headers.add(h.substring(0, i).trim() to h.substring(i + 1).trim())
        }
        return Req(parts[0].uppercase(Locale.ROOT), parts[1], headers)
    }

    /** Inhalt der Anfrage: kleine (bis 8 MB) ganz lesen – dann kann bei einem Wegwechsel wiederholt werden */
    private sealed class Body {
        object None : Body()
        class Bytes(val data: ByteArray) : Body()
        class Stream(val length: Long, val input: InputStream) : Body()
    }

    private fun readBody(req: Req, input: InputStream): Body {
        val chunked = req.header("Transfer-Encoding")?.contains("chunked", true) == true
        if (chunked) return Body.Bytes(readChunked(input))
        val len = req.header("Content-Length")?.toLongOrNull() ?: return Body.None
        if (len <= 0) return if (req.method in setOf("POST", "PUT", "PATCH")) Body.Bytes(ByteArray(0)) else Body.None
        if (len > MAX_REPLAY_BODY) return Body.Stream(len, input)
        val buf = ByteArray(len.toInt())
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) throw IOException("Inhalt unvollständig")
            off += n
        }
        return Body.Bytes(buf)
    }

    private fun readChunked(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val budget = intArrayOf(MAX_HEADER_BYTES)
        while (true) {
            val sizeLine = readLine(input, budget) ?: throw IOException("Abgebrochen")
            val size = sizeLine.substringBefore(';').trim().toInt(16)
            if (size == 0) {
                while (readLine(input, budget)?.isNotEmpty() == true) Unit // Trailer
                return out.toByteArray()
            }
            val buf = ByteArray(size)
            var off = 0
            while (off < size) {
                val n = input.read(buf, off, size - off)
                if (n < 0) throw IOException("Abgebrochen")
                off += n
            }
            out.write(buf)
            readLine(input, budget)
            budget[0] = MAX_HEADER_BYTES
        }
    }

    // ------------------------------------------------------------------------------------------------
    /** Eine Anfrage beantworten. Rückgabe: Verbindung offen halten? */
    private fun serve(req: Req, input: InputStream, output: OutputStream): Boolean {
        val body = readBody(req, input)
        if (req.target.startsWith("/__romeserver/")) return serveInternal(req, output)
        if (isApiTarget(req.target)) return serveApi(req, body, output)
        if (req.method == "GET" || req.method == "HEAD") EXTRAS_RX.find(req.target)?.let { m -> return serveExtras(req, m.groupValues[1].lowercase(Locale.ROOT), output) }
        if (req.method == "GET" && imageDir != null && body == Body.None && IMG_RX.containsMatchIn(req.target)) serveImage(req, output)?.let { return it }

        var attempt = 0
        while (true) {
            val base = RsConnection.awaitUpstream(UPSTREAM_WAIT_MS)
            if (base == null) {
                if (body is Body.Stream) drain(body)
                return serveOffline(req, output)
            }
            val response = try {
                client.newCall(buildUpstream(req, base, body)).execute()
            } catch (e: IOException) {
                Timber.i("Romeserver: %s %s über %s gescheitert (%s)", req.method, req.target.take(80), base, e.javaClass.simpleName)
                RsConnection.reportFailure(base)
                if (attempt++ == 0 && body !is Body.Stream) continue // einmal auf dem (neuen) Weg wiederholen
                // Seitenaufruf (Neuladen, Start): lieber die Offline-Seite als ein Fehler – sonst springt die App zur Serverauswahl
                if (req.method == "GET" && req.acceptsHtml) return serveOffline(req, output)
                writeSimple(output, 502, "Bad Gateway", "text/plain; charset=utf-8", "Server nicht erreichbar".toByteArray())
                return !req.wantsClose
            }
            return response.use { writeResponse(req, response, base, output) }
        }
    }

    // ---- Romeserver-Vermittler (rs-api: Anfragen über Seerr, Downloads) ----
    // Die Webseite fragt ihn unter /__rsapi/… an; weitergereicht wird an den Vermittler, der zum gerade gültigen Weg gehört
    // (zu Hause seine lokale, unterwegs seine Tailscale-Adresse). Fehler hier ändern NICHT den Weg für Jellyfin.
    private val apiClient: OkHttpClient by lazy { client.newBuilder().connectTimeout(4, TimeUnit.SECONDS).build() }

    private fun isApiTarget(target: String): Boolean {
        val p = RsConnection.API_PREFIX
        return target == p || target.startsWith("$p/") || target.startsWith("$p?")
    }

    private fun serveApi(req: Req, body: Body, output: OutputStream): Boolean {
        val api = RsConnection.apiUpstream(UPSTREAM_WAIT_MS)
        if (api == null) {
            if (body is Body.Stream) drain(body)
            writeSimple(output, 503, "Service Unavailable", "application/json; charset=utf-8", "{\"offline\":true}".toByteArray(), "Retry-After: 3\r\n")
            return !req.wantsClose
        }
        val path = req.target.removePrefix(RsConnection.API_PREFIX).let { if (it.startsWith("/")) it else "/$it" }
        val response = try {
            apiClient.newCall(buildUpstream(Req(req.method, path, req.headers), api, body)).execute()
        } catch (e: IOException) {
            Timber.i("Romeserver: Vermittler %s %s über %s gescheitert (%s)", req.method, path.take(80), api, e.javaClass.simpleName)
            writeSimple(output, 502, "Bad Gateway", "application/json; charset=utf-8", "{\"fehler\":\"Vermittler nicht erreichbar\"}".toByteArray())
            return !req.wantsClose
        }
        return response.use { writeResponse(req, response, api, output, RsConnection.PROXY_URL + RsConnection.API_PREFIX) }
    }

    private fun drain(body: Body.Stream) {
        var left = body.length
        val buf = ByteArray(COPY_BUFFER)
        while (left > 0) {
            val n = body.input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) break
            left -= n
        }
    }

    private fun buildUpstream(req: Req, base: String, body: Body): Request {
        val url = (base + req.target).toHttpUrlOrNull() ?: throw IOException("Ungültige Adresse")
        val headers = Headers.Builder()
        for ((k, v) in req.headers) {
            if (k.lowercase(Locale.ROOT) in hopByHop) continue
            // Herkunft/Verweis auf die Zieladresse umschreiben (manche Server prüfen sie)
            val value = if (k.equals("Origin", true) || k.equals("Referer", true)) v.replace(RsConnection.PROXY_URL, base) else v
            headers.addUnsafeNonAscii(k, value)
        }
        val requestBody: RequestBody? = when (body) {
            Body.None -> if (req.method in setOf("POST", "PUT", "PATCH")) ByteArray(0).toRequestBody(null) else null
            is Body.Bytes -> body.data.toRequestBody(null)
            is Body.Stream -> object : RequestBody() {
                override fun contentType() = null
                override fun contentLength() = body.length
                override fun writeTo(sink: BufferedSink) {
                    var left = body.length
                    val buf = ByteArray(COPY_BUFFER)
                    while (left > 0) {
                        val n = body.input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n < 0) throw IOException("Upload abgebrochen")
                        sink.write(buf, 0, n)
                        left -= n
                    }
                }
                override fun isOneShot() = true
            }
        }
        return Request.Builder().url(url).headers(headers.build()).method(req.method, requestBody).build()
    }

    private fun writeResponse(
        req: Req,
        response: Response,
        base: String,
        output: OutputStream,
        publicBase: String = RsConnection.PROXY_URL,
    ): Boolean {
        val noBody = req.method == "HEAD" || response.code == 204 || response.code == 304 || response.code in 100..199
        val respBody = response.body
        val length = if (noBody) 0L else respBody?.contentLength() ?: -1L
        val head = StringBuilder()
        head.append("HTTP/1.1 ").append(response.code).append(' ').append(response.message.ifEmpty { "OK" }).append("\r\n")
        for ((k, v) in response.headers) {
            val lk = k.lowercase(Locale.ROOT)
            if (lk in hopByHop) continue
            val value = if (lk == "location" || lk == "content-location") v.replace(base, publicBase) else v
            head.append(k).append(": ").append(value).append("\r\n")
        }
        val keepAlive = !req.wantsClose
        when {
            noBody -> if (req.method == "HEAD") response.header("Content-Length")?.let { head.append("Content-Length: ").append(it).append("\r\n") }
            length >= 0 -> head.append("Content-Length: ").append(length).append("\r\n")
            else -> head.append("Transfer-Encoding: chunked\r\n")
        }
        head.append(if (keepAlive) "Connection: keep-alive\r\n" else "Connection: close\r\n")
        head.append("\r\n")
        output.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        if (noBody || respBody == null) {
            output.flush()
            return keepAlive
        }
        val source = respBody.byteStream()
        val buf = ByteArray(COPY_BUFFER)
        if (length >= 0) {
            var left = length
            while (left > 0) {
                val n = readUpstream(base) { source.read(buf, 0, minOf(buf.size.toLong(), left).toInt()) }
                if (n < 0) throw IOException("Antwort unvollständig")
                output.write(buf, 0, n)
                left -= n
                if (source.available() == 0) output.flush() // Video: Daten sofort weitergeben
            }
        } else {
            while (true) {
                val n = readUpstream(base) { source.read(buf) }
                if (n < 0) break
                if (n == 0) continue
                output.write(Integer.toHexString(n).toByteArray(Charsets.ISO_8859_1))
                output.write(CRLF)
                output.write(buf, 0, n)
                output.write(CRLF)
                if (source.available() == 0) output.flush()
            }
            output.write("0\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
        }
        output.flush()
        return keepAlive
    }

    private val CRLF = "\r\n".toByteArray(Charsets.ISO_8859_1)

    /** Lesen vom Server – reißt der Weg mitten in der Antwort ab (z. B. WLAN weg), sofort neu prüfen */
    private inline fun readUpstream(base: String, read: () -> Int): Int = try {
        read()
    } catch (e: IOException) {
        RsConnection.reportFailure(base)
        throw e
    }

    private fun writeSimple(output: OutputStream, code: Int, message: String, type: String, body: ByteArray, extra: String = "") {
        val head = "HTTP/1.1 $code $message\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\n$extra\r\n"
        output.write(head.toByteArray(Charsets.ISO_8859_1))
        output.write(body)
        output.flush()
    }

    // ---- Romeserver-Erweiterung: Kopie in der App ----
    // Das Romeserver-Plugin liefert die Erweiterung unter /Romeserver/extras.js?v=<Fingerabdruck>. Die App behält die zuletzt
    // geladene Fassung selbst (übersteht auch ein Leeren des WebView-Zwischenspeichers) und gibt sie sofort heraus, ohne den
    // Server zu fragen – der Fingerabdruck in der Adresse garantiert, dass es genau diese Fassung ist (wird beim Speichern
    // nachgerechnet). Neue Fassung → neue Adresse → einmal vom Server, dann wieder aus der App.
    private val EXTRAS_RX = Regex("^/(?:[^?#]*/)?Romeserver/extras\\.js\\?(?:[^#]*&)?v=([0-9a-fA-F]{16})(?:[&#]|$)")
    private const val EXTRAS_MAX = 16 * 1024 * 1024

    /** Ablage für die Kopie (RsConnection.init setzt sie) */
    @Volatile var storageDir: File? = null

    private fun serveExtras(req: Req, v: String, output: OutputStream): Boolean {
        val file = storageDir?.let { File(it, "extras-$v.js") }
        if (file != null && file.isFile) {
            val bytes = try {
                file.readBytes()
            } catch (e: IOException) {
                null
            }
            if (bytes != null) return writeExtras(req, v, bytes, output)
        }
        val base = RsConnection.awaitUpstream(UPSTREAM_WAIT_MS) ?: return serveOffline(req, output)
        return try {
            client.newCall(Request.Builder().url(base + req.target).build()).execute().use { response ->
                val bytes = if (response.code == 200) response.body?.bytes() else null
                if (bytes == null || bytes.size > EXTRAS_MAX) {
                    writeSimple(output, response.code.takeIf { it != 200 } ?: 502, "Fehler", "text/plain; charset=utf-8", ByteArray(0))
                    return@use !req.wantsClose
                }
                if (sha256Hex(bytes).startsWith(v)) keepExtras(v, bytes, file)
                writeExtras(req, v, bytes, output)
            }
        } catch (e: IOException) {
            RsConnection.reportFailure(base)
            writeSimple(output, 502, "Bad Gateway", "text/plain; charset=utf-8", "Server nicht erreichbar".toByteArray())
            !req.wantsClose
        }
    }

    private fun keepExtras(v: String, bytes: ByteArray, file: File?) {
        val dir = storageDir ?: return
        try {
            dir.mkdirs()
            val tmp = File(dir, "extras-$v.tmp")
            tmp.writeBytes(bytes)
            val target = file ?: File(dir, "extras-$v.js")
            if (!tmp.renameTo(target)) tmp.delete()
            dir.listFiles()?.forEach { f -> if (f.name.startsWith("extras-") && f.name != target.name) f.delete() }
        } catch (e: IOException) {
            Timber.i("Romeserver: Kopie der Erweiterung nicht gespeichert (%s)", e.javaClass.simpleName)
        }
    }

    private fun writeExtras(req: Req, v: String, bytes: ByteArray, output: OutputStream): Boolean {
        val keepAlive = !req.wantsClose
        val head = "HTTP/1.1 200 OK\r\nContent-Type: application/javascript; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n" +
            "Cache-Control: public, max-age=31536000, immutable\r\nETag: \"$v\"\r\n" +
            (if (keepAlive) "Connection: keep-alive\r\n" else "Connection: close\r\n") + "\r\n"
        output.write(head.toByteArray(Charsets.ISO_8859_1))
        if (req.method != "HEAD") output.write(bytes)
        output.flush()
        return keepAlive
    }

    // ---- Romeserver: Bilder dauerhaft in der App ----
    // Bilder mit Kennung (…/Items/<id>/Images/<Art>?…&tag=…) ändern sich nie – eine neue Fassung hat eine neue Kennung, also eine
    // neue Adresse. Der Zwischenspeicher der WebView ist klein (Poster, Hintergründe und Logos verdrängen sich nach kurzer Zeit
    // gegenseitig); deshalb behält die App sie selbst: einmal vom Server, danach sofort von hier – auch nach Tagen, nach einem
    // Neustart oder ohne Netz. Gehalten werden bis zu IMG_MAX_BYTES (300 MB) (die am längsten nicht gebrauchten fallen zuerst weg).
    private val IMG_RX = Regex("^/(?:[^?#]*/)?Items/[0-9a-fA-F-]{32,36}/Images/[A-Za-z]+(?:/\\d+)?(?:/[^?#]*)?\\?(?:[^#]*&)?tag=[^&#]+", RegexOption.IGNORE_CASE)
    private const val IMG_MAX_BYTES = 300L * 1024 * 1024
    private const val IMG_KEEP_BYTES = 225L * 1024 * 1024
    private const val IMG_MAX_ONE = 12 * 1024 * 1024
    private val IMG_TYPES = mapOf("jpg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp", "gif" to "image/gif", "svg" to "image/svg+xml", "avif" to "image/avif")
    private val imgStores = AtomicInteger()
    private val imgTrim = Executors.newSingleThreadExecutor { r -> Thread(r, "rs-img-trim").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

    /** Ablage für die Bilder (JellyfinApplication setzt sie; im Cache-Ordner – Android darf ihn bei Platzmangel leeren) */
    @Volatile var imageDir: File? = null

    /** null = nicht zuständig (normal weiterreichen); sonst: Verbindung offen halten? */
    private fun serveImage(req: Req, output: OutputStream): Boolean? {
        val dir = imageDir ?: return null
        val key = sha256Hex(req.target.toByteArray(Charsets.UTF_8)).take(40)
        IMG_TYPES.keys.forEach { ext ->
            val f = File(dir, "$key.$ext")
            if (f.isFile) {
                val bytes = try { f.readBytes() } catch (e: IOException) { null }
                if (bytes != null && bytes.isNotEmpty()) {
                    runCatching { f.setLastModified(System.currentTimeMillis()) }
                    return writeImage(req, IMG_TYPES.getValue(ext), bytes, output)
                }
            }
        }
        val base = RsConnection.awaitUpstream(UPSTREAM_WAIT_MS) ?: return null
        var wrote = false
        return try {
            client.newCall(buildUpstream(req, base, Body.None)).execute().use { response ->
                val type = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
                val ext = IMG_TYPES.entries.firstOrNull { it.value == type }?.key
                val len = response.body?.contentLength() ?: -1L
                if (response.code != 200 || type == null || ext == null || len > IMG_MAX_ONE) {
                    wrote = true
                    return@use writeResponse(req, response, base, output)
                }
                val bytes = response.body?.bytes() ?: ByteArray(0)       // (ganz gelesen, bevor etwas an die Webseite geht)
                if (bytes.isNotEmpty() && bytes.size <= IMG_MAX_ONE) keepImage(dir, "$key.$ext", bytes)
                wrote = true
                writeImage(req, type, bytes, output)
            }
        } catch (e: IOException) {
            Timber.i("Romeserver: Bild %s nicht geladen (%s)", req.target.take(80), e.javaClass.simpleName)
            RsConnection.reportFailure(base)
            if (wrote) throw e
            null // noch nichts geschrieben → normal weiter: neu prüfen, auf dem neuen Weg wiederholen
        }
    }

    private fun writeImage(req: Req, type: String, bytes: ByteArray, output: OutputStream): Boolean {
        val keepAlive = !req.wantsClose
        val head = "HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\n" +
            "Cache-Control: public, max-age=31536000, immutable\r\nAccess-Control-Allow-Origin: *\r\n" +
            (if (keepAlive) "Connection: keep-alive\r\n" else "Connection: close\r\n") + "\r\n"
        output.write(head.toByteArray(Charsets.ISO_8859_1))
        output.write(bytes)
        output.flush()
        return keepAlive
    }

    private fun keepImage(dir: File, name: String, bytes: ByteArray) {
        try {
            dir.mkdirs()
            val tmp = File(dir, "$name.${Thread.currentThread().id}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(File(dir, name))) tmp.delete()
        } catch (e: IOException) {
            Timber.i("Romeserver: Bild nicht gespeichert (%s)", e.javaClass.simpleName)
            return
        }
        if (imgStores.incrementAndGet() % 40 == 1) imgTrim.execute { trimImages(dir) }
    }

    private fun trimImages(dir: File) {
        val files = dir.listFiles() ?: return
        val now = System.currentTimeMillis()
        files.filter { it.name.endsWith(".tmp") && now - it.lastModified() > 60_000 }.forEach { it.delete() }
        var total = files.sumOf { it.length() }
        if (total <= IMG_MAX_BYTES) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= IMG_KEEP_BYTES) break
            val l = f.length()
            if (f.delete()) total -= l
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    // ---- intern: Zustand für die Offline-Seite ----
    private fun serveInternal(req: Req, output: OutputStream): Boolean {
        val json = RsBridge.statusJson().toString().toByteArray()
        writeSimple(output, 200, "OK", "application/json; charset=utf-8", json, "Access-Control-Allow-Origin: *\r\n")
        return !req.wantsClose
    }

    private fun serveOffline(req: Req, output: OutputStream): Boolean {
        if (req.method == "GET" && req.acceptsHtml) {
            writeSimple(output, 200, "OK", "text/html; charset=utf-8", RsOfflinePage.html().toByteArray())
        } else {
            writeSimple(
                output, 503, "Service Unavailable", "application/json; charset=utf-8",
                "{\"offline\":true}".toByteArray(), "Retry-After: 3\r\n",
            )
        }
        return !req.wantsClose
    }

    // ------------------------------------------------------------------------------------------------
    /** WebSocket: Handschlag an den Server weitergeben, danach Bytes in beide Richtungen durchreichen */
    private fun tunnelWebSocket(req: Req, input: InputStream, output: OutputStream, client: Socket) {
        val base = RsConnection.awaitUpstream(UPSTREAM_WAIT_MS)
        if (base == null) {
            writeSimple(output, 503, "Service Unavailable", "text/plain", ByteArray(0))
            return
        }
        val url = (base + req.target).toHttpUrlOrNull() ?: return
        val upstream: Socket = try {
            if (url.isHttps) {
                (SSLSocketFactory.getDefault().createSocket(url.host, url.port) as SSLSocket).apply {
                    startHandshake()
                    if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(url.host, session)) {
                        close()
                        throw IOException("Zertifikat passt nicht zu ${url.host}")
                    }
                }
            } else {
                Socket().apply { connect(InetSocketAddress(url.host, url.port), 6000) }
            }
        } catch (e: IOException) {
            RsConnection.reportFailure(base)
            writeSimple(output, 502, "Bad Gateway", "text/plain", ByteArray(0))
            return
        }
        tunnels.add(client)
        tunnels.add(upstream)
        try {
            upstream.tcpNoDelay = true
            client.soTimeout = 0
            val up = BufferedOutputStream(upstream.getOutputStream())
            val hostHeader = if (url.port == (if (url.isHttps) 443 else 80)) url.host else "${url.host}:${url.port}"
            val sb = StringBuilder("${req.method} ${url.encodedPath}${url.encodedQuery?.let { "?$it" } ?: ""} HTTP/1.1\r\n")
            sb.append("Host: ").append(hostHeader).append("\r\n")
            for ((k, v) in req.headers) {
                if (k.equals("Host", true)) continue
                val value = if (k.equals("Origin", true)) v.replace(RsConnection.PROXY_URL, base) else v
                sb.append(k).append(": ").append(value).append("\r\n")
            }
            sb.append("\r\n")
            up.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
            up.flush()
            val upIn = upstream.getInputStream()
            threads.execute { pipe(upIn, output, client, upstream) }
            pipe(input, up, client, upstream)
        } finally {
            tunnels.remove(client)
            tunnels.remove(upstream)
            runCatching { upstream.close() }
            runCatching { client.close() }
        }
    }

    private fun pipe(from: InputStream, to: OutputStream, a: Socket, b: Socket) {
        val buf = ByteArray(16 * 1024)
        try {
            while (true) {
                val n = from.read(buf)
                if (n < 0) break
                to.write(buf, 0, n)
                to.flush()
            }
        } catch (e: IOException) {
            // eine Seite zu
        } finally {
            runCatching { a.close() }
            runCatching { b.close() }
        }
    }
}

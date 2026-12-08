package org.jellyfin.mobile.romeserver.net

import android.content.SharedPreferences
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPOutputStream
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Test des Vermittlers ohne Android: zwei „Server“ (Heimnetz A, Tailscale B) auf dem Rechner,
 * Anfragen über 127.0.0.1:48096, Ausfall und Rückkehr, Offline, WebSocket.
 */
class MemPrefs : SharedPreferences {
    val m = ConcurrentHashMap<String, Any>()
    override fun getString(key: String, def: String?): String? = m[key] as? String ?: def
    override fun getBoolean(key: String, def: Boolean): Boolean = m[key] as? Boolean ?: def
    override fun contains(key: String) = m.containsKey(key)
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val ops = ArrayList<() -> Unit>()
        override fun putString(key: String, value: String?) = apply { ops.add { if (value == null) m.remove(key) else m[key] = value } }
        override fun putBoolean(key: String, value: Boolean) = apply { ops.add { m[key] = value } }
        override fun remove(key: String) = apply { ops.add { m.remove(key) } }
        override fun apply() { ops.forEach { it() } }
    }
}

val BIG = ByteArray(3 * 1024 * 1024) { (it * 31 % 251).toByte() }

fun upstream(port: Int, name: String, id: String = "srv1"): HttpServer {
    val s = HttpServer.create(InetSocketAddress("127.0.0.1", port), 32)
    s.createContext("/") { ex ->
        val path = ex.requestURI.path
        fun send(code: Int, body: ByteArray, type: String = "text/plain", chunked: Boolean = false) {
            ex.responseHeaders.add("Content-Type", type)
            ex.sendResponseHeaders(code, if (chunked) 0 else if (body.isEmpty()) -1 else body.size.toLong())
            if (body.isNotEmpty()) ex.responseBody.use { it.write(body) } else ex.close()
        }
        when (path) {
            "/System/Info/Public" -> send(200, """{"Id":"$id","ServerName":"$name"}""".toByteArray(), "application/json")
            "/hello" -> send(200, name.toByteArray())
            "/big" -> send(200, BIG, "application/octet-stream")
            "/chunk" -> {
                ex.responseHeaders.add("Content-Type", "text/plain")
                ex.sendResponseHeaders(200, 0)
                ex.responseBody.use { o -> repeat(50) { i -> o.write("teil$i;".toByteArray()); o.flush() } }
            }
            "/echo" -> send(200, ex.requestBody.readBytes())
            "/headers" -> send(200, ("host=" + ex.requestHeaders.getFirst("Host") + ";x=" + ex.requestHeaders.getFirst("X-Emby-Authorization")).toByteArray())
            "/redirect" -> { ex.responseHeaders.add("Location", "http://127.0.0.1:$port/hello"); ex.sendResponseHeaders(302, -1); ex.close() }
            "/gz" -> {
                val bo = ByteArrayOutputStream(); GZIPOutputStream(bo).use { it.write("gepackt-$name".toByteArray()) }
                ex.responseHeaders.add("Content-Encoding", "gzip"); send(200, bo.toByteArray())
            }
            "/range" -> {
                val r = ex.requestHeaders.getFirst("Range")
                if (r != null) {
                    val (a, b) = r.removePrefix("bytes=").split("-").map { it.toInt() }
                    ex.responseHeaders.add("Content-Range", "bytes $a-$b/${BIG.size}")
                    ex.responseHeaders.add("Accept-Ranges", "bytes")
                    ex.sendResponseHeaders(206, (b - a + 1).toLong())
                    ex.responseBody.use { it.write(BIG, a, b - a + 1) }
                } else send(200, BIG)
            }
            "/" -> send(200, "<html>web $name</html>".toByteArray(), "text/html")
            "/Items/0123456789abcdef0123456789abcdef/Images/Primary" -> { IMG_HITS.incrementAndGet(); send(200, ("bild-$name-" + ex.requestURI.query).toByteArray(), "image/jpeg") }
            else -> send(404, "nicht da".toByteArray())
        }
    }
    s.executor = java.util.concurrent.Executors.newCachedThreadPool()
    s.start()
    return s
}

/** Romeserver-Vermittler (rs-api): /ping, /me (Name), /echo */
fun apiUpstream(port: Int, name: String): HttpServer {
    val s = HttpServer.create(InetSocketAddress("127.0.0.1", port), 16)
    s.createContext("/") { ex ->
        val (code, body) = when (ex.requestURI.path) {
            "/ping" -> 200 to """{"ok":true,"v":7}"""
            "/me" -> 200 to """{"name":"$name","q":"${ex.requestURI.rawQuery ?: ""}"}"""
            "/echo" -> 200 to String(ex.requestBody.readBytes())
            else -> 404 to """{"fehler":"nicht da"}"""
        }
        val b = body.toByteArray()
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(code, b.size.toLong())
        ex.responseBody.use { it.write(b) }
    }
    s.executor = java.util.concurrent.Executors.newCachedThreadPool()
    s.start()
    return s
}

/** WebSocket-„Server“: Handschlag 101, danach alles zurückschicken (mit Kennung vorneweg) */
fun wsUpstream(port: Int, name: String): ServerSocket {
    val ss = ServerSocket()
    ss.reuseAddress = true
    ss.bind(InetSocketAddress("127.0.0.1", port))
    thread(isDaemon = true) {
        while (!ss.isClosed) {
            val c = try { ss.accept() } catch (e: Exception) { break }
            thread(isDaemon = true) {
                try {
                    val inp = c.getInputStream()
                    val head = readHead(inp)
                    if (head.startsWith("GET /System/Info/Public")) {
                        val b = """{"Id":"srv1","ServerName":"$name"}""".toByteArray()
                        c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b)
                        c.close(); return@thread
                    }
                    c.getOutputStream().write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nX-Up: $name\r\n\r\n".toByteArray())
                    val buf = ByteArray(1024)
                    while (true) {
                        val n = inp.read(buf); if (n < 0) break
                        c.getOutputStream().write("$name:".toByteArray() + buf.copyOf(n)); c.getOutputStream().flush()
                    }
                } catch (e: Exception) { } finally { c.close() }
            }
        }
    }
    return ss
}

fun readHead(inp: InputStream): String {
    val sb = StringBuilder()
    while (!sb.endsWith("\r\n\r\n")) { val c = inp.read(); if (c < 0) break; sb.append(c.toChar()) }
    return sb.toString()
}

data class Res(val code: Int, val body: ByteArray, val headers: Map<String, List<String>>)

fun get(path: String, method: String = "GET", body: ByteArray? = null, headers: Map<String, String> = emptyMap()): Res {
    val c = URL(RsConnection.PROXY_URL + path).openConnection() as HttpURLConnection
    c.instanceFollowRedirects = false
    c.requestMethod = method
    c.connectTimeout = 5000; c.readTimeout = 15000
    headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
    if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body) } }
    val code = c.responseCode
    val stream = if (code >= 400) c.errorStream else c.inputStream
    val b = stream?.use { it.readBytes() } ?: ByteArray(0)
    // Kopfzeilen ohne Groß-/Kleinschreibung (der Test-Server schreibt z. B. „Content-encoding“)
    return Res(code, b, java.util.TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER).apply { c.headerFields.forEach { (k, v) -> if (k != null) put(k, v) } })
}

var failures = 0
fun check(name: String, ok: Boolean, info: Any? = null) {
    println((if (ok) "  ok   " else "  FEHLER ") + name + if (!ok && info != null) "  → $info" else "")
    if (!ok) failures++
}

fun waitFor(ms: Long, cond: () -> Boolean): Boolean {
    val end = System.currentTimeMillis() + ms
    while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(50) }
    return cond()
}

fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

val IMG_HITS = java.util.concurrent.atomic.AtomicInteger()

fun main() {
    val pA = 18091; val pB = 18092
    RsProxy.imageDir = java.nio.file.Files.createTempDirectory("rs-img").toFile()
    var a = upstream(pA, "A")
    val b = upstream(pB, "B")
    val prefs = MemPrefs()
    RsConnection.initForTest(prefs)
    RsConnection.save("127.0.0.1:$pA", "http://127.0.0.1:$pB/", true)

    println("1. Start: Heimnetz bevorzugt")
    check("online über Heimnetz", waitFor(5000) { (RsConnection.state.value as? RsConnection.State.Online)?.kind == RsConnection.Kind.LOCAL }, RsConnection.state.value)
    check("Adressen vereinheitlicht", RsConnection.localAddress == "http://127.0.0.1:$pA" && RsConnection.tailscaleAddress == "http://127.0.0.1:$pB", RsConnection.localAddress + " " + RsConnection.tailscaleAddress)
    val h = get("/hello"); check("GET /hello → A", h.code == 200 && String(h.body) == "A", String(h.body))

    println("2. Inhalte")
    val big = get("/big"); check("3 MB mit Länge", big.code == 200 && sha(big.body) == sha(BIG), big.body.size)
    val ch = get("/chunk"); check("gestückelt (chunked)", String(ch.body) == (0 until 50).joinToString("") { "teil$it;" }, String(ch.body).take(40))
    val post = ByteArray(200_000) { (it % 97).toByte() }
    val e = get("/echo", "POST", post, mapOf("Content-Type" to "application/octet-stream")); check("POST 200 KB zurück", sha(e.body) == sha(post), e.body.size)
    val bigPost = ByteArray(9 * 1024 * 1024) { (it % 89).toByte() }
    val e2 = get("/echo", "POST", bigPost); check("POST 9 MB (durchgereicht)", sha(e2.body) == sha(bigPost), e2.body.size)
    val hd = get("/headers", headers = mapOf("X-Emby-Authorization" to "MediaBrowser Token=\"abc\"")); check("Kopfzeilen + Host des Ziels", String(hd.body) == "host=127.0.0.1:$pA;x=MediaBrowser Token=\"abc\"", String(hd.body))
    val rd = get("/redirect"); check("Weiterleitung umgeschrieben", rd.code == 302 && rd.headers["Location"]?.first() == RsConnection.PROXY_URL + "/hello", rd.headers["Location"])
    val gz = get("/gz", headers = mapOf("Accept-Encoding" to "gzip")); check("gzip durchgereicht", gz.headers["Content-Encoding"]?.first() == "gzip" && runCatching { java.util.zip.GZIPInputStream(gz.body.inputStream()).readBytes().decodeToString() }.getOrNull() == "gepackt-A", "${gz.headers} / ${gz.body.size} B: ${String(gz.body).take(30)}")
    val rg = get("/range", headers = mapOf("Range" to "bytes=1000-1999")); check("Teilbereich 206", rg.code == 206 && rg.body.contentEquals(BIG.copyOfRange(1000, 2000)) && rg.headers["Content-Range"]?.first() == "bytes 1000-1999/${BIG.size}", "${rg.code} ${rg.headers} ${rg.body.size} B")
    val nf = get("/gibtsnicht"); check("404 durchgereicht", nf.code == 404 && String(nf.body) == "nicht da", nf.code)
    val head = get("/big", "HEAD"); check("HEAD ohne Inhalt", head.code == 200 && head.body.isEmpty(), head.body.size)

    println("2b. Bilder dauerhaft in der App")
    val ip = "/Items/0123456789abcdef0123456789abcdef/Images/Primary?fillHeight=300&tag=abc"
    val i1 = get(ip); val i2 = get(ip)
    check("Bild vom Server, dann aus der App", i1.code == 200 && String(i1.body) == "bild-A-fillHeight=300&tag=abc" && i2.body.contentEquals(i1.body) && IMG_HITS.get() == 1, "${i1.code} ${String(i1.body)} / Server-Anfragen ${IMG_HITS.get()}")
    check("Bild: lange gültig", i2.headers["Cache-Control"]?.first()?.contains("immutable") == true && i2.headers["Content-Type"]?.first() == "image/jpeg", i2.headers)
    val i3 = get("/Items/0123456789abcdef0123456789abcdef/Images/Primary?fillHeight=300"); val i4 = get("/Items/0123456789abcdef0123456789abcdef/Images/Primary?fillHeight=300")
    check("ohne Kennung (tag) nicht behalten", i4.code == 200 && IMG_HITS.get() == 3, "Server-Anfragen ${IMG_HITS.get()}")

    println("3. Mehrere Anfragen auf einer Verbindung (keep-alive)")
    Socket("127.0.0.1", RsConnection.PROXY_PORT).use { s ->
        val o = s.getOutputStream(); val i = s.getInputStream()
        var okAll = true
        repeat(3) {
            o.write("GET /hello HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray()); o.flush()
            val hdr = readHead(i)
            val len = Regex("Content-Length: (\\d+)").find(hdr)?.groupValues?.get(1)?.toInt() ?: -1
            val body = ByteArray(len.coerceAtLeast(0)); var off = 0
            while (off < body.size) { off += i.read(body, off, body.size - off) }
            okAll = okAll && hdr.startsWith("HTTP/1.1 200") && String(body) == "A"
        }
        check("3× auf derselben Verbindung", okAll)
    }

    println("3b. Vermittler (rs-api, Anfragen/Seerr) über /__rsapi")
    check("automatisch: gleicher Rechner, Port 8099", RsConnection.apiFor("http://192.168.1.5:8096", RsConnection.Kind.LOCAL) == "http://192.168.1.5:8099" &&
        RsConnection.apiFor("https://box.tail1234.ts.net", RsConnection.Kind.TAILSCALE) == "https://box.tail1234.ts.net:8099")
    val pXa = 18093; val pXb = 18094
    val xa = apiUpstream(pXa, "API-A"); val xb = apiUpstream(pXb, "API-B")
    RsConnection.saveApi("127.0.0.1:$pXa", "http://127.0.0.1:$pXb/")
    val m1 = get("/__rsapi/me?x=1"); check("Heimnetz → Vermittler A (samt Abfrage)", m1.code == 200 && String(m1.body) == """{"name":"API-A","q":"x=1"}""", "${m1.code} ${String(m1.body)}")
    val ep = get("/__rsapi/echo", "POST", "nzb-inhalt".toByteArray()); check("POST an den Vermittler", String(ep.body) == "nzb-inhalt", String(ep.body))
    var testRes: org.json.JSONObject? = null
    RsConnection.testAsync("127.0.0.1:$pA", "127.0.0.1:$pB", "127.0.0.1:$pXa", "", withApi = true) { testRes = it }
    check("Prüfen samt Vermittler", waitFor(8000) { testRes != null } && testRes!!.getJSONObject("apiLocal").getBoolean("ok") &&
        testRes!!.getJSONObject("apiTailscale").getString("address") == "http://127.0.0.1:8099" && !testRes!!.getJSONObject("apiTailscale").getBoolean("ok"), testRes)
    xa.stop(0)
    val m2 = get("/__rsapi/me"); check("Vermittler weg → 502, Jellyfin-Weg bleibt", m2.code == 502 && (RsConnection.state.value as? RsConnection.State.Online)?.kind == RsConnection.Kind.LOCAL, "${m2.code} ${RsConnection.state.value}")
    check("GET /hello → A (unberührt)", String(get("/hello").body) == "A")

    println("4. Heimnetz fällt weg → Tailscale, ohne Fehler für die Anfrage")
    a.stop(0)
    val f = get("/hello"); check("GET /hello → B (wiederholt über neuen Weg)", f.code == 200 && String(f.body) == "B", "${f.code} ${String(f.body)}")
    check("Zustand Tailscale", (RsConnection.state.value as? RsConnection.State.Online)?.kind == RsConnection.Kind.TAILSCALE, RsConnection.state.value)
    val m3 = get("/__rsapi/me"); check("Tailscale → Vermittler B", m3.code == 200 && String(m3.body).contains("API-B"), "${m3.code} ${String(m3.body)}")
    xb.stop(0)

    println("5. Heimnetz wieder da → zurück")
    a = upstream(pA, "A")
    RsConnection.refreshAsync("Test")
    check("wieder Heimnetz", waitFor(5000) { (RsConnection.state.value as? RsConnection.State.Online)?.kind == RsConnection.Kind.LOCAL }, RsConnection.state.value)
    check("GET /hello → A", String(get("/hello").body) == "A")

    println("6. Beide weg → offline")
    a.stop(0); b.stop(0)
    val off = get("/", headers = mapOf("Accept" to "text/html"))
    check("Seite: Offline-Seite (200)", off.code == 200 && String(off.body).contains("Server nicht erreichbar"), "${off.code} ${String(off.body).take(60)}")
    val offApi = get("/Users/Me", headers = mapOf("Accept" to "application/json"))
    check("Schnittstelle: 503", offApi.code == 503, offApi.code)
    check("Zustand offline", RsConnection.state.value == RsConnection.State.Offline, RsConnection.state.value)
    val st = get("/__romeserver/status"); check("Status-Abfrage", String(st.body).contains("\"offline\""), String(st.body))

    println("7. Fremder Server unter der Heimnetz-Adresse (andere Id) → nicht nehmen")
    val fremd = upstream(pA, "Fremd", id = "anderer")
    val b2 = upstream(pB, "B")
    RsConnection.refreshAsync("Test")
    check("nimmt Tailscale, nicht den fremden", waitFor(7000) { (RsConnection.state.value as? RsConnection.State.Online)?.kind == RsConnection.Kind.TAILSCALE }, RsConnection.state.value)
    check("GET /hello → B", String(get("/hello").body) == "B")
    fremd.stop(0); b2.stop(0)

    println("8. WebSocket durchgereicht, beim Wegwechsel geschlossen")
    val wa = wsUpstream(pA, "WA"); val wb = wsUpstream(pB, "WB")
    RsConnection.refreshAsync("Test")
    check("Heimnetz", waitFor(7000) { (RsConnection.state.value as? RsConnection.State.Online)?.kind == RsConnection.Kind.LOCAL }, RsConnection.state.value)
    Socket("127.0.0.1", RsConnection.PROXY_PORT).use { s ->
        s.soTimeout = 5000
        s.getOutputStream().write("GET /socket?api_key=x HTTP/1.1\r\nHost: 127.0.0.1:48096\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: abc\r\n\r\n".toByteArray())
        val hdr = readHead(s.getInputStream())
        check("101 vom Server (WA)", hdr.startsWith("HTTP/1.1 101") && hdr.contains("X-Up: WA"), hdr.lines().firstOrNull())
        s.getOutputStream().write("hallo".toByteArray()); s.getOutputStream().flush()
        val buf = ByteArray(64); val n = s.getInputStream().read(buf)
        check("Daten hin und zurück", n > 0 && String(buf, 0, n) == "WA:hallo", if (n > 0) String(buf, 0, n) else n)
        wa.close()
        RsConnection.reportFailure("http://127.0.0.1:$pA")
        check("Wechsel auf Tailscale", waitFor(7000) { (RsConnection.state.value as? RsConnection.State.Online)?.kind == RsConnection.Kind.TAILSCALE }, RsConnection.state.value)
        val closed = try { s.getInputStream().read() < 0 } catch (e: Exception) { true }
        check("alter WebSocket geschlossen (Seite verbindet neu)", closed)
    }
    wb.close()

    println(if (failures == 0) "\nAlles in Ordnung." else "\n$failures Fehler.")
    exitProcess(if (failures == 0) 0 else 1)
}

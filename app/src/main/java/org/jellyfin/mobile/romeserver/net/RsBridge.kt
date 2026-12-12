package org.jellyfin.mobile.romeserver.net

import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import timber.log.Timber
import java.lang.ref.WeakReference

/**
 * Romeserver: Verbindung zwischen Webseite (Einstellungen „Verbindung“, Offline-Seite) und [RsConnection].
 * Aufrufe kommen über NativeInterface aus dem JavaScript-Thread.
 */
object RsBridge {
    private val main = Handler(Looper.getMainLooper())
    private var webRef: WeakReference<WebView>? = null

    /** WebViewFragment: Offline-Seite wird gezeigt → WebView sichtbar machen, nicht zur Serverauswahl springen */
    @Volatile var onOfflinePageShown: (() -> Unit)? = null

    /** Hinweis-Pille oben: die Offline-Seite sagt es selbst → Pille weg */
    @Volatile var onOfflinePageBanner: (() -> Unit)? = null

    /** Gerade ist die Offline-Seite zu sehen (nicht Jellyfin) */
    @Volatile var offlinePageVisible = false
        private set

    fun attach(webView: WebView) {
        webRef = WeakReference(webView)
    }

    private fun eval(js: String) = main.post { webRef?.get()?.evaluateJavascript(js, null) }

    /**
     * Notfall (Jellyfin stürzt beim Start immer wieder ab): Zwischenspeicher der WebView leeren und neu laden.
     * Anmeldung und Einstellungen (localStorage) bleiben – nur zwischengespeicherte Dateien und Antworten gehen.
     */
    fun clearWebCacheAndReload() {
        main.post {
            val web = webRef?.get() ?: return@post
            try {
                web.clearCache(true)
            } catch (e: RuntimeException) {
                timber.log.Timber.w(e, "Romeserver: Zwischenspeicher nicht zu leeren")
            }
            web.reload()
        }
    }

    fun statusJson(): JSONObject = JSONObject().apply {
        val st = RsConnection.state.value
        put("enabled", RsConnection.enabled)
        put("local", RsConnection.localAddress ?: "")
        put("tailscale", RsConnection.tailscaleAddress ?: "")
        put("proxy", RsConnection.PROXY_URL)
        put("apiLocal", RsConnection.apiLocalAddress ?: "")
        put("apiTailscale", RsConnection.apiTailscaleAddress ?: "")
        put("apiPrefix", RsConnection.API_PREFIX)
        put(
            "state",
            when (st) {
                RsConnection.State.Off -> "off"
                RsConnection.State.Probing -> "probing"
                RsConnection.State.Offline -> "offline"
                is RsConnection.State.Online -> "online"
            },
        )
        if (st is RsConnection.State.Online) {
            put("kind", if (st.kind == RsConnection.Kind.LOCAL) "local" else "tailscale")
            put("active", st.base)
            put("ms", st.latencyMs)
            RsConnection.apiFor(st.base, st.kind)?.let { put("apiActive", it) }
        }
    }

    /** Zustand an die Webseite melden (Zeichen am Profilbild) – bei jedem Wechsel */
    /** App-Update: Zustand an die Webseite (romeserver-extras zeigt ihn an) */
    fun pushUpdate(json: String) {
        eval("window.__rsUpdate&&window.__rsUpdate(" + JSONObject.quote(json) + ")")
    }

    /** App-Einstellungen neu an die Webseite (nach der Ordnerwahl für Downloads) */
    fun pushAppPrefs() {
        main.post {
            val w = webRef?.get() ?: return@post
            val json = org.jellyfin.mobile.romeserver.RsAppPrefs.json(w.context)
            w.evaluateJavascript("window.__rsAppPrefs&&window.__rsAppPrefs(" + JSONObject.quote(json) + ")", null)
        }
    }

    fun pushState() {
        val json = statusJson().toString()
        eval("window.__rsConn&&window.__rsConn(" + JSONObject.quote(json) + ")")
    }

    fun test(local: String?, tailscale: String?) {
        RsConnection.testAsync(local, tailscale) { result ->
            eval("window.__rsConnTest&&window.__rsConnTest(" + JSONObject.quote(result.toString()) + ")")
        }
    }

    /** Prüfen samt Vermittler: [config] = {"local","tailscale","apiLocal","apiTailscale"} */
    fun testConfig(config: String?) {
        val c = runCatching { JSONObject(config ?: "{}") }.getOrElse { JSONObject() }
        RsConnection.testAsync(
            c.optString("local"),
            c.optString("tailscale"),
            c.optString("apiLocal"),
            c.optString("apiTailscale"),
            withApi = true,
        ) { result ->
            eval("window.__rsConnTest&&window.__rsConnTest(" + JSONObject.quote(result.toString()) + ")")
        }
    }

    /**
     * Speichern. [config] = {"local","tailscale","enabled"}; [origin] = Adresse, unter der die Webseite gerade läuft;
     * [seed] = Speicher der Webseite (Anmeldung, Einstellungen) zum Mitnehmen – die Platzhalter __RS_ORIGIN__ werden durch
     * die neue Adresse ersetzt. Rückgabe: "switch" (App lädt gleich unter neuer Adresse) oder "ok".
     */
    fun save(config: String?, origin: String?, seed: String?): String = try {
        val c = JSONObject(config ?: "{}")
        val enable = c.optBoolean("enabled", true)
        if (c.has("apiLocal") || c.has("apiTailscale")) RsConnection.saveApi(c.optString("apiLocal"), c.optString("apiTailscale"))
        RsConnection.save(c.optString("local"), c.optString("tailscale"), enable)
        val onProxy = RsConnection.isProxy(origin)
        val target: String? = when {
            RsConnection.enabled && !onProxy -> RsConnection.PROXY_URL
            !RsConnection.enabled && onProxy -> fallbackTarget()
            else -> null
        }
        if (target != null) {
            if (!seed.isNullOrEmpty()) RsConnection.putStorageSeed(seed.replace("__RS_ORIGIN__", target))
            val hook = RsConnection.switchServerHook
            if (hook != null) {
                main.post { hook(target) }
                "switch"
            } else {
                "ok"
            }
        } else {
            "ok"
        }
    } catch (e: Exception) {
        Timber.e(e, "Romeserver: Verbindung speichern")
        "error"
    }

    /** Beim Ausschalten: auf die Adresse wechseln, die gerade funktioniert (sonst die lokale) */
    private fun fallbackTarget(): String? {
        val st = RsConnection.state.value
        return (st as? RsConnection.State.Online)?.base ?: RsConnection.localAddress ?: RsConnection.tailscaleAddress
    }

    fun retry() = RsConnection.refreshAsync("Antippen")

    fun offlinePageShown() {
        offlinePageVisible = true
        main.post {
            onOfflinePageShown?.invoke()
            onOfflinePageBanner?.invoke()
        }
    }

    /** Jellyfin (die echte Seite) ist wieder geladen */
    fun webappShown() {
        offlinePageVisible = false
    }

    /** Origin (Schema://Host:Port) einer Adresse – für das Startskript, das den mitgenommenen Speicher einspielt */
    fun originOf(address: String): String? {
        val url = address.toHttpUrlOrNull() ?: return null
        val default = if (url.isHttps) 443 else 80
        return "${url.scheme}://${url.host}" + if (url.port != default) ":${url.port}" else ""
    }

    /** Startskript für jede Seite: Jellyfins Startlogo ausblenden, Hintergrund wie der Startbildschirm der App */
    const val BOOT_STYLE_SCRIPT = "(function(){try{if(document.getElementById('rs-boot-style'))return;" +
        "var s=document.createElement('style');s.id='rs-boot-style';" +
        "s.textContent='#reactRoot>.splashLogo,.splashLogo{display:none!important;animation:none!important}html{background-color:#18191C}';" +
        "(document.head||document.documentElement).appendChild(s);}catch(e){}})();"

    /**
     * Startskript: ein Bild, das ein Neuladen überdauern soll (romeserver-extras legt es vorher in sessionStorage „rs-carry“
     * ab: {t, id, html, css}), sofort wieder hinlegen – noch bevor die Seite irgendetwas zeichnet. So bleibt z. B. der
     * „Willkommen“-Bildschirm nach der ersten Anmeldung über das Neuladen hinweg stehen, ohne Blitzen und ohne Neustart der
     * Bewegung (Elemente mit data-rs-t0 laufen mit derselben Phase weiter). Höchstens 20 s alt; die Erweiterung räumt auf.
     */
    const val CARRY_SCRIPT = "(function(){try{var w=JSON.parse(sessionStorage.getItem('rs-carry')||'null');" +
        "if(!w||!w.html||!w.id||Date.now()-w.t>20000)return;" +
        "var go=function(){if(document.getElementById(w.id))return;var d=document.createElement('div');d.innerHTML=w.html;" +
        "var e=d.firstElementChild;if(!e)return;var a=e.querySelectorAll('[data-rs-t0]'),n=Date.now();" +
        "for(var i=0;i<a.length;i++)a[i].style.animationDelay=-(n-(+a[i].getAttribute('data-rs-t0')))+'ms';" +
        "if(w.css){var s=document.createElement('style');s.textContent=w.css;e.insertBefore(s,e.firstChild);}" +
        "e.setAttribute('data-rs-carried','1');document.documentElement.appendChild(e);" +
        // Notbremse: übernimmt die Erweiterung das Bild nicht (fehlt, Fehler), blendet es von selbst aus
        "setTimeout(function(){if(e.isConnected&&!e.hasAttribute('data-rs-adopted')){e.style.transition='opacity .4s';" +
        "e.style.opacity='0';setTimeout(function(){e.remove();},450);}},w.max||12000);};" +
        "if(document.documentElement)go();else new MutationObserver(function(m,o){if(document.documentElement){o.disconnect();go();}})" +
        ".observe(document,{childList:true});}catch(e){}})();"

    /** Startskript: einmalig mitgenommenen Speicher in die neue Adresse einspielen (vor allen Skripten der Seite) */
    const val SEED_SCRIPT = "(function(){try{var n=window.NativeInterface;if(!n||!n.romeserverStorageSeed)return;" +
        "var s=n.romeserverStorageSeed();if(!s)return;var o=JSON.parse(s);" +
        "for(var k in o){if(Object.prototype.hasOwnProperty.call(o,k))localStorage.setItem(k,o[k]);}}catch(e){}})();"
}

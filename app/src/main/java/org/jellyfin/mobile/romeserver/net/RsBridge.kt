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

    fun attach(webView: WebView) {
        webRef = WeakReference(webView)
    }

    private fun eval(js: String) = main.post { webRef?.get()?.evaluateJavascript(js, null) }

    fun statusJson(): JSONObject = JSONObject().apply {
        val st = RsConnection.state.value
        put("enabled", RsConnection.enabled)
        put("local", RsConnection.localAddress ?: "")
        put("tailscale", RsConnection.tailscaleAddress ?: "")
        put("proxy", RsConnection.PROXY_URL)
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
        }
    }

    fun test(local: String?, tailscale: String?) {
        RsConnection.testAsync(local, tailscale) { result ->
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
        main.post { onOfflinePageShown?.invoke() }
    }

    /** Origin (Schema://Host:Port) einer Adresse – für das Startskript, das den mitgenommenen Speicher einspielt */
    fun originOf(address: String): String? {
        val url = address.toHttpUrlOrNull() ?: return null
        val default = if (url.isHttps) 443 else 80
        return "${url.scheme}://${url.host}" + if (url.port != default) ":${url.port}" else ""
    }

    /** Startskript: einmalig mitgenommenen Speicher in die neue Adresse einspielen (vor allen Skripten der Seite) */
    const val SEED_SCRIPT = "(function(){try{var n=window.NativeInterface;if(!n||!n.romeserverStorageSeed)return;" +
        "var s=n.romeserverStorageSeed();if(!s)return;var o=JSON.parse(s);" +
        "for(var k in o){if(Object.prototype.hasOwnProperty.call(o,k))localStorage.setItem(k,o[k]);}}catch(e){}})();"
}

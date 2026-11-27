package org.jellyfin.mobile.romeserver.net

import org.json.JSONObject

// Test-Stubs für die Teile, die an Android/WebView hängen
object RsBridge {
    fun statusJson(): JSONObject = JSONObject().apply {
        val st = RsConnection.state.value
        put("state", when (st) { RsConnection.State.Off -> "off"; RsConnection.State.Probing -> "probing"; RsConnection.State.Offline -> "offline"; is RsConnection.State.Online -> "online" })
    }
}

object RsOfflinePage {
    fun html() = "<!DOCTYPE html><html><body>Server nicht erreichbar</body></html>"
}

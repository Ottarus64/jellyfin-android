package org.jellyfin.mobile.bridge

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.session.PlaybackState
import android.webkit.JavascriptInterface
import androidx.core.content.ContextCompat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.jellyfin.mobile.BuildConfig
import org.jellyfin.mobile.events.ActivityEvent
import org.jellyfin.mobile.events.ActivityEventHandler
import org.jellyfin.mobile.player.deviceprofile.DeviceProfileBuilder
import org.jellyfin.mobile.romeserver.RomeserverTheme
import org.jellyfin.mobile.romeserver.RsBarBg
import org.jellyfin.mobile.romeserver.RsEdge
import org.jellyfin.mobile.romeserver.RsSubStyle
import org.jellyfin.mobile.romeserver.RsUpdater
import org.jellyfin.mobile.romeserver.RsLangConductor
import org.jellyfin.mobile.romeserver.SplashHandoff
import org.jellyfin.mobile.romeserver.net.RsBridge
import org.jellyfin.mobile.romeserver.net.RsConnection
import org.jellyfin.mobile.utils.Constants
import org.jellyfin.mobile.utils.Constants.EXTRA_ALBUM
import org.jellyfin.mobile.utils.Constants.EXTRA_ARTIST
import org.jellyfin.mobile.utils.Constants.EXTRA_CAN_SEEK
import org.jellyfin.mobile.utils.Constants.EXTRA_DURATION
import org.jellyfin.mobile.utils.Constants.EXTRA_IMAGE_URL
import org.jellyfin.mobile.utils.Constants.EXTRA_IS_LOCAL_PLAYER
import org.jellyfin.mobile.utils.Constants.EXTRA_IS_PAUSED
import org.jellyfin.mobile.utils.Constants.EXTRA_ITEM_ID
import org.jellyfin.mobile.utils.Constants.EXTRA_PLAYER_ACTION
import org.jellyfin.mobile.utils.Constants.EXTRA_POSITION
import org.jellyfin.mobile.utils.Constants.EXTRA_TITLE
import org.jellyfin.mobile.webapp.RemotePlayerService
import org.jellyfin.mobile.webapp.RemoteVolumeProvider
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.util.AuthorizationHeaderBuilder
import org.jellyfin.sdk.model.serializer.toUUID
import org.json.JSONArray
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.koin.core.component.inject
import timber.log.Timber
import java.util.UUID

@Suppress("unused")
class NativeInterface(private val context: Context) : KoinComponent {
    private val activityEventHandler: ActivityEventHandler = get()
    private val remoteVolumeProvider: RemoteVolumeProvider by inject()
    private val deviceProfileBuilder: DeviceProfileBuilder by inject()

    @SuppressLint("HardwareIds")
    @JavascriptInterface
    fun getDeviceInformation(): String? = try {
        val apiClient: ApiClient = get()
        val deviceInfo = apiClient.deviceInfo
        val clientInfo = apiClient.clientInfo

        buildJsonObject {
            put("deviceId", deviceInfo.id)
            // normalize the name by removing special characters
            // and making sure it's at least 1 character long
            // otherwise the webui will fail to send it to the server
            val name = AuthorizationHeaderBuilder.encodeParameterValue(deviceInfo.name).padStart(1)
            put("deviceName", name)
            put("appName", clientInfo.name)
            put("appVersion", clientInfo.version)
        }.toString()
    } catch (e: Exception) {
        null
    }

    @JavascriptInterface
    fun getCodecCapabilities(): String = deviceProfileBuilder.getWebCodecCapabilitiesJson()

    @JavascriptInterface
    fun hasChromecast(): Boolean = BuildConfig.IS_PROPRIETARY

    /** Romeserver: Lage des Startbild-Zeichens für das Startbild der Webseite (JSON oder ""), siehe SplashHandoff */
    @JavascriptInterface
    fun romeserverSplashRect(): String = SplashHandoff.rect()

    /** Romeserver: Theme-Farbe der Webseite (#RRGGBB) – für den Player */
    @JavascriptInterface
    fun romeserverTheme(accent: String?, fill: String?) {
        RomeserverTheme.update(accent, fill)
    }

    /** Romeserver: Grundfarbe der Webseite (#RRGGBB) – auch hinter Status- und Navigationsleiste (Themes, „Überall farbig“) */
    @JavascriptInterface
    fun romeserverBarBg(hex: String?) {
        val act = context as? Activity ?: return
        RsBarBg.set(act, hex)
    }

    /** Romeserver: Webseite bis unter die Statusleiste (sie hält selbst Abstand) – Antwort: Höhe der Leiste in CSS-Pixeln */
    @JavascriptInterface
    fun romeserverEdge(on: Boolean): String = RsEdge.enable(on)

    /** Romeserver: Untertitel-Stil aus den Einstellungen (JSON; leer = Stil des Systems) – gilt ab dem nächsten Abspielen */
    @JavascriptInterface
    fun romeserverSubStyle(json: String?) = RsSubStyle.save(context, json)

    /** Romeserver: Farbstimmung eines Titels (wie auf der Detailseite) für den Player – ids durch Komma, Farben #RRGGBB */
    @JavascriptInterface
    fun romeserverMoodColor(ids: String?, accent: String?, fill: String?) {
        RomeserverTheme.moodFromWeb(ids, accent, fill)
    }

    /** Romeserver: Ton des App-Startbilds (#RRGGBB) – das Startbild der Webseite liegt auf demselben Grund */
    @JavascriptInterface
    fun romeserverSplashBg(): String = SplashHandoff.SPLASH_BG

    // ---- Romeserver: Sprach-Dirigent (Einstellungen → Sprache; Detailseite zeigt gleich die Wahl) ----
    @JavascriptInterface
    fun romeserverLangGet(): String = RsLangConductor.stateJson()

    @JavascriptInterface
    fun romeserverLangSet(json: String?) = RsLangConductor.setFromJson(json)

    @JavascriptInterface
    fun romeserverLangForget() = RsLangConductor.forget()

    @JavascriptInterface
    fun romeserverLangPick(json: String?): String = RsLangConductor.pickJson(json)

    @JavascriptInterface
    fun romeserverLangExplicit(itemId: String?) = RsLangConductor.markExplicit(itemId)

    /** Romeserver: Farbe nur für den Player – mode = auto | dyn | fix (fix: mit Farben #RRGGBB) */
    @JavascriptInterface
    fun romeserverPlayerColor(mode: String?, accent: String?, fill: String?) {
        RomeserverTheme.updatePlayer(mode, accent, fill)
    }

    // ---- Romeserver: Heimnetz/Tailscale (Einstellungen „Verbindung“ und Offline-Seite) ----
    @JavascriptInterface
    fun romeserverConnGet(): String = RsBridge.statusJson().toString()

    @JavascriptInterface
    fun romeserverConnTest(local: String?, tailscale: String?) {
        RsBridge.test(local, tailscale)
    }

    /** Prüfen samt Romeserver-Vermittler (Anfragen/Seerr): {"local","tailscale","apiLocal","apiTailscale"} */
    @JavascriptInterface
    fun romeserverConnTestCfg(config: String?) {
        RsBridge.testConfig(config)
    }

    @JavascriptInterface
    fun romeserverConnSave(config: String?, origin: String?, seed: String?): String = RsBridge.save(config, origin, seed)

    @JavascriptInterface
    fun romeserverConnRetry() {
        RsBridge.retry()
    }

    @JavascriptInterface
    fun romeserverOfflinePage() {
        RsBridge.offlinePageShown()
    }

    /** Einmalig: mitgenommener Speicher der Webseite (Anmeldung, Einstellungen) nach einem Adresswechsel */
    @JavascriptInterface
    fun romeserverStorageSeed(): String? = RsConnection.takeStorageSeed()

    /** Romeserver: Startbild der Webseite steht (seamless = an derselben Stelle wie das der App) */
    @JavascriptInterface
    fun romeserverSplashShown(seamless: Boolean) {
        SplashHandoff.webShown(seamless)
    }

    /** Romeserver: Notfall nach wiederholtem Absturz der Weboberfläche – Zwischenspeicher leeren und neu laden */
    @JavascriptInterface
    fun romeserverClearWebCache() {
        RsBridge.clearWebCacheAndReload()
    }

    // ---- Romeserver: App-Update (Anzeige in der Webseite, Arbeit in RsUpdater) ----
    @JavascriptInterface
    fun romeserverAppInfo(): String {
        RsUpdater.init(context)
        return RsUpdater.info().toString()
    }

    /** Nach Updates sehen; Antwort kommt über window.__rsUpdate */
    @JavascriptInterface
    fun romeserverUpdateCheck(force: Boolean) {
        RsUpdater.init(context)
        RsUpdater.check(force)
    }

    @JavascriptInterface
    fun romeserverUpdateStart() {
        RsUpdater.init(context)
        RsUpdater.start()
    }

    @JavascriptInterface
    fun romeserverUpdateCancel() {
        RsUpdater.cancel()
    }

    /** Romeserver: beim Verlassen – darf nach einer langen Pause das Startbild kommen? (nicht mitten in einem Dialog o. Ä.) */
    @JavascriptInterface
    fun romeserverIdleOk(ok: Boolean) {
        SplashHandoff.idleOk = ok
    }

    /** Romeserver: nach dem Zurückkommen – Startbild der Webseite steht (booted) oder kommt keines */
    @JavascriptInterface
    fun romeserverResume(booted: Boolean) {
        SplashHandoff.resumeDone(booted)
    }

    @JavascriptInterface
    fun enableFullscreen(): Boolean {
        emitEvent(ActivityEvent.ChangeFullscreen(true))
        return true
    }

    @JavascriptInterface
    fun disableFullscreen(): Boolean {
        emitEvent(ActivityEvent.ChangeFullscreen(false))
        return true
    }

    @JavascriptInterface
    fun openUrl(uri: String): Boolean {
        emitEvent(ActivityEvent.OpenUrl(uri))
        return true
    }

    @JavascriptInterface
    fun updateMediaSession(args: String): Boolean {
        val options = try {
            Json.parseToJsonElement(args).jsonObject
        } catch (e: Exception) {
            Timber.e("updateMediaSession: %s", e.message)
            return false
        }
        val intent = Intent(context, RemotePlayerService::class.java).apply {
            action = Constants.ACTION_REPORT
            putExtra(EXTRA_PLAYER_ACTION, options[EXTRA_PLAYER_ACTION]?.jsonPrimitive?.contentOrNull ?: "")
            putExtra(EXTRA_ITEM_ID, options[EXTRA_ITEM_ID]?.jsonPrimitive?.contentOrNull ?: "")
            putExtra(EXTRA_TITLE, options[EXTRA_TITLE]?.jsonPrimitive?.contentOrNull ?: "")
            putExtra(EXTRA_ARTIST, options[EXTRA_ARTIST]?.jsonPrimitive?.contentOrNull ?: "")
            putExtra(EXTRA_ALBUM, options[EXTRA_ALBUM]?.jsonPrimitive?.contentOrNull ?: "")
            putExtra(EXTRA_IMAGE_URL, options[EXTRA_IMAGE_URL]?.jsonPrimitive?.contentOrNull ?: "")
            putExtra(EXTRA_POSITION, options[EXTRA_POSITION]?.jsonPrimitive?.longOrNull ?: PlaybackState.PLAYBACK_POSITION_UNKNOWN)
            putExtra(EXTRA_DURATION, options[EXTRA_DURATION]?.jsonPrimitive?.longOrNull ?: 0L)
            putExtra(EXTRA_CAN_SEEK, options[EXTRA_CAN_SEEK]?.jsonPrimitive?.booleanOrNull ?: false)
            putExtra(EXTRA_IS_LOCAL_PLAYER, options[EXTRA_IS_LOCAL_PLAYER]?.jsonPrimitive?.booleanOrNull ?: true)
            putExtra(EXTRA_IS_PAUSED, options[EXTRA_IS_PAUSED]?.jsonPrimitive?.booleanOrNull ?: true)
        }

        ContextCompat.startForegroundService(context, intent)

        // We may need to request bluetooth permission to react to bluetooth disconnect events
        activityEventHandler.emit(ActivityEvent.RequestBluetoothPermission)
        return true
    }

    @JavascriptInterface
    fun hideMediaSession(): Boolean {
        val intent = Intent(context, RemotePlayerService::class.java).apply {
            action = Constants.ACTION_REPORT
            putExtra(EXTRA_PLAYER_ACTION, "playbackstop")
        }
        context.startService(intent)
        return true
    }

    @JavascriptInterface
    fun updateVolumeLevel(value: Int) {
        remoteVolumeProvider.currentVolume = value
    }

    @JavascriptInterface
    fun downloadFiles(args: String): Boolean {
        try {
            val files = Json.parseToJsonElement(args).jsonArray
            val itemIds = mutableSetOf<UUID>()

            files.forEach { element ->
                val file = element.jsonObject
                val itemId = file["itemId"]?.jsonPrimitive?.contentOrNull?.toUUID()

                if (itemId != null) {
                    itemIds.add(itemId)
                }
            }

            emitEvent(ActivityEvent.DownloadItems(itemIds))
        } catch (e: Exception) {
            Timber.e("Download failed: %s", e.message)
            return false
        }

        return true
    }

    // ---- Romeserver: Einstellungen der App (in den Einstellungen der Webseite) ----
    @JavascriptInterface
    fun romeserverAppPrefs(): String = org.jellyfin.mobile.romeserver.RsAppPrefs.json(context)

    @JavascriptInterface
    fun romeserverAppPrefSet(key: String?, value: String?): Boolean = org.jellyfin.mobile.romeserver.RsAppPrefs.set(context, key, value)

    @JavascriptInterface
    fun romeserverPlayerLog(): String = org.jellyfin.mobile.romeserver.RsPlayerLog.text()

    @JavascriptInterface
    fun romeserverPickStorage() {
        emitEvent(ActivityEvent.PickStorage)
    }

    @JavascriptInterface
    fun openDownloadManager() {
        emitEvent(ActivityEvent.OpenDownloads)
    }

    @JavascriptInterface
    fun openClientSettings() {
        emitEvent(ActivityEvent.OpenSettings)
    }

    @JavascriptInterface
    fun openServerSelection() {
        emitEvent(ActivityEvent.SelectServer)
    }

    @JavascriptInterface
    fun exitApp() {
        emitEvent(ActivityEvent.ExitApp)
    }

    @JavascriptInterface
    fun execCast(action: String, args: String) {
        emitEvent(ActivityEvent.CastMessage(action, JSONArray(args)))
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun emitEvent(event: ActivityEvent) {
        activityEventHandler.emit(event)
    }
}

package org.jellyfin.mobile.webapp

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient.FileChooserParams
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.interpolator.view.animation.FastOutLinearInInterpolator
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.webkit.WebViewAssetLoader.AssetsPathHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.jellyfin.mobile.MainViewModel
import org.jellyfin.mobile.R
import org.jellyfin.mobile.app.AppPreferences
import org.jellyfin.mobile.bridge.ExternalPlayer
import org.jellyfin.mobile.bridge.MediaSegments
import org.jellyfin.mobile.bridge.NativeInterface
import org.jellyfin.mobile.bridge.NativePlayer
import org.jellyfin.mobile.data.entity.ServerEntity
import org.jellyfin.mobile.databinding.FragmentWebviewBinding
import org.jellyfin.mobile.romeserver.RsEdge
import org.jellyfin.mobile.romeserver.SplashHandoff
import org.jellyfin.mobile.romeserver.net.RsBridge
import org.jellyfin.mobile.romeserver.net.RsConnection
import org.jellyfin.mobile.setup.ConnectFragment
import org.jellyfin.mobile.utils.AndroidVersion
import org.jellyfin.mobile.utils.BackPressInterceptor
import org.jellyfin.mobile.utils.Constants
import org.jellyfin.mobile.utils.Constants.FRAGMENT_WEB_VIEW_EXTRA_SERVER
import org.jellyfin.mobile.utils.applyDefault
import org.jellyfin.mobile.utils.dip
import org.jellyfin.mobile.utils.extensions.getParcelableCompat
import org.jellyfin.mobile.utils.extensions.replaceFragment
import org.jellyfin.mobile.utils.fadeIn
import org.jellyfin.mobile.utils.isOutdated
import org.jellyfin.mobile.utils.requestNoBatteryOptimizations
import org.jellyfin.mobile.utils.runOnUiThread
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import timber.log.Timber
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

class WebViewFragment : Fragment(), BackPressInterceptor, JellyfinWebChromeClient.FileChooserListener {
    val appPreferences: AppPreferences by inject()
    private val mainViewModel: MainViewModel by activityViewModel()
    private val webappFunctionChannel: WebappFunctionChannel by inject()
    private lateinit var assetsPathHandler: AssetsPathHandler
    private lateinit var jellyfinWebViewClient: JellyfinWebViewClient
    private val nativePlayer: NativePlayer by inject()
    private lateinit var externalPlayer: ExternalPlayer
    private val mediaSegments: MediaSegments by inject()

    lateinit var server: ServerEntity
        private set
    private var connected = false
    private val timeoutRunnable = Runnable {
        // Romeserver: über den Vermittler (Heimnetz/Tailscale) nicht zur Serverauswahl springen –
        // ohne Verbindung zeigt er eine Offline-Seite und lädt von selbst, sobald der Server wieder da ist
        if (!RsConnection.isProxy(server.hostname)) handleError()
    }
    private val showLoadingContainerRunnable = Runnable {
        webViewBinding?.loadingContainer?.isVisible = true
    }

    // UI
    private var webViewBinding: FragmentWebviewBinding? = null

    // External file access
    private var fileChooserActivityLauncher: ActivityResultLauncher<Intent> = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        fileChooserCallback?.onReceiveValue(parseChosenFiles(result.resultCode, result.data))
        fileChooserCallback = null
    }
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        server = requireNotNull(requireArguments().getParcelableCompat(FRAGMENT_WEB_VIEW_EXTRA_SERVER)) {
            "Server entity has not been supplied!"
        }

        assetsPathHandler = AssetsPathHandler(requireContext())
        jellyfinWebViewClient = object : JellyfinWebViewClient(
            lifecycleScope,
            server,
            assetsPathHandler,
            mainViewModel,
        ) {
            override fun onConnectedToWebapp() {
                SplashHandoff.onConnected()
                RsBridge.webappShown()
                offlineSwitching = false
                val webViewBinding = webViewBinding ?: return
                val webView = webViewBinding.webView
                webView.removeCallbacks(timeoutRunnable)
                webView.removeCallbacks(showLoadingContainerRunnable)
                connected = true
                runOnUiThread {
                    webViewBinding.loadingContainer.isVisible = false
                    // (nach der Offline-Seite ist die WebView schon sichtbar – nicht noch einmal einblenden)
                    if (!webView.isVisible || webView.alpha < 1f) webView.fadeIn()
                }
                requestNoBatteryOptimizations(webViewBinding.root)
                runOnUiThread { watchFirstLogin() }
            }

            override fun onErrorReceived() {
                handleError()
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                RsEdge.reset(view, url)
            }

            // Romeserver: Android beendet den Inhalt der WebView im Hintergrund manchmal (Speicher knapp). Ohne Behandlung
            // beendet sich dann die ganze App, oder sie kommt mit einer toten, leeren Seite zurück. Jetzt: frische WebView,
            // die Seite lädt neu (mit unserer Ladeanimation).
            @RequiresApi(Build.VERSION_CODES.O)
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                Timber.w("Romeserver: Inhalt der WebView beendet – neu laden")
                runOnUiThread { reloadAfterRendererGone(view) }
                return true
            }
        }
        externalPlayer = ExternalPlayer(requireContext(), this, requireActivity().activityResultRegistry)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return FragmentWebviewBinding.inflate(inflater, container, false).also { binding ->
            webViewBinding = binding
        }.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val webView = webViewBinding!!.webView

        // Apply window insets (Romeserver: auf Wunsch der Webseite bis unter die Statusleiste, siehe RsEdge)
        RsEdge.install(webView)

        // Setup exclusion rects for gestures
        if (AndroidVersion.isAtLeastQ) {
            @Suppress("MagicNumber")
            webView.doOnNextLayout {
                // Maximum allowed exclusion rect height is 200dp,
                // offsetting 100dp from the center in both directions
                // uses the maximum available space
                val verticalCenter = webView.measuredHeight / 2
                val offset = webView.resources.dip(100)

                // Arbitrary, currently 2x minimum touch target size
                val exclusionWidth = webView.resources.dip(96)

                webView.systemGestureExclusionRects = listOf(
                    Rect(
                        0,
                        verticalCenter - offset,
                        exclusionWidth,
                        verticalCenter + offset,
                    ),
                )
            }
        }

        // Romeserver: keine Bildlaufleisten (die Seite scrollt wie eine App)
        webView.isVerticalScrollBarEnabled = false
        webView.isHorizontalScrollBarEnabled = false
        // Romeserver: Startbild-Übergabe an die Webseite (SplashHandoff)
        SplashHandoff.attachWebView(webView)
        // Romeserver: Heimnetz/Tailscale – Einstellungen und Offline-Seite
        RsBridge.attach(webView)
        RsBridge.onOfflinePageShown = {
            offlineSwitching = false
            webViewBinding?.let { binding ->
                binding.webView.removeCallbacks(timeoutRunnable)
                binding.webView.removeCallbacks(showLoadingContainerRunnable)
                binding.loadingContainer.isVisible = false
                if (!binding.webView.isVisible || binding.webView.alpha < 1f) binding.webView.fadeIn()
                SplashHandoff.release(fade = true)
            }
        }
        watchOffline()

        // Setup WebView
        webView.initialize()

        webViewBinding!!.useDifferentServerButton.setOnClickListener {
            webView.removeCallbacks(timeoutRunnable)
            webView.stopLoading()
            webViewBinding!!.loadingContainer.isVisible = false
            onSelectServer(error = false)
        }

        // Process JS functions called from other components (e.g. the PlayerActivity)
        lifecycleScope.launch {
            for (function in webappFunctionChannel) {
                webView.evaluateJavascript(function, null)
            }
        }
    }

    // ---- Romeserver: erste Anmeldung → einmal neu laden ----
    // Die Romeserver-Erweiterung (eigene Startseite usw.) liefert der Server erst an angemeldete Nutzer aus. Nach der allerersten
    // Anmeldung wechselt Jellyfin aber ohne Neuladen zur Startseite – die Erweiterung fehlte dann, bis man die App neu startete.
    // Jetzt: Seite war beim Laden noch abgemeldet, ist jetzt angemeldet, und die Erweiterung fehlt → einmal neu laden.
    private var loginWatch: Job? = null

    private fun watchFirstLogin() {
        if (loginWatch?.isActive == true || firstLoginReloaded) return
        loginWatch = viewLifecycleOwner.lifecycleScope.launch {
            var sawLoggedOut = false
            var missing = 0
            val started = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - started < LOGIN_WATCH_MS) {
                delay(LOGIN_CHECK_MS)
                val webView = webViewBinding?.webView ?: return@launch
                if (RsBridge.offlinePageVisible) continue
                val state = CompletableDeferred<String>()
                webView.evaluateJavascript(
                    "(function(){try{var a=window.ApiClient,u=!!(a&&a.getCurrentUserId&&a.getCurrentUserId()&&a.accessToken&&a.accessToken());" +
                        "return (u?'u':'-')+(window.__rsExtras?'r':'-')+(/^#\\/(login|selectserver|startup|forgotpassword)/i.test(location.hash||'')?'l':'-')}catch(e){return '---'}})()",
                ) { state.complete(it.trim('"')) }
                val st = withTimeoutOrNull(1_000L) { state.await() } ?: continue
                val loggedIn = st.getOrNull(0) == 'u'
                val extras = st.getOrNull(1) == 'r'
                val onLogin = st.getOrNull(2) == 'l'
                if (extras) return@launch // alles da
                if (!loggedIn || onLogin) {
                    sawLoggedOut = true
                    missing = 0
                    continue
                }
                // angemeldet, Erweiterung fehlt: nur wenn die Anmeldung in DIESER Seite passierte (sonst hat der Server
                // schlicht keine Erweiterung – dann nicht ständig neu laden); kurz bestätigen (sie lädt evtl. gerade)
                if (sawLoggedOut && ++missing >= 2) {
                    firstLoginReloaded = true
                    Timber.i("Romeserver: nach der Anmeldung fehlt die Erweiterung → einmal neu laden")
                    activity?.let { SplashHandoff.coverForReload(it) }
                    webView.postDelayed({ webView.reload() }, RELOAD_AFTER_COVER_MS)
                    return@launch
                }
            }
        }
    }

    // ---- Romeserver: mitten in der App offline → nach ein paar Sekunden ruhig zur Offline-Seite ----
    // Bisher blieb die (tote) Seite stehen, nur die Pille oben sagte „Offline“. Jetzt: ist der Server ein paar Sekunden
    // lang nicht erreichbar (geprüft, nicht nur ein Aussetzer), blendet die Seite weich aus und die Offline-Seite blendet
    // ein. Sie lädt von selbst wieder genau dieselbe Stelle, sobald der Server zurück ist. Nicht im Player (dort läuft evtl.
    // noch Gepuffertes), nicht während man in ein Feld tippt, nicht im Hintergrund.
    private var offlineSince = 0L
    private var offlineJob: Job? = null
    @Volatile private var offlineSwitching = false

    private fun watchOffline() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                // (nach dem Zurückkommen erst die neue Prüfung abwarten – der alte Zustand kann veraltet sein)
                val resumedAt = SystemClock.elapsedRealtime()
                try {
                    RsConnection.state.collect { state ->
                        when (state) {
                            is RsConnection.State.Online, RsConnection.State.Off -> {
                                offlineSince = 0L
                                offlineJob?.cancel()
                            }
                            RsConnection.State.Offline -> {
                                if (offlineSince == 0L) offlineSince = SystemClock.elapsedRealtime()
                                if (offlineJob?.isActive != true) offlineJob = launch { offlineCountdown(resumedAt) }
                            }
                            RsConnection.State.Probing -> Unit // (zwischen zwei Versuchen – zählt weiter als offline)
                        }
                    }
                } finally {
                    offlineJob?.cancel()
                }
            }
        }
    }

    private suspend fun offlineCountdown(resumedAt: Long) {
        while (true) {
            val now = SystemClock.elapsedRealtime()
            val wait = maxOf(offlineSince + OFFLINE_SWITCH_MS - now, resumedAt + RESUME_SETTLE_MS - now)
            if (wait > 0) delay(wait)
            val state = RsConnection.state.value
            if (state is RsConnection.State.Online || state == RsConnection.State.Off || RsBridge.offlinePageVisible) return
            // gerade wird geprüft → Ergebnis abwarten
            if (state == RsConnection.State.Probing || !canShowOffline()) {
                delay(OFFLINE_RECHECK_MS)
                continue
            }
            if (typingInPage()) {
                delay(OFFLINE_RECHECK_MS)
                continue
            }
            if (RsConnection.state.value == RsConnection.State.Offline && canShowOffline()) switchToOffline()
            return
        }
    }

    private fun canShowOffline(): Boolean =
        connected && !offlineSwitching && !RsBridge.offlinePageVisible && isResumed &&
            parentFragmentManager.findFragmentById(R.id.fragment_container) === this

    /** Tippt man gerade in ein Feld der Seite? Dann nicht dazwischenfahren. */
    private suspend fun typingInPage(): Boolean {
        val webView = webViewBinding?.webView ?: return false
        val result = CompletableDeferred<Boolean>()
        webView.evaluateJavascript(
            "(function(){var a=document.activeElement;return !!(a&&(/^(INPUT|TEXTAREA|SELECT)$/.test(a.tagName)||a.isContentEditable))})()",
        ) { result.complete(it == "true") }
        return withTimeoutOrNull(1_000L) { result.await() } ?: false
    }

    private fun switchToOffline() {
        val webView = webViewBinding?.webView ?: return
        Timber.i("Romeserver: Server seit %d ms nicht erreichbar → Offline-Seite", SystemClock.elapsedRealtime() - offlineSince)
        offlineSwitching = true
        // Seite weich ausblenden (leicht kleiner, wie ein Seitenwechsel), darunter liegt die Hintergrundfarbe der App –
        // dieselbe wie die der Offline-Seite, die danach selbst sanft hereinkommt
        webView.animate().cancel()
        webView.animate()
            .alpha(0f).scaleX(OFFLINE_SCALE).scaleY(OFFLINE_SCALE)
            .setDuration(OFFLINE_FADE_MS)
            .setInterpolator(FastOutLinearInInterpolator())
            .withLayer()
            .withEndAction {
                webView.scaleX = 1f
                webView.scaleY = 1f
                webView.reload() // gleiche Adresse – der Vermittler liefert jetzt die Offline-Seite, die später genau hierher zurückkehrt
                // Notbremse: kommt keine der beiden Seiten, nicht unsichtbar bleiben
                webView.postDelayed({
                    offlineSwitching = false
                    if (webView.alpha < 1f) webView.fadeIn()
                }, OFFLINE_GUARD_MS)
            }
            .start()
    }

    override fun onInterceptBackPressed(): Boolean {
        return connected && webappFunctionChannel.goBack()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        webViewBinding = null
    }

    // ---- Romeserver: Zurück nach längerer Zeit – Seite lebt noch? ----
    // Selten kam die App nach längerer Pause nur mit einem schwarzen Bildschirm zurück, bis man sie schloss:
    //  · der Inhalt der WebView war im Hintergrund beendet worden, und das Neuladen durfte dort nicht laufen (Android erlaubt
    //    im Hintergrund keinen Wechsel der Ansicht) – jetzt wird es beim Zurückkommen nachgeholt;
    //  · die Seite hing (antwortet nicht mehr) – jetzt: kurz nach dem Zurückkommen nachfragen, ohne Antwort frisch laden;
    //  · das Startbild der Webseite (im Hintergrund still hingelegt) wurde nicht geweckt und blieb als leerer dunkler Grund
    //    stehen – jetzt weckt es die Nachfrage.
    private var stoppedAt = 0L
    private var pendingRendererReload = false
    private var wakeJob: Job? = null

    override fun onStart() {
        super.onStart()
        if (pendingRendererReload) {
            pendingRendererReload = false
            view?.post { if (isAdded && !parentFragmentManager.isStateSaved) parentFragmentManager.replaceFragment<WebViewFragment>(Bundle(requireArguments())) }
            return
        }
        val away = if (stoppedAt == 0L) 0L else SystemClock.elapsedRealtime() - stoppedAt
        stoppedAt = 0L
        if (away >= WAKE_CHECK_AFTER_MS) scheduleWakeCheck()
    }

    override fun onStop() {
        super.onStop()
        stoppedAt = SystemClock.elapsedRealtime()
        wakeJob?.cancel()
    }

    private fun scheduleWakeCheck() {
        wakeJob?.cancel()
        wakeJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(WAKE_CHECK_DELAY_MS)
            if (!connected || RsBridge.offlinePageVisible) return@launch
            val webView = webViewBinding?.webView ?: return@launch
            val answer = CompletableDeferred<String>()
            webView.evaluateJavascript(WAKE_CHECK_SCRIPT) { answer.complete(it.orEmpty()) }
            val result = withTimeoutOrNull(WAKE_CHECK_TIMEOUT_MS) { answer.await() }
            when {
                result == null -> {
                    Timber.w("Romeserver: Seite antwortet nach dem Zurückkommen nicht – frisch laden")
                    reloadAfterRendererGone(webView)
                }
                result.contains('w') -> Timber.i("Romeserver: liegengebliebenes Startbild geweckt")
            }
        }
    }

    private fun WebView.initialize() {
        if (!appPreferences.ignoreWebViewChecks && isOutdated()) { // Check WebView version
            showOutdatedWebViewDialog(this)
            return
        }
        webViewClient = jellyfinWebViewClient
        webChromeClient = JellyfinWebChromeClient(this@WebViewFragment)
        settings.applyDefault()
        // Romeserver: Schriftgröße des Systems nicht als „Text-Zoom“ (Chrome vergrößert Text dabei je nach Block verschieden –
        // ein Bild einer Seite außerhalb der Seite und die Seite selbst hatten dann unterschiedlich große Schrift, und Texte
        // „sprangen“ beim Wechsel; das gab es nur in der App), sondern als Grundschrift: alles in rem/em wächst gleichmäßig mit.
        val fontScale = resources.configuration.fontScale
        settings.textZoom = 100
        settings.defaultFontSize = (16 * fontScale).roundToInt().coerceIn(12, 32)
        settings.defaultFixedFontSize = (13 * fontScale).roundToInt().coerceIn(10, 26)
        addJavascriptInterface(NativeInterface(requireContext()), "NativeInterface")
        addJavascriptInterface(nativePlayer, "NativePlayer")
        addJavascriptInterface(externalPlayer, "ExternalPlayer")
        addJavascriptInterface(mediaSegments, "MediaSegments")

        // Romeserver: Jellyfins eigenes Startlogo (index.html, bis die Seite ihre Skripte hat) nie zeigen – sonst blitzte es
        // vor unserer Ladeanimation kurz auf, vor allem beim Neuladen (Wechsel Heimnetz/Tailscale). Gilt für jede Adresse.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            runCatching { WebViewCompat.addDocumentStartJavaScript(this, RsBridge.BOOT_STYLE_SCRIPT, setOf("*")) }
            // Romeserver: Bild, das ein Neuladen überdauern soll (z. B. „Willkommen“ nach der ersten Anmeldung), sofort wieder da
            runCatching { WebViewCompat.addDocumentStartJavaScript(this, RsBridge.CARRY_SCRIPT, setOf("*")) }
        }
        // Romeserver: mitgenommene Anmeldung/Einstellungen (beim Wechsel der Adresse) vor allen Skripten einspielen
        if (RsConnection.peekStorageSeed() && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            RsBridge.originOf(server.hostname.trimEnd('/'))?.let { origin ->
                runCatching { WebViewCompat.addDocumentStartJavaScript(this, RsBridge.SEED_SCRIPT, setOf(origin)) }
            }
        }

        loadUrl("${server.hostname.trimEnd('/')}/")
        postDelayed(timeoutRunnable, Constants.INITIAL_CONNECTION_TIMEOUT)
        postDelayed(showLoadingContainerRunnable, Constants.SHOW_PROGRESS_BAR_DELAY)
    }

    private fun showOutdatedWebViewDialog(webView: WebView) {
        AlertDialog.Builder(requireContext()).apply {
            setTitle(R.string.dialog_web_view_outdated)
            setMessage(R.string.dialog_web_view_outdated_message)
            setCancelable(false)

            val webViewPackage = WebViewCompat.getCurrentWebViewPackage(context)
            if (webViewPackage != null) {
                val marketUri = Uri.Builder().apply {
                    scheme("market")
                    authority("details")
                    appendQueryParameter("id", webViewPackage.packageName)
                }.build()
                val referrerUri = Uri.Builder().apply {
                    scheme("android-app")
                    authority(context.packageName)
                }.build()

                val marketIntent = Intent(Intent.ACTION_VIEW).apply {
                    data = marketUri
                    putExtra(Intent.EXTRA_REFERRER, referrerUri)
                }

                // Only show button if the intent can be resolved
                if (marketIntent.resolveActivity(context.packageManager) != null) {
                    setNegativeButton(R.string.dialog_button_check_for_updates) { _, _ ->
                        startActivity(marketIntent)
                        requireActivity().finishAfterTransition()
                    }
                }
            }
            if (AndroidVersion.isAtLeastN) {
                setPositiveButton(R.string.dialog_button_open_settings) { _, _ ->
                    startActivity(Intent(Settings.ACTION_WEBVIEW_SETTINGS))
                    Toast.makeText(context, R.string.toast_reopen_after_change, Toast.LENGTH_LONG).show()
                    requireActivity().finishAfterTransition()
                }
            }
            setNeutralButton(R.string.dialog_button_ignore) { _, _ ->
                appPreferences.ignoreWebViewChecks = true
                // Re-initialize
                webView.initialize()
            }
        }.show()
    }

    private fun onSelectServer(error: Boolean = false) = runOnUiThread {
        SplashHandoff.release(fade = true)
        val activity = activity
        if (activity != null && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            val extras = when {
                error -> Bundle().apply {
                    putBoolean(Constants.FRAGMENT_CONNECT_EXTRA_ERROR, true)
                }
                else -> null
            }
            parentFragmentManager.replaceFragment<ConnectFragment>(extras)
        }
    }

    private fun reloadAfterRendererGone(deadView: WebView) {
        // Romeserver: das Bild vom Verlassen bleibt stehen, bis die Startanimation darunter läuft (kein Aufblitzen)
        if (isAdded && isVisible) activity?.let { SplashHandoff.coverWithShot(it) }
        (deadView.parent as? ViewGroup)?.removeView(deadView)
        runCatching { deadView.destroy() }
        if (!isAdded) return
        connected = false
        // (im Hintergrund darf die Ansicht nicht gewechselt werden – dann beim Zurückkommen, siehe onStart)
        if (parentFragmentManager.isStateSaved) { pendingRendererReload = true; return }
        parentFragmentManager.replaceFragment<WebViewFragment>(Bundle(requireArguments()))
    }

    private fun handleError() {
        connected = false
        onSelectServer(error = true)
    }

    override fun onShowFileChooser(intent: Intent, filePathCallback: ValueCallback<Array<Uri>>) {
        // eine noch offene Auswahl abschließen, sonst nimmt die WebView keine neue mehr an
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = filePathCallback
        fileChooserActivityLauncher.launch(intent)
    }

    /**
     * Romeserver: alle gewählten Dateien weitergeben.
     * FileChooserParams.parseResult liest nur Intent.data – bei Mehrfachauswahl stehen die Dateien aber in clipData,
     * dort kam bisher nur eine (oder keine) an.
     */
    private fun parseChosenFiles(resultCode: Int, data: Intent?): Array<Uri>? {
        if (resultCode != Activity.RESULT_OK || data == null) return null
        val clip = data.clipData
        if (clip != null && clip.itemCount > 0) {
            val uris = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
            if (uris.isNotEmpty()) return uris.toTypedArray()
        }
        return FileChooserParams.parseResult(resultCode, data)
    }
}

// Romeserver: Zurück nach längerer Zeit (siehe WebViewFragment.onStart)
private const val WAKE_CHECK_AFTER_MS = 60_000L
private const val WAKE_CHECK_DELAY_MS = 2_500L
private const val WAKE_CHECK_TIMEOUT_MS = 6_000L
private const val WAKE_CHECK_SCRIPT = "(function(){try{var b=document.querySelector('.rs-boot-held');" +
    "if(b&&document.visibilityState==='visible'&&typeof b.__rsWake==='function'){b.__rsWake();return 'w'}return 'ok'}catch(e){return 'e'}})()"

// Romeserver: erste Anmeldung
private const val LOGIN_WATCH_MS = 15 * 60_000L
private const val LOGIN_CHECK_MS = 1_500L
private const val RELOAD_AFTER_COVER_MS = 60L

@Volatile private var firstLoginReloaded = false

// Romeserver: Wechsel zur Offline-Seite
private const val OFFLINE_SWITCH_MS = 1_500L // so lange (nach geprüftem „offline“) bleibt die Seite noch stehen (war 4 s)
private const val RESUME_SETTLE_MS = 1_500L // nach dem Zurückkommen: erst die frische Prüfung abwarten
private const val OFFLINE_RECHECK_MS = 1_000L
private const val OFFLINE_FADE_MS = 260L
private const val OFFLINE_SCALE = 0.985f
private const val OFFLINE_GUARD_MS = 10_000L

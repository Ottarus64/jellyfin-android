package org.jellyfin.mobile

import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Color
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.view.OrientationEventListener
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withStarted
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.jellyfin.mobile.events.ActivityEventHandler
import org.jellyfin.mobile.events.SWITCH_SERVER_STACK
import org.jellyfin.mobile.player.cast.Chromecast
import org.jellyfin.mobile.player.cast.IChromecast
import org.jellyfin.mobile.player.ui.PlayerFragment
import org.jellyfin.mobile.romeserver.RomeserverTheme
import org.jellyfin.mobile.romeserver.RsUpdater
import org.jellyfin.mobile.romeserver.RsLangConductor
import org.jellyfin.mobile.romeserver.SplashHandoff
import org.jellyfin.mobile.romeserver.net.RsConnection
import org.jellyfin.mobile.romeserver.net.RsConnectionBanner
import org.jellyfin.mobile.setup.ConnectFragment
import org.jellyfin.mobile.utils.AndroidVersion
import org.jellyfin.mobile.utils.BackPressInterceptor
import org.jellyfin.mobile.utils.BluetoothPermissionHelper
import org.jellyfin.mobile.utils.Constants
import org.jellyfin.mobile.utils.PermissionRequestHelper
import org.jellyfin.mobile.utils.SmartOrientationListener
import org.jellyfin.mobile.utils.extensions.replaceFragment
import org.jellyfin.mobile.utils.isWebViewSupported
import org.jellyfin.mobile.webapp.RemotePlayerService
import org.jellyfin.mobile.webapp.WebViewFragment
import org.koin.android.ext.android.get
import org.koin.android.ext.android.inject
import org.koin.androidx.fragment.android.setupKoinFragmentFactory
import org.koin.androidx.viewmodel.ext.android.viewModel

class MainActivity : AppCompatActivity() {
    private val activityEventHandler: ActivityEventHandler = get()
    val mainViewModel: MainViewModel by viewModel()
    val bluetoothPermissionHelper: BluetoothPermissionHelper = BluetoothPermissionHelper(this, get())
    val chromecast: IChromecast = Chromecast()
    private val permissionRequestHelper: PermissionRequestHelper by inject()

    var serviceBinder: RemotePlayerService.ServiceBinder? = null
        private set
    private val serviceConnection: ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(componentName: ComponentName, binder: IBinder) {
            serviceBinder = binder as? RemotePlayerService.ServiceBinder
        }

        override fun onServiceDisconnected(componentName: ComponentName) {
            serviceBinder = null
        }
    }

    private val orientationListener: OrientationEventListener by lazy { SmartOrientationListener(this, keepUiPortrait = true) }

    // Romeserver: Ordner für Downloads wählen (aus den Einstellungen der Webseite)
    private val rsStoragePicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
        org.jellyfin.mobile.romeserver.RsAppPrefs.storagePicked(uri)
    }

    fun rsPickStorage() {
        val sm: org.jellyfin.mobile.app.StorageManager = get()
        try {
            rsStoragePicker.launch(sm.getStorageLocation()?.uri ?: sm.defaultStorageLocation)
        } catch (e: android.content.ActivityNotFoundException) {
            timber.log.Timber.e(e, "Keine Ordnerwahl verfügbar")
        }
    }

    /**
     * Passes back press events onto the currently visible [Fragment] if it implements the [BackPressInterceptor] interface.
     *
     * If the current fragment does not implement [BackPressInterceptor] or has decided not to intercept the event
     * (see result of [BackPressInterceptor.onInterceptBackPressed]), the topmost backstack entry will be popped.
     *
     * If there is no topmost backstack entry, the event will be passed onto the dispatcher's fallback handler.
     */
    private val onBackPressedCallback: OnBackPressedCallback.() -> Unit = callback@{
        val currentFragment = supportFragmentManager.findFragmentById(R.id.fragment_container)
        if (currentFragment is BackPressInterceptor && currentFragment.onInterceptBackPressed()) {
            // Top fragment handled back press
            return@callback
        }

        // This is the same default action as in Activity.onBackPressed
        if (!supportFragmentManager.isStateSaved && supportFragmentManager.popBackStackImmediate()) {
            // Removed fragment from back stack
            return@callback
        }

        // Let the system handle the back press
        isEnabled = false
        // Make sure that we *really* call the fallback handler
        assert(!onBackPressedDispatcher.hasEnabledCallbacks()) {
            "MainActivity should be the lowest onBackPressCallback"
        }
        onBackPressedDispatcher.onBackPressed()
        isEnabled = true // re-enable callback in case activity isn't finished
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Romeserver: ein Startbild bis zur fertigen Startseite (SplashHandoff)
        RomeserverTheme.init(this)
        RsLangConductor.init(this)
        // Romeserver: nach langer Pause wird die Seite im Hintergrund geschlossen – nicht, solange die Webseite etwas abspielt
        val selfRef = java.lang.ref.WeakReference(this)
        SplashHandoff.busyCheck = { selfRef.get()?.serviceBinder?.isPlaying == true }
        installSplashScreen().setOnExitAnimationListener { provider -> SplashHandoff.takeOver(this, provider) }
        setupKoinFragmentFactory()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // Romeserver: ruhige Fläche schon vor dem ersten Bild (auch, wenn Android kein Startbild zeigt – z. B. nach einem Update)
        SplashHandoff.coverAtStart(this)

        // Check WebView support
        if (!isWebViewSupported()) {
            AlertDialog.Builder(this).apply {
                setTitle(R.string.dialog_web_view_not_supported)
                setMessage(R.string.dialog_web_view_not_supported_message)
                setCancelable(false)
                if (AndroidVersion.isAtLeastN) {
                    setNeutralButton(R.string.dialog_button_open_settings) { _, _ ->
                        startActivity(Intent(Settings.ACTION_WEBVIEW_SETTINGS))
                        Toast.makeText(context, R.string.toast_reopen_after_change, Toast.LENGTH_LONG).show()
                        finishAfterTransition()
                    }
                }
                setNegativeButton(R.string.dialog_button_close_app) { _, _ ->
                    finishAfterTransition()
                }
            }.show()
            return
        }

        // Bind player service
        bindService(Intent(this, RemotePlayerService::class.java), serviceConnection, Service.BIND_AUTO_CREATE)

        // Subscribe to activity events
        with(activityEventHandler) { subscribe() }

        // Romeserver: Heimnetz/Tailscale – Hinweis oben und Serverwechsel beim Ein-/Ausschalten
        RsConnectionBanner(this, lifecycleScope)
        RsUpdater.init(this)
        RsUpdater.installHook = { aborted -> selfRef.get()?.let { if (aborted) SplashHandoff.updateAborted(it) else SplashHandoff.beforeUpdate(it) } }
        RsConnection.switchServerHook = { hostname ->
            // ruhiger Grund, bis das Startbild der Webseite unter der neuen Adresse steht (sonst: leer → Startbild springt)
            SplashHandoff.cover(this)
            lifecycleScope.launch { mainViewModel.switchServer(hostname) }
        }

        // Load UI
        lifecycleScope.launch {
            mainViewModel.serverState.collectLatest { state ->
                lifecycle.withStarted {
                    handleServerState(state)
                }
            }
        }

        // Handle back presses
        onBackPressedDispatcher.addCallback(this, onBackPressed = onBackPressedCallback)

        // Setup Chromecast
        chromecast.initializePlugin(this)
    }

    override fun onPause() {
        super.onPause()
        // Romeserver: Bild vom Verlassen merken (falls Android die WebView im Hintergrund beendet → nahtlos weiter)
        if (supportFragmentManager.findFragmentById(R.id.fragment_container) is WebViewFragment) SplashHandoff.captureOnLeave(this)
    }

    override fun onResume() {
        super.onResume()
        // Romeserver: zurück aus „Unbekannte Apps installieren“ → Update geht weiter; Meldung „aktualisiert“ weg
        RsUpdater.onResume()
        RsUpdater.clearNotice()
    }

    override fun onStart() {
        super.onStart()
        orientationListener.enable()
        RsConnection.onForeground()
        SplashHandoff.onStart()
        // Romeserver: nach langer Pause liegt der Startbild-Grund schon, bevor Android das erste Bild zeigt
        SplashHandoff.onForeground(this, webVisible())
        // Romeserver: sonst das erste Bild erst, wenn die WebView ihren Inhalt wieder hat (kein dunkles Blitzen)
        if (webVisible()) SplashHandoff.holdFirstFrame(this)
    }

    private fun handleServerState(state: ServerState) {
        with(supportFragmentManager) {
            val currentFragment = findFragmentById(R.id.fragment_container)
            when (state) {
                ServerState.Pending -> {
                    // TODO add loading indicator
                }
                is ServerState.Unset -> {
                    SplashHandoff.release(fade = true)
                    if (currentFragment !is ConnectFragment) {
                        replaceFragment<ConnectFragment>()
                    }
                }
                is ServerState.Available -> {
                    // Romeserver: Serverwahl lag über der Seite (Einstellungen → Server wechseln)
                    if (currentFragment is ConnectFragment && backStackEntryCount > 0 && !isStateSaved) {
                        val below = fragments.firstOrNull { it is WebViewFragment } as? WebViewFragment
                        if (below != null && below.server.id == state.server.id) {
                            // derselbe Server: einfach zurück – angemeldet wie vorher, nichts lädt neu
                            popBackStack(SWITCH_SERVER_STACK, FragmentManager.POP_BACK_STACK_INCLUSIVE)
                            return
                        }
                        SplashHandoff.cover(this@MainActivity)
                        popBackStackImmediate(SWITCH_SERVER_STACK, FragmentManager.POP_BACK_STACK_INCLUSIVE)
                        replaceFragment<WebViewFragment>(
                            Bundle().apply {
                                putParcelable(Constants.FRAGMENT_WEB_VIEW_EXTRA_SERVER, state.server)
                            },
                        )
                        return
                    }
                    // Romeserver: von „Mit Server verbinden“ zur Webseite – ruhiger Grund, bis deren Startbild steht
                    if (currentFragment is ConnectFragment) SplashHandoff.cover(this@MainActivity)
                    if (currentFragment !is WebViewFragment || currentFragment.server != state.server) {
                        replaceFragment<WebViewFragment>(
                            Bundle().apply {
                                putParcelable(Constants.FRAGMENT_WEB_VIEW_EXTRA_SERVER, state.server)
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        permissionRequestHelper.handleRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        for (fragment in supportFragmentManager.fragments) {
            if (fragment is PlayerFragment && fragment.isVisible) {
                fragment.onUserLeaveHint()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        SplashHandoff.releaseFirstFrame()
        orientationListener.disable()
        SplashHandoff.onBackground(this, webVisible())
    }

    private fun webVisible() = supportFragmentManager.findFragmentById(R.id.fragment_container) is WebViewFragment

    override fun onDestroy() {
        unbindService(serviceConnection)
        chromecast.destroy()
        super.onDestroy()
    }
}


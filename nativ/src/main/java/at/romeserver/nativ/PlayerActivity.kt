package at.romeserver.nativ

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

/** Schlichter Player für die Probe: Datei direkt abspielen, Stelle merken (meldet Start/Fortschritt/Ende an Jellyfin) */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var api: Api
    private var player: ExoPlayer? = null
    private var itemId = ""
    private var sourceId: String? = null
    private val playSession = UUID.randomUUID().toString()
    private var started = false
    private var ticker: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        api = Api(Session(applicationContext))
        itemId = intent.getStringExtra("id") ?: run { finish(); return }
        val startMs = intent.getLongExtra("ticks", 0L) / 10_000L
        val title = intent.getStringExtra("title") ?: ""

        val renderers = DefaultRenderersFactory(this).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
        val p = ExoPlayer.Builder(this, renderers).build()
        player = p
        // Ton & Untertitel wie auf der Detailseite gewählt (Sprache der Spur)
        val aLang = intent.getStringExtra("aLang")
        val sLang = intent.getStringExtra("sLang")
        val sOff = intent.getBooleanExtra("sOff", false)
        if (aLang != null || sLang != null || sOff) {
            val b = p.trackSelectionParameters.buildUpon()
            if (aLang != null) b.setPreferredAudioLanguage(aLang)
            if (sOff) b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            else if (sLang != null) b.setPreferredTextLanguage(sLang).setSelectUndeterminedTextLanguage(true)
            p.trackSelectionParameters = b.build()
        }
        val view = PlayerView(this).apply {
            this.player = p
            keepScreenOn = true
            setShowNextButton(false)
            setShowPreviousButton(false)
            setBackgroundColor(android.graphics.Color.BLACK)
        }
        setContentView(view)

        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && !started) {
                    started = true
                    scope.launch { api.reportStart(itemId, sourceId, p.currentPosition * 10_000L, playSession) }
                }
                if (state == Player.STATE_ENDED) finish()
            }

            override fun onPlayerError(error: PlaybackException) {
                android.widget.Toast.makeText(this@PlayerActivity, "Abspielen nicht möglich: " + error.errorCodeName, android.widget.Toast.LENGTH_LONG).show()
            }
        })

        scope.launch {
            val full = runCatching { api.item(itemId) }.getOrNull()
            sourceId = full?.mediaSources?.firstOrNull()?.id
            val media = MediaItem.Builder()
                .setUri(api.streamUrl(itemId, sourceId))
                .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
                .build()
            p.setMediaItem(media, startMs)
            p.prepare()
            p.play()
            ticker = scope.launch {
                while (isActive) {
                    delay(10_000)
                    val pl = player ?: break
                    api.reportProgress(itemId, sourceId, pl.currentPosition * 10_000L, !pl.isPlaying, playSession)
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        player?.let { pl ->
            pl.pause()
            val pos = pl.currentPosition * 10_000L
            scope.launch { api.reportProgress(itemId, sourceId, pos, true, playSession) }
        }
    }

    override fun onDestroy() {
        ticker?.cancel()
        val pl = player
        player = null
        if (pl != null) {
            val pos = pl.currentPosition * 10_000L
            pl.release()
            // Ende melden – eigener kurzer Ablauf, damit es auch nach dem Schließen ankommt
            CoroutineScope(Dispatchers.IO).launch { api.reportStop(itemId, sourceId, pos, playSession) }
        }
        scope.cancel()
        super.onDestroy()
    }
}

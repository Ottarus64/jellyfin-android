package org.jellyfin.mobile.player.ui

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.OrientationEventListener
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
import android.widget.ImageButton
import androidx.annotation.RequiresApi
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.view.setPadding
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.widget.AssSubtitleView
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.jellyfin.mobile.R
import org.jellyfin.mobile.app.AppPreferences
import org.jellyfin.mobile.databinding.ExoPlayerControlViewBinding
import org.jellyfin.mobile.databinding.FragmentPlayerBinding
import org.jellyfin.mobile.player.PlayerException
import org.jellyfin.mobile.player.PlayerViewModel
import org.jellyfin.mobile.player.interaction.PlayOptions
import org.jellyfin.mobile.player.interaction.PlayerWebPreferences
import org.jellyfin.mobile.player.source.itemDisplayName
import org.jellyfin.mobile.player.ui.playermenuhelper.PlayerMenuHelper
import org.jellyfin.mobile.romeserver.RomeserverTheme
import org.jellyfin.mobile.romeserver.RsSubStyle
import org.jellyfin.mobile.utils.AndroidVersion
import org.jellyfin.mobile.utils.BackPressInterceptor
import org.jellyfin.mobile.utils.Constants
import org.jellyfin.mobile.utils.Constants.DEFAULT_CONTROLS_TIMEOUT_MS
import org.jellyfin.mobile.utils.Constants.PIP_MAX_RATIONAL
import org.jellyfin.mobile.utils.Constants.PIP_MIN_RATIONAL
import org.jellyfin.mobile.utils.SmartOrientationListener
import org.jellyfin.mobile.utils.brightness
import org.jellyfin.mobile.utils.extensions.aspectRational
import org.jellyfin.mobile.utils.extensions.getParcelableCompat
import org.jellyfin.mobile.utils.extensions.isLandscape
import org.jellyfin.mobile.utils.extensions.keepScreenOn
import org.jellyfin.mobile.utils.extensions.rsUiOrientation
import org.jellyfin.mobile.utils.toast
import org.jellyfin.sdk.model.api.MediaSegmentDto
import org.jellyfin.sdk.model.api.MediaStream
import org.koin.android.ext.android.inject
import kotlin.math.max
import kotlin.math.pow
import androidx.media3.ui.R as Media3R

@Suppress("TooManyFunctions")
class PlayerFragment : Fragment(), BackPressInterceptor {
    private val appPreferences: AppPreferences by inject()
    private val assHandler: AssHandler by inject()
    private val viewModel: PlayerViewModel by viewModels()
    private var _playerBinding: FragmentPlayerBinding? = null
    private val playerBinding: FragmentPlayerBinding get() = _playerBinding!!
    private val playerView: PlayerView get() = playerBinding.playerView
    private val playerOverlay: View get() = playerBinding.playerOverlay
    private val loadingIndicator: View get() = playerBinding.loadingIndicator
    private var _playerControlsBinding: ExoPlayerControlViewBinding? = null
    private val playerControlsBinding: ExoPlayerControlViewBinding get() = _playerControlsBinding!!
    private val playerControlsView: View get() = playerControlsBinding.root
    private val toolbar: Toolbar get() = playerControlsBinding.toolbar
    private val fullscreenSwitcher: ImageButton get() = playerControlsBinding.fullscreenSwitcher
    private var playerMenus: PlayerMenus? = null

    /** Romeserver: Folgenliste im Player (Folgen der laufenden Staffel) */
    private var playerEpisodes: PlayerEpisodes? = null
    private val episodesBack = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { playerEpisodes?.hide() }
    }

    private lateinit var playerFullscreenHelper: PlayerFullscreenHelper
    lateinit var playerLockScreenHelper: PlayerLockScreenHelper
    lateinit var playerGestureHelper: PlayerGestureHelper

    private val currentVideoStream: MediaStream?
        get() = viewModel.mediaSourceOrNull?.selectedVideoStream

    /**
     * Listener that watches the current device orientation.
     * It makes sure that the orientation sensor can still be used (if enabled)
     * after toggling the orientation through the fullscreen button.
     *
     * If the requestedOrientation was reset directly after setting it in the fullscreenSwitcher click handler,
     * the orientation would get reverted before the user had any chance to rotate the device to the desired position.
     */
    private val orientationListener: OrientationEventListener by lazy { SmartOrientationListener(requireActivity()) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val window = requireActivity().window
        playerFullscreenHelper = PlayerFullscreenHelper(window)
        // Romeserver: die Oberfläche steht am Handy fest hochkant – im Player wieder frei drehen (wie bisher)
        if (requireActivity().requestedOrientation == requireActivity().rsUiOrientation()) {
            requireActivity().requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }

        // Observe ViewModel
        viewModel.player.observe(this) { player ->
            playerView.player = player
            // Automatically close fragment, unless we're in PiP mode
            if (player == null && !(AndroidVersion.isAtLeastN && requireActivity().isInPictureInPictureMode)) {
                parentFragmentManager.popBackStack()
            }
        }
        viewModel.playerState.observe(this) { playerState ->
            val isPlaying = viewModel.playerOrNull?.isPlaying == true
            requireActivity().window.keepScreenOn = isPlaying
            // Romeserver: kein Ladekreis im Intro und beim Übergang vom Intro zum Video (das letzte Bild bleibt stehen)
            if (playerState == Player.STATE_READY && introHandover) {
                introHandover = false
                finishIntroHandover()
            }
            loadingIndicator.isVisible = playerState == Player.STATE_BUFFERING && !introPlaying && !introHandover
        }
        viewModel.decoderType.observe(this) { type ->
            playerMenus?.updatedSelectedDecoder(type)
        }
        viewModel.error.observe(this) { message ->
            val safeMessage = message.ifEmpty { requireContext().getString(R.string.player_error_unspecific_exception) }
            requireContext().toast(safeMessage)
        }
        viewModel.queueManager.currentMediaSource.observe(this) { mediaSource ->
            if (mediaSource.selectedVideoStream?.isLandscape == false) {
                // For portrait videos, immediately enable fullscreen
                playerFullscreenHelper.enableFullscreen()
            } else if (appPreferences.exoPlayerStartLandscapeVideoInLandscape) {
                // Auto-switch to landscape for landscape videos if enabled
                requireActivity().requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }

            // Romeserver: Intro ohne Steuerelemente, nur mit Hinweis unten
            setIntroMode(viewModel.queueManager.isIntro(mediaSource))

            // Update title and player menus
            // (Romeserver: im Intro schon der Titel des eigentlichen Videos – das Intro gehört dazu)
            val main = if (introPlaying) viewModel.queueManager.introMainItem.value else null
            toolbar.title = main?.let { itemDisplayName(requireContext(), it) } ?: mediaSource.getName(requireContext())
            playerMenus?.onQueueItemChanged(mediaSource, viewModel.queueManager.hasNext())
            applyPlayerColors(main ?: mediaSource.item)
            // Romeserver: Folgenliste – Knopf nur bei Folgen einer Serie (gestreamt), Hervorhebung nachziehen
            val epItem = main ?: mediaSource.item
            _playerControlsBinding?.episodesButton?.isVisible =
                playerEpisodes?.availableFor(epItem, mediaSource is org.jellyfin.mobile.player.source.RemoteJellyfinMediaSource) == true
            playerEpisodes?.onItemChanged(epItem)
        }
        // Romeserver: Eintrag des eigentlichen Videos ist da → Titel in der Leiste (im Intro) und Farben (Dynamisch)
        viewModel.queueManager.introMainItem.observe(this) { item ->
            if (item == null || !introPlaying) return@observe
            toolbar.title = itemDisplayName(requireContext(), item)
            applyPlayerColors(item)
        }

        // Handle fragment arguments, extract playback options and start playback
        lifecycleScope.launch {
            val context = requireContext()
            val playOptions = requireArguments().getParcelableCompat<PlayOptions>(Constants.EXTRA_MEDIA_PLAY_OPTIONS)
            val preferences = requireArguments().getParcelableCompat<PlayerWebPreferences>(Constants.EXTRA_WEB_PREFERENCES)
            if (playOptions == null) {
                context.toast(R.string.player_error_invalid_play_options)
                return@launch
            }
            when (viewModel.queueManager.initializePlaybackQueue(playOptions, preferences)) {
                is PlayerException.InvalidPlayOptions -> context.toast(R.string.player_error_invalid_play_options)
                is PlayerException.NetworkFailure -> context.toast(R.string.player_error_network_failure)
                is PlayerException.UnsupportedContent -> context.toast(R.string.player_error_unsupported_content)
                null -> Unit // success
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _playerBinding = FragmentPlayerBinding.inflate(layoutInflater)
        _playerControlsBinding = ExoPlayerControlViewBinding.bind(playerBinding.root.findViewById(R.id.player_controls))
        return playerBinding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Insets handling
        ViewCompat.setOnApplyWindowInsetsListener(playerBinding.root) { _, insets ->
            playerFullscreenHelper.onWindowInsetsChanged(insets)

            val systemInsets = when {
                AndroidVersion.isAtLeastR -> insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars())
                else -> insets.getInsets(WindowInsetsCompat.Type.systemBars())
            }
            // Romeserver: links und rechts gleich viel Abstand (der größere von beiden). Bisher nur auf der Seite der Kamera –
            // Wiedergabe-Knopf und Steuerung saßen dadurch rechts neben der Bildmitte, die Ladeanzeige (anders eingerückt) daneben
            val side = max(
                max(insets.displayCutout?.safeInsetLeft ?: 0, systemInsets.left),
                max(insets.displayCutout?.safeInsetRight ?: 0, systemInsets.right),
            )
            if (playerFullscreenHelper.isFullscreen) {
                playerView.setPadding(0)
                playerControlsView.updatePadding(
                    left = side,
                    top = max(insets.displayCutout?.safeInsetTop ?: 0, systemInsets.top),
                    right = side,
                    bottom = max(insets.displayCutout?.safeInsetBottom ?: 0, systemInsets.bottom),
                )
            } else {
                playerView.updatePadding(
                    left = systemInsets.left,
                    top = systemInsets.top,
                    right = systemInsets.right,
                    bottom = systemInsets.bottom,
                )
                playerControlsView.setPadding(0) // Padding is handled by PlayerView
            }
            playerOverlay.updatePadding(
                left = side,
                top = systemInsets.top,
                right = side,
                bottom = systemInsets.bottom,
            )

            // Update fullscreen switcher icon
            val fullscreenDrawable = when {
                playerFullscreenHelper.isFullscreen -> R.drawable.ic_fullscreen_exit_white_32dp
                else -> R.drawable.ic_fullscreen_enter_white_32dp
            }
            fullscreenSwitcher.setImageResource(fullscreenDrawable)

            insets
        }

        // Handle toolbar back button
        toolbar.setNavigationOnClickListener { parentFragmentManager.popBackStack() }

        // Create playback menus
        playerMenus = PlayerMenus(this, playerBinding, playerControlsBinding)

        // Romeserver: Folgenliste – liegt über allem; der Knopf unten rechts öffnet sie
        playerEpisodes = PlayerEpisodes(this).also { it.attach(playerBinding.root) }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, episodesBack)
        playerControlsBinding.episodesButton.setOnClickListener { openEpisodes() }
        playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                playerMenus?.onControllerVisibilityChanged(visibility == View.VISIBLE)
            },
        )

        // Romeserver: Farben der gewählten Theme-Farbe (von der Webseite gemeldet) bzw. der Player-Farbe
        RomeserverTheme.applyToPlayer(playerBinding, playerControlsBinding, viewModel.queueManager.getCurrentMediaSourceOrNull()?.item)
        // Romeserver: gemerkte Helligkeit – Steuerung gleich passend gedämpft
        playerBinding.root.post { onWindowBrightnessChanged() }

        // Set controller timeout
        suppressControllerAutoHide(false)

        // Disable controller animations
        playerView.setControllerAnimationEnabled(false)

        if (appPreferences.exoPlayerDirectPlayAss) {
            playerView.subtitleView?.apply {
                addView(AssSubtitleView(this.context, assHandler))
            }
        }

        // Romeserver: Untertitel-Stil aus den Einstellungen
        playerView.subtitleView?.let { RsSubStyle.apply(it) }

        playerLockScreenHelper = PlayerLockScreenHelper(this, playerBinding, orientationListener)
        playerGestureHelper = PlayerGestureHelper(this, playerBinding, playerLockScreenHelper)

        // Handle fullscreen switcher
        fullscreenSwitcher.setOnClickListener {
            toggleFullscreen()
        }
    }

    override fun onStart() {
        super.onStart()
        orientationListener.enable()
    }

    override fun onResume() {
        super.onResume()

        // When returning from another app, fullscreen mode for landscape orientation has to be set again
        if (isLandscape()) {
            playerFullscreenHelper.enableFullscreen()
        }

        // If playback ended during picture in picture we'll return to the main app when PiP is closed
        if (viewModel.playerOrNull == null) {
            parentFragmentManager.popBackStack()
        }
    }

    /**
     * Handle current orientation and update fullscreen state and switcher icon
     */
    private fun updateFullscreenState(configuration: Configuration) {
        // Do not handle any orientation changes while being in Picture-in-Picture mode
        if (AndroidVersion.isAtLeastN && activity?.isInPictureInPictureMode == true) {
            return
        }

        when {
            isLandscape(configuration) -> {
                // Landscape orientation is always fullscreen
                playerFullscreenHelper.enableFullscreen()
            }
            currentVideoStream?.isLandscape != false -> {
                // Disable fullscreen for landscape video in portrait orientation
                playerFullscreenHelper.disableFullscreen()
            }
        }
    }

    /**
     * Toggle fullscreen.
     *
     * If playing a portrait video, this just hides the status and navigation bars.
     * For landscape videos, additionally the screen gets rotated.
     */
    private fun toggleFullscreen() {
        val videoTrack = currentVideoStream
        if (videoTrack == null || videoTrack.isLandscape) {
            val current = resources.configuration.orientation
            requireActivity().requestedOrientation = when (current) {
                Configuration.ORIENTATION_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            // No need to call playerFullscreenHelper in this case,
            // since the configuration change triggers updateFullscreenState,
            // which does it for us.
        } else {
            playerFullscreenHelper.toggleFullscreen()
        }
    }

    /**
     * Romeserver: läuft gerade ein Intro (Vorspann aus dem Kino-Modus)?
     * Es läuft wie ein Teil des eigentlichen Videos: Steuerung wie immer (anhalten, zurück …), oben in der Leiste steht schon
     * der Titel des eigentlichen Videos – zu sehen nur, wenn man die Steuerung aufmacht. Kein Ladekreis beim Übergang.
     */
    var introPlaying = false
        private set
    private var introHandover = false

    private fun setIntroMode(intro: Boolean) {
        if (_playerBinding == null || intro == introPlaying) return
        introPlaying = intro
        // Steuerung im Intro: oben der Titel (siehe Beobachter), unten statt Zeitleiste und Zeiten der Hinweis
        val controls = playerControlsBinding
        listOf(controls.seekBarContainer, controls.exoPosition, controls.exoDuration).forEach { it.isInvisible = intro }
        controls.introControlsLabel.isVisible = intro
        if (intro) {
            // startet ganz normal: Steuerung zu, und sie geht von selbst auch nicht auf (erst wenn man tippt)
            playerView.controllerAutoShow = false
            playerView.hideController()
        } else {
            // Übergang zum eigentlichen Video: Steuerung bleibt, wie sie am Ende des Intros war (auf oder zu)
            introHandover = true
            handoverControllerVisible = playerView.isControllerFullyVisible
            loadingIndicator.isVisible = false
            // (Notbremse, falls kein neues „bereit“ mehr kommt)
            playerView.postDelayed({
                if (_playerBinding != null && introHandover) {
                    introHandover = false
                    finishIntroHandover()
                }
            }, INTRO_HANDOVER_MAX_MS)
        }
    }

    private var handoverControllerVisible = false

    /** erstes fertiges Bild nach dem Intro: Zustand der Steuerung wie am Ende des Intros, dann wieder wie immer */
    private fun finishIntroHandover() {
        if (handoverControllerVisible) playerView.showController() else playerView.hideController()
        playerView.controllerAutoShow = true
    }

    /** Romeserver: Player-Farbe für diesen Titel (Automatisch, Dynamisch oder fest) */
    private fun applyPlayerColors(item: org.jellyfin.sdk.model.api.BaseItemDto?) {
        val binding = _playerBinding ?: return
        val controls = _playerControlsBinding ?: return
        RomeserverTheme.applyToPlayer(binding, controls, item)
    }

    /**
     * Romeserver: Helligkeit per Wischen heller als üblich → der Bildschirm wird insgesamt heller, auch die (weißen) Steuerelemente.
     * Damit nur das Bild heller wirkt, werden Steuerung, Knöpfe und Hinweise im selben Maß abgedunkelt – sie bleiben so hell wie vorher.
     */
    private var baseBrightness = -1f

    fun onWindowBrightnessChanged() {
        val binding = _playerBinding ?: return
        val activity = activity ?: return
        systemBrightness()
        val cur = activity.window.attributes.screenBrightness
        val k = if (cur < 0f || cur <= baseBrightness) 1f else (baseBrightness / cur).toDouble().pow(0.8).toFloat().coerceIn(0.38f, 1f)
        // (auch die Untertitel: sie bleiben so hell wie der Bildschirm sonst – heller wird nur das Bild)
        val targets = listOfNotNull(playerControlsView, binding.skipSegmentButton, binding.playbackInfo, binding.unlockScreenButton, playerView.subtitleView)
        targets.forEach { view -> dimView(view, k) }
    }

    /**
     * Romeserver: Helligkeit gilt nur für das Bild. Heller als der Bildschirm sonst → Bildschirm heller, Untertitel und Steuerung
     * gleich viel abgedunkelt (siehe oben). Dunkler → der Bildschirm bleibt, wie er ist, und nur das Bild wird über eine
     * schwarze Fläche zwischen Video und Untertiteln abgedunkelt – die Untertitel bleiben gut lesbar.
     */
    private var videoDim: View? = null

    private fun systemBrightness(): Float {
        val activity = activity ?: return 0.5f
        if (baseBrightness < 0f) {
            baseBrightness = runCatching {
                android.provider.Settings.System.getInt(activity.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f
            }.getOrDefault(0.5f).coerceIn(0.05f, 1f)
        }
        return baseBrightness
    }

    private fun setVideoDim(alpha: Float) {
        val a = alpha.coerceIn(0f, 0.97f)
        var dim = videoDim
        if (dim == null || dim.parent == null) {
            if (a <= 0f) return
            val frame = playerView.findViewById<ViewGroup>(androidx.media3.ui.R.id.exo_content_frame) ?: return
            dim = View(requireContext()).apply {
                setBackgroundColor(android.graphics.Color.BLACK)
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val sub = playerView.subtitleView
            val at = if (sub != null && sub.parent === frame) frame.indexOfChild(sub) else frame.childCount
            frame.addView(dim, at, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            videoDim = dim
        }
        dim.alpha = a
        dim.isVisible = a > 0f
    }

    /** Helligkeit des Bildes (linear, 0…1), wie gerade eingestellt */
    fun videoBrightness(): Float {
        val activity = activity ?: return 0.5f
        val base = systemBrightness()
        val cur = activity.window.attributes.screenBrightness
        val dim = videoDim?.takeIf { it.parent != null && it.isVisible }?.alpha ?: 0f
        return if (cur >= 0f) cur else base * (1f - dim)
    }

    fun applyVideoBrightness(linear: Float) {
        val activity = activity ?: return
        val base = systemBrightness()
        val v = linear.coerceIn(0f, 1f)
        if (v >= base) {
            activity.window.attributes = activity.window.attributes.apply { screenBrightness = v }
            setVideoDim(0f)
        } else {
            activity.window.attributes = activity.window.attributes.apply { screenBrightness = BRIGHTNESS_OVERRIDE_NONE }
            setVideoDim(1f - v / base)
        }
        onWindowBrightnessChanged()
    }

    private fun dimView(view: View, k: Float) {
        if (k >= 0.995f) {
            if (view.layerType != View.LAYER_TYPE_NONE) view.setLayerType(View.LAYER_TYPE_NONE, null)
            return
        }
        val paint = android.graphics.Paint().apply {
            colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setScale(k, k, k, 1f) })
        }
        view.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
    }

    /**
     * If true, the player controls will show indefinitely
     */
    fun suppressControllerAutoHide(suppress: Boolean) {
        playerView.controllerShowTimeoutMs = if (suppress) -1 else DEFAULT_CONTROLS_TIMEOUT_MS
    }

    fun isLandscape(configuration: Configuration = resources.configuration) =
        configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    fun onRewind() = viewModel.rewind()

    fun onFastForward() = viewModel.fastForward()

    fun onSeekByOffset(offsetMs: Long) = viewModel.seekByOffset(offsetMs)

    fun onPreviousChapter() = viewModel.previousChapter()

    fun onNextChapter() = viewModel.nextChapter()

    /**
     * @param callback called if track selection was successful and UI needs to be updated
     */
    fun onAudioTrackSelected(index: Int, callback: TrackSelectionCallback): Job = lifecycleScope.launch {
        if (viewModel.trackSelectionHelper.selectAudioTrack(index)) {
            callback.onTrackSelected(true)
        }
    }

    /**
     * @param callback called if track selection was successful and UI needs to be updated
     */
    fun onSubtitleSelected(index: Int, callback: TrackSelectionCallback): Job = lifecycleScope.launch {
        if (viewModel.trackSelectionHelper.selectSubtitleTrack(index)) {
            callback.onTrackSelected(true)
        }
    }

    /**
     * Toggle subtitles, selecting the first by [MediaStream.index] if there are multiple.
     *
     * @return true if subtitles are enabled now, false if not
     */
    fun toggleSubtitles(callback: TrackSelectionCallback) = lifecycleScope.launch {
        callback.onTrackSelected(viewModel.trackSelectionHelper.toggleSubtitles())
    }

    fun onBitrateChanged(bitrate: Int?, callback: TrackSelectionCallback) = lifecycleScope.launch {
        callback.onTrackSelected(viewModel.changeBitrate(bitrate))
    }

    /**
     * @return true if the playback speed was changed
     */
    fun onSpeedSelected(speed: Float): Boolean {
        return viewModel.setPlaybackSpeed(speed)
    }

    fun onPressSpeedUp(isPressing: Boolean): Boolean {
        return viewModel.setPressSpeedUp(isPressing, Constants.HOLD_SPEEDUP_MULTIPLIER)
    }

    fun onDecoderSelected(type: DecoderType) {
        viewModel.updateDecoderType(type)
    }

    fun onSkipToPrevious() {
        viewModel.skipToPrevious()
    }

    fun onSkipToNext() {
        viewModel.skipToNext()
    }

    fun onSkipMediaSegment(mediaSegmentDto: MediaSegmentDto?) {
        viewModel.skipMediaSegment(mediaSegmentDto)
    }

    fun onPopupDismissed() {
        if (!AndroidVersion.isAtLeastR) {
            updateFullscreenState(resources.configuration)
        }
    }

    fun onUserLeaveHint() {
        if (AndroidVersion.isAtLeastN && viewModel.playerOrNull != null) {
            requireActivity().enterPictureInPicture()
        }
    }

    @Suppress("NestedBlockDepth")
    @RequiresApi(Build.VERSION_CODES.N)
    private fun Activity.enterPictureInPicture() {
        if (AndroidVersion.isAtLeastO) {
            val params = PictureInPictureParams.Builder().apply {
                val aspectRational = currentVideoStream?.aspectRational?.let { aspectRational ->
                    when {
                        aspectRational < PIP_MIN_RATIONAL -> PIP_MIN_RATIONAL
                        aspectRational > PIP_MAX_RATIONAL -> PIP_MAX_RATIONAL
                        else -> aspectRational
                    }
                }
                setAspectRatio(aspectRational)
                val contentFrame: View = playerView.findViewById(Media3R.id.exo_content_frame)
                val contentRect = with(contentFrame) {
                    val (x, y) = intArrayOf(0, 0).also(::getLocationInWindow)
                    Rect(x, y, x + width, y + height)
                }
                setSourceRectHint(contentRect)
            }.build()
            enterPictureInPictureMode(params)
        } else {
            @Suppress("DEPRECATION")
            enterPictureInPictureMode()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean) {
        playerView.useController = !isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            playerMenus?.dismissPlaybackInfo()
            playerLockScreenHelper.hideUnlockButton()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Handler(Looper.getMainLooper()).post {
            if (!isAdded) return@post

            updateFullscreenState(newConfig)
            playerGestureHelper.handleConfiguration(newConfig)
        }
    }

    override fun onStop() {
        super.onStop()
        orientationListener.disable()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        // Detach player from PlayerView
        playerView.player = null

        // Set binding references to null
        _playerBinding = null
        _playerControlsBinding = null
        playerMenus = null
        playerEpisodes = null
        episodesBack.isEnabled = false
    }

    // ---- Romeserver: Folgenliste ----
    private fun openEpisodes() {
        val src = viewModel.queueManager.getCurrentMediaSourceOrNull() ?: return
        val item = (if (introPlaying) viewModel.queueManager.introMainItem.value else null) ?: src.item ?: return
        val list = playerEpisodes ?: return
        list.show(item)
        episodesBack.isEnabled = true
        // Steuerung im selben Takt ausblenden, in dem die Liste samt Abdunkeln einblendet (Überblenden) – vorher war sie sofort weg,
        // und für ein paar Bilder stand das Video ganz ohne Abdunkeln da, bevor die Liste kam (blitzte hell auf)
        val cv = playerControlsView
        cv.animate().cancel()
        cv.postOnAnimation {
            if (_playerBinding == null) return@postOnAnimation
            cv.animate().alpha(0f).setDuration(PlayerEpisodes.FADE_MS.toLong()).setInterpolator(android.view.animation.LinearInterpolator())
                .withEndAction {
                    if (_playerBinding == null) return@withEndAction
                    if (playerEpisodes?.isOpen == true) playerView.hideController()
                    cv.alpha = 1f
                }.start()
        }
    }

    /** von [PlayerEpisodes]: geschlossen → Steuerung wieder zeigen (weich, im selben Takt wie die Liste ausblendet) */
    fun onEpisodesClosed() {
        episodesBack.isEnabled = false
        if (_playerBinding == null) return
        val cv = playerControlsView
        cv.animate().cancel()
        cv.alpha = 0f
        playerView.showController()
        cv.animate().alpha(1f).setDuration(PlayerEpisodes.FADE_MS.toLong()).setInterpolator(android.view.animation.LinearInterpolator()).withEndAction(null).start()
    }

    /** von [PlayerEpisodes]: Folge gewählt */
    fun playEpisodeFromList(ids: List<java.util.UUID>, index: Int, startTime: kotlin.time.Duration?) {
        episodesBack.isEnabled = false
        if (_playerBinding != null) { playerControlsView.animate().cancel(); playerView.hideController(); playerControlsView.alpha = 1f }
        lifecycleScope.launch { viewModel.queueManager.playFromList(ids, index, startTime) }
    }

    override fun onDestroy() {
        super.onDestroy()
        with(requireActivity()) {
            // Reset screen orientation (Romeserver: Oberfläche am Handy wieder hochkant)
            requestedOrientation = rsUiOrientation()
            playerFullscreenHelper.disableFullscreen()
            // Reset screen brightness
            window.brightness = BRIGHTNESS_OVERRIDE_NONE
        }
    }

    fun setPlayerMenuHelper(menuHelper: PlayerMenuHelper) {
        viewModel.setPlayerMenuHelper(menuHelper)
    }

    private companion object {
        const val INTRO_HANDOVER_MAX_MS = 5_000L
    }

}

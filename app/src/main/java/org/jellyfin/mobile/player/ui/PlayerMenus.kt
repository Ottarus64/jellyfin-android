package org.jellyfin.mobile.player.ui

import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.widget.AppCompatImageView
import androidx.appcompat.widget.AppCompatTextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.TimeBar
import org.jellyfin.mobile.R
import org.jellyfin.mobile.databinding.ExoPlayerControlViewBinding
import org.jellyfin.mobile.databinding.FragmentPlayerBinding
import org.jellyfin.mobile.player.qualityoptions.QualityOptionsProvider
import org.jellyfin.mobile.player.source.JellyfinMediaSource
import org.jellyfin.mobile.player.source.LocalJellyfinMediaSource
import org.jellyfin.mobile.player.source.RemoteJellyfinMediaSource
import org.jellyfin.mobile.player.ui.playermenuhelper.PlayerMenuHelper
import org.jellyfin.mobile.player.ui.playermenuhelper.SkipMediaSegmentButton
import org.jellyfin.sdk.model.api.ChapterInfo
import org.jellyfin.sdk.model.api.MediaStream
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.Locale

/**
 *  Provides a menu UI for audio, subtitle and video stream selection
 */
class PlayerMenus(
    private val fragment: PlayerFragment,
    private val playerBinding: FragmentPlayerBinding,
    private val playerControlsBinding: ExoPlayerControlViewBinding,
) : KoinComponent {

    private val context = playerBinding.root.context
    private val qualityOptionsProvider: QualityOptionsProvider by inject()
    private val playPauseContainer: View by playerControlsBinding::playPauseContainer
    private val previousButton: View by playerControlsBinding::previousButton
    private val nextButton: View by playerControlsBinding::nextButton
    private val previousChapterButton: View by playerControlsBinding::previousChapterButton
    private val nextChapterButton: View by playerControlsBinding::nextChapterButton
    private val lockScreenButton: View by playerControlsBinding::lockScreenButton
    private val audioStreamsButton: View by playerControlsBinding::audioStreamsButton
    private val subtitlesButton: ImageButton by playerControlsBinding::subtitlesButton
    private val speedButton: View by playerControlsBinding::speedButton
    private val qualityButton: View by playerControlsBinding::qualityButton
    private val decoderButton: View by playerControlsBinding::decoderButton
    private val infoButton: View by playerControlsBinding::infoButton
    private val playbackInfo: TextView by playerBinding::playbackInfo
    private val audioStreamsMenu: RsPlayerMenu = createAudioStreamsMenu()
    private val subtitlesMenu: RsPlayerMenu = createSubtitlesMenu()
    private val speedMenu: RsPlayerMenu = createSpeedMenu()
    private val qualityMenu: RsPlayerMenu = createQualityMenu()
    private val decoderMenu: RsPlayerMenu = createDecoderMenu()
    private val chapterMarkingContainer: ConstraintLayout by playerControlsBinding::chapterMarkingContainer
    private val exoProgress: DefaultTimeBar by playerControlsBinding::exoProgress
    private val seekBarContainer: View by playerControlsBinding::seekBarContainer
    private val trickplayContainer: View by playerControlsBinding::trickplayContainer
    private val trickplayThumbnail: AppCompatImageView by playerControlsBinding::trickplayThumbnail
    private val trickplayChapterName: AppCompatTextView by playerControlsBinding::trickplayChapterName
    private val trickplayTime: AppCompatTextView by playerControlsBinding::trickplayTime
    private val skipSegmentButton: Button by playerBinding::skipSegmentButton

    private var subtitleCount = 0
    private var subtitlesEnabled = false

    private val trickplayHelper = TrickplayHelper(
        trickplayContainer,
        trickplayThumbnail,
        seekBarContainer,
        trickplayChapterName,
        trickplayTime,
    )

    private val playerMenuHelper: PlayerMenuHelper = PlayerMenuHelper(
        skipMediaSegmentButton = SkipMediaSegmentButton(skipSegmentButton, fragment::onSkipMediaSegment),
    )

    /** Romeserver: Steuerelemente ein/aus – „Überspringen“ ist dann wieder sichtbar */
    fun onControllerVisibilityChanged(visible: Boolean) {
        playerMenuHelper.skipMediaSegmentButton.setControllerVisible(visible)
    }

    init {
        exoProgress.addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) = trickplayHelper.onScrubMove(position)
            override fun onScrubMove(timeBar: TimeBar, position: Long) = trickplayHelper.onScrubMove(position)
            override fun onScrubStop(
                timeBar: TimeBar,
                position: Long,
                cancelled: Boolean,
            ) = trickplayHelper.onScrubStop()
        })

        previousButton.setOnClickListener {
            fragment.onSkipToPrevious()
        }
        nextButton.setOnClickListener {
            fragment.onSkipToNext()
        }
        previousChapterButton.setOnClickListener {
            fragment.onPreviousChapter()
        }
        nextChapterButton.setOnClickListener {
            fragment.onNextChapter()
        }
        lockScreenButton.setOnClickListener {
            fragment.playerLockScreenHelper.lockScreen()
        }
        audioStreamsButton.setOnClickListener {
            fragment.suppressControllerAutoHide(true)
            audioStreamsMenu.show()
        }
        subtitlesButton.setOnClickListener {
            when (subtitleCount) {
                0 -> return@setOnClickListener
                1 -> {
                    fragment.toggleSubtitles { enabled ->
                        subtitlesEnabled = enabled
                        updateSubtitlesButton()
                    }
                }
                else -> {
                    fragment.suppressControllerAutoHide(true)
                    subtitlesMenu.show()
                }
            }
        }
        speedButton.setOnClickListener {
            fragment.suppressControllerAutoHide(true)
            speedMenu.show()
        }
        qualityButton.setOnClickListener {
            fragment.suppressControllerAutoHide(true)
            qualityMenu.show()
        }
        decoderButton.setOnClickListener {
            fragment.suppressControllerAutoHide(true)
            decoderMenu.show()
        }
        infoButton.setOnClickListener {
            playbackInfo.isVisible = !playbackInfo.isVisible
        }
        playbackInfo.setOnClickListener {
            dismissPlaybackInfo()
        }

        fragment.setPlayerMenuHelper(playerMenuHelper)
    }

    fun onQueueItemChanged(mediaSource: JellyfinMediaSource, hasNext: Boolean) {
        // previousButton is always enabled and will rewind if at the start of the queue
        nextButton.isEnabled = hasNext

        trickplayHelper.onMediaSourceChanged(mediaSource)

        val chapters = mediaSource.item?.chapters
        updateLayoutConstraints(!chapters.isNullOrEmpty())
        val runTimeTicks = mediaSource.item?.runTimeTicks
        setChapterMarkings(chapters, runTimeTicks)

        val videoStream = mediaSource.selectedVideoStream

        val audioStreams = mediaSource.audioStreams
        buildMenuItems(
            audioStreamsMenu,
            audioStreams,
            mediaSource.selectedAudioStream,
            audio = true,
        )

        val subtitleStreams = mediaSource.subtitleStreams
        val selectedSubtitleStream = mediaSource.selectedSubtitleStream
        buildMenuItems(
            subtitlesMenu,
            subtitleStreams,
            selectedSubtitleStream,
            audio = false,
            showNone = true,
        )
        subtitleCount = subtitleStreams.size
        subtitlesEnabled = selectedSubtitleStream != null

        updateSubtitlesButton()

        val height = videoStream?.height
        val width = videoStream?.width
        when (mediaSource) {
            is LocalJellyfinMediaSource -> qualityButton.isVisible = false
            is RemoteJellyfinMediaSource -> if (height != null && width != null) {
                buildQualityMenu(qualityMenu, mediaSource.maxStreamingBitrate, width, height)
            }
        }

        val playMethod = context.getString(R.string.playback_info_play_method, mediaSource.playMethod)
        val videoTracksInfo = buildMediaStreamsInfo(
            mediaStreams = listOfNotNull(videoStream),
            prefix = R.string.playback_info_video_streams,
            maxStreams = MAX_VIDEO_STREAMS_DISPLAY,
            streamSuffix = { stream ->
                stream.bitRate?.let { bitrate -> " (${formatBitrate(bitrate.toDouble())})" }.orEmpty()
            },
        )
        val audioTracksInfo = buildMediaStreamsInfo(
            mediaStreams = audioStreams,
            prefix = R.string.playback_info_audio_streams,
            maxStreams = MAX_AUDIO_STREAMS_DISPLAY,
            streamSuffix = { stream ->
                stream.language?.let { lang -> " ($lang)" }.orEmpty()
            },
        )

        playbackInfo.text = listOf(
            playMethod,
            videoTracksInfo,
            audioTracksInfo,
        ).joinToString("\n\n")
    }

    // Romeserver: keine eigenen Knöpfe zum Springen (Kapitel vor/zurück) – gespult wird per Geste (doppelt tippen,
    // wischen) und über die Zeitleiste; neben Wiedergabe stehen nur vorherige/nächste Folge
    @Suppress("UNUSED_PARAMETER")
    private fun updateLayoutConstraints(hasChapters: Boolean) {
        previousButton.updateLayoutParams<ConstraintLayout.LayoutParams> { endToStart = playPauseContainer.id }
        nextButton.updateLayoutParams<ConstraintLayout.LayoutParams> { startToEnd = playPauseContainer.id }
        previousChapterButton.isVisible = false
        nextChapterButton.isVisible = false
    }

    private fun setChapterMarkings(chapters: List<ChapterInfo>?, runTimeTicks: Long?) {
        chapterMarkingContainer.removeAllViews()

        if (chapters.isNullOrEmpty() || runTimeTicks == null || runTimeTicks <= 0) {
            playerMenuHelper.chapterMarkings.setMarkings(emptyList())
            return
        }

        val chapterMarkings = chapters.map { ch ->
            val percent = ch.startPositionTicks.toFloat() / runTimeTicks
            val bias = percent.coerceIn(0f, 1f)
            val marking = ChapterMarking(context, bias)
            chapterMarkingContainer.addView(marking.view) // Add view as side effect to avoid another loop
            marking
        }
        playerMenuHelper.chapterMarkings.setMarkings(chapterMarkings)
    }

    private fun buildMediaStreamsInfo(
        mediaStreams: List<MediaStream>,
        @StringRes prefix: Int,
        maxStreams: Int,
        streamSuffix: (MediaStream) -> String,
    ): String = mediaStreams.joinToString(
        "\n",
        "${fragment.getString(prefix)}:\n",
        limit = maxStreams,
        truncated = fragment.getString(R.string.playback_info_and_x_more, mediaStreams.size - maxStreams),
    ) { stream ->
        val title = stream.displayTitle?.takeUnless(String::isEmpty)
            ?: fragment.getString(R.string.playback_info_stream_unknown_title)
        val suffix = streamSuffix(stream)
        "- $title$suffix"
    }

    private fun menu(anchor: View, title: Int, onSelected: (RsPlayerMenu.Item) -> Boolean) = RsPlayerMenu(
        anchor = anchor,
        title = context.getString(title),
        onDismissed = ::onMenuDismissed,
        onSelected = onSelected,
    )

    private fun createSubtitlesMenu() = menu(subtitlesButton, R.string.rs_menu_subtitles) { item ->
        // The id is the MediaStream.index of the track (-1: none)
        val selectedSubtitleStreamIndex = item.id
        fragment.onSubtitleSelected(selectedSubtitleStreamIndex) {
            subtitlesEnabled = selectedSubtitleStreamIndex >= 0
            updateSubtitlesButton()
        }
        true
    }

    private fun createAudioStreamsMenu() = menu(audioStreamsButton, R.string.rs_menu_audio) { item ->
        fragment.onAudioTrackSelected(item.id) {}
        true
    }

    private fun createSpeedMenu() = menu(speedButton, R.string.rs_menu_speed) { item ->
        fragment.onSpeedSelected(item.id * SPEED_MENU_STEP_SIZE)
    }.apply {
        items = (SPEED_MENU_STEP_MIN..SPEED_MENU_STEP_MAX).map { step ->
            val speed = step * SPEED_MENU_STEP_SIZE
            val label = if (speed == 1f) {
                context.getString(R.string.rs_menu_normal)
            } else {
                "%.2f".format(Locale.getDefault(), speed).trimEnd('0').trimEnd('.', ',') + "×"
            }
            RsPlayerMenu.Item(step, label)
        }
        checkedId = (1f / SPEED_MENU_STEP_SIZE).toInt()
    }

    private fun createQualityMenu() = menu(qualityButton, R.string.rs_menu_quality) { item ->
        val newBitrate = item.id.takeUnless { bitrate -> bitrate == 0 }
        fragment.onBitrateChanged(newBitrate) {
            // Ignore callback - menu will be recreated if bitrate changes
        }
        true
    }

    private fun createDecoderMenu() = menu(decoderButton, R.string.rs_menu_decoder) { item ->
        val type = DecoderType.values()[item.id]
        fragment.onDecoderSelected(type)
        true
    }.apply {
        items = listOf(
            RsPlayerMenu.Item(DecoderType.HARDWARE.ordinal, context.getString(R.string.menu_item_hardware_decoding)),
            RsPlayerMenu.Item(DecoderType.SOFTWARE.ordinal, context.getString(R.string.menu_item_software_decoding)),
        )
    }

    fun updatedSelectedDecoder(type: DecoderType) {
        decoderMenu.checkedId = type.ordinal
    }

    private fun buildMenuItems(
        menu: RsPlayerMenu,
        mediaStreams: List<MediaStream>,
        selectedStream: MediaStream?,
        audio: Boolean,
        showNone: Boolean = false,
    ) {
        val items = ArrayList<RsPlayerMenu.Item>(mediaStreams.size + 1)
        if (showNone) items += RsPlayerMenu.Item(-1, context.getString(R.string.rs_menu_off))
        mediaStreams.forEach { stream -> items += StreamLabels.item(context, stream, audio) }
        menu.items = items
        // Check selected item or first item if possible
        menu.checkedId = selectedStream?.index ?: items.firstOrNull()?.id
    }

    private fun updateSubtitlesButton() {
        subtitlesButton.isVisible = subtitleCount > 0
        val stateSet = intArrayOf(android.R.attr.state_checked * if (subtitlesEnabled) 1 else -1)
        subtitlesButton.setImageState(stateSet, true)
    }

    private fun buildQualityMenu(menu: RsPlayerMenu, maxStreamingBitrate: Int?, videoWidth: Int, videoHeight: Int) {
        val options = qualityOptionsProvider.getApplicableQualityOptions(videoWidth, videoHeight)
        menu.items = options.map { option ->
            val title = when (val bitrate = option.bitrate) {
                0 -> context.getString(R.string.rs_menu_auto)
                else -> "${option.maxHeight}p"
            }
            val detail = option.bitrate.takeIf { it != 0 }?.let { formatBitrate(it.toDouble()) }
            RsPlayerMenu.Item(option.bitrate, title, detail)
        }
        // Last element is "auto"
        menu.checkedId = maxStreamingBitrate?.takeIf { b -> options.any { it.bitrate == b } } ?: options.lastOrNull()?.bitrate
    }

    fun dismissPlaybackInfo() {
        playbackInfo.isVisible = false
    }

    private fun onMenuDismissed() {
        fragment.suppressControllerAutoHide(false)
        fragment.onPopupDismissed()
    }

    private fun formatBitrate(bitrate: Double): String {
        val (value, unit) = when {
            bitrate > BITRATE_MEGA_BIT -> bitrate / BITRATE_MEGA_BIT to " Mbps"
            bitrate > BITRATE_KILO_BIT -> bitrate / BITRATE_KILO_BIT to " kbps"
            else -> bitrate to " bps"
        }

        // Romeserver: ohne überflüssige Nullen („3 Mbps“, „1,5 Mbps“, „720 kbps“) – auch mit deutschem Komma
        val formatted = "%.2f".format(Locale.getDefault(), value).trimEnd('0').trimEnd('.', ',')
        return formatted + unit
    }

    companion object {
        private const val MAX_VIDEO_STREAMS_DISPLAY = 3
        private const val MAX_AUDIO_STREAMS_DISPLAY = 5

        private const val BITRATE_MEGA_BIT = 1_000_000
        private const val BITRATE_KILO_BIT = 1_000

        private const val SPEED_MENU_STEP_SIZE = 0.25f
        private const val SPEED_MENU_STEP_MIN = 2 // → 0.5x
        private const val SPEED_MENU_STEP_MAX = 8 // → 2x
    }
}

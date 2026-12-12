package org.jellyfin.mobile.player.queue

import android.net.Uri
import androidx.annotation.CheckResult
import androidx.core.net.toUri
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jellyfin.mobile.data.dao.DownloadDao
import org.jellyfin.mobile.downloads.DownloadFileType
import org.jellyfin.mobile.player.PlayerException
import org.jellyfin.mobile.player.PlayerViewModel
import org.jellyfin.mobile.player.deviceprofile.DeviceProfileBuilder
import org.jellyfin.mobile.player.interaction.PlayOptions
import org.jellyfin.mobile.player.interaction.PlayerWebPreferences
import org.jellyfin.mobile.player.source.ExternalSubtitleStream
import org.jellyfin.mobile.player.source.JellyfinMediaSource
import org.jellyfin.mobile.player.source.LocalJellyfinMediaSource
import org.jellyfin.mobile.player.source.MediaSourceResolver
import org.jellyfin.mobile.player.source.PlaybackDetails
import org.jellyfin.mobile.player.source.RemoteJellyfinMediaSource
import org.jellyfin.mobile.romeserver.RsLangConductor
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.systemApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.api.client.extensions.videosApi
import org.jellyfin.sdk.api.operations.VideosApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaProtocol
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamProtocol
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.PlayMethod
import org.jellyfin.sdk.model.api.SubtitleDeliveryMethod
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.koin.core.component.inject
import timber.log.Timber
import java.util.UUID
import kotlin.time.Duration

class QueueManager(
    private val viewModel: PlayerViewModel,
) : KoinComponent {
    private val apiClient: ApiClient = get()
    private val videosApi: VideosApi = apiClient.videosApi
    private val mediaSourceResolver: MediaSourceResolver by inject()
    private val deviceProfileBuilder: DeviceProfileBuilder by inject()
    private val downloadDao: DownloadDao by inject()
    private val deviceProfile = deviceProfileBuilder.getDeviceProfile()

    private var currentQueue: List<UUID> = emptyList()
    private var currentQueueIndex: Int = 0

    /** Romeserver: Vorspann-Videos (Kino-Modus „Intros“) am Anfang der Warteschlange. */
    private var introIds: Set<UUID> = emptySet()

    /** Romeserver: das eigentliche Video hinter den Intros (sein Titel steht schon während des Intros oben) */
    private var introMainId: UUID? = null
    private val _introMainItem: MutableLiveData<BaseItemDto?> = MutableLiveData(null)
    val introMainItem: LiveData<BaseItemDto?>
        get() = _introMainItem

    /** Romeserver: während des Intros vorbereitetes nächstes Video */
    private var preResolved: Pair<UUID, Deferred<Result<RemoteJellyfinMediaSource>>>? = null

    private var playbackRetries = 0
    private var lastPlaybackError = 0L

    private val _currentMediaSource: MutableLiveData<JellyfinMediaSource> = MutableLiveData()
    val currentMediaSource: LiveData<JellyfinMediaSource>
        get() = _currentMediaSource

    fun getCurrentMediaSourceOrNull(): JellyfinMediaSource? = currentMediaSource.value

    /**
     * Handle initial playback options from fragment.
     * Start of a playback session that can contain one or multiple played videos.
     *
     * @return an error of type [PlayerException] or null on success.
     */
    suspend fun initializePlaybackQueue(playOptions: PlayOptions, preferences: PlayerWebPreferences? = null): PlayerException? {
        org.jellyfin.mobile.romeserver.RsPlayerLog.mark("Wiedergabe: " + playOptions.ids.size + " Titel, Start " + playOptions.startIndex)
        currentQueue = playOptions.ids
        currentQueueIndex = playOptions.startIndex
        preResolved = null
        resetPlaybackFallback()
        introMainId = null
        _introMainItem.value = null
        introIds = if (playOptions.playFromDownloads == true) emptySet() else detectIntros(playOptions)
        // Romeserver: Eintrag des eigentlichen Videos still holen – sein Titel steht dann schon während des Intros oben
        introMainId?.let { mainId ->
            viewModel.viewModelScope.launch(Dispatchers.IO) {
                runCatching { apiClient.userLibraryApi.getItem(itemId = mainId).content }.getOrNull()?.let { item ->
                    if (introMainId == mainId) _introMainItem.postValue(item)
                }
            }
        }

        val itemId = when {
            currentQueue.isNotEmpty() -> currentQueue[currentQueueIndex]
            else -> playOptions.mediaSourceId?.toUUIDOrNull()
        } ?: return PlayerException.InvalidPlayOptions()

        val maxStreamingBitrate = preferences?.let {
            withContext(Dispatchers.IO) {
                runCatching {
                    val endpoint by apiClient.systemApi.getEndpointInfo()
                    if (endpoint.isInNetwork) it.maxStreamingBitrateLocal
                    else it.maxStreamingBitrateRemote
                }
            }.getOrNull()
        }

        when (playOptions.playFromDownloads) {
            true -> playOptions.mediaSourceId?.let {
                startDownloadPlayback(
                    itemId = itemId,
                    playWhenReady = true,
                )
            }
            else -> startRemotePlayback(
                itemId = itemId,
                mediaSourceId = playOptions.mediaSourceId,
                maxStreamingBitrate = maxStreamingBitrate,
                startTime = playOptions.startPosition,
                audioStreamIndex = playOptions.audioStreamIndex,
                subtitleStreamIndex = playOptions.subtitleStreamIndex,
                playWhenReady = true,
                conduct = true,
            )
        }

        return null
    }

    /**
     * Romeserver: Ist das gerade gespielte Video ein Vorspann (Intro aus dem Kino-Modus)?
     * Folgen und Filme sind nie ein Intro – auch wenn die Erkennung unten sie fälschlich vorgemerkt hätte.
     */
    fun isIntro(mediaSource: JellyfinMediaSource?): Boolean {
        mediaSource ?: return false
        if (mediaSource.itemId !in introIds) return false
        val type = mediaSource.item?.type
        return type != BaseItemKind.EPISODE && type != BaseItemKind.MOVIE && type != BaseItemKind.MUSIC_VIDEO
    }

    /**
     * Romeserver: jellyfin-web stellt die Intros einfach vor das eigentliche Video in die Warteschlange.
     * Welche Einträge das sind, verrät der Server: seine Intro-Liste für das eigentliche Video (an Position 1, 2 oder 3)
     * passt zu den Einträgen davor.
     */
    private suspend fun detectIntros(playOptions: PlayOptions): Set<UUID> {
        if (currentQueue.size < 2 || currentQueueIndex != 0) return emptySet()
        if (playOptions.startPosition?.isPositive() == true) return emptySet()
        return withTimeoutOrNull(INTRO_LOOKUP_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                // (alle möglichen Stellen gleichzeitig fragen – Filme haben im Kino-Modus oft mehrere Trailer vor dem Intro,
                // nacheinander gefragt hätte das den Start verzögert)
                val candidates = (1..minOf(MAX_INTROS, currentQueue.size - 1)).map { main ->
                    async {
                        main to runCatching {
                            apiClient.userLibraryApi.getIntros(itemId = currentQueue[main]).content.items.orEmpty()
                        }.getOrNull()
                    }
                }.awaitAll()
                for ((main, intros) in candidates) {
                    intros ?: continue
                    val before = currentQueue.subList(0, main)
                    if (intros.isNotEmpty() && (intros.size == main || intros.any { it.id in before })) {
                        introMainId = currentQueue[main]
                        return@withContext before.toSet()
                    }
                }
                emptySet()
            }
        } ?: emptySet()
    }

    private suspend fun startDownloadPlayback(
        itemId: UUID,
        startTime: Duration? = null,
        audioStreamIndex: Int? = null,
        subtitleStreamIndex: Int? = null,
        playWhenReady: Boolean = true,
    ): PlayerException? {
        val download = withContext(Dispatchers.IO) {
            downloadDao.getDownloadByItemId(itemId)
        } ?: return PlayerException.UnsupportedContent()

        val files = withContext(Dispatchers.IO) {
            downloadDao.getFiles(download.id)
        }

        val mainFile = files.find { it.type == DownloadFileType.ITEM } ?: return PlayerException.NetworkFailure()

        val mediaSource = LocalJellyfinMediaSource(
            itemId = download.itemId,
            item = download.item,
            sourceInfo = download.item.mediaSources!!.first(),
            playSessionId = download.id.toString(),
            playbackDetails = PlaybackDetails(startTime, audioStreamIndex, subtitleStreamIndex),
            remoteFileUri = mainFile.uri,
        )
        startTime?.let { duration -> mediaSource.startTime = duration }
        audioStreamIndex?.let { index -> mediaSource.selectAudioStream(mediaSource.audioStreams[index]) }
        subtitleStreamIndex?.let { index -> mediaSource.selectSubtitleStream(mediaSource.subtitleStreams[index]) }

        _currentMediaSource.value = mediaSource

        // Load new media source
        viewModel.load(mediaSource, prepareStreams(mediaSource), playWhenReady)

        return null
    }

    /**
     * Play a specific media item specified by [itemId] and [mediaSourceId].
     *
     * @return an error of type [PlayerException] or null on success.
     */
    private suspend fun startRemotePlayback(
        itemId: UUID,
        mediaSourceId: String?,
        maxStreamingBitrate: Int?,
        startTime: Duration? = null,
        audioStreamIndex: Int? = null,
        subtitleStreamIndex: Int? = null,
        playWhenReady: Boolean = true,
        enableDirectPlay: Boolean? = null,
        enableDirectStream: Boolean? = null,
        conduct: Boolean = false,
    ): PlayerException? {
        // Romeserver: während des Intros schon vorbereitet? Dann ohne erneute Anfrage weiter (kein Warten nach dem Intro)
        val prepared = preResolved?.takeIf { (id, _) ->
            id == itemId && mediaSourceId == null && startTime == null && audioStreamIndex == null &&
                subtitleStreamIndex == null && enableDirectPlay == null && enableDirectStream == null
        }?.second
        preResolved = null
        org.jellyfin.mobile.romeserver.RsPlayerLog.add("Server fragen: " + itemId.toString().take(8) + (if (prepared != null) " (schon vorbereitet)" else "") +
            (startTime?.let { " ab " + it.inWholeSeconds + " s" } ?: "") + (audioStreamIndex?.let { " Ton " + it } ?: "") + (subtitleStreamIndex?.let { " UT " + it } ?: "") +
            (if (enableDirectPlay == false) " ohne Direkt" else ""))
        val preparedResult = runCatching { prepared?.await() }.getOrNull()?.takeIf { it.isSuccess }
        (
            preparedResult ?: mediaSourceResolver.resolveMediaSource(
                itemId = itemId,
                mediaSourceId = mediaSourceId,
                deviceProfile = deviceProfile,
                maxStreamingBitrate = maxStreamingBitrate,
                startTime = startTime,
                audioStreamIndex = audioStreamIndex,
                subtitleStreamIndex = subtitleStreamIndex,
                enableDirectPlay = enableDirectPlay,
                enableDirectStream = enableDirectStream,
            )
        ).mapCatching { source ->
            // Romeserver: Sprach-Dirigent – Ton und Untertitel nach Gelerntem bzw. den eigenen Regeln
            if (conduct) conductLanguages(source, itemId, maxStreamingBitrate, startTime, mediaSourceId) else source
        }.onSuccess { jellyfinMediaSource ->
            org.jellyfin.mobile.romeserver.RsPlayerLog.add("Antwort: " + (jellyfinMediaSource.item?.name ?: "?") + " · " + jellyfinMediaSource.playMethod +
                (if (isIntro(jellyfinMediaSource)) " · Intro" else "") + " · Ton " + jellyfinMediaSource.selectedAudioStreamIndex +
                " · UT " + (jellyfinMediaSource.selectedSubtitleStream?.let { it.index.toString() + "/" + it.codec + "/" + it.deliveryMethod } ?: "aus"))
            // Ensure transcoding of the current element is stopped
            getCurrentMediaSourceOrNull()?.let { oldMediaSource ->
                viewModel.stopTranscoding(oldMediaSource as RemoteJellyfinMediaSource)
            }

            _currentMediaSource.value = jellyfinMediaSource

            // Load new media source
            viewModel.load(jellyfinMediaSource, prepareStreams(jellyfinMediaSource), playWhenReady)

            // Romeserver: läuft ein Intro, das Video danach schon jetzt beim Server vorbereiten
            if (isIntro(jellyfinMediaSource) && hasNext()) {
                val nextId = currentQueue[currentQueueIndex + 1]
                val job = viewModel.viewModelScope.async {
                    mediaSourceResolver.resolveMediaSource(
                        itemId = nextId,
                        deviceProfile = deviceProfile,
                        maxStreamingBitrate = maxStreamingBitrate,
                    )
                }
                preResolved = nextId to job
                // (rs-1.0.52) Datei schon während des Intros anlesen: Anfang und Ende (dort liegt bei MKV das Inhaltsverzeichnis).
                // Eine eingeschlafene Festplatte im Server wacht so schon jetzt auf, und die Stücke liegen beim Server bereit
                viewModel.viewModelScope.launch { warmUp(runCatching { job.await().getOrNull() }.getOrNull()) }
            }
        }.onFailure { error ->
            // Should always be of this type, other errors are silently dropped
            return error as? PlayerException
        }
        return null
    }

    private suspend fun warmUp(source: RemoteJellyfinMediaSource?) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        if (source == null || source.playMethod != PlayMethod.DIRECT_PLAY || source.sourceInfo.protocol != MediaProtocol.FILE) return@withContext
        val url = runCatching {
            videosApi.getVideoStreamUrl(
                itemId = source.itemId,
                static = true,
                playSessionId = source.playSessionId,
                mediaSourceId = source.id,
                deviceId = apiClient.deviceInfo.id,
            )
        }.getOrNull() ?: return@withContext
        val factory: androidx.media3.datasource.DataSource.Factory = get()
        val buf = ByteArray(64 * 1024)
        val read = { pos: Long, len: Long ->
            val ds = factory.createDataSource()
            runCatching {
                ds.open(androidx.media3.datasource.DataSpec.Builder().setUri(url).setPosition(pos).setLength(len).build())
                var left = len
                while (left > 0) {
                    val n = ds.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n < 0) break
                    left -= n
                }
            }
            runCatching { ds.close() }
        }
        val t0 = android.os.SystemClock.elapsedRealtime()
        read(0L, WARM_HEAD)
        val size = source.sourceInfo.size ?: -1L
        if (size > WARM_HEAD * 4) read(size - WARM_TAIL, WARM_TAIL)
        org.jellyfin.mobile.romeserver.RsPlayerLog.add("Datei angelesen (" + (android.os.SystemClock.elapsedRealtime() - t0) + " ms)")
    }

    /**
     * Romeserver: Sprach-Dirigent. Auf der Detailseite selbst gewählt → so lassen und für die Serie merken. Sonst Gelerntes bzw.
     * Regeln anwenden: bei direkter Wiedergabe nur umschalten; wird umgewandelt (oder ein Untertitel eingebrannt), den Server mit
     * den gewünschten Spuren noch einmal fragen.
     */
    private suspend fun conductLanguages(
        source: RemoteJellyfinMediaSource,
        itemId: UUID,
        maxStreamingBitrate: Int?,
        startTime: Duration?,
        mediaSourceId: String?,
    ): RemoteJellyfinMediaSource {
        if (isIntro(source)) return source
        if (RsLangConductor.takeExplicit(itemId)) {
            RsLangConductor.learn(source.item, source.selectedAudioStream, source.selectedSubtitleStream)
            return source
        }
        val pick = RsLangConductor.pick(source.item?.seriesId?.toString(), RsLangConductor.tracksOf(source.mediaStreams)) ?: return source
        val audio = pick.audio?.let { i -> source.mediaStreams.getOrNull(i) }
        val sub = pick.sub.takeIf { it >= 0 }?.let { i -> source.mediaStreams.getOrNull(i) }
        val sameAudio = audio == null || audio === source.selectedAudioStream
        val sameSub = sub === source.selectedSubtitleStream
        if (sameAudio && sameSub) return source
        Timber.i("Romeserver: Sprache gewählt – Ton %s, Untertitel %s", audio?.language, sub?.language ?: "aus")
        org.jellyfin.mobile.romeserver.RsPlayerLog.add("Sprache gewählt: Ton " + (audio?.language ?: "=") + ", UT " + (sub?.language ?: "aus") + " (" + (sub?.codec ?: "-") + ")")
        val viaServer = source.playMethod == PlayMethod.TRANSCODE || audio?.isExternal == true ||
            sub?.deliveryMethod == SubtitleDeliveryMethod.ENCODE || source.selectedSubtitleStream?.deliveryMethod == SubtitleDeliveryMethod.ENCODE
        org.jellyfin.mobile.romeserver.RsPlayerLog.add(if (viaServer) "→ Server noch einmal fragen (umwandeln/einbrennen)" else "→ nur umschalten")
        if (!viaServer) {
            if (audio != null) source.selectAudioStream(audio)
            source.selectSubtitleStream(sub)
            return source
        }
        return mediaSourceResolver.resolveMediaSource(
            itemId = itemId,
            mediaSourceId = mediaSourceId ?: source.id,
            deviceProfile = deviceProfile,
            maxStreamingBitrate = maxStreamingBitrate,
            startTime = startTime,
            audioStreamIndex = audio?.index ?: source.selectedAudioStreamIndex,
            subtitleStreamIndex = sub?.index ?: -1,
        ).getOrNull() ?: source
    }

    /**
     * Reinitialize current media source without changing settings
     */
    fun tryRestartPlayback() {
        with(getCurrentMediaSourceOrNull()) {
            when (this) {
                is LocalJellyfinMediaSource -> prepareStreams(this)
                is RemoteJellyfinMediaSource -> prepareStreams(this)
                null -> return
            }.let {
                viewModel.load(this, it, playWhenReady = true)
            }
        }
    }

    private fun resetPlaybackFallback() {
        playbackRetries = 0
        lastPlaybackError = 0L
        viewModel.cancelFallbackRetry()
    }

    /**
     * Retry playback with progressively degraded settings to work around source errors.
     *
     * Retry 1: no constraints — lets the server decide freely.
     * Retry 2: disable direct play, allowing the server to fall back to direct stream.
     * Retry 3: disable direct stream too, forcing the server to transcode.
     *
     * @param startPosition The position at which to resume playback after the retry.
     * @return true if a retry was initiated, false if retries are exhausted or not applicable.
     */
    suspend fun restartPlaybackWithFallback(startPosition: Duration): Boolean {
        org.jellyfin.mobile.romeserver.RsPlayerLog.add("restartPlaybackWithFallback")
        val currentMediaSource = getCurrentMediaSourceOrNull() as? RemoteJellyfinMediaSource ?: return false

        val now = System.currentTimeMillis()
        if (playbackRetries > 0 && now - lastPlaybackError > PLAYBACK_RETRY_RESET_MS) {
            Timber.i("Playback stabilized, resetting retry count from %d", playbackRetries)
            playbackRetries = 0
        }

        playbackRetries++
        lastPlaybackError = now

        if (playbackRetries > MAX_PLAYBACK_RETRIES) return false

        Timber.i("Retrying playback (attempt %d of %d)", playbackRetries, MAX_PLAYBACK_RETRIES)

        // If already transcoding, only retry once (for transient errors); flags are null on
        // retry 1 anyway, so no special-casing needed in the startRemotePlayback call.
        if (currentMediaSource.playMethod == PlayMethod.TRANSCODE && playbackRetries > 1) return false

        return startRemotePlayback(
            itemId = currentMediaSource.itemId,
            mediaSourceId = currentMediaSource.id,
            maxStreamingBitrate = currentMediaSource.maxStreamingBitrate,
            startTime = startPosition,
            audioStreamIndex = currentMediaSource.selectedAudioStreamIndex,
            subtitleStreamIndex = currentMediaSource.selectedSubtitleStreamIndex,
            playWhenReady = true,
            enableDirectPlay = if (playbackRetries > 1) false else null,
            enableDirectStream = if (playbackRetries > 2) false else null,
        ) == null
    }

    /** Romeserver: Bild kann dieses Gerät nicht → derselbe Titel an derselben Stelle, vom Server umgewandelt */
    suspend fun restartWithTranscoding(startPosition: Duration): Boolean {
        org.jellyfin.mobile.romeserver.RsPlayerLog.add("restartWithTranscoding")
        val currentMediaSource = getCurrentMediaSourceOrNull() as? RemoteJellyfinMediaSource ?: return false
        if (currentMediaSource.playMethod == PlayMethod.TRANSCODE) return false
        return startRemotePlayback(
            itemId = currentMediaSource.itemId,
            mediaSourceId = currentMediaSource.id,
            maxStreamingBitrate = currentMediaSource.maxStreamingBitrate,
            startTime = startPosition,
            audioStreamIndex = currentMediaSource.selectedAudioStreamIndex,
            subtitleStreamIndex = currentMediaSource.selectedSubtitleStreamIndex,
            playWhenReady = true,
            enableDirectPlay = false,
            enableDirectStream = false,
        ) == null
    }

    /**
     * Change the maximum bitrate to the specified value.
     */
    suspend fun changeBitrate(bitrate: Int?): Boolean {
        val currentMediaSource = getCurrentMediaSourceOrNull() as? RemoteJellyfinMediaSource ?: return false

        // Bitrate didn't change, ignore
        if (currentMediaSource.maxStreamingBitrate == bitrate) return true

        val currentPlayState = viewModel.getStateAndPause() ?: return false

        return startRemotePlayback(
            itemId = currentMediaSource.itemId,
            mediaSourceId = currentMediaSource.id,
            maxStreamingBitrate = bitrate,
            startTime = currentPlayState.position,
            audioStreamIndex = currentMediaSource.selectedAudioStreamIndex,
            subtitleStreamIndex = currentMediaSource.selectedSubtitleStreamIndex,
            playWhenReady = currentPlayState.playWhenReady,
        ) == null
    }

    /**
     * Romeserver: Folgenliste im Player – eine Folge der Staffel gewählt. Die Staffel wird die Warteschlange (weiter/zurück und
     * „nächste Folge“ gehen dann durch sie); begonnene Folgen laufen an der gemerkten Stelle weiter.
     */
    suspend fun playFromList(ids: List<UUID>, index: Int, startTime: Duration?): Boolean {
        val current = getCurrentMediaSourceOrNull() as? RemoteJellyfinMediaSource ?: return false
        if (index !in ids.indices) return false
        currentQueue = ids
        currentQueueIndex = index
        introIds = emptySet()
        introMainId = null
        _introMainItem.value = null
        preResolved = null
        resetPlaybackFallback()
        startRemotePlayback(
            itemId = ids[index],
            mediaSourceId = null,
            maxStreamingBitrate = current.maxStreamingBitrate,
            startTime = startTime,
            conduct = true,
        )
        return true
    }

    fun hasPrevious(): Boolean = currentQueue.isNotEmpty() && currentQueueIndex > 0

    fun hasNext(): Boolean = currentQueue.isNotEmpty() && currentQueueIndex < currentQueue.lastIndex

    suspend fun previous(): Boolean {
        if (!hasPrevious()) return false

        val currentMediaSource = getCurrentMediaSourceOrNull() as? RemoteJellyfinMediaSource ?: return false

        resetPlaybackFallback()

        startRemotePlayback(
            itemId = currentQueue[--currentQueueIndex],
            mediaSourceId = null,
            maxStreamingBitrate = currentMediaSource.maxStreamingBitrate,
            conduct = true,
        )
        return true
    }

    suspend fun next(): Boolean {
        if (!hasNext()) return false

        resetPlaybackFallback()

        when (val currentMediaSource = getCurrentMediaSourceOrNull()) {
            is LocalJellyfinMediaSource -> startDownloadPlayback(
                itemId = currentQueue[++currentQueueIndex],
                playWhenReady = true,
            )
            is RemoteJellyfinMediaSource -> startRemotePlayback(
                itemId = currentQueue[++currentQueueIndex],
                mediaSourceId = null,
                maxStreamingBitrate = currentMediaSource.maxStreamingBitrate,
                conduct = true,
            )
            null -> return false
        }
        return true
    }

    /**
     * Builds the [MediaSource] to be played by ExoPlayer.
     *
     * @param source The [JellyfinMediaSource] object containing all necessary info about the item to be played.
     * @return A [MediaSource]. This can be the media stream of the correct type for the playback method or
     * a [MergingMediaSource] containing the mentioned media stream and all external subtitle streams.
     */
    @CheckResult
    private fun prepareStreams(source: LocalJellyfinMediaSource): MediaSource {
        return createDownloadVideoMediaSource(source.id, source.remoteFileUri)
    }

    private fun prepareStreams(source: RemoteJellyfinMediaSource): MediaSource {
        val subtitleConfigurations = createExternalSubtitleMediaSources(source)
        return createVideoMediaSource(source, subtitleConfigurations)
    }

    /**
     * Builds the [MediaSource] for the main media stream (video/audio/embedded subs).
     *
     * @param source The [JellyfinMediaSource] object containing all necessary info about the item to be played.
     * @return A [MediaSource]. The type of MediaSource depends on the playback method/protocol.
     */
    @CheckResult
    private fun createVideoMediaSource(
        source: JellyfinMediaSource,
        externalSubtitleConfigurations: List<MediaItem.SubtitleConfiguration>
    ): MediaSource {
        val sourceInfo = source.sourceInfo
        val (url, forcedMimeType) = when (source.playMethod) {
            PlayMethod.DIRECT_PLAY -> {
                when (sourceInfo.protocol) {
                    MediaProtocol.FILE -> {
                        val url = videosApi.getVideoStreamUrl(
                            itemId = source.itemId,
                            static = true,
                            playSessionId = source.playSessionId,
                            mediaSourceId = source.id,
                            deviceId = apiClient.deviceInfo.id,
                        )

                        url to null
                    }
                    MediaProtocol.HTTP -> {
                        val url = requireNotNull(sourceInfo.path)

                        url to MimeTypes.APPLICATION_M3U8
                    }
                    else -> throw IllegalArgumentException("Unsupported protocol ${sourceInfo.protocol}")
                }
            }
            PlayMethod.DIRECT_STREAM -> {
                val container = requireNotNull(sourceInfo.container) { "Missing direct stream container" }
                val url = videosApi.getVideoStreamByContainerUrl(
                    itemId = source.itemId,
                    container = container,
                    playSessionId = source.playSessionId,
                    mediaSourceId = source.id,
                    deviceId = apiClient.deviceInfo.id,
                )

                url to null
            }
            PlayMethod.TRANSCODE -> {
                val transcodingPath = requireNotNull(sourceInfo.transcodingUrl) { "Missing transcode URL" }
                val protocol = sourceInfo.transcodingSubProtocol
                require(protocol == MediaStreamProtocol.HLS) { "Unsupported transcode protocol '$protocol'" }
                val transcodingUrl = apiClient.createUrl(transcodingPath)

                transcodingUrl to MimeTypes.APPLICATION_M3U8
            }
        }

        // DefaultMediaSourceFactory
        val factory = get<MediaSource.Factory>()

        val mediaItem = MediaItem.Builder()
            .setMediaId(source.itemId.toString())
            .setUri(url)
            .setMimeType(forcedMimeType)
            .setSubtitleConfigurations(externalSubtitleConfigurations)
            .build()

        return factory.createMediaSource(mediaItem)
    }

    /**
     * Creates [MediaSource]s for all external subtitle streams in the [JellyfinMediaSource].
     *
     * @param source The [JellyfinMediaSource] object containing all necessary info about the item to be played.
     * @return The parsed MediaSources for the subtitles.
     */
    @CheckResult
    private fun createExternalSubtitleMediaSources(
        source: JellyfinMediaSource,
    ): List<MediaItem.SubtitleConfiguration> {
        return source.externalSubtitleStreams.map { stream ->
            val uri = apiClient.createUrl(stream.deliveryUrl).toUri()
            MediaItem.SubtitleConfiguration.Builder(uri).apply {
                setId("${ExternalSubtitleStream.ID_PREFIX}${stream.index}")
                setLabel(stream.displayTitle)
                setMimeType(stream.mimeType)
                setLanguage(stream.language)
            }.build()
        }.toList()
    }

    @CheckResult
    private fun createDownloadVideoMediaSource(mediaSourceId: String, fileUri: Uri): MediaSource {
        val factory: MediaSource.Factory = get()

        val mediaItem = MediaItem.Builder()
            .setMediaId(mediaSourceId)
            .setUri(fileUri)
            .setCustomCacheKey(fileUri.toString())
            .build()

        return factory.createMediaSource(mediaItem)
    }

    /**
     * Switch to the specified [audio stream][stream] and restart playback, for example while transcoding.
     *
     * @return true if playback was restarted with the new selection.
     */
    suspend fun selectAudioStreamAndRestartPlayback(stream: MediaStream): Boolean {
        org.jellyfin.mobile.romeserver.RsPlayerLog.add("selectAudioStreamAndRestartPlayback")
        require(stream.type == MediaStreamType.AUDIO)
        val currentPlayState = viewModel.getStateAndPause() ?: return false
        resetPlaybackFallback()

        when (val currentMediaSource = getCurrentMediaSourceOrNull()) {
            is LocalJellyfinMediaSource -> startDownloadPlayback(
                itemId = currentMediaSource.itemId,
                startTime = currentPlayState.position,
                audioStreamIndex = stream.index,
                subtitleStreamIndex = currentMediaSource.selectedSubtitleStreamIndex,
                playWhenReady = currentPlayState.playWhenReady,
            )
            is RemoteJellyfinMediaSource -> startRemotePlayback(
                itemId = currentMediaSource.itemId,
                mediaSourceId = currentMediaSource.id,
                maxStreamingBitrate = currentMediaSource.maxStreamingBitrate,
                startTime = currentPlayState.position,
                audioStreamIndex = stream.index,
                subtitleStreamIndex = currentMediaSource.selectedSubtitleStreamIndex,
                playWhenReady = currentPlayState.playWhenReady,
            )
            null -> return false
        }
        return true
    }

    /**
     * Switch to the specified [subtitle stream][stream] and restart playback,
     * for example because the selected subtitle has to be encoded into the video.
     *
     * @param stream The subtitle stream to select, or null to disable subtitles.
     * @return true if playback was restarted with the new selection.
     */
    suspend fun selectSubtitleStreamAndRestartPlayback(stream: MediaStream?): Boolean {
        org.jellyfin.mobile.romeserver.RsPlayerLog.add("selectSubtitleStreamAndRestartPlayback")
        require(stream == null || stream.type == MediaStreamType.SUBTITLE)
        val currentPlayState = viewModel.getStateAndPause() ?: return false
        resetPlaybackFallback()

        when (val mediaSource = getCurrentMediaSourceOrNull()) {
            is LocalJellyfinMediaSource -> startDownloadPlayback(
                itemId = mediaSource.itemId,
                startTime = currentPlayState.position,
                audioStreamIndex = mediaSource.selectedAudioStreamIndex,
                subtitleStreamIndex = stream?.index ?: -1, // -1 disables subtitles, null would select the default subtitle
                playWhenReady = currentPlayState.playWhenReady,
            )
            is RemoteJellyfinMediaSource -> startRemotePlayback(
                itemId = mediaSource.itemId,
                mediaSourceId = mediaSource.id,
                maxStreamingBitrate = mediaSource.maxStreamingBitrate,
                startTime = currentPlayState.position,
                audioStreamIndex = mediaSource.selectedAudioStreamIndex,
                subtitleStreamIndex = stream?.index ?: -1, // -1 disables subtitles, null would select the default subtitle
                playWhenReady = currentPlayState.playWhenReady,
            )
            null -> return false
        }
        return true
    }

    companion object {
        private const val MAX_PLAYBACK_RETRIES = 3
        private const val PLAYBACK_RETRY_RESET_MS = 30_000L
        private const val MAX_INTROS = 8
        private const val INTRO_LOOKUP_TIMEOUT_MS = 2500L
    }
}

private const val WARM_HEAD = 4L * 1024 * 1024
private const val WARM_TAIL = 2L * 1024 * 1024

package org.jellyfin.mobile.romeserver

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecList
import android.os.Build
import android.os.Handler
import android.view.Display
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import timber.log.Timber

/**
 * Romeserver: Dolby Vision Profil 7 (UHD-Blu-ray, auch 7.6 – Basisschicht + Erweiterungsschicht in einer Spur).
 *
 * ExoPlayer spielt Profil 7 nur mit einem Dolby-Vision-Decoder, der es ausdrücklich kann – das können praktisch keine
 * Handys; dann gab es keinen Decoder für die Bildspur und nur Ton (schwarzes Bild). Die Basisschicht von Profil 7 ist
 * aber ganz normales HEVC Main10 mit HDR10; die Zusatzdaten (Erweiterungsschicht, RPU) stecken in NAL-Einheiten, die
 * jeder HEVC-Decoder überspringt. Also: Profil 7 → als HEVC/HDR10 abspielen (wie Kodi, Plex & Co.), außer Gerät und
 * Bildschirm können echtes Dolby Vision Profil 7.
 */
object RsDolbyVision {
    private const val PROFILE_DVHE_DTB = 0x20 // MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheDtb (Profil 7)

    /** Dolby-Vision-Profil aus "dvhe.07.06" / "dvh1.08.06" … (oder -1) */
    fun profileOf(format: Format): Int {
        if (format.sampleMimeType != MimeTypes.VIDEO_DOLBY_VISION) return -1
        val parts = format.codecs?.split('.') ?: return -1
        return parts.getOrNull(1)?.toIntOrNull() ?: -1
    }

    @Volatile private var nativeP7: Boolean? = null

    /** Kann dieses Gerät Profil 7 wirklich als Dolby Vision (Decoder meldet Profil 7 und Bildschirm kann DV)? */
    private fun nativeProfile7(context: Context): Boolean = nativeP7 ?: run {
        val ok = try {
            val decoder = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                val type = info.supportedTypes.firstOrNull { it.equals(MimeTypes.VIDEO_DOLBY_VISION, ignoreCase = true) }
                !info.isEncoder && type != null && info.getCapabilitiesForType(type).profileLevels.any { it.profile == PROFILE_DVHE_DTB }
            }
            decoder && displaySupportsDolbyVision(context)
        } catch (e: RuntimeException) {
            Timber.d(e, "Romeserver: Dolby-Vision-Prüfung fehlgeschlagen")
            false
        }
        nativeP7 = ok
        ok
    }

    @Suppress("DEPRECATION")
    private fun displaySupportsDolbyVision(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return false
        return display.hdrCapabilities?.supportedHdrTypes?.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) == true
    }

    /** Profil 7 ohne echten DV-Weg → dasselbe Video als HEVC (Basisschicht, HDR10-Farbinfos bleiben erhalten) */
    fun adapt(context: Context, format: Format): Format {
        if (profileOf(format) != 7 || nativeProfile7(context)) return format
        return format.buildUpon()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setCodecs(null) // (Profil/Stufe nicht aus dem DV-Kennzeichen ableiten – die Basisschicht ist HEVC Main10)
            .build()
    }

    /** Bildspur-Renderer, der Profil 7 als HEVC behandelt (Auswahl des Decoders, Prüfung, Einrichtung) */
    class VideoRenderer(private val ctx: Context, builder: MediaCodecVideoRenderer.Builder) : MediaCodecVideoRenderer(builder) {
        override fun supportsFormat(mediaCodecSelector: MediaCodecSelector, format: Format): Int =
            super.supportsFormat(mediaCodecSelector, adapt(ctx, format))

        override fun getDecoderInfos(
            mediaCodecSelector: MediaCodecSelector,
            format: Format,
            requiresSecureDecoder: Boolean,
        ): List<MediaCodecInfo> = super.getDecoderInfos(mediaCodecSelector, adapt(ctx, format), requiresSecureDecoder)

        override fun onInputFormatChanged(formatHolder: FormatHolder): DecoderReuseEvaluation? {
            formatHolder.format?.let { f -> formatHolder.format = adapt(ctx, f) }
            return super.onInputFormatChanged(formatHolder)
        }
    }

    /** Standard-Renderer, nur die Bildspur (MediaCodec) durch [VideoRenderer] ersetzt */
    open class RenderersFactory(context: Context) : DefaultRenderersFactory(context) {
        override fun buildVideoRenderers(
            context: Context,
            extensionRendererMode: Int,
            mediaCodecSelector: MediaCodecSelector,
            enableDecoderFallback: Boolean,
            eventHandler: Handler,
            eventListener: VideoRendererEventListener,
            allowedVideoJoiningTimeMs: Long,
            out: ArrayList<Renderer>,
        ) {
            val built = ArrayList<Renderer>()
            super.buildVideoRenderers(
                context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
                eventHandler, eventListener, allowedVideoJoiningTimeMs, built,
            )
            for (i in built.indices) {
                if (built[i]::class.java != MediaCodecVideoRenderer::class.java) continue
                built[i] = VideoRenderer(
                    context,
                    MediaCodecVideoRenderer.Builder(context)
                        .setCodecAdapterFactory(getCodecAdapterFactory())
                        .setMediaCodecSelector(mediaCodecSelector)
                        .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
                        .setEnableDecoderFallback(enableDecoderFallback)
                        .setEventHandler(eventHandler)
                        .setEventListener(eventListener)
                        .setMaxDroppedFramesToNotify(DefaultRenderersFactory.MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY),
                )
            }
            out.addAll(built)
        }
    }
}

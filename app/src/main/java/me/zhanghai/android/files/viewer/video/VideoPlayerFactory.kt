/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.video.VideoRendererEventListener
import me.zhanghai.android.files.settings.PerformanceModeManager

/** The player of the app's videos: the same for the video player and for the videos of the gallery. */
@OptIn(UnstableApi::class)
internal object VideoPlayerFactory {
    fun create(context: Context, isRemote: Boolean, seekStepMs: Long): ExoPlayer {
        val ultraRam = PerformanceModeManager.isEnabled
        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildVideoRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                eventHandler: Handler,
                eventListener: VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long,
                out: ArrayList<Renderer>
            ) {
                // First in the list: AV1 goes to dav1d on every core when there is no AV1
                // hardware decoder; every other format falls through to MediaCodec.
                if (Av1SoftwareDecoder.shouldUse()) {
                    out.add(Av1SoftwareDecoder.createRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener))
                }
                super.buildVideoRenderers(
                    context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
                    eventHandler, eventListener, allowedVideoJoiningTimeMs, out
                )
            }
        }
            // If the preferred (hardware) decoder cannot be configured for this stream, try the
            // next one instead of failing: the main reason 4K files "don't play" on some devices.
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
        // Sources are local, so a few MB of queued samples are plenty. ExoPlayer's default video
        // target (~128 MB) kept ~40 MB of 4K samples on the Java heap, which on low-RAM devices
        // means GC pauses and dropped frames.
        // Over the network there are pauses to cover: more seconds ahead, within the same memory.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                if (isRemote) 20_000 else if (ultraRam) 2_500 else 5_000,
                if (isRemote) 50_000 else if (ultraRam) 8_000 else 15_000,
                if (isRemote) 1_500 else 1_000,
                if (isRemote) 4_000 else 2_000
            )
            .setTargetBufferBytes(sampleBufferBytes(Runtime.getRuntime().maxMemory(), ultraRam))
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        val player = ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(context, IndexingExtractorsFactory()))
            .setLoadControl(loadControl)
            .setSeekBackIncrementMs(seekStepMs)
            .setSeekForwardIncrementMs(seekStepMs)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        player.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
        return player
    }
}

/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.MotionEvent
import android.widget.SeekBar
import androidx.annotation.OptIn
import androidx.core.view.isVisible
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java8.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.ImageViewerVideoItemBinding
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.viewer.video.IndexingExtractorsFactory
import me.zhanghai.android.files.viewer.video.RemoteVideoSource
import me.zhanghai.android.files.viewer.video.VideoPlayerFactory
import me.zhanghai.android.files.viewer.video.VideoResumeStore
import me.zhanghai.android.files.viewer.video.formatTime

/**
 * Plays the videos of the gallery in their page. There is one player at most: it is created when a
 * video starts and released as soon as its page is left, so swiping through a folder of videos
 * never holds more than one decoder.
 */
@OptIn(UnstableApi::class)
internal class GalleryVideoPlayer(
    private val context: Context,
    /** The page needs the screen for itself: the video has been playing for a moment. */
    private val hideChrome: () -> Unit,
    /** The server only sends whole files: only the video player can copy the video first. */
    private val openPlayer: (Path) -> Unit
) {
    /** Where a video was: to go on after a rotation, or after being hidden. */
    class Snapshot(val path: Path, val positionMs: Long, val isPlaying: Boolean)

    /** The video of the page, playing or paused; null with none. */
    var path: Path? = null
        private set

    private var player: ExoPlayer? = null
    private var remoteSource: RemoteVideoSource? = null
    private var binding: ImageViewerVideoItemBinding? = null

    private var isChromeVisible = true
    private var isTracking = false

    private val resumeStore = VideoResumeStore(context)
    /** Also the short videos, which [resumeStore] leaves out: only while the gallery is open. */
    private val positions = HashMap<Path, Long>()

    private val handler = Handler(Looper.getMainLooper())
    private val hideChromeRunnable = Runnable { if (player?.isPlaying == true && !isTracking) hideChrome() }
    private val progressRunnable = object : Runnable {
        override fun run() {
            updateProgress()
            handler.postDelayed(this, PROGRESS_INTERVAL_MS)
        }
    }

    /** A page that shows its thumbnail, and nothing of a player. */
    @SuppressLint("ClickableViewAccessibility")
    fun bind(path: Path, binding: ImageViewerVideoItemBinding) {
        showIdle(binding)
        binding.playButton.setOnClickListener { togglePlayPause(path, binding) }
        binding.openPlayer.setOnClickListener { openPlayer(path) }
        binding.seekBar.setOnTouchListener { view, event ->
            // A finger on the bar moves the video, not the pages.
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                view.parent.requestDisallowInterceptTouchEvent(true)
            }
            false
        }
        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) binding.elapsed.text = formatTime(progress.toLong())
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                isTracking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                isTracking = false
                if (this@GalleryVideoPlayer.binding === binding) {
                    player?.seekTo(seekBar.progress.toLong())
                }
                scheduleHideChrome()
            }
        })
    }

    /** The page is used for another file, or its list has changed. */
    fun unbind(binding: ImageViewerVideoItemBinding) {
        if (this.binding === binding) release()
    }

    private fun togglePlayPause(path: Path, binding: ImageViewerVideoItemBinding) {
        val player = player
        if (player == null || this.binding !== binding) {
            play(path, binding, savedPosition(path), true)
            return
        }
        when {
            player.isPlaying -> player.pause()
            else -> {
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
            }
        }
    }

    fun play(path: Path, binding: ImageViewerVideoItemBinding, positionMs: Long, isPlaying: Boolean) {
        release()
        this.path = path
        this.binding = binding
        val player = VideoPlayerFactory.create(context, !path.isLinuxPath, SEEK_STEP_MS)
        this.player = player
        player.addListener(listener)
        player.setVideoTextureView(binding.videoTexture)
        if (path.isLinuxPath && path.toFile().canRead()) {
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(path.toFile())))
        } else {
            val source = RemoteVideoSource(path)
            remoteSource = source
            player.setMediaSource(
                DefaultMediaSourceFactory(source, IndexingExtractorsFactory())
                    .createMediaSource(MediaItem.fromUri(source.uri))
            )
        }
        if (positionMs > 0) player.seekTo(positionMs)
        player.playWhenReady = isPlaying
        player.prepare()
        // The texture only gets its surface once it is laid out; the thumbnail stays over it until
        // the first frame.
        binding.videoFrame.isVisible = true
        binding.errorText.isVisible = false
        updateButton()
        updateControls()
        handler.post(progressRunnable)
        Log.i(TAG, "Video ${path.fileName} at=$positionMs playing=$isPlaying")
    }

    /** Where the video of the page is, if there is one; [keepPlaying] if it should go on by itself. */
    fun snapshot(keepPlaying: Boolean): Snapshot? {
        val path = path ?: return null
        val player = player ?: return null
        return Snapshot(path, currentPosition(player), keepPlaying && player.playWhenReady)
    }

    fun savedPosition(path: Path): Long = positions[path] ?: resumeStore.get(path.toString()) ?: 0

    fun setSavedPosition(path: Path, positionMs: Long) {
        positions[path] = positionMs
    }

    /** With the app bar: the controls of the video show and hide with it. */
    fun setChromeVisible(visible: Boolean) {
        isChromeVisible = visible
        updateButton()
        updateControls()
        handler.removeCallbacks(hideChromeRunnable)
        if (visible) scheduleHideChrome()
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        val path = path
        val player = player
        val binding = binding
        this.path = null
        this.player = null
        this.binding = null
        isTracking = false
        if (player != null) {
            if (path != null) {
                val position = currentPosition(player)
                positions[path] = position
                val duration = player.duration
                if (duration != C.TIME_UNSET) resumeStore.put(path.toString(), position, duration)
            }
            player.removeListener(listener)
            player.release()
            Log.i(TAG, "Video released ${path?.fileName}")
        }
        remoteSource?.close()
        remoteSource = null
        if (binding != null) showIdle(binding)
    }

    private fun currentPosition(player: ExoPlayer): Long =
        if (player.playbackState == Player.STATE_ENDED) 0 else player.currentPosition

    private fun showIdle(binding: ImageViewerVideoItemBinding) {
        binding.root.keepScreenOn = false
        binding.videoFrame.isVisible = false
        binding.thumbnail.isVisible = true
        binding.buffering.isVisible = false
        binding.errorText.isVisible = false
        binding.controls.isVisible = false
        binding.playButton.isVisible = true
        binding.playButton.setImageResource(R.drawable.ic_play_arrow_24dp)
        binding.playButton.contentDescription = context.getString(R.string.om_open_play_video)
    }

    private fun updateButton() {
        val binding = binding ?: return
        val player = player ?: return
        // Not the state of being buffering, which would make the button blink on every seek.
        val isPlaying = player.playWhenReady && player.playbackState != Player.STATE_ENDED &&
            player.playbackState != Player.STATE_IDLE
        val isBuffering = player.playbackState == Player.STATE_BUFFERING
        binding.buffering.isVisible = isBuffering
        binding.playButton.isVisible = !isBuffering && (!isPlaying || isChromeVisible)
        binding.playButton.setImageResource(
            if (isPlaying) R.drawable.ic_pause_24dp else R.drawable.ic_play_arrow_24dp
        )
        binding.playButton.contentDescription = context.getString(
            if (isPlaying) R.string.om_video_pip_pause else R.string.om_open_play_video
        )
        binding.root.keepScreenOn = isPlaying
    }

    private fun updateControls() {
        val binding = binding ?: return
        binding.controls.isVisible = isChromeVisible
        updateProgress()
    }

    private fun updateProgress() {
        val binding = binding ?: return
        val player = player ?: return
        if (!binding.controls.isVisible || isTracking) return
        val duration = player.duration.takeIf { it != C.TIME_UNSET }
        binding.seekBar.isEnabled = duration != null && player.isCurrentMediaItemSeekable
        val durationText = if (duration != null) formatTime(duration) else UNKNOWN_TIME
        // Only what changed: the same text again would also redraw the page.
        if (binding.duration.text.toString() != durationText) binding.duration.text = durationText
        val max = (duration ?: 0).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        if (binding.seekBar.max != max) binding.seekBar.max = max
        val position = player.currentPosition.coerceAtLeast(0)
        binding.seekBar.progress = if (duration != null) position.coerceAtMost(max.toLong()).toInt() else 0
        val elapsed = formatTime(position)
        if (binding.elapsed.text.toString() != elapsed) binding.elapsed.text = elapsed
    }

    private fun scheduleHideChrome() {
        handler.removeCallbacks(hideChromeRunnable)
        if (isChromeVisible && player?.isPlaying == true) {
            handler.postDelayed(hideChromeRunnable, HIDE_CHROME_DELAY_MS)
        }
    }

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) player?.pause()
            if (playbackState != Player.STATE_IDLE) binding?.errorText?.isVisible = false
            updateButton()
            updateProgress()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = updateButton()

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) scheduleHideChrome() else handler.removeCallbacks(hideChromeRunnable)
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) = updateProgress()

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width == 0 || videoSize.height == 0) return
            binding?.videoFrame?.setAspectRatio(
                videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
            )
        }

        override fun onRenderedFirstFrame() {
            binding?.thumbnail?.isVisible = false
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "Playback error ${error.errorCodeName}", error)
            val path = path
            val binding = binding
            if (path != null && remoteSource != null && generateSequence<Throwable>(error) { it.cause }
                    .any { it is RemoteVideoSource.RangeNotSupportedException }) {
                // Not from the player's own callback. Released, or coming back would try again.
                handler.post {
                    release()
                    openPlayer(path)
                }
                return
            }
            binding?.errorText?.apply {
                text = context.getString(R.string.om_video_load_error_format, error.errorCodeName)
                isVisible = true
            }
            updateButton()
        }
    }

    companion object {
        private const val TAG = "OMGallery"
        private const val SEEK_STEP_MS = 10_000L
        private const val PROGRESS_INTERVAL_MS = 250L
        private const val HIDE_CHROME_DELAY_MS = 3_000L
        private const val UNKNOWN_TIME = "--:--"
    }
}

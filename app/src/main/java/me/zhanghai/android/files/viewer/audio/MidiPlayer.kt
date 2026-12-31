/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlin.random.Random

/**
 * Plays MIDI files with Android's own [MediaPlayer] (Sonivox EAS synthesizer), because ExoPlayer
 * has no MIDI synthesizer. It is a [Player] as ExoPlayer is, so [MusicService] gives the MIDI files
 * the same window, notification and queue as the other songs.
 *
 * With Shuffle on the songs themselves are in the order they play in: [SimpleBasePlayer] does not
 * know any other order.
 */
@OptIn(UnstableApi::class)
internal class MidiPlayer(context: Context) : SimpleBasePlayer(Looper.getMainLooper()) {
    private class Song(val id: Long, val mediaItem: MediaItem) {
        var durationMs = C.TIME_UNSET
    }

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val audioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    private val handler = Handler(Looper.getMainLooper())

    private var songs = listOf<Song>()
        set(value) {
            field = value
            playlist = null
        }
    /** What [songs] are for [getState], which is asked for after every change. */
    private var playlist: List<MediaItemData>? = null
    /** [songs] as they were before Shuffle. */
    private var unshuffledSongs = listOf<Song>()
    private var nextSongId = 0L
    private var index = 0

    private var player: MediaPlayer? = null
    private var isPrepared = false
    private var state = Player.STATE_IDLE
    private var wantsToPlay = false
    private var playWhenReadyReason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
    private var startPositionMs = 0L
    private var error: PlaybackException? = null
    private var mode = Player.REPEAT_MODE_OFF
    private var isShuffled = false
    private var speed = 1f

    private var isNoisyRegistered = false
    private var focusRequest: AudioFocusRequest? = null
    private var resumesOnFocusGain = false

    /** As the one of ExoPlayer: stops after the song playing now. */
    var pauseAtEndOfMediaItems = false

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                pauseFor(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)
            }
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS ->
                pauseFor(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                val wasPlaying = wantsToPlay
                pauseFor(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
                resumesOnFocusGain = wasPlaying
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK ->
                runCatching { player?.setVolume(DUCK_VOLUME, DUCK_VOLUME) }
            AudioManager.AUDIOFOCUS_GAIN -> {
                runCatching { player?.setVolume(1f, 1f) }
                if (resumesOnFocusGain) {
                    resumesOnFocusGain = false
                    wantsToPlay = true
                    playWhenReadyReason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
                    applyPlayWhenReady()
                    invalidateState()
                }
            }
        }
    }

    override fun getState(): State {
        val builder = State.Builder()
            .setAvailableCommands(COMMANDS)
            .setPlayWhenReady(wantsToPlay, playWhenReadyReason)
            .setRepeatMode(mode)
            .setShuffleModeEnabled(isShuffled)
            .setPlaybackParameters(PlaybackParameters(speed))
            .setMaxSeekToPreviousPositionMs(MAX_SEEK_TO_PREVIOUS_MS)
            .setPlayerError(error)
            .setPlaylist(playlist ?: createPlaylist().also { playlist = it })
            .setPlaybackState(
                // Without songs a player is idle or ended.
                if (songs.isEmpty() && state != Player.STATE_IDLE) Player.STATE_ENDED else state
            )
        if (songs.isNotEmpty()) {
            builder.setCurrentMediaItemIndex(index)
            builder.setContentPositionMs { currentPositionMs() }
        }
        return builder.build()
    }

    private fun createPlaylist(): List<MediaItemData> =
        songs.map { song ->
            MediaItemData.Builder(song.id)
                .setMediaItem(song.mediaItem)
                .setIsSeekable(true)
                .setDurationUs(
                    if (song.durationMs == C.TIME_UNSET) C.TIME_UNSET else song.durationMs * 1000
                )
                .build()
        }

    private fun currentPositionMs(): Long =
        if (isPrepared) {
            runCatching { player?.currentPosition?.toLong() }.getOrNull()?.coerceAtLeast(0) ?: 0
        } else {
            startPositionMs
        }

    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long
    ): ListenableFuture<*> {
        songs = mediaItems.map { Song(nextSongId++, it) }
        unshuffledSongs = songs
        val first = if (startIndex == C.INDEX_UNSET) 0 else startIndex
        index = first.coerceIn(0, (songs.size - 1).coerceAtLeast(0))
        if (isShuffled) shuffle()
        load(if (startPositionMs == C.TIME_UNSET) 0 else startPositionMs)
        return done()
    }

    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
        val current = songs.getOrNull(index)
        val moving = songs.subList(fromIndex, toIndex).toList()
        val others = songs - moving.toSet()
        songs = others.subList(0, newIndex) + moving + others.subList(newIndex, others.size)
        if (!isShuffled) unshuffledSongs = songs
        index = songs.indexOf(current).coerceAtLeast(0)
        return done()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        val current = songs.getOrNull(index)
        val removed = songs.subList(fromIndex, toIndex).toSet()
        songs = songs.filter { it !in removed }
        unshuffledSongs = unshuffledSongs.filter { it !in removed }
        if (current in removed) {
            // The one after it takes its place, as in ExoPlayer.
            val isLast = fromIndex >= songs.size
            index = if (isLast) (songs.size - 1).coerceAtLeast(0) else fromIndex
            load(0)
            if (isLast && state != Player.STATE_IDLE) end()
        } else {
            index = songs.indexOf(current).coerceAtLeast(0)
        }
        return done()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        error = null
        if (state == Player.STATE_IDLE) {
            state = if (songs.isEmpty()) Player.STATE_ENDED else Player.STATE_BUFFERING
            load(startPositionMs)
        }
        return done()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        resumesOnFocusGain = false
        wantsToPlay = playWhenReady
        playWhenReadyReason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
        applyPlayWhenReady()
        return done()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        if (songs.isEmpty()) return done()
        val target = if (mediaItemIndex == C.INDEX_UNSET) index else mediaItemIndex
        val position = if (positionMs == C.TIME_UNSET) 0 else positionMs
        if (target == index && isPrepared) {
            if (state == Player.STATE_ENDED) state = Player.STATE_READY
            runCatching { player?.seekTo(position.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
            applyPlayWhenReady()
        } else {
            index = target.coerceIn(songs.indices)
            if (state != Player.STATE_IDLE) state = Player.STATE_BUFFERING
            load(position)
        }
        return done()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        mode = repeatMode
        return done()
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        if (shuffleModeEnabled != isShuffled) {
            isShuffled = shuffleModeEnabled
            if (isShuffled) {
                unshuffledSongs = songs
                shuffle()
            } else {
                val current = songs.getOrNull(index)
                songs = unshuffledSongs
                index = songs.indexOf(current).coerceAtLeast(0)
            }
        }
        return done()
    }

    private fun shuffle() {
        val order = MusicQueue.shuffled(songs.size, index, Random.Default)
        songs = order.map { songs[it] }
        index = 0
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        speed = playbackParameters.speed
        // Setting the speed of a paused MediaPlayer starts it.
        player?.let { if (isPrepared && wantsToPlay && state == Player.STATE_READY) applySpeed(it) }
        return done()
    }

    override fun handleStop(): ListenableFuture<*> {
        startPositionMs = currentPositionMs()
        releasePlayer()
        state = Player.STATE_IDLE
        unregisterNoisy()
        abandonFocus()
        return done()
    }

    override fun handleRelease(): ListenableFuture<*> {
        releasePlayer()
        unregisterNoisy()
        abandonFocus()
        return done()
    }

    private fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()

    /** Opens the current song, unless the player is idle: then it waits for prepare(). */
    private fun load(positionMs: Long) {
        releasePlayer()
        startPositionMs = positionMs
        if (state == Player.STATE_IDLE) return
        val uri = songs.getOrNull(index)?.mediaItem?.localConfiguration?.uri
        if (uri == null) {
            end()
            return
        }
        state = Player.STATE_BUFFERING
        val mediaPlayer = MediaPlayer()
        player = mediaPlayer
        try {
            mediaPlayer.setAudioAttributes(audioAttributes)
            mediaPlayer.setWakeMode(appContext, PowerManager.PARTIAL_WAKE_LOCK)
            mediaPlayer.setDataSource(appContext, uri)
            mediaPlayer.setOnPreparedListener { onPrepared(it) }
            mediaPlayer.setOnCompletionListener { if (it === player) onSongEnd() }
            mediaPlayer.setOnErrorListener { failed, what, extra ->
                if (failed === player) fail("MIDI error ($what/$extra)", null)
                true
            }
            mediaPlayer.prepareAsync()
        } catch (e: Exception) {
            // Not while the call that opens it is still being handled.
            handler.post {
                if (mediaPlayer === player) fail(e.message ?: "Cannot play MIDI", e)
            }
        }
    }

    private fun onPrepared(prepared: MediaPlayer) {
        if (prepared !== player) return
        isPrepared = true
        state = Player.STATE_READY
        songs.getOrNull(index)?.durationMs = prepared.duration.toLong().takeIf { it > 0 } ?: C.TIME_UNSET
        playlist = null
        if (startPositionMs > 0) runCatching { prepared.seekTo(startPositionMs.toInt()) }
        applyPlayWhenReady()
        invalidateState()
    }

    private fun onSongEnd() {
        if (pauseAtEndOfMediaItems) {
            wantsToPlay = false
            playWhenReadyReason = Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
        }
        val next = MusicQueue.positionAfterEnd(index, songs.size, mode)
        when {
            next == null -> end()
            next == index && isPrepared -> {
                runCatching { player?.seekTo(0) }
                applyPlayWhenReady()
            }
            else -> {
                index = next
                load(0)
            }
        }
        invalidateState()
    }

    private fun end() {
        state = Player.STATE_ENDED
        unregisterNoisy()
        abandonFocus()
    }

    private fun fail(message: String, cause: Exception?) {
        Log.w(TAG, "$message: ${songs.getOrNull(index)?.mediaItem?.mediaId}", cause)
        releasePlayer()
        state = Player.STATE_IDLE
        startPositionMs = 0
        error = PlaybackException(message, cause, PlaybackException.ERROR_CODE_DECODING_FAILED)
        unregisterNoisy()
        abandonFocus()
        invalidateState()
    }

    /** Starts or pauses what is ready, as asked. */
    private fun applyPlayWhenReady() {
        val mediaPlayer = player ?: return
        if (!isPrepared || state != Player.STATE_READY) return
        if (wantsToPlay) {
            requestFocus()
            registerNoisy()
            runCatching {
                mediaPlayer.start()
                applySpeed(mediaPlayer)
            }.onFailure { Log.w(TAG, "MIDI start failed", it) }
        } else {
            runCatching { if (mediaPlayer.isPlaying) mediaPlayer.pause() }
            unregisterNoisy()
        }
    }

    private fun pauseFor(reason: Int) {
        resumesOnFocusGain = false
        if (!wantsToPlay) return
        wantsToPlay = false
        playWhenReadyReason = reason
        applyPlayWhenReady()
        invalidateState()
    }

    private fun applySpeed(mediaPlayer: MediaPlayer) {
        // Some synthesizers ignore or refuse another speed: the song goes on at the normal one.
        runCatching {
            val params = mediaPlayer.playbackParams
            if (params.speed != speed) {
                params.speed = speed
                mediaPlayer.playbackParams = params
            }
        }
    }

    private fun releasePlayer() {
        isPrepared = false
        player?.let { mediaPlayer ->
            player = null
            runCatching { mediaPlayer.setOnPreparedListener(null) }
            runCatching { mediaPlayer.setOnCompletionListener(null) }
            runCatching { mediaPlayer.setOnErrorListener(null) }
            runCatching { mediaPlayer.reset() }
            runCatching { mediaPlayer.release() }
        }
    }

    private fun requestFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(audioAttributes)
                .setOnAudioFocusChangeListener(focusListener)
                .build()
                .also { focusRequest = it }
            audioManager.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN
            )
        }
    }

    private fun abandonFocus() {
        resumesOnFocusGain = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(focusListener)
        }
    }

    private fun registerNoisy() {
        if (isNoisyRegistered) return
        ContextCompat.registerReceiver(
            appContext, noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        isNoisyRegistered = true
    }

    private fun unregisterNoisy() {
        if (!isNoisyRegistered) return
        runCatching { appContext.unregisterReceiver(noisyReceiver) }
        isNoisyRegistered = false
    }

    companion object {
        private const val TAG = "OMMidi"
        private const val DUCK_VOLUME = 0.25f
        /** Previous goes back to the start of the song after this long, as in ExoPlayer. */
        private const val MAX_SEEK_TO_PREVIOUS_MS = 3_000L

        private val COMMANDS = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP,
                Player.COMMAND_RELEASE, Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD,
                Player.COMMAND_SET_SPEED_AND_PITCH, Player.COMMAND_SET_SHUFFLE_MODE,
                Player.COMMAND_SET_REPEAT_MODE, Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA,
                Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS,
                Player.COMMAND_GET_TRACKS
            )
            .build()
    }
}

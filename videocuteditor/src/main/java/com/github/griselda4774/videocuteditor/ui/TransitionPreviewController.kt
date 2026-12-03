package com.github.griselda4774.videocuteditor.ui

import android.content.Context
import android.os.SystemClock
import android.view.Choreographer
import android.view.TextureView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.github.griselda4774.videocuteditor.composition.ScheduledClip
import com.github.griselda4774.videocuteditor.composition.TransitionFrameCalculator
import com.github.griselda4774.videocuteditor.composition.TransitionFrameState
import com.github.griselda4774.videocuteditor.composition.TransitionSchedule

/**
 * Per-frame visual state emitted by [TransitionPreviewController] for both preview surfaces.
 */
internal data class PreviewVisualUpdate(
    val track0State: TransitionFrameState,
    val track1State: TransitionFrameState,
    val timelineUs: Long,
    val totalDurationUs: Long,
    val isPlaying: Boolean,
)

/**
 * Drives real-time, render-free highlight preview using two pre-warmed [ExoPlayer] instances
 * (even cuts on Track 0, odd cuts on Track 1) synchronized against [TransitionSchedule] and
 * [TransitionFrameCalculator] — avoiding Media3 CompositionPlayer's multi-sequence deadlocks.
 */
internal class TransitionPreviewController(
    context: Context,
    private val session: PreviewSession,
    surfaceTrack0: TextureView,
    surfaceTrack1: TextureView,
    private val onVisualUpdate: (PreviewVisualUpdate) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val schedule: TransitionSchedule = session.schedule
    private val track0Clips: List<ScheduledClip> = schedule.clips.filter { it.trackIndex == 0 }
    private val track1Clips: List<ScheduledClip> = schedule.clips.filter { it.trackIndex == 1 }

    private val track0Slot: TrackSlot
    private val track1Slot: TrackSlot
    private val choreographer = Choreographer.getInstance()

    private var timelineUs: Long = 0L
    private var isPlayingRequested: Boolean = false
    private var isReleased: Boolean = false
    private var lastFrameElapsedMs: Long = 0L
    private var isScrubbing: Boolean = false

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (isReleased) return
            tickFrame()
            if (isPlayingRequested && !isScrubbing) {
                choreographer.postFrameCallback(this)
            }
        }
    }

    init {
        track0Slot = TrackSlot(
            trackIndex = 0,
            clips = track0Clips,
            player = createTrackPlayer(context, surfaceTrack0),
        )
        track1Slot = TrackSlot(
            trackIndex = 1,
            clips = track1Clips,
            player = createTrackPlayer(context, surfaceTrack1),
        )
        seekTo(0L)
    }

    fun play() {
        if (isReleased) return
        if (timelineUs >= schedule.totalDurationUs && schedule.totalDurationUs > 0L) {
            seekTo(0L)
        }
        isPlayingRequested = true
        lastFrameElapsedMs = SystemClock.elapsedRealtime()
        syncTrackPlaybackState(timelineUs, shouldPlay = true)
        choreographer.removeFrameCallback(frameCallback)
        choreographer.postFrameCallback(frameCallback)
        emitVisualUpdate()
    }

    fun pause() {
        if (isReleased) return
        isPlayingRequested = false
        choreographer.removeFrameCallback(frameCallback)
        track0Slot.pause()
        track1Slot.pause()
        emitVisualUpdate()
    }

    fun togglePlayPause() {
        if (isPlayingRequested) pause() else play()
    }

    fun beginScrub() {
        isScrubbing = true
        choreographer.removeFrameCallback(frameCallback)
        track0Slot.pause()
        track1Slot.pause()
    }

    fun scrubTo(targetTimelineUs: Long) {
        seekTo(targetTimelineUs)
    }

    fun endScrub() {
        isScrubbing = false
        if (isPlayingRequested) {
            lastFrameElapsedMs = SystemClock.elapsedRealtime()
            syncTrackPlaybackState(timelineUs, shouldPlay = true)
            choreographer.postFrameCallback(frameCallback)
        }
        emitVisualUpdate()
    }

    fun seekTo(targetTimelineUs: Long) {
        if (isReleased) return
        timelineUs = targetTimelineUs.coerceIn(0L, schedule.totalDurationUs.coerceAtLeast(0L))
        lastFrameElapsedMs = SystemClock.elapsedRealtime()
        track0Slot.seekForTimeline(timelineUs)
        track1Slot.seekForTimeline(timelineUs)
        if (isPlayingRequested && !isScrubbing) {
            syncTrackPlaybackState(timelineUs, shouldPlay = true)
        }
        emitVisualUpdate()
    }

    fun release() {
        if (isReleased) return
        isReleased = true
        isPlayingRequested = false
        choreographer.removeFrameCallback(frameCallback)
        track0Slot.release()
        track1Slot.release()
    }

    private fun createTrackPlayer(context: Context, textureView: TextureView): ExoPlayer {
        return ExoPlayer.Builder(context).build().apply {
            setVideoTextureView(textureView)
            setMediaItem(MediaItem.fromUri(session.sourceUri))
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    val message = error.cause?.localizedMessage?.takeIf { it.isNotBlank() }
                        ?: error.localizedMessage
                        ?: "Unable to play this preview."
                    pause()
                    onError(message)
                }
            })
            prepare()
        }
    }

    private fun tickFrame() {
        val nowMs = SystemClock.elapsedRealtime()
        val deltaUs = ((nowMs - lastFrameElapsedMs).coerceIn(0L, MAX_FRAME_DELTA_MS)) * 1_000L
        lastFrameElapsedMs = nowMs

        val activeSlots = listOf(track0Slot, track1Slot).filter { it.hasActiveClip(timelineUs) }
        val allActiveReady = activeSlots.all { it.isReadyForPlayback() }
        if (allActiveReady) {
            // Keep master clock monotonic while anchored to the active ExoPlayer media clock.
            val primaryClockUs = deriveTimelineFromActivePlayer(activeSlots)
            val wallNextUs = timelineUs + deltaUs
            timelineUs = when {
                primaryClockUs != null && primaryClockUs > timelineUs -> primaryClockUs
                primaryClockUs != null && wallNextUs - primaryClockUs <= CLOCK_JITTER_US -> wallNextUs
                else -> wallNextUs
            }.coerceAtMost(schedule.totalDurationUs)
        }

        if (timelineUs >= schedule.totalDurationUs) {
            timelineUs = schedule.totalDurationUs
            isPlayingRequested = false
            track0Slot.pause()
            track1Slot.pause()
            emitVisualUpdate()
            return
        }

        syncTrackPlaybackState(timelineUs, shouldPlay = isPlayingRequested)
        emitVisualUpdate()
    }

    private fun deriveTimelineFromActivePlayer(activeSlots: List<TrackSlot>): Long? {
        // Prefer the newest incoming active clip during transitions so handoff never stalls when outgoing ends.
        val driver = activeSlots.maxByOrNull { it.activeClip?.index ?: -1 } ?: return null
        val clip = driver.activeClip ?: return null
        if (!driver.player.isPlaying) return null
        val sourcePosUs = driver.player.currentPosition * 1_000L
        if (sourcePosUs < clip.sourceStartUs - CLOCK_JITTER_US) return null
        val localUs = (sourcePosUs - clip.sourceStartUs).coerceIn(0L, clip.durationUs)
        return clip.timelineStartUs + localUs
    }

    private fun syncTrackPlaybackState(nowUs: Long, shouldPlay: Boolean) {
        track0Slot.update(nowUs, shouldPlay)
        track1Slot.update(nowUs, shouldPlay)
    }

    private fun emitVisualUpdate() {
        val track0State = TransitionFrameCalculator.evaluate(schedule, trackIndex = 0, timelineUs)
        val track1State = TransitionFrameCalculator.evaluate(schedule, trackIndex = 1, timelineUs)
        onVisualUpdate(
            PreviewVisualUpdate(
                track0State = track0State,
                track1State = track1State,
                timelineUs = timelineUs,
                totalDurationUs = schedule.totalDurationUs,
                isPlaying = isPlayingRequested,
            )
        )
    }

    /**
     * Manages one [ExoPlayer] assigned to either even (Track 0) or odd (Track 1) clips,
     * pre-seeking to the next scheduled clip ahead of time so transitions start instantaneously.
     */
    private class TrackSlot(
        private val trackIndex: Int,
        private val clips: List<ScheduledClip>,
        val player: ExoPlayer,
    ) {
        var activeClip: ScheduledClip? = null
            private set

        private var preparedClipIndex: Int = -1

        fun hasActiveClip(nowUs: Long): Boolean = findActiveClip(nowUs) != null

        fun isReadyForPlayback(): Boolean {
            val state = player.playbackState
            return state == Player.STATE_READY || state == Player.STATE_ENDED
        }

        fun seekForTimeline(nowUs: Long) {
            val active = findActiveClip(nowUs)
            if (active != null) {
                activeClip = active
                preparedClipIndex = active.index
                val targetSourceUs = active.sourceStartUs + (nowUs - active.timelineStartUs)
                player.seekTo((targetSourceUs / 1_000L).coerceAtLeast(0L))
                applyAudioGain(active, nowUs)
            } else {
                activeClip = null
                player.pause()
                player.volume = 0f
                prewarmNextClip(nowUs)
            }
        }

        fun update(nowUs: Long, shouldPlay: Boolean) {
            val active = findActiveClip(nowUs)
            if (active != null) {
                if (preparedClipIndex != active.index) {
                    preparedClipIndex = active.index
                    val targetSourceUs = active.sourceStartUs + (nowUs - active.timelineStartUs)
                    player.seekTo((targetSourceUs / 1_000L).coerceAtLeast(0L))
                }
                activeClip = active
                applyAudioGain(active, nowUs)
                if (shouldPlay && !player.playWhenReady) {
                    player.playWhenReady = true
                } else if (!shouldPlay && player.playWhenReady) {
                    player.playWhenReady = false
                }
            } else {
                activeClip = null
                if (player.playWhenReady) {
                    player.playWhenReady = false
                }
                player.volume = 0f
                prewarmNextClip(nowUs)
            }
        }

        fun pause() {
            player.playWhenReady = false
        }

        fun release() {
            player.clearVideoSurface()
            player.release()
        }

        private fun findActiveClip(nowUs: Long): ScheduledClip? =
            clips.firstOrNull { nowUs >= it.timelineStartUs && nowUs < it.timelineEndUs }

        private fun prewarmNextClip(nowUs: Long) {
            val next = clips.firstOrNull { it.timelineStartUs >= nowUs } ?: return
            if (preparedClipIndex == next.index) return
            preparedClipIndex = next.index
            player.playWhenReady = false
            player.seekTo((next.sourceStartUs / 1_000L).coerceAtLeast(0L))
        }

        private fun applyAudioGain(clip: ScheduledClip, nowUs: Long) {
            val localUs = (nowUs - clip.timelineStartUs).coerceIn(0L, clip.durationUs)
            var gain = 1f
            if (clip.incomingOverlapUs > 0L && localUs < clip.incomingOverlapUs) {
                gain *= (localUs.toFloat() / clip.incomingOverlapUs.toFloat()).coerceIn(0f, 1f)
            }
            val outgoingStartUs = clip.durationUs - clip.outgoingOverlapUs
            if (clip.outgoingOverlapUs > 0L && localUs > outgoingStartUs) {
                val remainingUs = (clip.durationUs - localUs).coerceAtLeast(0L)
                gain *= (remainingUs.toFloat() / clip.outgoingOverlapUs.toFloat()).coerceIn(0f, 1f)
            }
            player.volume = gain
        }
    }

    companion object {
        private const val MAX_FRAME_DELTA_MS = 100L
        private const val CLOCK_JITTER_US = 80_000L
    }
}

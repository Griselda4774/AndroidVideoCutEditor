package com.github.griselda4774.videocuteditor.composition

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import com.github.griselda4774.videocuteditor.model.VideoCut
import com.github.griselda4774.videocuteditor.model.VideoTransition
import com.github.griselda4774.videocuteditor.model.VideoTransitionSettings
import com.github.griselda4774.videocuteditor.storage.VideoMetadata

/**
 * Result of building a Media3 [Composition] shared by both real-time preview and MP4 export.
 */
@OptIn(UnstableApi::class)
internal data class BuiltComposition(
    val composition: Composition,
    val schedule: TransitionSchedule,
)

/**
 * Builds a single-pass Media3 [Composition] directly from source clip time ranges,
 * using two interleaved tracks with gaps when transitions are enabled.
 */
@OptIn(UnstableApi::class)
internal object TransitionCompositionBuilder {

    fun build(
        sourceUri: Uri,
        cuts: List<VideoCut>,
        settings: VideoTransitionSettings,
        metadata: VideoMetadata,
    ): BuiltComposition {
        require(cuts.isNotEmpty()) { "There are no clips to compose." }
        require(metadata.hasVideo) { "The source video doesn't contain a video track." }

        val schedule = TransitionScheduleCalculator.build(cuts, settings)
        val useTwoTracks = settings.transition != VideoTransition.NONE && schedule.clips.size > 1

        val sequences = if (useTwoTracks) {
            listOf(
                buildTrackSequence(sourceUri, schedule, trackIndex = 0, hasAudio = metadata.hasAudio),
                buildTrackSequence(sourceUri, schedule, trackIndex = 1, hasAudio = metadata.hasAudio),
            )
        } else {
            listOf(buildSingleSequence(sourceUri, schedule, hasAudio = metadata.hasAudio))
        }

        val compositionBuilder = Composition.Builder(sequences)
        if (useTwoTracks) {
            compositionBuilder.setVideoCompositorSettings(
                TransitionVideoCompositorSettings(
                    schedule = schedule,
                    fallbackWidth = ensureEvenDimension(metadata.displayWidth),
                    fallbackHeight = ensureEvenDimension(metadata.displayHeight),
                )
            )
        }

        return BuiltComposition(
            composition = compositionBuilder.build(),
            schedule = schedule,
        )
    }

    private fun buildSingleSequence(
        sourceUri: Uri,
        schedule: TransitionSchedule,
        hasAudio: Boolean,
    ): EditedMediaItemSequence {
        val builder = EditedMediaItemSequence.Builder()
        for (clip in schedule.clips) {
            builder.addItem(makeEditedMediaItem(sourceUri, clip, VideoTransition.NONE, hasAudio))
        }
        return builder.build()
    }

    private fun buildTrackSequence(
        sourceUri: Uri,
        schedule: TransitionSchedule,
        trackIndex: Int,
        hasAudio: Boolean,
    ): EditedMediaItemSequence {
        val builder = EditedMediaItemSequence.Builder()
            .experimentalSetForceVideoTrack(true)
        if (hasAudio) {
            // Keep silent gaps aligned with the primary audio track.
            builder.experimentalSetForceAudioTrack(true)
        }

        var cursorUs = 0L
        val trackClips = schedule.clips.filter { it.trackIndex == trackIndex }
        for (clip in trackClips) {
            val gapUs = clip.timelineStartUs - cursorUs
            if (gapUs > 0L) {
                builder.addGap(gapUs)
            }
            builder.addItem(makeEditedMediaItem(sourceUri, clip, schedule.transition, hasAudio))
            cursorUs = clip.timelineEndUs
        }

        val trailingGapUs = schedule.totalDurationUs - cursorUs
        if (trailingGapUs > 0L) {
            builder.addGap(trailingGapUs)
        }
        return builder.build()
    }

    private fun makeEditedMediaItem(
        sourceUri: Uri,
        clip: ScheduledClip,
        transition: VideoTransition,
        hasAudio: Boolean,
    ): EditedMediaItem {
        val mediaItem = MediaItem.Builder()
            .setUri(sourceUri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionUs(clip.sourceStartUs)
                    .setEndPositionUs(clip.sourceEndUs)
                    .build()
            )
            .build()

        val audioProcessors = mutableListOf<AudioProcessor>()
        if (hasAudio && (clip.incomingOverlapUs > 0L || clip.outgoingOverlapUs > 0L)) {
            audioProcessors += TransitionAudioProcessor(
                clipDurationUs = clip.durationUs,
                incomingOverlapUs = clip.incomingOverlapUs,
                outgoingOverlapUs = clip.outgoingOverlapUs,
            )
        }

        val videoEffects = mutableListOf<Effect>()
        if (transition == VideoTransition.WIPE && clip.trackIndex == 1) {
            videoEffects += WipeGlEffect(clip = clip, transition = transition)
        }

        return EditedMediaItem.Builder(mediaItem)
            .setRemoveAudio(!hasAudio)
            .setEffects(Effects(audioProcessors, videoEffects))
            .build()
    }

    private fun ensureEvenDimension(size: Int): Int {
        val clamped = size.coerceAtLeast(2)
        return if (clamped % 2 == 0) clamped else clamped + 1
    }
}

@OptIn(UnstableApi::class)
private class TransitionVideoCompositorSettings(
    private val schedule: TransitionSchedule,
    private val fallbackWidth: Int,
    private val fallbackHeight: Int,
) : VideoCompositorSettings {

    override fun getOutputSize(inputSizes: List<Size>): Size {
        val primary = inputSizes.firstOrNull()
        val width = ensureEven(primary?.width ?: fallbackWidth)
        val height = ensureEven(primary?.height ?: fallbackHeight)
        return Size(width, height)
    }

    override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings {
        val state = TransitionFrameCalculator.evaluate(
            schedule = schedule,
            trackIndex = inputId,
            presentationTimeUs = presentationTimeUs,
        )
        // NDC spans [-1, +1] (width 2.0), so shifting by one full frame width equals 2.0 in NDC.
        val anchorX = state.translationXFraction * 2f
        return StaticOverlaySettings.Builder()
            .setAlphaScale(state.alpha)
            .setScale(state.scale, state.scale)
            .setOverlayFrameAnchor(0f, 0f)
            .setBackgroundFrameAnchor(anchorX, 0f)
            .build()
    }

    private fun ensureEven(value: Int): Int {
        val clamped = value.coerceAtLeast(2)
        return if (clamped % 2 == 0) clamped else clamped + 1
    }
}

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
import kotlin.math.max
import kotlin.math.roundToLong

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
        val sourceDurationUs = (metadata.durationSec * MICROS_PER_SECOND).roundToLong()

        val sequences = if (useTwoTracks) {
            listOf(
                buildTrackSequence(
                    sourceUri = sourceUri,
                    schedule = schedule,
                    trackIndex = 0,
                    hasAudio = metadata.hasAudio,
                    sourceDurationUs = sourceDurationUs,
                ),
                buildTrackSequence(
                    sourceUri = sourceUri,
                    schedule = schedule,
                    trackIndex = 1,
                    hasAudio = metadata.hasAudio,
                    sourceDurationUs = sourceDurationUs,
                ),
            )
        } else {
            listOf(
                buildSingleSequence(
                    sourceUri = sourceUri,
                    schedule = schedule,
                    hasAudio = metadata.hasAudio,
                    sourceDurationUs = sourceDurationUs,
                )
            )
        }

        val compositionBuilder = Composition.Builder(sequences)
        if (useTwoTracks) {
            // DefaultVideoCompositor requires uniform SDR ColorInfo across video and gap tracks.
            compositionBuilder.setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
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
        sourceDurationUs: Long,
    ): EditedMediaItemSequence {
        val builder = EditedMediaItemSequence.Builder()
        for (clip in schedule.clips) {
            builder.addItem(
                makeEditedMediaItem(
                    sourceUri = sourceUri,
                    clip = clip,
                    transition = VideoTransition.NONE,
                    hasAudio = hasAudio,
                    sourceDurationUs = sourceDurationUs,
                )
            )
        }
        return builder.build()
    }

    private fun buildTrackSequence(
        sourceUri: Uri,
        schedule: TransitionSchedule,
        trackIndex: Int,
        hasAudio: Boolean,
        sourceDurationUs: Long,
    ): EditedMediaItemSequence {
        val builder = EditedMediaItemSequence.Builder()
        if (hasAudio) {
            // Keep silent gap fillers aligned with the audio graph during export.
            builder.experimentalSetForceAudioTrack(true)
        }

        var cursorUs = 0L
        val trackClips = schedule.clips.filter { it.trackIndex == trackIndex }
        for (clip in trackClips) {
            val gapUs = clip.timelineStartUs - cursorUs
            if (gapUs > 0L) {
                appendSilentVideoGap(builder, sourceUri, gapUs, sourceDurationUs, hasAudio)
            }
            builder.addItem(
                makeEditedMediaItem(
                    sourceUri = sourceUri,
                    clip = clip,
                    transition = schedule.transition,
                    hasAudio = hasAudio,
                    sourceDurationUs = sourceDurationUs,
                )
            )
            cursorUs = clip.timelineEndUs
        }

        val trailingGapUs = schedule.totalDurationUs - cursorUs
        if (trailingGapUs > 0L) {
            appendSilentVideoGap(builder, sourceUri, trailingGapUs, sourceDurationUs, hasAudio)
        }
        return builder.build()
    }

    /**
     * Fills inactive track intervals with silent video slices from [sourceUri] instead of
     * `addGap()`, ensuring DefaultVideoCompositor always receives matching-format frames on
     * both tracks in both CompositionPlayer and Transformer while rendering them at alpha 0.
     */
    private fun appendSilentVideoGap(
        builder: EditedMediaItemSequence.Builder,
        sourceUri: Uri,
        totalGapUs: Long,
        sourceDurationUs: Long,
        hasAudio: Boolean,
    ) {
        val safeSourceDurationUs = sourceDurationUs.coerceAtLeast(1L)
        var remainingUs = totalGapUs
        while (remainingUs > 0L) {
            val chunkUs = remainingUs.coerceAtMost(safeSourceDurationUs)
            val mediaItem = MediaItem.Builder()
                .setUri(sourceUri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionUs(0L)
                        .setEndPositionUs(chunkUs)
                        .build()
                )
                .build()

            val audioProcessors = if (hasAudio) listOf(MuteAudioProcessor()) else emptyList()
            builder.addItem(
                EditedMediaItem.Builder(mediaItem)
                    .setDurationUs(safeSourceDurationUs)
                    .setRemoveAudio(!hasAudio)
                    .setEffects(Effects(audioProcessors, emptyList()))
                    .build()
            )
            remainingUs -= chunkUs
        }
    }

    private fun makeEditedMediaItem(
        sourceUri: Uri,
        clip: ScheduledClip,
        transition: VideoTransition,
        hasAudio: Boolean,
        sourceDurationUs: Long,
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

        // CompositionPlayer requires durationUs >= clippingConfiguration.endPositionUs upfront.
        val itemDurationUs = max(sourceDurationUs, clip.sourceEndUs).coerceAtLeast(1L)

        return EditedMediaItem.Builder(mediaItem)
            .setDurationUs(itemDurationUs)
            .setRemoveAudio(!hasAudio)
            .setEffects(Effects(audioProcessors, videoEffects))
            .build()
    }

    private fun ensureEvenDimension(size: Int): Int {
        val clamped = size.coerceAtLeast(2)
        return if (clamped % 2 == 0) clamped else clamped + 1
    }

    private const val MICROS_PER_SECOND = 1_000_000.0
}

@OptIn(UnstableApi::class)
private class TransitionVideoCompositorSettings(
    private val schedule: TransitionSchedule,
    private val fallbackWidth: Int,
    private val fallbackHeight: Int,
) : VideoCompositorSettings {

    override fun getOutputSize(inputSizes: List<Size>): Size {
        // Ignore 1x1 placeholder frames produced by video gap items.
        val valid = inputSizes.firstOrNull { it.width > 1 && it.height > 1 }
        val width = ensureEven(valid?.width ?: fallbackWidth)
        val height = ensureEven(valid?.height ?: fallbackHeight)
        return Size(width, height)
    }

    override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings {
        val state = TransitionFrameCalculator.evaluate(
            schedule = schedule,
            trackIndex = inputId,
            presentationTimeUs = presentationTimeUs,
        )
        val (backgroundAnchorX, overlayAnchorX) = TransitionFrameCalculator.computeOverlayAnchors(
            translationXFraction = state.translationXFraction,
            scale = state.scale,
        )
        return StaticOverlaySettings.Builder()
            .setAlphaScale(state.alpha.coerceAtLeast(0f))
            .setScale(state.scale, state.scale)
            .setOverlayFrameAnchor(overlayAnchorX, 0f)
            .setBackgroundFrameAnchor(backgroundAnchorX, 0f)
            .build()
    }

    private fun ensureEven(value: Int): Int {
        val clamped = value.coerceAtLeast(2)
        return if (clamped % 2 == 0) clamped else clamped + 1
    }
}

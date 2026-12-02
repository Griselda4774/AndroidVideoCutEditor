package com.github.griselda4774.videocuteditor.composition

import com.github.griselda4774.videocuteditor.model.VideoCut
import com.github.griselda4774.videocuteditor.model.VideoTransition
import com.github.griselda4774.videocuteditor.model.VideoTransitionSettings
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Scheduled placement of a single cut clip on the interleaved two-track composition timeline.
 */
data class ScheduledClip(
    val index: Int,
    val trackIndex: Int,
    val sourceStartUs: Long,
    val sourceEndUs: Long,
    val timelineStartUs: Long,
    val timelineEndUs: Long,
    val incomingOverlapUs: Long,
    val outgoingOverlapUs: Long,
) {
    val durationUs: Long get() = timelineEndUs - timelineStartUs
}

/**
 * Active overlap window between an outgoing clip and the immediately following incoming clip.
 */
data class TransitionWindow(
    val outgoingClipIndex: Int,
    val incomingClipIndex: Int,
    val outgoingTrackIndex: Int,
    val incomingTrackIndex: Int,
    val startUs: Long,
    val endUs: Long,
) {
    val durationUs: Long get() = endUs - startUs
}

data class TransitionSchedule(
    val clips: List<ScheduledClip>,
    val windows: List<TransitionWindow>,
    val transition: VideoTransition,
    val totalDurationUs: Long,
)

/**
 * Computes two-track interleaved clip timelines and clamped transition overlaps.
 */
object TransitionScheduleCalculator {

    private const val MICROS_PER_SECOND = 1_000_000.0

    fun build(
        cuts: List<VideoCut>,
        settings: VideoTransitionSettings,
    ): TransitionSchedule {
        if (cuts.isEmpty()) {
            return TransitionSchedule(emptyList(), emptyList(), settings.transition, 0L)
        }

        val overlapsUs = LongArray(cuts.size)
        if (settings.transition != VideoTransition.NONE) {
            val targetDurationSec = settings.clampedDurationSec
            for (i in 1 until cuts.size) {
                val prevDuration = cuts[i - 1].duration
                val currDuration = cuts[i].duration
                val overlapSec = max(
                    0.0,
                    min(targetDurationSec, min(prevDuration * 0.5, currDuration * 0.5)),
                )
                overlapsUs[i] = (overlapSec * MICROS_PER_SECOND).roundToLong()
            }
        }

        val clips = mutableListOf<ScheduledClip>()
        val windows = mutableListOf<TransitionWindow>()
        var cursorUs = 0L

        for (i in cuts.indices) {
            val cut = cuts[i]
            val srcStartUs = (cut.startTime * MICROS_PER_SECOND).roundToLong()
            val srcEndUs = (cut.endTime * MICROS_PER_SECOND).roundToLong()
            val clipDurationUs = max(1L, srcEndUs - srcStartUs)
            val incomingUs = overlapsUs[i]
            val outgoingUs = if (i + 1 < overlapsUs.size) overlapsUs[i + 1] else 0L
            val timelineStartUs = max(0L, cursorUs - incomingUs)
            val timelineEndUs = timelineStartUs + clipDurationUs

            clips += ScheduledClip(
                index = i,
                trackIndex = i % 2,
                sourceStartUs = srcStartUs,
                sourceEndUs = srcEndUs,
                timelineStartUs = timelineStartUs,
                timelineEndUs = timelineEndUs,
                incomingOverlapUs = incomingUs,
                outgoingOverlapUs = outgoingUs,
            )

            if (i > 0 && incomingUs > 0L) {
                windows += TransitionWindow(
                    outgoingClipIndex = i - 1,
                    incomingClipIndex = i,
                    outgoingTrackIndex = (i - 1) % 2,
                    incomingTrackIndex = i % 2,
                    startUs = timelineStartUs,
                    endUs = timelineStartUs + incomingUs,
                )
            }
            cursorUs = timelineEndUs
        }

        return TransitionSchedule(
            clips = clips,
            windows = windows,
            transition = settings.transition,
            totalDurationUs = cursorUs,
        )
    }
}

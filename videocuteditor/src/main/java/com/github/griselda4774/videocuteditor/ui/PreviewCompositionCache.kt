package com.github.griselda4774.videocuteditor.ui

import android.net.Uri
import com.github.griselda4774.videocuteditor.composition.TransitionSchedule
import com.github.griselda4774.videocuteditor.model.VideoCut
import com.github.griselda4774.videocuteditor.model.VideoTransitionSettings
import com.github.griselda4774.videocuteditor.storage.VideoMetadata
import java.util.UUID

/**
 * Lightweight preview payload shared between [VideoCutEditorActivity] and [CutPreviewActivity].
 */
internal data class PreviewSession(
    val sourceUri: Uri,
    val cuts: List<VideoCut>,
    val settings: VideoTransitionSettings,
    val metadata: VideoMetadata,
    val schedule: TransitionSchedule,
)

/**
 * In-memory cache bridging [VideoCutEditorActivity] and [CutPreviewActivity] so repeated
 * previews reuse the same [PreviewSession] instantaneously.
 */
internal object PreviewCompositionCache {

    data class Key(
        val cuts: List<VideoCut>,
        val settings: VideoTransitionSettings,
    )

    private var cachedKey: Key? = null
    private var cachedToken: String? = null
    private var cachedSession: PreviewSession? = null

    @Synchronized
    fun getIfMatches(key: Key): String? {
        return if (cachedKey == key && cachedSession != null) cachedToken else null
    }

    @Synchronized
    fun put(key: Key, session: PreviewSession): String {
        val token = UUID.randomUUID().toString()
        cachedKey = key
        cachedToken = token
        cachedSession = session
        return token
    }

    @Synchronized
    fun find(token: String): PreviewSession? {
        return if (cachedToken == token) cachedSession else null
    }

    @Synchronized
    fun clear() {
        cachedKey = null
        cachedToken = null
        cachedSession = null
    }
}

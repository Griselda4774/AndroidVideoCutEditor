package com.github.griselda4774.videocuteditor.ui

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.github.griselda4774.videocuteditor.composition.BuiltComposition
import com.github.griselda4774.videocuteditor.model.VideoCut
import com.github.griselda4774.videocuteditor.model.VideoTransitionSettings
import java.util.UUID

/**
 * In-memory cache bridging [VideoCutEditorActivity] and [CutPreviewActivity] so repeated
 * previews reuse an unchanged [BuiltComposition] without re-building or rendering to disk.
 */
@OptIn(UnstableApi::class)
internal object PreviewCompositionCache {

    data class Key(
        val cuts: List<VideoCut>,
        val settings: VideoTransitionSettings,
    )

    private var cachedKey: Key? = null
    private var cachedToken: String? = null
    private var cachedComposition: BuiltComposition? = null

    @Synchronized
    fun getIfMatches(key: Key): String? {
        return if (cachedKey == key && cachedComposition != null) cachedToken else null
    }

    @Synchronized
    fun put(key: Key, composition: BuiltComposition): String {
        val token = UUID.randomUUID().toString()
        cachedKey = key
        cachedToken = token
        cachedComposition = composition
        return token
    }

    @Synchronized
    fun find(token: String): BuiltComposition? {
        return if (cachedToken == token) cachedComposition else null
    }

    @Synchronized
    fun clear() {
        cachedKey = null
        cachedToken = null
        cachedComposition = null
    }
}

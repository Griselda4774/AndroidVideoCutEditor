package com.github.griselda4774.videocuteditor.storage

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/**
 * Lightweight video stream metadata extracted from a source URI.
 */
data class VideoMetadata(
    val durationSec: Double,
    val displayWidth: Int,
    val displayHeight: Int,
    val hasVideo: Boolean,
    val hasAudio: Boolean,
    val fileSizeBytes: Long,
) {
    val aspectRatio: Float
        get() = if (displayWidth > 0 && displayHeight > 0) {
            displayWidth.toFloat() / displayHeight.toFloat()
        } else {
            16f / 9f
        }
}

interface VideoMetadataReader {
    fun read(uri: Uri): VideoMetadata
}

class AndroidVideoMetadataReader(private val context: Context) : VideoMetadataReader {

    override fun read(uri: Uri): VideoMetadata {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val durationMs = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION
            )?.toLongOrNull() ?: 0L
            val rawWidth = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH
            )?.toIntOrNull() ?: 0
            val rawHeight = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT
            )?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
            )?.toIntOrNull() ?: 0
            val hasVideo = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO
            ) == "yes" || (rawWidth > 0 && rawHeight > 0)
            val hasAudio = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO
            ) == "yes"

            val rotated = rotation == 90 || rotation == 270
            val displayWidth = if (rotated) rawHeight else rawWidth
            val displayHeight = if (rotated) rawWidth else rawHeight

            VideoMetadata(
                durationSec = durationMs / 1000.0,
                displayWidth = displayWidth,
                displayHeight = displayHeight,
                hasVideo = hasVideo,
                hasAudio = hasAudio,
                fileSizeBytes = queryFileSize(uri),
            )
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun queryFileSize(uri: Uri): Long {
        if (uri.scheme == "file") {
            return uri.path?.let { File(it).length() } ?: 0L
        }
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (index >= 0 && cursor.moveToFirst()) cursor.getLong(index) else 0L
                } ?: 0L
        }.getOrDefault(0L)
    }
}

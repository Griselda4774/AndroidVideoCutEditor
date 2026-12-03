package com.github.griselda4774.videocuteditor.demo

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.github.griselda4774.videocuteditor.storage.AndroidVideoMetadataReader
import com.github.griselda4774.videocuteditor.storage.VideoCutFileManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Loads the bundled sample video, handles picked video copies, and generates default demo cuts.
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val metadataReader = AndroidVideoMetadataReader(appContext)

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        loadBundledSampleVideo()
    }

    fun onVideoPicked(sourceUri: Uri) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val tempFile = File(
                        appContext.cacheDir,
                        "demo-selected-video-${UUID.randomUUID()}.mp4",
                    )
                    appContext.contentResolver.openInputStream(sourceUri)?.use { input ->
                        tempFile.outputStream().use { output -> input.copyTo(output) }
                    } ?: error("Unable to open the selected video")

                    val uri = Uri.fromFile(tempFile)
                    val metadata = metadataReader.read(uri)
                    require(metadata.durationSec.isFinite() && metadata.durationSec > 0.0) {
                        "Unable to read the selected video"
                    }
                    uri to tempFile.name
                }
            }

            result.fold(
                onSuccess = { (uri, fileName) ->
                    _uiState.update {
                        it.copy(
                            selectedVideoUri = uri,
                            demoCuts = emptyList(),
                            statusText = "Selected: $fileName",
                        )
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            statusText = "Failed to copy selected video: ${error.localizedMessage ?: "Unknown error"}",
                        )
                    }
                },
            )
        }
    }

    fun onExportCompleted(outputFile: File) {
        _uiState.update { it.copy(statusText = "Exported: ${outputFile.name}") }
    }

    fun clearTemporaryFiles() {
        VideoCutFileManager.clearTemporaryFiles(appContext).fold(
            onSuccess = {
                _uiState.update { it.copy(statusText = "Temporary files cleared") }
            },
            onFailure = { error ->
                _uiState.update {
                    it.copy(statusText = "Cleanup failed: ${error.localizedMessage ?: "Unknown error"}")
                }
            },
        )
    }

    private fun loadBundledSampleVideo() {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val cachedSample = File(appContext.cacheDir, BUNDLED_SAMPLE_NAME)
                    if (!cachedSample.exists() || cachedSample.length() == 0L) {
                        appContext.assets.open(BUNDLED_SAMPLE_NAME).use { input ->
                            cachedSample.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                    val uri = Uri.fromFile(cachedSample)
                    val metadata = metadataReader.read(uri)
                    require(metadata.durationSec.isFinite() && metadata.durationSec > 0.0) {
                        "Sample video duration is invalid."
                    }
                    uri
                }
            }

            result.fold(
                onSuccess = { uri ->
                    _uiState.update {
                        it.copy(
                            selectedVideoUri = uri,
                            demoCuts = emptyList(),
                            statusText = "Default: $BUNDLED_SAMPLE_NAME",
                        )
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            statusText = "Unable to read $BUNDLED_SAMPLE_NAME: ${error.localizedMessage ?: "Unknown error"}",
                        )
                    }
                },
            )
        }
    }

    companion object {
        private const val BUNDLED_SAMPLE_NAME = "test-video.MP4"
    }
}

package com.github.griselda4774.videocuteditor.demo

import android.net.Uri
import com.github.griselda4774.videocuteditor.model.VideoCut

data class MainUiState(
    val selectedVideoUri: Uri? = null,
    val demoCuts: List<VideoCut> = emptyList(),
    val statusText: String = "No video selected",
) {
    val canOpenEditor: Boolean
        get() = selectedVideoUri != null
}

interface MainHandlers {
    fun onSelectVideoClicked()
    fun onOpenEditorClicked()
    fun onClearFilesClicked()
}

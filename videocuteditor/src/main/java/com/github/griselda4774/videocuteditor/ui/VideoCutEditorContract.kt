package com.github.griselda4774.videocuteditor.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Parcelable
import androidx.activity.result.contract.ActivityResultContract
import com.github.griselda4774.videocuteditor.model.VideoCut
import kotlinx.parcelize.Parcelize
import java.io.File

/**
 * Input payload used to launch [VideoCutEditorActivity].
 */
@Parcelize
data class VideoCutEditorInput(
    val videoUri: Uri,
    val cuts: List<VideoCut> = emptyList(),
) : Parcelable

/**
 * Activity Result API contract that launches [VideoCutEditorActivity] and returns the exported
 * MP4 [File] on success, or null if the user cancelled.
 */
class VideoCutEditorContract : ActivityResultContract<VideoCutEditorInput, File?>() {

    override fun createIntent(context: Context, input: VideoCutEditorInput): Intent =
        VideoCutEditorActivity.createIntent(context, input.videoUri, input.cuts)

    override fun parseResult(resultCode: Int, intent: Intent?): File? {
        if (resultCode != Activity.RESULT_OK) return null
        return VideoCutEditorActivity.parseOutputFile(intent)
    }
}

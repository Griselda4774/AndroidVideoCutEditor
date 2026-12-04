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
 *
 * @property videoUri Source video URI to edit.
 * @property cuts Optional initial highlight cuts in seconds.
 * @property autoSaveToGallery When true (default), saves the exported MP4 to the device Gallery
 * and displays the saved confirmation dialog before finishing. When false, skips Gallery saving
 * and returns the temporary exported MP4 immediately via [Activity.RESULT_OK].
 */
@Parcelize
data class VideoCutEditorInput(
    val videoUri: Uri,
    val cuts: List<VideoCut> = emptyList(),
    val autoSaveToGallery: Boolean = true,
) : Parcelable

/**
 * Activity Result API contract that launches [VideoCutEditorActivity] and returns the exported
 * MP4 [File] on success, or null if the user cancelled.
 */
class VideoCutEditorContract : ActivityResultContract<VideoCutEditorInput, File?>() {

    override fun createIntent(context: Context, input: VideoCutEditorInput): Intent =
        VideoCutEditorActivity.createIntent(
            context = context,
            videoUri = input.videoUri,
            cuts = input.cuts,
            autoSaveToGallery = input.autoSaveToGallery,
        )

    override fun parseResult(resultCode: Int, intent: Intent?): File? {
        if (resultCode != Activity.RESULT_OK) return null
        return VideoCutEditorActivity.parseOutputFile(intent)
    }
}

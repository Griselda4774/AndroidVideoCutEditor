package com.github.griselda4774.videocuteditor.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.activity.enableEdgeToEdge
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.databinding.DataBindingUtil
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.CompositionPlayer
import com.github.griselda4774.videocuteditor.R
import com.github.griselda4774.videocuteditor.databinding.ActivityCutPreviewBinding

/**
 * Full-screen composition preview player using Media3 [CompositionPlayer],
 * matching iOS's instant render-free preview flow.
 */
@OptIn(UnstableApi::class)
class CutPreviewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCutPreviewBinding
    private var compositionPlayer: CompositionPlayer? = null
    private var errorDialogShown = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = DataBindingUtil.setContentView(this, R.layout.activity_cut_preview)
        binding.onClose = View.OnClickListener { finish() }

        applyEdgeToEdgeInsets()

        val token = intent.getStringExtra(EXTRA_PREVIEW_TOKEN)
        val built = token?.let { PreviewCompositionCache.find(it) }
        if (built == null) {
            showPreviewError(getString(R.string.vce_alert_preview_error_fallback))
            return
        }

        val player = CompositionPlayer.Builder(this).build().apply {
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    val message = error.localizedMessage
                        ?: getString(R.string.vce_alert_preview_error_fallback)
                    showPreviewError(message)
                }
            })
            setComposition(built.composition)
            prepare()
            playWhenReady = true
        }

        compositionPlayer = player
        binding.previewPlayerView.player = player
    }

    override fun onPause() {
        super.onPause()
        compositionPlayer?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        binding.previewPlayerView.player = null
        compositionPlayer?.release()
        compositionPlayer = null
    }

    private fun applyEdgeToEdgeInsets() {
        val baseMargin = (16f * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.previewRoot) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            binding.closePreviewButton.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                topMargin = bars.top + baseMargin
                marginStart = bars.left + baseMargin
            }
            insets
        }
    }

    private fun showPreviewError(message: String) {
        if (errorDialogShown || isFinishing || isDestroyed) return
        errorDialogShown = true
        AlertDialog.Builder(this)
            .setTitle(R.string.vce_alert_preview_error_title)
            .setMessage(message)
            .setCancelable(false)
            .setPositiveButton(R.string.vce_action_close) { _, _ -> finish() }
            .show()
    }

    companion object {
        private const val EXTRA_PREVIEW_TOKEN = "extra_preview_token"

        internal fun createIntent(context: Context, token: String): Intent =
            Intent(context, CutPreviewActivity::class.java).apply {
                putExtra(EXTRA_PREVIEW_TOKEN, token)
            }
    }
}

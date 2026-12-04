package com.github.griselda4774.videocuteditor.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.PopupMenu
import android.widget.SeekBar
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.databinding.DataBindingUtil
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.LinearLayoutManager
import com.github.griselda4774.videocuteditor.R
import com.github.griselda4774.videocuteditor.composition.TransitionScheduleCalculator
import com.github.griselda4774.videocuteditor.databinding.ActivityVideoCutEditorBinding
import com.github.griselda4774.videocuteditor.export.VideoCutExporter
import com.github.griselda4774.videocuteditor.model.VideoCut
import com.github.griselda4774.videocuteditor.model.VideoTransition
import com.github.griselda4774.videocuteditor.model.VideoTransitionSettings
import com.github.griselda4774.videocuteditor.storage.AndroidVideoMetadataReader
import com.github.griselda4774.videocuteditor.storage.GalleryVideoSaver
import com.github.griselda4774.videocuteditor.storage.MediaStoreGalleryVideoSaver
import com.github.griselda4774.videocuteditor.storage.VideoCutFileManager
import com.github.griselda4774.videocuteditor.storage.VideoMetadata
import com.github.griselda4774.videocuteditor.timeline.VideoTimelineView
import com.github.griselda4774.videocuteditor.validation.VideoCutValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Full-featured video highlight cut editor with interactive thumbnail timeline,
 * inline handle trimming, 7 visual transitions with audio crossfade, fast preview,
 * drag-to-reorder & swipe-to-delete list, single-pass MP4 export, and Gallery saving.
 */
@OptIn(UnstableApi::class)
class VideoCutEditorActivity : AppCompatActivity(), VideoCutEditorHandlers {

    private enum class InteractionMode {
        IDLE,
        PLAYING,
        USER_SCRUBBING,
        EXPORTING,
    }

    private lateinit var binding: ActivityVideoCutEditorBinding
    private val viewModel: VideoCutEditorViewModel by viewModels()

    private lateinit var videoUri: Uri
    private var initialCuts: List<VideoCut> = emptyList()
    private var autoSaveToGallery: Boolean = true
    private var videoMetadata: VideoMetadata? = null

    private var player: ExoPlayer? = null
    private var scrubSeekController: ScrubSeekController? = null
    private var interactionMode: InteractionMode = InteractionMode.IDLE

    private lateinit var exporter: VideoCutExporter
    private lateinit var gallerySaver: GalleryVideoSaver
    private lateinit var cutAdapter: CutItemAdapter

    private var previewJob: Job? = null
    private var previewRequestId: UUID? = null
    private var pendingGallerySaveFile: File? = null

    private val legacyStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val pendingFile = pendingGallerySaveFile
        pendingGallerySaveFile = null
        if (pendingFile == null) return@registerForActivityResult
        if (granted) {
            saveFileAndComplete(pendingFile)
        } else {
            presentAlert(
                title = getString(R.string.vce_alert_save_error_title),
                message = getString(R.string.vce_permission_denied_save),
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val parsedUri = IntentCompat.getParcelableExtra(intent, EXTRA_VIDEO_URI, Uri::class.java)
        if (parsedUri == null) {
            finish()
            return
        }
        videoUri = parsedUri
        initialCuts = IntentCompat.getParcelableArrayListExtra(
            intent,
            EXTRA_INITIAL_CUTS,
            VideoCut::class.java,
        ) ?: emptyList()
        autoSaveToGallery = intent.getBooleanExtra(EXTRA_AUTO_SAVE_TO_GALLERY, true)

        exporter = VideoCutExporter(this)
        gallerySaver = MediaStoreGalleryVideoSaver(this)

        binding = DataBindingUtil.setContentView(this, R.layout.activity_video_cut_editor)
        binding.handlers = this
        binding.uiState = viewModel.uiState.value

        applyEdgeToEdgeInsets()
        setupTransitionSeekBar()
        setupCutsList()
        setupPlayer()
        setupTimelineCallbacks()
        observeUiState()
        startPlaybackSyncLoop()
        loadVideoMetadata()
    }

    override fun onStop() {
        super.onStop()
        player?.pause()
        binding.timelineView.cancelThumbnailLoading()
        cancelPreviewPreparation()
        if (interactionMode == InteractionMode.EXPORTING && isFinishing) {
            exporter.cancel()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelPreviewPreparation()
        exporter.cancel()
        scrubSeekController?.release()
        scrubSeekController = null
        binding.playerView.player = null
        player?.release()
        player = null
        binding.timelineView.release()
        if (isFinishing) {
            PreviewCompositionCache.clear()
        }
    }

    // region VideoCutEditorHandlers

    override fun onCancelClicked() {
        cancelPreviewPreparation()
        if (interactionMode == InteractionMode.EXPORTING) {
            exporter.cancel()
        }
        setResult(Activity.RESULT_CANCELED)
        finish()
    }

    override fun onDoneClicked() {
        if (previewRequestId != null || interactionMode == InteractionMode.EXPORTING) return
        viewModel.normalizeCuts()
        syncViewsWithModel(scrollToSelected = false)

        val outputFile = try {
            VideoCutFileManager.makeOutputFile(this).also {
                VideoCutFileManager.remove(this, it)
            }
        } catch (error: Throwable) {
            presentAlert(
                title = getString(R.string.vce_alert_export_error_title),
                message = error.localizedDescription(),
            )
            return
        }

        interactionMode = InteractionMode.EXPORTING
        player?.pause()
        viewModel.updatePlayingOnly(false)
        viewModel.setExporting(exporting = true, progress = 0f)

        exporter.export(
            sourceUri = videoUri,
            cuts = viewModel.cuts,
            transitionSettings = viewModel.uiState.value.transitionSettings,
            outputFile = outputFile,
            onProgress = { progress ->
                viewModel.setExporting(exporting = true, progress = progress)
            },
            onComplete = { result ->
                interactionMode = InteractionMode.IDLE
                viewModel.setExporting(exporting = false, progress = 0f)
                result.fold(
                    onSuccess = { exportedFile ->
                        if (autoSaveToGallery) {
                            persistToGalleryOrRequestPermission(exportedFile)
                        } else {
                            finishWithExportedFile(exportedFile)
                        }
                    },
                    onFailure = { error ->
                        if (error !is CancellationException) {
                            presentAlert(
                                title = getString(R.string.vce_alert_export_error_title),
                                message = error.localizedDescription(),
                            )
                        }
                    },
                )
            },
        )
    }

    override fun onPlayPauseClicked() {
        val activePlayer = player ?: return
        if (activePlayer.isPlaying) {
            activePlayer.pause()
            interactionMode = InteractionMode.IDLE
            viewModel.updatePlayingOnly(false)
        } else {
            if (activePlayer.playbackState == Player.STATE_ENDED) {
                activePlayer.seekTo(0L)
            }
            activePlayer.play()
            interactionMode = InteractionMode.PLAYING
            viewModel.updatePlayingOnly(true)
        }
    }

    override fun onTransitionButtonClicked(anchor: View) {
        val popup = PopupMenu(this, anchor)
        val current = viewModel.uiState.value.transitionSettings.transition
        VideoTransition.entries.forEachIndexed { index, transition ->
            popup.menu.add(0, index, index, transition.displayName).apply {
                isCheckable = true
                isChecked = transition == current
            }
        }
        popup.menu.setGroupCheckable(0, true, true)
        popup.setOnMenuItemClickListener { item ->
            val selected = VideoTransition.entries.getOrNull(item.itemId) ?: return@setOnMenuItemClickListener false
            viewModel.setTransition(selected)
            true
        }
        popup.show()
    }

    override fun onAddCutClicked() {
        val currentSec = binding.timelineView.currentTime
        when (val result = viewModel.addCutAt(currentSec)) {
            is VideoCutEditorViewModel.AddCutResult.VideoTooShort -> {
                presentAlert(
                    title = getString(R.string.vce_alert_video_too_short_title),
                    message = getString(R.string.vce_alert_video_too_short_message),
                )
            }

            is VideoCutEditorViewModel.AddCutResult.Added -> {
                player?.pause()
                interactionMode = InteractionMode.IDLE
                viewModel.updatePlayingOnly(false)
                syncViewsWithModel(scrollToSelected = false)
                binding.timelineView.setCurrentTime(result.centerTimeSec, animated = false)
                scrubSeekController?.finishScrubSeek(result.centerTimeSec)
                binding.cutsRecyclerView.smoothScrollToPosition(result.index)
            }
        }
    }

    override fun onPreviewClicked() {
        if (previewRequestId != null || interactionMode == InteractionMode.EXPORTING) return
        val metadata = videoMetadata ?: return
        val selectedCuts = VideoCutValidator.clampedCuts(viewModel.cuts, metadata.durationSec)
        if (selectedCuts.isEmpty()) {
            presentAlert(
                title = getString(R.string.vce_alert_nothing_to_preview_title),
                message = getString(R.string.vce_alert_nothing_to_preview_message),
            )
            return
        }

        player?.pause()
        scrubSeekController?.cancelPendingSeeks()
        interactionMode = InteractionMode.IDLE
        viewModel.updatePlayingOnly(false)

        val settings = viewModel.uiState.value.transitionSettings
        val cacheKey = PreviewCompositionCache.Key(cuts = selectedCuts, settings = settings)
        PreviewCompositionCache.getIfMatches(cacheKey)?.let { cachedToken ->
            startActivity(CutPreviewActivity.createIntent(this, cachedToken))
            return
        }

        val requestId = UUID.randomUUID()
        previewRequestId = requestId
        viewModel.setPreparingPreview(true)

        previewJob = lifecycleScope.launch {
            try {
                val session = withContext(Dispatchers.Default) {
                    val schedule = TransitionScheduleCalculator.build(selectedCuts, settings)
                    PreviewSession(
                        sourceUri = videoUri,
                        cuts = selectedCuts,
                        settings = settings,
                        metadata = metadata,
                        schedule = schedule,
                    )
                }
                if (!canPresentPreview(requestId)) return@launch
                val token = PreviewCompositionCache.put(cacheKey, session)
                finishPreviewPreparation(requestId)
                startActivity(CutPreviewActivity.createIntent(this@VideoCutEditorActivity, token))
            } catch (cancelled: CancellationException) {
                finishPreviewPreparation(requestId)
                throw cancelled
            } catch (error: Throwable) {
                if (!canPresentPreview(requestId)) return@launch
                finishPreviewPreparation(requestId)
                presentAlert(
                    title = getString(R.string.vce_alert_preview_error_title),
                    message = error.localizedDescription(),
                )
            }
        }
    }

    override fun onCancelProgressClicked() {
        if (previewRequestId != null) {
            cancelPreviewPreparation()
            return
        }
        exporter.cancel()
        interactionMode = InteractionMode.IDLE
        viewModel.setExporting(exporting = false, progress = 0f)
    }

    // endregion

    private fun applyEdgeToEdgeInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.updatePadding(
                left = bars.left,
                top = bars.top,
                right = bars.right,
                bottom = bars.bottom,
            )
            insets
        }
    }

    private fun setupTransitionSeekBar() {
        binding.transitionDurationSeekBar.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val duration = VideoTransitionSettings.MIN_DURATION_SEC + progress * 0.1
                    viewModel.setTransitionDuration(duration)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            }
        )
    }

    private fun setupCutsList() {
        cutAdapter = CutItemAdapter { index ->
            selectHighlight(index)
        }
        binding.cutsRecyclerView.apply {
            layoutManager = LinearLayoutManager(this@VideoCutEditorActivity)
            adapter = cutAdapter
        }

        // Match iOS compact (88dp) vs wide (76dp) row height.
        val isWide = resources.configuration.screenWidthDp >= 700 &&
            resources.configuration.screenWidthDp > resources.configuration.screenHeightDp * 1.15f
        val rowHeightDp = if (isWide) 76f else 88f
        cutAdapter.setRowHeightPx((rowHeightDp * resources.displayMetrics.density).roundToInt())

        cutAdapter.attachTouchGestures(
            recyclerView = binding.cutsRecyclerView,
            onDelete = { index -> deleteCutAt(index) },
            onMove = { from, to -> moveCut(from, to) },
            onDragFinished = {
                // Re-bind rows after drag settles so "1.", "2.", ... numbering stays accurate.
                cutAdapter.submitList(viewModel.cuts, viewModel.selectedCutIndex)
            },
        )
    }

    private fun setupPlayer() {
        val exoPlayer = ExoPlayer.Builder(this).build().apply {
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (interactionMode != InteractionMode.USER_SCRUBBING) {
                        interactionMode = if (isPlaying) InteractionMode.PLAYING else InteractionMode.IDLE
                    }
                    viewModel.updatePlayingOnly(isPlaying)
                }
            })
            setMediaItem(MediaItem.fromUri(videoUri))
            prepare()
        }
        player = exoPlayer
        scrubSeekController = ScrubSeekController(exoPlayer)
        binding.playerView.player = exoPlayer
    }

    private fun setupTimelineCallbacks() {
        val timeline = binding.timelineView
        timeline.automaticallySelectsCutsWhileScrubbing = true
        timeline.onSelectionChanged = { index ->
            viewModel.selectCut(index)
            synchronizeSelectedRow(
                index = index,
                scroll = timeline.interaction != VideoTimelineView.Interaction.USER_SCRUBBING,
            )
        }
        timeline.onSelectedCutChanged = { index ->
            selectHighlight(index)
        }
        timeline.onSeekRequested = { timeSec ->
            if (previewRequestId == null) {
                scrubSeekController?.requestScrubSeek(timeSec)
            }
        }
        timeline.onFinalSeekRequested = { timeSec ->
            scrubSeekController?.finishScrubSeek(timeSec)
        }
        timeline.onCurrentTimeChanged = { timeSec ->
            viewModel.updateCurrentTimeOnly(timeSec)
        }
        timeline.onScrubbingChanged = { isScrubbing ->
            if (isScrubbing) {
                player?.pause()
                interactionMode = InteractionMode.USER_SCRUBBING
                viewModel.updatePlayingOnly(false)
            } else {
                interactionMode = InteractionMode.IDLE
                synchronizeSelectedRow(viewModel.selectedCutIndex, scroll = true)
            }
        }
        timeline.onSelectedCutUpdated = { updatedCut ->
            val index = viewModel.updateSelectedCut(updatedCut)
            if (index != null) {
                cutAdapter.updateRow(index, updatedCut, selected = true)
            }
        }
        timeline.onInteractionChanged = { interaction ->
            if (interaction != VideoTimelineView.Interaction.IDLE) {
                player?.pause()
                interactionMode = InteractionMode.USER_SCRUBBING
                viewModel.updatePlayingOnly(false)
            } else if (interactionMode == InteractionMode.USER_SCRUBBING) {
                interactionMode = InteractionMode.IDLE
            }
        }
    }

    private fun observeUiState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    binding.uiState = state
                    binding.executePendingBindings()
                }
            }
        }
    }

    private fun startPlaybackSyncLoop() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (isActive) {
                    val activePlayer = player
                    if (activePlayer != null &&
                        previewRequestId == null &&
                        interactionMode != InteractionMode.USER_SCRUBBING &&
                        interactionMode != InteractionMode.EXPORTING
                    ) {
                        val currentSec = activePlayer.currentPosition.coerceAtLeast(0L) / 1000.0
                        viewModel.updatePlaybackTime(currentSec, activePlayer.isPlaying)
                        binding.timelineView.updatePlayhead(currentSec)
                    }
                    delay(PLAYBACK_SYNC_INTERVAL_MS)
                }
            }
        }
    }

    private fun loadVideoMetadata() {
        lifecycleScope.launch {
            val metadata = withContext(Dispatchers.IO) {
                runCatching { AndroidVideoMetadataReader(this@VideoCutEditorActivity).read(videoUri) }
                    .getOrNull()
            } ?: return@launch

            videoMetadata = metadata
            applyVideoAspectRatio(metadata)
            viewModel.initializeIfNeeded(initialCuts, metadata.durationSec)
            binding.timelineView.bindVideo(videoUri, metadata.durationSec)
            syncViewsWithModel(scrollToSelected = false)
        }
    }

    private fun applyVideoAspectRatio(metadata: VideoMetadata) {
        if (metadata.displayWidth <= 0 || metadata.displayHeight <= 0) return
        val lp = binding.videoContainer.layoutParams as? ConstraintLayout.LayoutParams ?: return
        lp.dimensionRatio = "${metadata.displayWidth}:${metadata.displayHeight}"

        // Mirror iOS compact portrait cap: video height <= 42% of available screen height.
        val isWide = resources.configuration.screenWidthDp >= 700 &&
            resources.configuration.screenWidthDp > resources.configuration.screenHeightDp * 1.15f
        if (!isWide) {
            val maxHeightPx = (resources.displayMetrics.heightPixels * 0.42f).roundToInt()
            lp.matchConstraintMaxHeight = maxHeightPx
        }
        binding.videoContainer.layoutParams = lp
    }

    private fun syncViewsWithModel(scrollToSelected: Boolean) {
        binding.timelineView.cuts = viewModel.cuts
        binding.timelineView.selectedCutIndex = viewModel.selectedCutIndex
        cutAdapter.submitList(viewModel.cuts, viewModel.selectedCutIndex)
        if (scrollToSelected) {
            viewModel.selectedCutIndex?.let { binding.cutsRecyclerView.smoothScrollToPosition(it) }
        }
    }

    private fun synchronizeSelectedRow(index: Int?, scroll: Boolean) {
        cutAdapter.submitList(viewModel.cuts, index)
        if (scroll && index != null && index in viewModel.cuts.indices) {
            binding.cutsRecyclerView.smoothScrollToPosition(index)
        }
    }

    private fun selectHighlight(index: Int) {
        val cut = viewModel.cuts.getOrNull(index) ?: return
        viewModel.selectCut(index)
        binding.timelineView.scrollToCut(index, animated = false)
        scrubSeekController?.finishScrubSeek(cut.startTime)
        interactionMode = InteractionMode.IDLE
        player?.pause()
        viewModel.updatePlaybackTime(cut.startTime, isPlaying = false)
        cutAdapter.submitList(viewModel.cuts, index)
    }

    private fun deleteCutAt(index: Int) {
        if (!viewModel.deleteCut(index)) return
        binding.timelineView.cuts = viewModel.cuts
        binding.timelineView.selectedCutIndex = viewModel.selectedCutIndex
        cutAdapter.removeItemLocally(index)
        // Re-number remaining rows cleanly after removal animation.
        binding.cutsRecyclerView.post {
            cutAdapter.submitList(viewModel.cuts, viewModel.selectedCutIndex)
        }
    }

    private fun moveCut(fromIndex: Int, toIndex: Int) {
        if (!viewModel.moveCut(fromIndex, toIndex)) return
        binding.timelineView.cuts = viewModel.cuts
        binding.timelineView.selectedCutIndex = viewModel.selectedCutIndex
    }

    private fun canPresentPreview(requestId: UUID): Boolean =
        previewRequestId == requestId && !isFinishing && !isDestroyed

    private fun finishPreviewPreparation(requestId: UUID) {
        if (previewRequestId != requestId) return
        previewRequestId = null
        previewJob = null
        viewModel.setPreparingPreview(false)
    }

    private fun cancelPreviewPreparation() {
        val activeId = previewRequestId ?: return
        previewJob?.cancel()
        finishPreviewPreparation(activeId)
    }

    private fun persistToGalleryOrRequestPermission(exportedFile: File) {
        val needsLegacyPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) != PackageManager.PERMISSION_GRANTED

        if (needsLegacyPermission) {
            pendingGallerySaveFile = exportedFile
            legacyStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            saveFileAndComplete(exportedFile)
        }
    }

    private fun saveFileAndComplete(exportedFile: File) {
        lifecycleScope.launch {
            val saveResult = gallerySaver.saveToGallery(exportedFile)
            saveResult.fold(
                onSuccess = {
                    presentAlert(
                        title = getString(R.string.vce_alert_saved_title),
                        message = getString(R.string.vce_alert_saved_message),
                    ) {
                        finishWithExportedFile(exportedFile)
                    }
                },
                onFailure = { error ->
                    presentAlert(
                        title = getString(R.string.vce_alert_save_error_title),
                        message = error.localizedDescription(),
                    )
                },
            )
        }
    }

    private fun finishWithExportedFile(exportedFile: File) {
        val resultIntent = Intent().putExtra(
            EXTRA_OUTPUT_FILE_PATH,
            exportedFile.absolutePath,
        )
        setResult(Activity.RESULT_OK, resultIntent)
        finish()
    }

    private fun presentAlert(
        title: String,
        message: String,
        onDismissed: (() -> Unit)? = null,
    ) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setCancelable(false)
            .setPositiveButton(R.string.vce_action_ok) { _, _ -> onDismissed?.invoke() }
            .show()
    }

    private fun Throwable.localizedDescription(): String =
        localizedMessage?.takeIf { it.isNotBlank() } ?: javaClass.simpleName

    companion object {
        private const val EXTRA_VIDEO_URI = "extra_video_uri"
        private const val EXTRA_INITIAL_CUTS = "extra_initial_cuts"
        private const val EXTRA_AUTO_SAVE_TO_GALLERY = "extra_auto_save_to_gallery"
        private const val EXTRA_OUTPUT_FILE_PATH = "extra_output_file_path"
        private const val PLAYBACK_SYNC_INTERVAL_MS = 33L

        fun createIntent(
            context: Context,
            videoUri: Uri,
            cuts: List<VideoCut> = emptyList(),
            autoSaveToGallery: Boolean = true,
        ): Intent = Intent(context, VideoCutEditorActivity::class.java).apply {
            putExtra(EXTRA_VIDEO_URI, videoUri)
            putParcelableArrayListExtra(EXTRA_INITIAL_CUTS, ArrayList(cuts))
            putExtra(EXTRA_AUTO_SAVE_TO_GALLERY, autoSaveToGallery)
        }

        fun parseOutputFile(resultIntent: Intent?): File? {
            val path = resultIntent?.getStringExtra(EXTRA_OUTPUT_FILE_PATH) ?: return null
            return File(path)
        }
    }
}

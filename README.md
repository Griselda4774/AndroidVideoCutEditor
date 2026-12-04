# AndroidVideoCutEditor

[![JitPack](https://jitpack.io/v/Griselda4774/AndroidVideoCutEditor.svg)](https://jitpack.io/#Griselda4774/AndroidVideoCutEditor)

Android Kotlin library (`:videocuteditor`) + Demo app (`:app`) with XML + Data Binding and 100% feature parity with iOS `VideoCutEditor`.

## Features

- Interactive horizontal thumbnail timeline with lazy decoding, pinch-to-zoom (`6..96 dp/s`), centered playhead, and time bubble (`MM:SS.d`).
- Inline start/end handle trimming (`>= 3s` minimum cut duration), tap-to-select, and dimmed gaps outside cuts.
- 7 visual transitions (`None`, `Fade`, `Slide`, `Zoom`, `Wipe`, `Cube`, `Glitch`) with configurable duration (`0.1s..2.0s`) and audio crossfade.
- Instant render-free full-screen preview via dual synchronized Media3 `ExoPlayer` tracks with preview session caching.
- Cuts list supporting tap selection, swipe-left deletion, and long-press drag reordering.
- Single-pass MP4 export via Media3 `Transformer` with disk-space check, progress reporting, cancellation, and Gallery saving (`MediaStore`).
- Adaptive compact portrait & wide landscape (`w700dp-land`) layouts with full Android 15/16 edge-to-edge support (`compileSdk = 36`, `minSdk = 28`).

## Requirements

- Android API 28+ (`minSdk = 28`)
- `compileSdk = 36`
- Java 17

## Installation (JitPack)

1. Add JitPack to `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}
```

2. Add the dependency in your app module `build.gradle.kts`:

```kotlin
dependencies {
    implementation("com.github.Griselda4774:AndroidVideoCutEditor:1.0.1")
}
```

## Public API Usage

### Launch the Editor UI

```kotlin
import android.net.Uri
import com.github.griselda4774.videocuteditor.model.VideoCut
import com.github.griselda4774.videocuteditor.ui.VideoCutEditorContract
import com.github.griselda4774.videocuteditor.ui.VideoCutEditorInput

private val editorLauncher = registerForActivityResult(VideoCutEditorContract()) { outputFile ->
    outputFile?.let { file ->
        // Exported MP4 file inside <cacheDir>/VideoCutEditor/<UUID>.mp4
    }
}

fun openEditor(
    videoUri: Uri,
    cuts: List<VideoCut>,
    autoSaveToGallery: Boolean = true,
) {
    editorLauncher.launch(
        VideoCutEditorInput(
            videoUri = videoUri,
            cuts = cuts,
            autoSaveToGallery = autoSaveToGallery,
        )
    )
}
```

Set `autoSaveToGallery = false` if the host app wants to handle saving the exported MP4 itself (for example via `ActivityResultContracts.CreateDocument`) — the editor skips `MediaStore` Gallery saving and the `"Saved"` dialog, returning the temporary exported file immediately.

### Headless Export & File Cleanup

```kotlin
import com.github.griselda4774.videocuteditor.export.VideoCutExporter
import com.github.griselda4774.videocuteditor.model.VideoTransition
import com.github.griselda4774.videocuteditor.model.VideoTransitionSettings
import com.github.griselda4774.videocuteditor.storage.VideoCutFileManager

val outputFile = VideoCutFileManager.makeOutputFile(context)
val exporter = VideoCutExporter(context)
exporter.export(
    sourceUri = videoUri,
    cuts = cuts,
    transitionSettings = VideoTransitionSettings.create(VideoTransition.FADE, 0.5),
    outputFile = outputFile,
    onProgress = { progress -> /* 0f..1f */ },
    onComplete = { result -> /* Result<File> */ }
)

// Cancel an in-progress export if needed
exporter.cancel()

// Clean up temporary exported files
VideoCutFileManager.remove(context, outputFile)
VideoCutFileManager.clearTemporaryFiles(context)
```

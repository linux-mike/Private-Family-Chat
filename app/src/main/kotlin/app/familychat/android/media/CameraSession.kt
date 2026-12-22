package app.familychat.android.media

import android.annotation.SuppressLint
import android.content.Context
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * The phone's camera, used inside the app: shows what it sees, takes photos and records videos into files of ours.
 * One camera at a time; everything here is called from the main thread. The camera is given back when the screen it
 * is bound to goes away, and by [release].
 */
class CameraSession(context: Context) {
    private val context = context.applicationContext
    private val main = ContextCompat.getMainExecutor(this.context)
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var photo: ImageCapture? = null
    private var video: VideoCapture<Recorder>? = null
    private var recording: Recording? = null

    private suspend fun provider(): ProcessCameraProvider? {
        provider?.let { return it }
        val future = ProcessCameraProvider.getInstance(context)
        return suspendCancellableCoroutine { cont ->
            future.addListener({
                val p = try { future.get() } catch (e: ExecutionException) { null } catch (e: InterruptedException) { null }
                provider = p
                if (cont.isActive) cont.resume(p)
            }, main)
        }
    }

    /** Whether the phone has a camera on that side at all. */
    suspend fun has(front: Boolean): Boolean = try {
        provider()?.hasCamera(if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA) == true
    } catch (e: Exception) {
        false
    }

    /**
     * Shows the [front] or back camera in [view] and gets ready to record at [quality] (or the nearest the camera
     * can do) and, with [photos], to take pictures. False if that camera cannot be used.
     */
    suspend fun bind(owner: LifecycleOwner, view: PreviewView, front: Boolean, photos: Boolean, quality: Quality): Boolean {
        val p = provider() ?: return false
        val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        return try {
            if (!p.hasCamera(selector)) return false
            p.unbindAll()
            val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
            val recorder = Recorder.Builder().setQualitySelector(QualitySelector.from(quality, FallbackStrategy.lowerQualityOrHigherThan(quality))).build()
            val capture = VideoCapture.withOutput(recorder)
            val still = if (photos) ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build() else null
            val cases: List<UseCase> = listOfNotNull(preview, still, capture)
            camera = p.bindToLifecycle(owner, selector, *cases.toTypedArray())
            lastHeld?.let { r -> still?.targetRotation = r; capture.targetRotation = r }
            photo = still; video = capture
            true
        } catch (e: IllegalArgumentException) {       // this camera cannot do all of that at once
            android.util.Log.w("familychat", "camera could not be started", e); false
        } catch (e: IllegalStateException) {
            android.util.Log.w("familychat", "camera could not be started", e); false
        } catch (e: Exception) {                      // camera in use by another app, or taken away by the phone's policy
            android.util.Log.w("familychat", "camera could not be started", e); false
        }
    }

    private var lastHeld: Int? = null

    /** Whether this camera has a light. */
    val hasFlash: Boolean get() = camera?.cameraInfo?.hasFlashUnit() == true

    /** The way the phone is held ([android.view.Surface] rotation): photos and videos come out upright. */
    fun held(rotation: Int) {
        lastHeld = rotation
        photo?.targetRotation = rotation
        if (recording == null) video?.targetRotation = rotation
    }

    fun light(on: Boolean) { try { camera?.cameraControl?.enableTorch(on) } catch (e: Exception) { } }

    /** Takes a photo into [file]; [onDone] says whether there is one. */
    fun takePhoto(file: File, flash: Boolean, onDone: (Boolean) -> Unit) {
        val still = photo ?: return onDone(false)
        still.flashMode = if (flash) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        try {
            still.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), main, object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) = onDone(file.length() > 0)
                override fun onError(e: ImageCaptureException) { android.util.Log.w("familychat", "photo failed", e); onDone(false) }
            })
        } catch (e: Exception) {
            android.util.Log.w("familychat", "photo failed", e); onDone(false)
        }
    }

    val isRecording: Boolean get() = recording != null

    /**
     * Records into [file] until [stopVideo], or for [maxMs] at most. [sound] needs the microphone permission.
     * False if recording could not start; otherwise [onEnd] says, once it is over, whether the camera failed and how
     * long the recording is.
     */
    @SuppressLint("MissingPermission")
    fun startVideo(file: File, sound: Boolean, maxMs: Long, onEnd: (failed: Boolean, durationMs: Long) -> Unit): Boolean {
        val capture = video ?: return false
        if (recording != null) return false
        return try {
            var pending = capture.output.prepareRecording(context, FileOutputOptions.Builder(file).setDurationLimitMillis(maxMs).build())
            if (sound) pending = pending.withAudioEnabled()
            recording = pending.start(main) { event ->
                if (event is VideoRecordEvent.Finalize) {
                    recording = null
                    // Stopped by its time limit, or because the app left the screen: what was recorded until then is good.
                    val fine = !event.hasError() || event.error in setOf(VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED,
                        VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED, VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE)
                    if (!fine) android.util.Log.w("familychat", "video recording failed (${event.error})", event.cause)
                    onEnd(!fine, TimeUnit.NANOSECONDS.toMillis(event.recordingStats.recordedDurationNanos))
                }
            }
            true
        } catch (e: Exception) {
            android.util.Log.w("familychat", "video recording could not start", e); recording = null; false
        }
    }

    fun stopVideo() { try { recording?.stop() } catch (e: Exception) { } }

    /** Gives the camera back. A running recording ends (and reports through its onEnd). */
    fun release() {
        stopVideo()
        try { provider?.unbindAll() } catch (e: Exception) { }
        camera = null; photo = null; video = null
    }
}

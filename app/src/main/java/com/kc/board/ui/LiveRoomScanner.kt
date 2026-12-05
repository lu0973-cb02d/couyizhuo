@file:Suppress("DEPRECATION")
package com.kc.board.ui

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.Camera
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.PlanarYUVLuminanceSource
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max

@Composable
internal fun LiveRoomScanner(modifier: Modifier, onCode: (RoomInvite) -> Unit, onInvalid: () -> Unit, onError: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val latestFound by rememberUpdatedState(onCode)
    val latestFailure by rememberUpdatedState(onError)
    val latestInvalid by rememberUpdatedState(onInvalid)
    val camera = remember(context) { ScanCamera(context, { latestFound(it) }, { latestInvalid() }, { latestFailure() }) }
    AndroidView(factory = { camera.view }, modifier = modifier)
    DisposableEffect(camera, owner) {
        val lifecycle = owner.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) camera.resume()
            if (event == Lifecycle.Event.ON_PAUSE) camera.pause()
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) camera.resume()
        onDispose { lifecycle.removeObserver(observer); camera.close() }
    }
}

private class ScanCamera(val context: Context, val found: (RoomInvite) -> Unit, val invalid: () -> Unit, val failure: () -> Unit) :
    TextureView.SurfaceTextureListener {
    val view = TextureView(context).also { it.surfaceTextureListener = this }
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val reading = AtomicBoolean()
    private var active = false
    private var disposed = false
    private var camera: Camera? = null
    private var generation = 0
    private var lastFrame = 0L
    private var reportedInvalid = false
    private var ratio = 1f

    fun resume() { active = true; view.surfaceTexture?.let(::start) }
    fun pause() { active = false; stop() }
    fun close() { disposed = true; pause(); view.surfaceTextureListener = null; worker.shutdownNow() }
    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, w: Int, h: Int) { start(surface) }
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, w: Int, h: Int) { fit() }
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean { stop(); return true }

    private fun fit() {
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) return
        val aspect = w.toFloat() / h
        view.setTransform(Matrix().apply { setScale(max(1f, ratio / aspect), max(1f, aspect / ratio), w * .5f, h * .5f) })
    }

    private fun start(texture: SurfaceTexture) {
        if (!active || disposed || camera != null) return
        try {
            val info = Camera.CameraInfo()
            val ids = 0 until Camera.getNumberOfCameras()
            val id = ids.firstOrNull { Camera.getCameraInfo(it, info); info.facing == Camera.CameraInfo.CAMERA_FACING_BACK }
                ?: ids.firstOrNull() ?: error("camera unavailable")
            Camera.getCameraInfo(id, info)
            val device = Camera.open(id)
            camera = device
            val params = device.parameters
            val preview = params.supportedPreviewSizes.minByOrNull { abs(it.width.toLong() * it.height - 921600L) } ?: params.previewSize
            params.setPreviewSize(preview.width, preview.height)
            params.previewFormat = ImageFormat.NV21
            val focus = params.supportedFocusModes.orEmpty()
            if (Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE in focus) params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            else if (Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO in focus) params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO
            device.parameters = params
            val display = (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
            val degrees = when (display.rotation) { Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0 }
            val angle = if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT)
                (360 - (info.orientation + degrees) % 360) % 360 else (info.orientation - degrees + 360) % 360
            device.setDisplayOrientation(angle)
            ratio = if (angle % 180 == 0) preview.width.toFloat() / preview.height else preview.height.toFloat() / preview.width
            fit()
            device.setPreviewTexture(texture)
            val w = preview.width
            val h = preview.height
            val version = ++generation
            device.addCallbackBuffer(ByteArray(w * h * 3 / 2 + 32))
            device.setPreviewCallbackWithBuffer { bytes, sender ->
                try {
                    if (bytes != null && active && version == generation && bytes.size >= w * h &&
                        SystemClock.elapsedRealtime() - lastFrame >= 175 && reading.compareAndSet(false, true)) {
                        lastFrame = SystemClock.elapsedRealtime()
                        val luma = bytes.copyOf(w * h)
                        worker.execute {
                            val payload = try { RoomQrCodec.readPayload(PlanarYUVLuminanceSource(luma, w, h, 0, 0, w, h, false)) }
                                catch (_: RuntimeException) { null } finally { reading.set(false) }
                            if (payload != null) handler.post {
                                if (!active || disposed || version != generation) return@post
                                val code = RoomQrCodec.invitation(payload)
                                if (code != null) { pause(); found(code) }
                                else if (!reportedInvalid) { reportedInvalid = true; invalid() }
                            }
                        }
                    }
                } finally { if (bytes != null && camera === sender) runCatching { sender.addCallbackBuffer(bytes) } }
            }
            device.startPreview()
        } catch (_: Exception) {
            stop()
            handler.post { if (active && !disposed) failure() }
        }
    }

    private fun stop() {
        generation++
        val device = camera ?: return
        camera = null
        runCatching { device.setPreviewCallbackWithBuffer(null) }
        runCatching { device.stopPreview() }
        runCatching { device.release() }
    }
}

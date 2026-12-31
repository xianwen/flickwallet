package app.flickwallet.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Size
import android.view.Surface
import java.util.concurrent.Executor
import app.flickwallet.model.QrDecode

class QrScan(
    private val context: Context,
    private val onText: (String) -> Unit,
    private val onFailure: (Failure) -> Unit,
) {
    enum class Failure {
        NO_CAMERA,

        DENIED,

        IN_USE,

        FAILED,
    }

    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("qr-scan").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }

    @Volatile private var stopped = false

    @Volatile private var paused = false

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var decode: QrDecode? = null
    private var plane = ByteArray(0)
    private var last: String? = null

    fun start(preview: Surface?) {
        handler.post { open(preview) }
    }

    fun pause() {
        paused = true
    }

    fun resume() {
        handler.post { last = null }
        paused = false
    }

    fun stop() {
        handler.post {
            stopped = true
            closeCamera()
            thread.quitSafely()
        }
    }

    private fun open(preview: Surface?) {
        if (stopped || device != null) return
        if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return fail(Failure.DENIED)
        val manager = context.getSystemService(CameraManager::class.java)
        try {
            val id = backCamera(manager) ?: return fail(Failure.NO_CAMERA)
            val size = frameSize(manager.getCameraCharacteristics(id)) ?: return fail(Failure.FAILED)
            val r = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
            r.setOnImageAvailableListener({ onFrame(it) }, handler)
            reader = r
            decode = QrDecode()
            manager.openCamera(id, executor, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    if (stopped) return d.close()
                    device = d
                    configure(d, listOfNotNull(preview, r.surface))
                }

                override fun onDisconnected(d: CameraDevice) {
                    d.close()
                    if (device === d) closeCamera()
                }

                override fun onError(d: CameraDevice, error: Int) {
                    d.close()
                    if (device === d || device == null) {
                        closeCamera()
                        fail(when (error) {
                            CameraDevice.StateCallback.ERROR_CAMERA_IN_USE, CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE -> Failure.IN_USE
                            CameraDevice.StateCallback.ERROR_CAMERA_DISABLED -> Failure.DENIED
                            else -> Failure.FAILED
                        })
                    }
                }
            })
        } catch (e: CameraAccessException) {
            closeCamera()
            fail(if (e.reason == CameraAccessException.CAMERA_DISABLED) Failure.DENIED else Failure.FAILED)
        } catch (e: SecurityException) {
            closeCamera()
            fail(Failure.DENIED)
        }
    }

    private fun configure(d: CameraDevice, targets: List<Surface>) {
        val outputs = targets.map { OutputConfiguration(it) }
        d.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, executor, object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                if (stopped || device !== d) return s.close()
                session = s
                try {
                    val request = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        targets.forEach { addTarget(it) }
                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    }.build()
                    s.setSingleRepeatingRequest(request, executor, object : CameraCaptureSession.CaptureCallback() {})
                } catch (e: CameraAccessException) {
                    closeCamera()
                    fail(Failure.FAILED)
                } catch (e: IllegalStateException) {
                }
            }

            override fun onConfigureFailed(s: CameraCaptureSession) {
                closeCamera()
                fail(Failure.FAILED)
            }
        }))
    }

    private fun onFrame(r: ImageReader) {
        val image = r.acquireLatestImage() ?: return
        try {
            if (stopped || paused) return
            val y = image.planes[0]
            val buffer = y.buffer
            if (plane.size != buffer.remaining()) plane = ByteArray(buffer.remaining())
            buffer.get(plane)
            val text = decode?.read(plane, y.rowStride, image.width, image.height) ?: return
            if (text != last) {
                last = text
                main.post { if (!stopped && !paused) onText(text) }
            }
        } finally {
            image.close()
        }
    }

    private fun backCamera(manager: CameraManager): String? {
        val ids = manager.cameraIdList
        return ids.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
            ?: ids.firstOrNull()
    }

    private fun frameSize(c: CameraCharacteristics): Size? {
        val sizes = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.YUV_420_888) ?: return null
        val area = { s: Size -> s.width.toLong() * s.height }
        return sizes.filter { maxOf(it.width, it.height) >= 1280 && minOf(it.width, it.height) >= 720 }.minByOrNull(area)
            ?: sizes.maxByOrNull(area)
    }

    private fun closeCamera() {
        session?.close()
        session = null
        device?.close()
        device = null
        reader?.close()
        reader = null
        decode = null
    }

    private fun fail(f: Failure) {
        main.post { if (!stopped) onFailure(f) }
    }
}

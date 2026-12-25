package com.eouser.obs.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ScreenCaptureService : Service() {
    companion object {
        const val EXTRA_RESULT_CODE = "projection_result_code"
        const val EXTRA_RESULT_DATA = "projection_result_data"
        private const val CHANNEL_ID = "obs_screen_capture"
        private const val NOTIFICATION_ID = 731
        const val ACTION_START_RECORDING = "com.eouser.obs.action.START_RECORDING"
        const val ACTION_STOP_RECORDING = "com.eouser.obs.action.STOP_RECORDING"
        const val ACTION_RECORDING_STATE = "com.eouser.obs.action.RECORDING_STATE"
        const val EXTRA_RECORDING = "recording"
        const val EXTRA_RECORDING_ERROR = "recording_error"
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var worker: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var nativeStarted = false
    private var reusableRgba: ByteArray? = null
    private var reusableRow: ByteArray? = null
    private var captureWidth = 0
    private var captureHeight = 0
    private var recorder: Mp4ScreenRecorder? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopCapture()
            stopSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("OBS Studio")
            .setContentText("Captura de tela ativa")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_RECORDING -> {
                workerHandler?.post { startRecording() } ?: sendRecordingState(false, "A captura ainda está iniciando.")
                return START_NOT_STICKY
            }
            ACTION_STOP_RECORDING -> {
                workerHandler?.post { stopRecording() }
                return START_NOT_STICKY
            }
        }
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, ActivityResult.RESULT_CANCELED)
            ?: ActivityResult.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val resultData = intent?.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        if (resultCode != ActivityResult.RESULT_OK || resultData == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        startCapture(resultCode, resultData)
        return START_NOT_STICKY
    }

    private fun startCapture(resultCode: Int, resultData: Intent) {
        if (projection != null) return
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mediaProjection = manager.getMediaProjection(resultCode, resultData)
        projection = mediaProjection
        mediaProjection.registerCallback(projectionCallback, Handler(mainLooper))

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        val width = metrics.widthPixels.coerceAtLeast(2)
        val height = metrics.heightPixels.coerceAtLeast(2)
        captureWidth = width
        captureHeight = height
        val density = metrics.densityDpi

        worker = HandlerThread("OBS-Capture").also { it.start() }
        workerHandler = Handler(worker!!.looper)
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        imageReader!!.setOnImageAvailableListener({ reader ->
            val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
            image.use { submitImage(it) }
        }, workerHandler)

        nativeStarted = NativeBridge.nativeStart()
        if (!nativeStarted) {
            stopCapture()
            stopSelf()
            return
        }

        virtualDisplay = mediaProjection.createVirtualDisplay(
            "OBS-Screen",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface,
            null,
            workerHandler
        )
    }

    private fun submitImage(image: Image) {
        if (!nativeStarted) return
        val plane = image.planes.firstOrNull() ?: return
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val width = image.width
        val height = image.height
        if (pixelStride != 4 || rowStride < width * pixelStride) return

        val requiredSize = width * height * 4
        var row = reusableRow
        if (row == null || row.size != width * 4) {
            row = ByteArray(width * 4)
            reusableRow = row
        }
        var rgba = reusableRgba
        if (rgba == null || rgba.size != requiredSize) {
            rgba = ByteArray(requiredSize)
            reusableRgba = rgba
        }
        for (y in 0 until height) {
            buffer.position(y * rowStride)
            buffer.get(row, 0, row.size)
            System.arraycopy(row, 0, rgba, y * width * 4, row.size)
        }
        NativeBridge.nativeSubmitFrame(rgba, width, height, image.timestamp)
        val composed = NativeBridge.nativeComposeFrame(rgba, width, height, image.timestamp)
        if (composed != null && composed.size > 8) {
            val header = ByteBuffer.wrap(composed).order(ByteOrder.LITTLE_ENDIAN)
            val outputWidth = header.int
            val outputHeight = header.int
            val expected = outputWidth.toLong() * outputHeight.toLong() * 4L
            if (outputWidth > 0 && outputHeight > 0 && expected == header.remaining().toLong()) {
                val outputPixels = ByteArray(header.remaining())
                header.get(outputPixels)
                recorder?.encode(outputPixels, outputWidth, outputHeight, image.timestamp)
            }
        } else {
            recorder?.encode(rgba, width, height, image.timestamp)
        }
    }

    private fun startRecording() {
        if (projection == null || !nativeStarted) {
            sendRecordingState(false, "Inicie a captura de tela antes de gravar.")
            return
        }
        if (recorder?.isRecording == true) return
        try {
            val prefs = getSharedPreferences("obs_encoder_settings", Context.MODE_PRIVATE)
            val resolution = prefs.getString("resolution", "Automática")
            val requestedWidth = if (resolution == "1280 × 720") 1280 else if (resolution == "1920 × 1080") 1920 else 0
            val requestedHeight = if (resolution == "1280 × 720") 720 else if (resolution == "1920 × 1080") 1080 else 0
            val fps = prefs.getString("fps", "30")?.toIntOrNull() ?: 30
            val bitrate = when (prefs.getString("bitrate", "2500 kb/s")) {
                "1500 kb/s" -> 1_500_000
                "4000 kb/s" -> 4_000_000
                "6000 kb/s" -> 6_000_000
                "8000 kb/s" -> 8_000_000
                else -> 2_500_000
            }
            recorder = Mp4ScreenRecorder(this).also {
                it.start(captureWidth, captureHeight, requestedWidth, requestedHeight, fps, bitrate)
            }
            sendRecordingState(true, null)
        } catch (error: Throwable) {
            recorder = null
            sendRecordingState(false, error.message ?: "Não foi possível iniciar a gravação.")
        }
    }

    private fun stopRecording() {
        val current = recorder ?: return
        val saved = current.savedUri
        try {
            current.stop()
            sendRecordingState(false, null, saved?.toString())
        } catch (error: Throwable) {
            sendRecordingState(false, error.message ?: "Erro ao finalizar o vídeo.")
        } finally {
            recorder = null
        }
    }

    private fun sendRecordingState(recording: Boolean, error: String?, uri: String? = null) {
        val state = Intent(ACTION_RECORDING_STATE).setPackage(packageName)
            .putExtra(EXTRA_RECORDING, recording)
        if (error != null) state.putExtra(EXTRA_RECORDING_ERROR, error)
        if (uri != null) state.putExtra("saved_uri", uri)
        sendBroadcast(state)
    }

    private fun stopCapture() {
        stopRecording()
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.setOnImageAvailableListener(null, null)
        imageReader?.close()
        imageReader = null
        if (nativeStarted) {
            NativeBridge.nativeStop()
            nativeStarted = false
        }
        projection?.unregisterCallback(projectionCallback)
        projection?.stop()
        projection = null
        worker?.quitSafely()
        worker = null
        workerHandler = null
        reusableRgba = null
        reusableRow = null
        captureWidth = 0
        captureHeight = 0
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Captura OBS",
                NotificationManager.IMPORTANCE_LOW
            )
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private object ActivityResult {
        const val RESULT_CANCELED = 0
        const val RESULT_OK = -1
    }
}

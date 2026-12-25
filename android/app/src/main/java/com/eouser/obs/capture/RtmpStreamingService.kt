package com.eouser.obs.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import com.pedro.common.ConnectChecker
import com.pedro.library.rtmp.RtmpStream
import com.pedro.encoder.input.sources.audio.MixAudioSource
import com.pedro.encoder.input.sources.video.ScreenSource

class RtmpStreamingService : Service(), ConnectChecker {
    companion object {
        const val ACTION_START = "com.eouser.obs.action.START_STREAM"
        const val ACTION_STOP = "com.eouser.obs.action.STOP_STREAM"
        const val ACTION_MIXER_UPDATE = "com.eouser.obs.action.MIXER_UPDATE"
        const val EXTRA_INTERNAL_VOLUME = "mixer_internal_volume"
        const val EXTRA_MIC_VOLUME = "mixer_mic_volume"
        const val EXTRA_INTERNAL_MUTED = "mixer_internal_muted"
        const val EXTRA_MIC_MUTED = "mixer_mic_muted"
        const val ACTION_STATE = "com.eouser.obs.action.STREAM_STATE"
        const val EXTRA_RESULT_CODE = "stream_result_code"
        const val EXTRA_RESULT_DATA = "stream_result_data"
        const val EXTRA_URL = "stream_url"
        const val EXTRA_STREAM_TITLE = "stream_title"
        const val EXTRA_STREAM_DESCRIPTION = "stream_description"
        const val EXTRA_STREAM_THUMBNAIL = "stream_thumbnail"
        const val EXTRA_STATUS = "stream_status"
        const val EXTRA_ERROR = "stream_error"
        const val EXTRA_FPS = "stream_fps"
        const val EXTRA_BITRATE = "stream_bitrate"
        const val EXTRA_WIDTH = "stream_width"
        const val EXTRA_HEIGHT = "stream_height"
        private const val CHANNEL = "obs_live_stream"
        private const val NOTIFICATION_ID = 732
    }

    private var stream: RtmpStream? = null
    private var audioMixer: MixAudioSource? = null
    private var mediaProjection: MediaProjection? = null
    private var streamTitle: String = "OBS Android"
    private var streamDescription: String = ""
    private var streamThumbnail: String = ""

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Transmissão OBS Android", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("OBS Android")
            .setContentText("Preparando transmissão ao vivo")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_MIXER_UPDATE) {
            val internalVolume = intent.getFloatExtra(EXTRA_INTERNAL_VOLUME, 1f).coerceIn(0f, 2f)
            val micVolume = intent.getFloatExtra(EXTRA_MIC_VOLUME, 1f).coerceIn(0f, 2f)
            val internalMuted = intent.getBooleanExtra(EXTRA_INTERNAL_MUTED, false)
            val micMuted = intent.getBooleanExtra(EXTRA_MIC_MUTED, false)
            audioMixer?.internalVolume = if (internalMuted) 0f else internalVolume
            audioMixer?.microphoneVolume = if (micMuted) 0f else micVolume
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            stopLive()
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action != ACTION_START) return START_NOT_STICKY
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        val url = intent.getStringExtra(EXTRA_URL).orEmpty()
        streamTitle = intent.getStringExtra(EXTRA_STREAM_TITLE)?.take(100) ?: "OBS Android"
        streamDescription = intent.getStringExtra(EXTRA_STREAM_DESCRIPTION)?.take(5000).orEmpty()
        streamThumbnail = intent.getStringExtra(EXTRA_STREAM_THUMBNAIL).orEmpty()
        if (data == null || resultCode != android.app.Activity.RESULT_OK || !url.startsWith("rtmp", true)) {
            publish("error", "Permissão de captura ou endereço RTMP inválido.")
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
            val requestedWidth = intent.getIntExtra(EXTRA_WIDTH, 0)
            val requestedHeight = intent.getIntExtra(EXTRA_HEIGHT, 0)
            val scale = if (requestedWidth > 0 && requestedHeight > 0) minOf(1.0, requestedWidth.toDouble() / metrics.widthPixels, requestedHeight.toDouble() / metrics.heightPixels) else minOf(1.0, 1920.0 / metrics.widthPixels, 1080.0 / metrics.heightPixels)
            val width = (metrics.widthPixels * scale).toInt() and -2
            val height = (metrics.heightPixels * scale).toInt() and -2
            val fps = intent.getIntExtra(EXTRA_FPS, 30).coerceIn(15, 60)
            val bitrate = intent.getIntExtra(EXTRA_BITRATE, 2_500_000).coerceIn(500_000, 12_000_000)
            check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                "A mixagem de áudio interno exige Android 10 ou superior."
            }
            val projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = projectionManager.getMediaProjection(resultCode, data)
                ?: error("Não foi possível iniciar a captura de áudio e tela.")
            mediaProjection = projection
            val mixer = MixAudioSource(projection)
            audioMixer = mixer
            val mixerPrefs = getSharedPreferences("obs_audio_mixer", MODE_PRIVATE)
            mixer.internalVolume = if (mixerPrefs.getBoolean("internal_muted", false)) 0f
                else mixerPrefs.getInt("internal_volume", 100) / 100f
            mixer.microphoneVolume = if (mixerPrefs.getBoolean("mic_muted", false)) 0f
                else mixerPrefs.getInt("mic_volume", 100) / 100f

            val encoder = RtmpStream(this, this, ScreenSource(this, projection), mixer)
            stream = encoder
            check(encoder.prepareVideo(width, height, bitrate, fps, 2, 0)) {
                "Não foi possível preparar o encoder H.264 neste dispositivo."
            }
            check(encoder.prepareAudio(44_100, true, 128_000, true, true)) {
                "Não foi possível preparar o encoder AAC para o mixer."
            }
            encoder.startStream(url)
            publish("connecting", "Conectando ao servidor RTMP…")
        } catch (error: Throwable) {
            publish("error", error.message ?: "Falha ao iniciar o encoder/transmissão.")
            stopLive()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun stopLive() {
        try { stream?.stopStream() } catch (_: Throwable) {}
        try { stream?.release() } catch (_: Throwable) {}
        stream = null
        audioMixer = null
        try { mediaProjection?.stop() } catch (_: Throwable) {}
        mediaProjection = null
        publish("stopped", "Transmissão encerrada.")
    }

    private fun publish(status: String, message: String) {
        val event = Intent(ACTION_STATE).setPackage(packageName)
            .putExtra(EXTRA_STATUS, status)
            .putExtra(EXTRA_ERROR, message)
        sendBroadcast(event)
    }

    override fun onConnectionStarted(url: String) {
        publish("connecting", "Conectando ao servidor de transmissão…")
    }

    override fun onConnectionSuccess() {
        publish("live", "Transmissão ao vivo conectada.")
    }

    override fun onNewBitrate(bitrate: Long) {
        publish("live", "Transmitindo • ${bitrate / 1000} kb/s")
    }

    override fun onConnectionFailed(reason: String) {
        publish("error", "Falha na conexão: $reason")
        stopLive()
        stopSelf()
    }

    override fun onDisconnect() {
        publish("stopped", "Servidor desconectado.")
    }

    override fun onAuthError() {
        publish("error", "O servidor rejeitou a chave de transmissão.")
        stopLive()
        stopSelf()
    }

    override fun onAuthSuccess() {
        publish("live", "Autenticação RTMP aceita.")
    }

    override fun onDestroy() {
        stopLive()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

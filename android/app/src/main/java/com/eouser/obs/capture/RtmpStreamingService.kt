package com.eouser.obs.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import com.pedro.common.ConnectChecker
import com.pedro.library.rtmp.RtmpDisplay

class RtmpStreamingService : Service(), ConnectChecker {
    companion object {
        const val ACTION_START = "com.eouser.obs.action.START_STREAM"
        const val ACTION_STOP = "com.eouser.obs.action.STOP_STREAM"
        const val ACTION_STATE = "com.eouser.obs.action.STREAM_STATE"
        const val EXTRA_RESULT_CODE = "stream_result_code"
        const val EXTRA_RESULT_DATA = "stream_result_data"
        const val EXTRA_URL = "stream_url"
        const val EXTRA_STATUS = "stream_status"
        const val EXTRA_ERROR = "stream_error"
        private const val CHANNEL = "obs_live_stream"
        private const val NOTIFICATION_ID = 732
    }

    private var display: RtmpDisplay? = null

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
        if (data == null || resultCode != android.app.Activity.RESULT_OK || !url.startsWith("rtmp", true)) {
            publish("error", "Permissão de captura ou endereço RTMP inválido.")
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
            val scale = minOf(1.0, 1920.0 / metrics.widthPixels, 1080.0 / metrics.heightPixels)
            val width = (metrics.widthPixels * scale).toInt() and -2
            val height = (metrics.heightPixels * scale).toInt() and -2
            val encoder = RtmpDisplay(this, false, this)
            display = encoder
            encoder.setIntentResult(resultCode, data)
            check(encoder.prepareVideo(width, height, 30, 2_500_000, 0, metrics.densityDpi)) {
                "Não foi possível preparar o encoder H.264 neste dispositivo."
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
        try { display?.stopStream() } catch (_: Throwable) {}
        display = null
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

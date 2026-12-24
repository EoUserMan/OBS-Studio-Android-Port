package com.eouser.obs.capture

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.os.Build
import android.widget.Toast
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.opengl.GLSurfaceView

class CaptureActivity : Activity() {
    private val requestCapture = 4102
    private lateinit var preview: GLSurfaceView
    private lateinit var status: TextView
    private lateinit var captureButton: Button
    private lateinit var recordButton: Button
    private lateinit var previewPlaceholder: TextView
    private lateinit var sceneList: LinearLayout
    private var captureActive = false
    private var recordingActive = false
    private var recordingPending = false
    private var receiverRegistered = false
    private var sceneCount = 1

    private val recordingReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ScreenCaptureService.ACTION_RECORDING_STATE) return
            recordingPending = false
            recordingActive = intent.getBooleanExtra(ScreenCaptureService.EXTRA_RECORDING, false)
            recordButton.text = if (recordingActive) "■  PARAR GRAVAÇÃO" else "●  GRAVAR"
            recordButton.isEnabled = captureActive
            val error = intent.getStringExtra(ScreenCaptureService.EXTRA_RECORDING_ERROR)
            if (error != null) {
                status.text = "ERRO NA GRAVAÇÃO"
                Toast.makeText(this@CaptureActivity, error, Toast.LENGTH_LONG).show()
            } else if (!recordingActive && intent.hasExtra("saved_uri")) {
                status.text = "VÍDEO SALVO"
                Toast.makeText(this@CaptureActivity, "Vídeo salvo em Filmes/OBS Studio", Toast.LENGTH_LONG).show()
            } else if (recordingActive) {
                status.text = "GRAVANDO  •  H.264"
            } else if (captureActive) {
                status.text = "CAPTURA ATIVA  •  RUST"
            }
        }
    }

    private val bg = Color.rgb(17, 18, 22)
    private val panel = Color.rgb(27, 29, 35)
    private val panel2 = Color.rgb(36, 39, 46)
    private val accent = Color.rgb(90, 150, 255)
    private val muted = Color.rgb(155, 161, 174)
    private val white = Color.rgb(242, 244, 248)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        buildDashboard()
    }

    private fun buildDashboard() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(label("OBS", 23, white, true))
        header.addView(label("  STUDIO  /  MOBILE", 12, muted, true), LinearLayout.LayoutParams(0, dp(38), 1f))
        status = label("PRONTO PARA CAPTURAR", 11, muted, true)
        header.addView(status)
        root.addView(header, LinearLayout.LayoutParams(-1, dp(42)))

        val workspace = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        workspace.addView(buildScenesPanel(), LinearLayout.LayoutParams(dp(170), -1))
        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(10), 0)
        }
        val previewHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        previewHeader.addView(label("PRÉVIA", 12, white, true), LinearLayout.LayoutParams(0, dp(34), 1f))
        previewHeader.addView(label("OPENGL ES 3.0  •  RUST CORE", 10, muted, false))
        center.addView(previewHeader, LinearLayout.LayoutParams(-1, dp(34)))
        val previewFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        preview = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setRenderer(PreviewRenderer())
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            setBackgroundColor(Color.BLACK)
        }
        previewFrame.addView(preview, FrameLayout.LayoutParams(-1, -1))
        previewPlaceholder = label("A prévia aparecerá aqui quando a captura começar", 13, muted, false).apply {
            gravity = Gravity.CENTER
            setBackgroundColor(Color.TRANSPARENT)
        }
        previewFrame.addView(previewPlaceholder, FrameLayout.LayoutParams(-1, -1))
        center.addView(previewFrame, LinearLayout.LayoutParams(0, 0, 1f))
        center.addView(label("CANVAS  •  TELA DO DISPOSITIVO", 10, muted, false).apply {
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, dp(25)))
        workspace.addView(center, LinearLayout.LayoutParams(0, -1, 1f))
        workspace.addView(buildMixerPanel(), LinearLayout.LayoutParams(dp(205), -1))
        root.addView(workspace, LinearLayout.LayoutParams(-1, 0, 1f))

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        captureButton = actionButton("INICIAR CAPTURA", accent, white) { requestScreenCapture() }
        footer.addView(captureButton, LinearLayout.LayoutParams(dp(170), dp(42)))
        recordButton = actionButton("●  GRAVAR", panel2, muted) { toggleRecording() }
        recordButton.isEnabled = false
        footer.addView(recordButton, LinearLayout.LayoutParams(dp(145), dp(42)).apply { leftMargin = dp(8) })
        val stream = actionButton("↗  TRANSMITIR", panel2, muted) { }
        stream.isEnabled = false
        footer.addView(stream, LinearLayout.LayoutParams(dp(145), dp(42)).apply { leftMargin = dp(8) })
        footer.addView(label("GRAVAÇÃO E LIVE: PRÓXIMA ETAPA", 10, muted, false).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.RIGHT
        }, LinearLayout.LayoutParams(0, dp(42), 1f))
        root.addView(footer, LinearLayout.LayoutParams(-1, dp(52)))
        setContentView(root)
    }

    private fun buildScenesPanel(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(panel)
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        box.addView(label("CENAS", 12, white, true), LinearLayout.LayoutParams(-1, dp(30)))
        sceneList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        addSceneRow("Cena 1", true)
        box.addView(sceneList)
        box.addView(actionButton("+  Adicionar cena", panel2, white) {
            sceneCount++
            addSceneRow("Cena $sceneCount", false)
        }, LinearLayout.LayoutParams(-1, dp(38)).apply { topMargin = dp(8) })
        val spacer = View(this)
        box.addView(spacer, LinearLayout.LayoutParams(1, 0, 1f))
        box.addView(label("FONTES", 12, white, true), LinearLayout.LayoutParams(-1, dp(30)))
        box.addView(label("▣  Captura de tela\n\nA fonte será ativada ao iniciar a captura.", 11, muted, false))
        box.addView(actionButton("+  Adicionar fonte", panel2, white) {
            status.text = "CAPTURA DE TELA É A FONTE DISPONÍVEL"
        }, LinearLayout.LayoutParams(-1, dp(38)).apply { topMargin = dp(8) })
        return box
    }

    private fun addSceneRow(name: String, selected: Boolean) {
        val row = label("▰  $name", 12, if (selected) white else muted, selected).apply {
            setPadding(dp(8), dp(10), dp(4), dp(10))
            setBackgroundColor(if (selected) Color.rgb(48, 70, 105) else Color.TRANSPARENT)
        }
        sceneList.addView(row, LinearLayout.LayoutParams(-1, dp(38)).apply { bottomMargin = dp(4) })
    }

    private fun buildMixerPanel(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(panel)
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        box.addView(label("MIXER DE ÁUDIO", 12, white, true), LinearLayout.LayoutParams(-1, dp(30)))
        box.addView(label("Áudio do dispositivo", 12, white, true))
        box.addView(label("—  Sem sinal", 10, muted, false), LinearLayout.LayoutParams(-1, dp(28)))
        box.addView(label("Microfone", 12, white, true), LinearLayout.LayoutParams(-1, dp(28)))
        box.addView(label("—  Não conectado", 10, muted, false), LinearLayout.LayoutParams(-1, dp(28)))
        val divider = View(this).apply { setBackgroundColor(panel2) }
        box.addView(divider, LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(10); bottomMargin = dp(10) })
        box.addView(label("CONTROLES", 12, white, true), LinearLayout.LayoutParams(-1, dp(30)))
        box.addView(label("Resolução\nAutomática (tela)", 11, muted, false), LinearLayout.LayoutParams(-1, dp(44)))
        box.addView(label("Renderizador\nOpenGL ES", 11, muted, false), LinearLayout.LayoutParams(-1, dp(44)))
        box.addView(label("Processamento\nRust • arm64", 11, muted, false), LinearLayout.LayoutParams(-1, dp(44)))
        box.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        box.addView(label("ÁUDIO E ENCODERS\nAINDA NÃO IMPLEMENTADOS", 9, muted, true))
        return box
    }

    private fun requestScreenCapture() {
        if (captureActive) {
            stopService(Intent(this, ScreenCaptureService::class.java))
            captureActive = false
            recordingActive = false
            recordingPending = false
            recordButton.isEnabled = false
            recordButton.text = "●  GRAVAR"
            previewPlaceholder.visibility = View.VISIBLE
            captureButton.text = "INICIAR CAPTURA"
            status.text = "CAPTURA PARADA"
            return
        }
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), requestCapture)
    }

    @Deprecated("MediaProjection consent result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != requestCapture) return
        if (resultCode == RESULT_OK && data != null) {
            val service = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
            }
            startForegroundService(service)
            captureActive = true
            recordButton.isEnabled = true
            previewPlaceholder.visibility = View.GONE
            captureButton.text = "PARAR CAPTURA"
            status.text = "CAPTURA ATIVA  •  RUST"
        } else {
            status.text = "PERMISSÃO DE CAPTURA NÃO CONCEDIDA"
        }
    }


    private fun toggleRecording() {
        if (!captureActive || recordingPending) return
        recordingPending = true
        if (recordingActive) {
            recordButton.text = "FINALIZANDO..."
            startService(Intent(this, ScreenCaptureService::class.java).setAction(ScreenCaptureService.ACTION_STOP_RECORDING))
        } else {
            recordButton.text = "INICIANDO..."
            startService(Intent(this, ScreenCaptureService::class.java).setAction(ScreenCaptureService.ACTION_START_RECORDING))
        }
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(ScreenCaptureService.ACTION_RECORDING_STATE)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(recordingReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(recordingReceiver, filter)
        }
        receiverRegistered = true
    }

    override fun onStop() {
        if (receiverRegistered) {
            unregisterReceiver(recordingReceiver)
            receiverRegistered = false
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (::preview.isInitialized) preview.onResume()
    }

    override fun onPause() {
        if (::preview.isInitialized) preview.onPause()
        super.onPause()
    }

    private fun label(text: String, size: Int, color: Int, bold: Boolean): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL
        }

    private fun actionButton(text: String, color: Int, textColor: Int, action: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 10f
            isAllCaps = false
            setTextColor(textColor)
            setBackgroundColor(color)
            setOnClickListener { action() }
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

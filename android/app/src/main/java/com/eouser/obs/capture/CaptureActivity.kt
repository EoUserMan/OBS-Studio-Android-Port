package com.eouser.obs.capture

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.os.Build
import android.widget.Toast
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Bitmap.CompressFormat
import android.graphics.RectF
import android.net.Uri
import java.io.ByteArrayOutputStream
import com.eouser.obs.R
import android.app.ProgressDialog
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Color
import android.graphics.Typeface
import java.io.File
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.app.Dialog
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.webkit.WebView
import android.webkit.WebViewClient
import android.opengl.GLSurfaceView
import android.widget.ScrollView
import android.widget.SeekBar
import org.json.JSONArray
import org.json.JSONObject

class CaptureActivity : Activity() {
    private val requestCapture = 4102
    private val requestStream = 4103
    private lateinit var preview: GLSurfaceView
    private lateinit var status: TextView
    private lateinit var captureButton: Button
    private lateinit var recordButton: Button
    private lateinit var streamButton: Button
    private var pendingStreamUrl: String? = null
    private var selectedStreamThumbnail: String? = null
    private var pendingStreamTitle: String = ""
    private var pendingStreamDescription: String = ""
    private val requestAudioPermission = 4202
    private lateinit var previewPlaceholder: TextView
    private lateinit var sceneList: LinearLayout
    private lateinit var sourceList: LinearLayout
    private lateinit var sourceRenderHost: FrameLayout
    private lateinit var mixerDeviceState: TextView
    private lateinit var mixerMicState: TextView
    private val sceneSources = mutableMapOf<Int, MutableList<SceneSource>>()
    private val webSourceViews = mutableMapOf<Long, WebView>()
    private val sceneNativeIds = mutableListOf(1L)
    private val settingsPrefs by lazy { getSharedPreferences("obs_encoder_settings", MODE_PRIVATE) }
    private data class SceneSource(val name: String, val type: String, val value: String, val nativeId: Long, var enabled: Boolean = true, var width: Int = 1280, var height: Int = 720, var fontUri: String = "", var x: Float = -1f, var y: Float = -1f)
    private var pendingFontSourceId: Long = 0L
    private var captureActive = false
    private var recordingActive = false
    private var recordingPending = false
    private var receiverRegistered = false
    private var sceneCount = 1
    private val sceneNames = mutableListOf("Cena principal")
    private var selectedScene = 0
    private val sceneRows = mutableListOf<TextView>()
    private var selectedSourceId: Long = 0L

    private val recordingReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == RtmpStreamingService.ACTION_STATE) {
                val state = intent.getStringExtra(RtmpStreamingService.EXTRA_STATUS).orEmpty()
                val message = intent.getStringExtra(RtmpStreamingService.EXTRA_ERROR).orEmpty()
                streamButton.text = if (state == "live" || state == "connecting") "■  PARAR LIVE" else "↗  TRANSMITIR"
                if (::mixerDeviceState.isInitialized) mixerDeviceState.text = if (state == "live") "●  Áudio interno mixado" else "—   " + if (state == "error") "Falha na captura" else "Aguardando captura"
                if (::mixerMicState.isInitialized) mixerMicState.text = if (state == "live") "●  Microfone mixado" else "—   " + if (state == "error") "Falha no microfone" else "Aguardando transmissão"
                status.text = when (state) { "live" -> "  AO VIVO"; "connecting" -> "  CONECTANDO"; "error" -> "  ERRO NA LIVE"; else -> if (captureActive) "  CAPTURA ATIVA  •  RUST" else "  PRONTO" }
                if (message.isNotBlank()) Toast.makeText(this@CaptureActivity, message, Toast.LENGTH_LONG).show()
                return
            }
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
                Toast.makeText(this@CaptureActivity, "Vídeo salvo na pasta Movies", Toast.LENGTH_LONG).show()
            } else if (recordingActive) {
                status.text = "GRAVANDO  •  H.264"
            } else if (captureActive) {
                status.text = "CAPTURA ATIVA  •  RUST"
            }
        }
    }

    private val bg = Color.rgb(9, 12, 18)
    private val panel = Color.rgb(17, 23, 34)
    private val panel2 = Color.rgb(25, 33, 48)
    private val panel3 = Color.rgb(36, 47, 66)
    private val accent = Color.rgb(91, 142, 255)
    private val accentDark = Color.rgb(38, 61, 105)
    private val muted = Color.rgb(151, 164, 186)
    private val white = Color.rgb(242, 246, 255)
    private val green = Color.rgb(66, 214, 155)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        restoreSceneState()
        buildDashboard()
    }

    private fun restoreSceneState() {
        val saved = settingsPrefs.getString("scene_state", null) ?: return
        try {
            val root = JSONObject(saved)
            val savedScenes = root.optJSONArray("scenes") ?: return
            if (savedScenes.length() == 0) return
            sceneNames.clear()
            sceneNativeIds.clear()
            sceneSources.clear()
            for (sceneIndex in 0 until savedScenes.length()) {
                val scene = savedScenes.optJSONObject(sceneIndex) ?: continue
                val name = scene.optString("name", "Cena " + (sceneIndex + 1)).take(32)
                val nativeId = if (sceneIndex == 0) 1L else NativeBridge.nativeCreateScene(name)
                if (nativeId <= 0L) continue
                sceneNames.add(name)
                sceneNativeIds.add(nativeId)
                val sources = scene.optJSONArray("sources") ?: JSONArray()
                for (sourceIndex in 0 until sources.length()) {
                    val source = sources.optJSONObject(sourceIndex) ?: continue
                    val sourceName = source.optString("name", "Fonte").take(48)
                    val type = source.optString("type", "screen")
                    val value = source.optString("value", "")
                    val kind = when (type) { "image" -> "image"; "web" -> "browser"; "text" -> "text"; "camera" -> "camera"; "audio" -> "audio_input"; else -> "screen" }
                    val sourceId = NativeBridge.nativeAddSource(nativeId, sourceName, kind)
                    if (sourceId > 0L) {
                        val enabled = source.optBoolean("enabled", true)
                        if (!enabled) NativeBridge.nativeSetSourceEnabled(sourceId, false)
                        val defaultWidth = if (type == "text") 1280 else if (type == "web") 960 else 1280
                        val defaultHeight = if (type == "text") 360 else if (type == "web") 540 else 720
                        val restored = SceneSource(sourceName, type, value, sourceId, enabled,
                            source.optInt("width", defaultWidth).coerceIn(64, 1920),
                            source.optInt("height", defaultHeight).coerceIn(64, 1080),
                            source.optString("fontUri", ""),
                            source.optDouble("x", -1.0).toFloat(), source.optDouble("y", -1.0).toFloat())
                        sceneSources.getOrPut(sceneNames.lastIndex) { mutableListOf() }.add(restored)
                        installSourceVisual(restored)
                    }
                }
            }
            if (sceneNames.isEmpty()) {
                sceneNames.add("Cena principal")
                sceneNativeIds.add(1L)
            }
            selectedScene = root.optInt("selected", 0).coerceIn(0, sceneNames.lastIndex)
            NativeBridge.nativeSetActiveScene(sceneNativeIds[selectedScene])
        } catch (_: Exception) {
            sceneNames.clear()
            sceneNames.add("Cena principal")
            sceneNativeIds.clear()
            sceneNativeIds.add(1L)
            sceneSources.clear()
            selectedScene = 0
        }
    }

    private fun saveSceneState() {
        try {
            val root = JSONObject()
            val scenes = JSONArray()
            sceneNames.forEachIndexed { index, name ->
                val scene = JSONObject().put("name", name)
                val sources = JSONArray()
                sceneSources[index].orEmpty().forEach { source ->
                    sources.put(JSONObject()
                        .put("name", source.name)
                        .put("type", source.type)
                        .put("value", source.value)
                        .put("enabled", source.enabled)
                        .put("width", source.width)
                        .put("height", source.height)
                        .put("fontUri", source.fontUri)
                        .put("x", source.x.toDouble())
                        .put("y", source.y.toDouble()))
                }
                scene.put("sources", sources)
                scenes.put(scene)
            }
            root.put("scenes", scenes)
            root.put("selected", selectedScene)
            settingsPrefs.edit().putString("scene_state", root.toString()).apply()
        } catch (_: Exception) {
            Toast.makeText(this, "Não foi possível salvar as cenas.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildDashboard() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brand = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        brand.addView(label("OBS Android", 19, white, true))
        brand.addView(label("MOBILE STUDIO  /  RUST CORE", 8, muted, true))
        header.addView(brand, LinearLayout.LayoutParams(0, -1, 1f))
        header.addView(actionButton("CONTAS", panel2, white) {
            startActivity(Intent(this, AccountsActivity::class.java))
        }, LinearLayout.LayoutParams(dp(66), dp(32)).apply { rightMargin = dp(9) })
        val statusPill = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = rounded(panel2, 30)
        }
        val statusDot = View(this).apply {
            background = rounded(if (captureActive) green else muted, 20)
        }
        statusPill.addView(statusDot, LinearLayout.LayoutParams(dp(7), dp(7)))
        status = label("  PRONTO PARA CAPTURAR", 10, muted, true)
        statusPill.addView(status)
        header.addView(statusPill)
        root.addView(header, LinearLayout.LayoutParams(-1, dp(34)).apply { bottomMargin = dp(3) })

        sourceRenderHost = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            translationX = -10000f
        }
        root.addView(sourceRenderHost, LinearLayout.LayoutParams(1, 1))

        val workspace = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val compactUi = resources.configuration.screenWidthDp < 600
        workspace.addView(buildScenesPanel(), LinearLayout.LayoutParams(dp(if (compactUi) 102 else 194), -1))
        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), 0, dp(6), 0)
        }
        val previewHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        previewHeader.addView(label("PRÉVIA", if (compactUi) 9 else 11, white, true), LinearLayout.LayoutParams(0, dp(if (compactUi) 22 else 36), 1f))
        if (!compactUi) previewHeader.addView(label("OPENGL ES 3.0   /   ARM64", 9, muted, true))
        center.addView(previewHeader, LinearLayout.LayoutParams(-1, dp(if (compactUi) 22 else 36)))
        val previewFrame = FrameLayout(this).apply {
            background = rounded(Color.rgb(5, 7, 11), 16, panel3)
            clipToOutline = true
        }
        preview = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setRenderer(PreviewRenderer())
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            setBackgroundColor(Color.TRANSPARENT)
        }
        previewFrame.addView(preview, FrameLayout.LayoutParams(-1, -1))
        val emptyState = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val previewMark = label("OBS", 34, Color.rgb(68, 76, 94), true).apply { gravity = Gravity.CENTER }
        emptyState.addView(previewMark)
        previewPlaceholder = label("Sua tela aparecerá aqui\nquando a captura for iniciada", 12, muted, true).apply {
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
        }
        emptyState.addView(previewPlaceholder, LinearLayout.LayoutParams(-1, dp(48)))
        previewFrame.addView(emptyState, FrameLayout.LayoutParams(-1, -1))
        center.addView(previewFrame, LinearLayout.LayoutParams(-1, 0, 1f))
        val canvasInfo = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), 0)
        }
        canvasInfo.addView(label("CANVAS  •  TELA DO DISPOSITIVO", 9, muted, true), LinearLayout.LayoutParams(0, dp(30), 1f))
        canvasInfo.addView(label("PROPORÇÃO AUTOMÁTICA", 9, muted, false))
        center.addView(canvasInfo, LinearLayout.LayoutParams(-1, dp(if (compactUi) 18 else 30)))
        workspace.addView(center, LinearLayout.LayoutParams(0, -1, 1f))
        workspace.addView(buildMixerPanel(), LinearLayout.LayoutParams(dp(if (compactUi) 104 else 218), -1))
        root.addView(workspace, LinearLayout.LayoutParams(-1, 0, 1f))

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(if (compactUi) 4 else 12), 0, 0)
        }
        captureButton = actionButton("▶   INICIAR CAPTURA", accent, white) { requestScreenCapture() }
        footer.addView(captureButton, LinearLayout.LayoutParams(dp(if (compactUi) 112 else 194), dp(40)))
        recordButton = actionButton("●   GRAVAR", panel2, white) { toggleRecording() }
        recordButton.isEnabled = false
        footer.addView(recordButton, LinearLayout.LayoutParams(dp(if (compactUi) 82 else 154), dp(40)).apply { leftMargin = dp(5) })
        streamButton = actionButton("↗   TRANSMITIR", accentDark, white) { showStreamDialog() }
        footer.addView(streamButton, LinearLayout.LayoutParams(dp(if (compactUi) 96 else 154), dp(40)).apply { leftMargin = dp(5) })
        footer.addView(label("RTMP  •  H.264", 9, muted, true).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.RIGHT
        }, LinearLayout.LayoutParams(0, dp(46), 1f))
        root.addView(footer, LinearLayout.LayoutParams(-1, dp(if (compactUi) 42 else 58)))
        setContentView(root)
    }

    private fun buildScenesPanel(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(7), dp(6), dp(7), dp(6))
            background = rounded(panel, 13, panel3)
        }
        val sceneHeader = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        sceneHeader.addView(label("CENAS", 9, white, true), LinearLayout.LayoutParams(0, dp(30), 1f))
        sceneHeader.addView(actionButton("+", accentDark, white) { showNewSceneDialog() }, LinearLayout.LayoutParams(dp(34), dp(30)))
        box.addView(sceneHeader)
        sceneList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        addSceneRow("Cena principal", 0)
        val sceneScroll = ScrollView(this).apply { overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS; addView(sceneList) }
        box.addView(sceneScroll, LinearLayout.LayoutParams(-1, 0, 1.1f))
        val sourcesHeader = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        sourcesHeader.addView(label("FONTES", 9, white, true), LinearLayout.LayoutParams(0, dp(30), 1f))
        sourcesHeader.addView(actionButton("+", accentDark, white) { showAddSourceDialog() }, LinearLayout.LayoutParams(dp(30), dp(27)))
        box.addView(sourcesHeader)
        sourceList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val sourceScroll = ScrollView(this).apply { overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS; addView(sourceList) }
        box.addView(sourceScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        box.addView(actionButton("+   ADICIONAR FONTE", panel2, white) { showAddSourceDialog() },
            LinearLayout.LayoutParams(-1, dp(30)).apply { topMargin = dp(4) })
        refreshSourceRows()
        return box
    }

    private fun addSceneRow(name: String, index: Int) {
        val row = label("", 11, white, true).apply {
            setPadding(dp(10), dp(8), dp(6), dp(8))
            setOnClickListener { selectScene(index) }
            setOnLongClickListener {
                if (sceneNames.size > 1) {
                    val confirm = label("Deseja remover “" + sceneNames[index] + "” e suas fontes?", 13, white, false)
                    showStudioDialog("Remover cena", "Esta ação não pode ser desfeita.", confirm, "REMOVER") { removeSceneAt(index) }
                } else Toast.makeText(this@CaptureActivity, "Mantenha pelo menos uma cena.", Toast.LENGTH_SHORT).show()
                true
            }
        }
        sceneRows.add(row)
        sceneList.addView(row, LinearLayout.LayoutParams(-1, dp(42)).apply { bottomMargin = dp(4) })
        updateSceneRows()
    }

    private fun selectScene(index: Int) {
        if (index !in sceneNames.indices) return
        selectedScene = index
        runCatching { NativeBridge.nativeSetActiveScene(sceneNativeIds[index]) }
        saveSceneState()
        updateSceneRows()
        refreshSourceRows()
    }

    private fun updateSceneRows() {
        sceneRows.forEachIndexed { index, row ->
            row.text = (if (index == selectedScene) "▰   " else "—   ") + sceneNames[index]
            row.setTextColor(if (index == selectedScene) white else muted)
            row.background = rounded(if (index == selectedScene) accentDark else Color.TRANSPARENT, 9)
        }
    }

    private fun rebuildSceneRows() {
        selectedScene = selectedScene.coerceAtMost(sceneNames.lastIndex)
        sceneRows.clear()
        sceneList.removeAllViews()
        sceneNames.forEachIndexed { index, name -> addSceneRow(name, index) }
        refreshSourceRows()
    }

    private fun removeSceneAt(index: Int) {
        if (sceneNames.size <= 1 || index !in sceneNames.indices) return
        val nativeId = sceneNativeIds[index]
        if (!runCatching { NativeBridge.nativeRemoveScene(nativeId) }.getOrDefault(false)) {
            Toast.makeText(this, "Não foi possível remover a cena no motor Rust.", Toast.LENGTH_LONG).show()
            return
        }
        sceneNames.removeAt(index)
        sceneNativeIds.removeAt(index)
        val shifted = mutableMapOf<Int, MutableList<SceneSource>>()
        sceneSources.forEach { (oldIndex, sources) ->
            if (oldIndex != index) shifted[if (oldIndex > index) oldIndex - 1 else oldIndex] = sources
        }
        sceneSources.clear()
        sceneSources.putAll(shifted)
        selectedScene = when {
            selectedScene > index -> selectedScene - 1
            selectedScene == index -> index.coerceAtMost(sceneNames.lastIndex)
            else -> selectedScene
        }
        NativeBridge.nativeSetActiveScene(sceneNativeIds[selectedScene])
        saveSceneState()
        rebuildSceneRows()
    }

    private fun showNewSceneDialog() {
        val field = studioInput("Nome da cena").apply { setSingleLine(true) }
        showStudioDialog("Nova cena", "Crie um espaço separado para organizar suas fontes.", field, "CRIAR") {
            val cleanName = field.text.toString().trim().ifBlank { "Cena " + (sceneNames.size + 1) }.take(32)
            val nativeId = runCatching { NativeBridge.nativeCreateScene(cleanName) }.getOrDefault(0L)
            if (nativeId <= 0L) {
                Toast.makeText(this, "O motor Rust não conseguiu criar a cena.", Toast.LENGTH_LONG).show()
                return@showStudioDialog
            }
            sceneNames.add(cleanName)
            sceneNativeIds.add(nativeId)
            selectedScene = sceneNames.lastIndex
            NativeBridge.nativeSetActiveScene(nativeId)
            saveSceneState()
            rebuildSceneRows()
        }
    }

    private fun showAddSourceDialog() {
        val choices = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val entries = listOf(
            Triple("▣", "Captura de tela", "Exibir a tela do dispositivo"),
            Triple("T", "Texto", "Adicionar texto personalizado"),
            Triple("▧", "Imagem", "Escolher uma imagem do aparelho"),
            Triple("◎", "Página da web", "Adicionar uma URL HTTPS")
        )
        entries.forEachIndexed { index, entry ->
            choices.addView(studioChoice(entry.first, entry.second, entry.third) {
                when (index) {
                    0 -> { addSceneSource(SceneSource("Captura de tela", "screen", "device", 0L)); if (!captureActive) requestScreenCapture() }
                    1 -> showTextSourceDialog()
                    2 -> pickImageSource()
                    3 -> showWebSourceDialog()
                }
            }, LinearLayout.LayoutParams(-1, dp(58)).apply { bottomMargin = dp(6) })
        }
        showStudioDialog("Adicionar fonte", "Escolha o conteúdo que deseja inserir nesta cena.", choices, null, null)
    }

    private fun addSceneSource(source: SceneSource) {
        val nativeKind = when (source.type) { "image" -> "image"; "web" -> "browser"; "text" -> "text"; "camera" -> "camera"; "audio" -> "audio_input"; else -> "screen" }
        val nativeId = runCatching { NativeBridge.nativeAddSource(sceneNativeIds[selectedScene], source.name, nativeKind) }.getOrDefault(0L)
        if (nativeId <= 0L) { Toast.makeText(this, "O motor Rust rejeitou esta fonte.", Toast.LENGTH_LONG).show(); return }
        val stored = source.copy(nativeId = nativeId)
        sceneSources.getOrPut(selectedScene) { mutableListOf() }.add(stored)
        installSourceVisual(stored)
        saveSceneState()
        refreshSourceRows()
        Toast.makeText(this, "Fonte adicionada à cena " + sceneNames[selectedScene], Toast.LENGTH_SHORT).show()
    }

    private fun installSourceVisual(source: SceneSource) {
        if (!source.enabled) return
        if (source.x >= 0f && source.y >= 0f) NativeBridge.nativeSetSourceTransform(source.nativeId, source.x, source.y, source.width, source.height)
        when (source.type) {
            "text" -> {
                val bitmap = createTextBitmap(source.value, source.width, source.height, source.fontUri)
                uploadBitmap(source.nativeId, bitmap)
                bitmap.recycle()
            }
            "image" -> {
                try {
                    val decoded = contentResolver.openInputStream(android.net.Uri.parse(source.value))?.use {
                        BitmapFactory.decodeStream(it)
                    } ?: return
                    val bitmap = Bitmap.createScaledBitmap(decoded, source.width.coerceIn(64, 3840), source.height.coerceIn(64, 2160), true)
                    uploadBitmap(source.nativeId, bitmap)
                    if (bitmap !== decoded) bitmap.recycle()
                    decoded.recycle()
                } catch (error: Exception) {
                    Toast.makeText(this, "Não foi possível carregar a imagem.", Toast.LENGTH_LONG).show()
                }
            }
            "web" -> loadWebSource(source)
        }
    }

    private fun createTextBitmap(value: String, width: Int = 1280, height: Int = 360, fontUri: String = ""): Bitmap {
        val safeWidth = width.coerceIn(64, 3840)
        val safeHeight = height.coerceIn(64, 2160)
        val bitmap = Bitmap.createBitmap(safeWidth, safeHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = (safeHeight * 0.19f).coerceIn(16f, 112f)
            if (fontUri.isNotBlank()) {
                runCatching {
                    val fontFile = File(cacheDir, "obs-font-${fontUri.hashCode()}.font")
                    if (!fontFile.exists()) contentResolver.openInputStream(Uri.parse(fontUri))?.use { input -> fontFile.outputStream().use(input::copyTo) }
                    if (fontFile.exists()) typeface = Typeface.createFromFile(fontFile)
                }
            }
            setShadowLayer(5f, 2f, 3f, Color.BLACK)
        }
        val maxWidth = (safeWidth - 48f).coerceAtLeast(32f)
        val lines = mutableListOf<String>()
        value.lines().forEach { paragraph ->
            var line = ""
            paragraph.split(Regex("\\s+")).forEach { word ->
                val candidate = if (line.isEmpty()) word else "$line $word"
                if (paint.measureText(candidate) > maxWidth && line.isNotEmpty()) {
                    lines.add(line)
                    line = word
                } else line = candidate
            }
            if (line.isNotEmpty()) lines.add(line)
        }
        val lineHeight = paint.textSize * 1.18f
        lines.take((safeHeight / lineHeight).toInt().coerceAtLeast(1)).forEachIndexed { index, line -> canvas.drawText(line, 24f, paint.textSize + 12f + index * lineHeight, paint) }
        return bitmap
    }

    private fun loadWebSource(source: SceneSource) {
        if (android.net.Uri.parse(source.value).scheme != "https") {
            Toast.makeText(this, "Use uma URL HTTPS para a fonte web.", Toast.LENGTH_LONG).show()
            return
        }
        val targetWidth = source.width.coerceIn(64, 1920)
        val targetHeight = source.height.coerceIn(64, 1080)
        val web = WebView(this).apply {
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            setBackgroundColor(Color.TRANSPARENT)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadsImagesAutomatically = true
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    view.postDelayed({
                        if (isFinishing || isDestroyed) return@postDelayed
                        val bitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                        view.measure(
                            View.MeasureSpec.makeMeasureSpec(targetWidth, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(targetHeight, View.MeasureSpec.EXACTLY)
                        )
                        view.layout(0, 0, targetWidth, targetHeight)
                        view.draw(Canvas(bitmap))
                        uploadBitmap(source.nativeId, bitmap)
                        bitmap.recycle()
                    }, 1200)
                }

                override fun onReceivedError(
                    view: WebView,
                    request: android.webkit.WebResourceRequest,
                    error: android.webkit.WebResourceError
                ) {
                    if (request.isForMainFrame) {
                        Toast.makeText(this@CaptureActivity, "Falha ao carregar a página: ${error.description}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        // WebView precisa estar anexado à janela para renderizar corretamente.
        // O host fica fora da área visível da interface; somente o bitmap vai para a cena.
        sourceRenderHost.addView(web, FrameLayout.LayoutParams(targetWidth, targetHeight))
        webSourceViews[source.nativeId] = web
        web.loadUrl(source.value)
    }

    private fun uploadBitmap(sourceId: Long, bitmap: Bitmap) {
        if (bitmap.isRecycled || sourceId <= 0L) return
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val rgba = ByteArray(width * height * 4)
        var offset = 0
        pixels.forEach { pixel ->
            rgba[offset++] = (pixel shr 16).toByte()
            rgba[offset++] = (pixel shr 8).toByte()
            rgba[offset++] = pixel.toByte()
            rgba[offset++] = (pixel ushr 24).toByte()
        }
        if (!NativeBridge.nativeSetSourceVisual(sourceId, rgba, width, height)) {
            Toast.makeText(this, "O motor Rust não aceitou o conteúdo da fonte.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshSourceRows() {
        if (!::sourceList.isInitialized) return
        sourceList.removeAllViews()
        val items = sceneSources[selectedScene].orEmpty()
        if (items.isEmpty()) {
            selectedSourceId = 0L
            sourceList.addView(label("Nenhuma fonte nesta cena", 9, muted, false).apply {
                setPadding(dp(4), dp(8), dp(4), dp(8))
            })
            return
        }
        if (items.none { it.nativeId == selectedSourceId }) selectedSourceId = items.last().nativeId
        items.forEachIndexed { index, item ->
            val selected = item.nativeId == selectedSourceId
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(5), dp(3), dp(3), dp(3))
                background = rounded(if (selected) accentDark else panel2, 8)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    selectedSourceId = item.nativeId
                    refreshSourceRows()
                    editSourceTransform(item)
                }
                setOnLongClickListener {
                    selectedSourceId = item.nativeId
                    refreshSourceRows()
                    editSourceTransform(item)
                    true
                }
            }
            val icon = when (item.type) { "text" -> "T"; "image" -> "▧"; "web" -> "◎"; else -> "▣" }
            row.addView(label(icon + "  " + item.name, 9, if (item.enabled) white else muted, true),
                LinearLayout.LayoutParams(0, dp(30), 1f))
            row.addView(actionButton(if (item.enabled) "VIS" else "OFF", panel3,
                if (item.enabled) green else muted) {
                val updated = !item.enabled
                if (NativeBridge.nativeSetSourceEnabled(item.nativeId, updated)) {
                    item.enabled = updated
                    saveSceneState()
                    refreshSourceRows()
                } else Toast.makeText(this, "Não foi possível alterar a visibilidade.", Toast.LENGTH_SHORT).show()
            }, LinearLayout.LayoutParams(dp(38), dp(27)))
            row.addView(actionButton("DEL", panel3, muted) {
                val current = sceneSources[selectedScene]?.getOrNull(index) ?: return@actionButton
                if (NativeBridge.nativeRemoveSource(sceneNativeIds[selectedScene], current.nativeId)) {
                    sceneSources[selectedScene]?.removeAt(index)
                    if (selectedSourceId == current.nativeId) selectedSourceId = 0L
                    saveSceneState()
                    refreshSourceRows()
                } else Toast.makeText(this, "Não foi possível remover a fonte.", Toast.LENGTH_SHORT).show()
            }, LinearLayout.LayoutParams(dp(38), dp(27)).apply { leftMargin = dp(3) })
            sourceList.addView(row, LinearLayout.LayoutParams(-1, dp(38)).apply { bottomMargin = dp(4) })
        }
    }

    private fun editSourceTransform(source: SceneSource) {
        val widthInput = studioInput("Largura (64–1920 px)").apply { setSingleLine(true); inputType = android.text.InputType.TYPE_CLASS_NUMBER; setText(source.width.toString()) }
        val heightInput = studioInput("Altura (64–1080 px)").apply { setSingleLine(true); inputType = android.text.InputType.TYPE_CLASS_NUMBER; setText(source.height.toString()) }
        val xInput = studioInput("Posição horizontal X (0–100%)").apply { setSingleLine(true); inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL; setText(if (source.x < 0f) "4" else (source.x * 100f).toInt().toString()) }
        val yInput = studioInput("Posição vertical Y (0–100%)").apply { setSingleLine(true); inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL; setText(if (source.y < 0f) "4" else (source.y * 100f).toInt().toString()) }
        val fontStatus = label(if (source.fontUri.isBlank()) "Fonte: padrão" else "Fonte personalizada selecionada", 9, muted, false)
        val fontButton = actionButton("ESCOLHER FONTE .TTF / .OTF", panel2, white) {
            pendingFontSourceId = source.nativeId
            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("font/ttf", "font/otf", "application/x-font-ttf", "application/octet-stream"))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            }
            startActivityForResult(picker, 4204)
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label("Redimensione livremente a fonte. Largura e altura são independentes.", 10, muted, false), LinearLayout.LayoutParams(-1, dp(42)))
            addView(widthInput, LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(8) })
            addView(heightInput, LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(8) })
            addView(label("POSIÇÃO NA CENA", 8, white, true), LinearLayout.LayoutParams(-1, dp(22)))
            addView(xInput, LinearLayout.LayoutParams(-1, dp(40)).apply { bottomMargin = dp(6) })
            addView(yInput, LinearLayout.LayoutParams(-1, dp(40)).apply { bottomMargin = dp(8) })
            if (source.type == "text") {
                addView(fontStatus, LinearLayout.LayoutParams(-1, dp(24)))
                addView(fontButton, LinearLayout.LayoutParams(-1, dp(38)).apply { bottomMargin = dp(8) })
            }
        }
        showStudioDialog("Transformar fonte", "Toque e segure uma fonte para abrir estas opções.", form, "APLICAR") {
            val width = widthInput.text.toString().toIntOrNull()
            val height = heightInput.text.toString().toIntOrNull()
            val x = xInput.text.toString().toFloatOrNull()
            val y = yInput.text.toString().toFloatOrNull()
            if (width == null || height == null || x == null || y == null || width !in 64..1920 || height !in 64..1080 || x !in 0f..100f || y !in 0f..100f) {
                Toast.makeText(this, "Informe dimensões válidas.", Toast.LENGTH_LONG).show()
                return@showStudioDialog
            }
            source.width = width
            source.height = height
            source.x = x / 100f
            source.y = y / 100f
            NativeBridge.nativeSetSourceTransform(source.nativeId, source.x, source.y, source.width, source.height)
            saveSceneState()
            installSourceVisual(source)
            Toast.makeText(this, "Dimensões da fonte atualizadas.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showTextSourceDialog() {
        val name = studioInput("Nome da fonte").apply { setSingleLine(true); setText("Texto") }
        val content = studioInput("Digite o texto que aparecerá na cena", multiline = true)
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(name, LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(10) })
            addView(content, LinearLayout.LayoutParams(-1, dp(104)))
        }
        showStudioDialog("Fonte de texto", "Configure o nome e o conteúdo da fonte.", form, "ADICIONAR") {
            if (content.text.isNotBlank()) {
                addSceneSource(SceneSource(name.text.toString().ifBlank { "Texto" }, "text", content.text.toString(), 0L, width = 1280, height = 360))
            } else Toast.makeText(this, "Digite o texto da fonte.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showWebSourceDialog() {
        val url = studioInput("https://exemplo.com").apply { setSingleLine(true) }
        showStudioDialog("Fonte de página da web", "Informe um endereço seguro começando com HTTPS.", url, "ADICIONAR") {
            val value = url.text.toString().trim()
            if (value.startsWith("https://")) addSceneSource(SceneSource("Página da web", "web", value, 0L, width = 960, height = 540))
            else Toast.makeText(this, "Use um endereço HTTPS.", Toast.LENGTH_LONG).show()
        }
    }

    private fun pickImageSource() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "image/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, 4201)
    }

    private fun buildMixerPanel(): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(6), dp(6), dp(6), dp(6)); background = rounded(panel, 13, panel3) }
        box.addView(label("MIXER DE ÁUDIO", 11, white, true), LinearLayout.LayoutParams(-1, dp(28)))
        box.addView(label("Áudio do dispositivo", 10, white, true))
        mixerDeviceState = label("—   Aguardando captura", 9, muted, false)
        box.addView(mixerDeviceState, LinearLayout.LayoutParams(-1, dp(22)))
        addMixerChannel(box, "ÁUDIO DO DISPOSITIVO", "internal")
        mixerDeviceState = label("—   Aguardando transmissão", 8, muted, false)
        box.addView(mixerDeviceState, LinearLayout.LayoutParams(-1, dp(19)))
        addMixerChannel(box, "MICROFONE", "mic")
        mixerMicState = label("—   Aguardando transmissão", 8, muted, false)
        box.addView(mixerMicState, LinearLayout.LayoutParams(-1, dp(19)))
        box.addView(space(1, dp(1)).apply { setBackgroundColor(panel3) }, LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(7); bottomMargin = dp(7) })
        box.addView(label("CONFIGURAÇÕES DE SAÍDA", 11, white, true), LinearLayout.LayoutParams(-1, dp(28)))
        addSettingButton(box, "Resolução", "resolution", arrayOf("Automática", "1280 × 720", "1920 × 1080"))
        addSettingButton(box, "FPS", "fps", arrayOf("24", "30", "48", "60"))
        addSettingButton(box, "Taxa de bits", "bitrate", arrayOf("1500 kb/s", "2500 kb/s", "4000 kb/s", "6000 kb/s", "8000 kb/s"))
        addSettingButton(box, "Qualidade", "quality", arrayOf("Econômica", "Equilibrada", "Alta"))
        box.addView(label("Renderizador  •  OpenGL ES 3.0", 9, muted, false), LinearLayout.LayoutParams(-1, dp(24)))
        box.addView(space(1, 0), LinearLayout.LayoutParams(1, 0, 1f))
        box.addView(label("Aplicado na próxima transmissão.", 9, muted, false))
        return ScrollView(this).apply { isFillViewport = true; overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS; addView(box) }
    }

    private fun addMixerChannel(parent: LinearLayout, title: String, channel: String) {
        val prefs = getSharedPreferences("obs_audio_mixer", MODE_PRIVATE)
        val volumeKey = if (channel == "internal") "internal_volume" else "mic_volume"
        val mutedKey = if (channel == "internal") "internal_muted" else "mic_muted"
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(label(title, 8, white, true), LinearLayout.LayoutParams(0, dp(22), 1f))
        val percent = label(prefs.getInt(volumeKey, 100).toString() + "%", 8, muted, true)
        header.addView(percent)
        parent.addView(header)
        val slider = SeekBar(this).apply {
            max = 200
            progress = prefs.getInt(volumeKey, 100).coerceIn(0, 200)
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(white)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean) {
                    percent.text = "$value%"
                    if (fromUser) {
                        prefs.edit().putInt(volumeKey, value).apply()
                        sendMixerSettings()
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        parent.addView(slider, LinearLayout.LayoutParams(-1, dp(30)))
        lateinit var mute: Button
        mute = actionButton(
            if (prefs.getBoolean(mutedKey, false)) "ATIVAR" else "MUTAR",
            panel2, white
        ) {
            val next = !prefs.getBoolean(mutedKey, false)
            prefs.edit().putBoolean(mutedKey, next).apply()
            mute.text = if (next) "ATIVAR" else "MUTAR"
            sendMixerSettings()
        }
        mute.textSize = 8f
        parent.addView(mute, LinearLayout.LayoutParams(-1, dp(25)).apply { bottomMargin = dp(5) })
    }

    private fun sendMixerSettings() {
        if (!::streamButton.isInitialized || !streamButton.text.toString().contains("PARAR")) return
        val prefs = getSharedPreferences("obs_audio_mixer", MODE_PRIVATE)
        val update = Intent(this, RtmpStreamingService::class.java).apply {
            action = RtmpStreamingService.ACTION_MIXER_UPDATE
            putExtra(RtmpStreamingService.EXTRA_INTERNAL_VOLUME, prefs.getInt("internal_volume", 100) / 100f)
            putExtra(RtmpStreamingService.EXTRA_MIC_VOLUME, prefs.getInt("mic_volume", 100) / 100f)
            putExtra(RtmpStreamingService.EXTRA_INTERNAL_MUTED, prefs.getBoolean("internal_muted", false))
            putExtra(RtmpStreamingService.EXTRA_MIC_MUTED, prefs.getBoolean("mic_muted", false))
        }
        startService(update)
    }

    private fun addSettingButton(parent: LinearLayout, title: String, key: String, options: Array<String>) {
        val defaults = mapOf("resolution" to "Automática", "fps" to "30", "bitrate" to "2500 kb/s", "quality" to "Equilibrada")
        val current = settingsPrefs.getString(key, defaults[key]).orEmpty()
        lateinit var button: Button
        button = actionButton(title + "  •  " + current + "  ▾", panel2, white) {
            val selected = settingsPrefs.getString(key, defaults[key]).orEmpty()
            val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            lateinit var dialog: Dialog
            options.forEach { option ->
                val isSelected = option == selected
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), 0, dp(12), 0)
                    background = rounded(if (isSelected) accentDark else panel2, 10, if (isSelected) accent else panel3)
                    setOnClickListener {
                        settingsPrefs.edit().putString(key, option).apply()
                        if (key == "quality") {
                            val linkedBitrate = when (option) {
                                "Econômica" -> "1500 kb/s"
                                "Alta" -> "8000 kb/s"
                                else -> "4000 kb/s"
                            }
                            settingsPrefs.edit().putString("bitrate", linkedBitrate).apply()
                        }
                        applyOutputSettings()
                        button.text = title + "  •  " + option + "  ▾"
                        refreshSettingLabels(parent)
                        dialog.dismiss()
                    }
                }
                row.addView(label(option, 13, if (isSelected) white else muted, isSelected), LinearLayout.LayoutParams(0, dp(44), 1f))
                row.addView(label(if (isSelected) "✓" else "○", 15, if (isSelected) accent else muted, true))
                list.addView(row, LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(6) })
            }
            dialog = showStudioDialog(title, "Selecione uma opção. A escolha será aplicada à próxima transmissão.", list, null, null)
        }
        button.textSize = 8f
        button.tag = key
        parent.addView(button, LinearLayout.LayoutParams(-1, dp(27)).apply { bottomMargin = dp(3) })
    }

    private fun refreshSettingLabels(parent: LinearLayout) {
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child is Button) {
                val key = child.tag as? String ?: continue
                val title = when (key) {
                    "resolution" -> "Resolução"
                    "fps" -> "FPS"
                    "bitrate" -> "Taxa de bits"
                    "quality" -> "Qualidade"
                    else -> continue
                }
                val fallback = when (key) {
                    "resolution" -> "Automática"
                    "fps" -> "30"
                    "bitrate" -> "2500 kb/s"
                    else -> "Equilibrada"
                }
                child.text = title + "  •  " + settingsPrefs.getString(key, fallback) + "  ▾"
            }
        }
    }

    private fun applyOutputSettings() {
        val resolution = settingsPrefs.getString("resolution", "Automática")
        val fps = settingsPrefs.getString("fps", "30")?.toIntOrNull() ?: 30
        val bitrateText = settingsPrefs.getString("bitrate", "2500 kb/s")
        val bitrate = when (bitrateText) {
            "1500 kb/s" -> 1_500_000
            "4000 kb/s" -> 4_000_000
            "6000 kb/s" -> 6_000_000
            "8000 kb/s" -> 8_000_000
            else -> 2_500_000
        }
        val width = if (resolution == "1280 × 720") 1280 else if (resolution == "1920 × 1080") 1920 else 0
        val height = if (resolution == "1280 × 720") 720 else if (resolution == "1920 × 1080") 1080 else 0
        if (!NativeBridge.nativeSetOutputConfig(width, height, fps, bitrate)) {
            Toast.makeText(this, "Configuração rejeitada pelo motor Rust.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestScreenCapture() {
        if (captureActive) {
            stopService(Intent(this, ScreenCaptureService::class.java))
            captureActive = false
            recordingActive = false
            recordingPending = false
            recordButton.isEnabled = false
            recordButton.text = "●   GRAVAR"
            previewPlaceholder.visibility = View.VISIBLE
            captureButton.text = "▶   INICIAR CAPTURA"
            status.text = "  CAPTURA PARADA"
            return
        }
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), requestCapture)
    }

    @Deprecated("MediaProjection consent result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == requestStream) {
            val url = pendingStreamUrl
            pendingStreamUrl = null
            if (resultCode == RESULT_OK && data != null && !url.isNullOrBlank()) {
                val service = Intent(this, RtmpStreamingService::class.java).apply {
                    action = RtmpStreamingService.ACTION_START
                    putExtra(RtmpStreamingService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(RtmpStreamingService.EXTRA_RESULT_DATA, data)
                    putExtra(RtmpStreamingService.EXTRA_URL, url)
                    putExtra(RtmpStreamingService.EXTRA_STREAM_TITLE, pendingStreamTitle)
                    putExtra(RtmpStreamingService.EXTRA_STREAM_DESCRIPTION, pendingStreamDescription)
                    putExtra(RtmpStreamingService.EXTRA_STREAM_THUMBNAIL, selectedStreamThumbnail ?: "android.resource://$packageName/" + R.drawable.obs_logo)
                    val prefs = getSharedPreferences("obs_encoder_settings", MODE_PRIVATE)
                    putExtra(RtmpStreamingService.EXTRA_FPS, prefs.getString("fps", "30")?.toIntOrNull() ?: 30)
                    putExtra(RtmpStreamingService.EXTRA_BITRATE, when (prefs.getString("bitrate", "2500 kb/s")) {
                        "1500 kb/s" -> 1_500_000; "4000 kb/s" -> 4_000_000; "6000 kb/s" -> 6_000_000; "8000 kb/s" -> 8_000_000; else -> 2_500_000
                    })
                    val resolution = prefs.getString("resolution", "Automática")
                    putExtra(RtmpStreamingService.EXTRA_WIDTH, if (resolution == "1280 × 720") 1280 else if (resolution == "1920 × 1080") 1920 else 0)
                    putExtra(RtmpStreamingService.EXTRA_HEIGHT, if (resolution == "1280 × 720") 720 else if (resolution == "1920 × 1080") 1080 else 0)
                }
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(service) else startService(service)
                streamButton.text = "■  PARAR LIVE"
                status.text = "  CONECTANDO AO RTMP"
            } else {
                Toast.makeText(this, "Permissão de captura não concedida.", Toast.LENGTH_LONG).show()
            }
            return
        }
        if (requestCode == 4203) {
            if (resultCode == RESULT_OK && data?.data != null) {
                selectedStreamThumbnail = data.data.toString()
                try { contentResolver.takePersistableUriPermission(data.data!!, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                Toast.makeText(this, "Thumbnail selecionada.", Toast.LENGTH_SHORT).show()
            }
            return
        }
        if (requestCode == 4204) {
            if (resultCode == RESULT_OK && data?.data != null) {
                val uri = data.data!!
                try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                val source = sceneSources.values.flatten().firstOrNull { it.nativeId == pendingFontSourceId && it.type == "text" }
                if (source != null) {
                    source.fontUri = uri.toString()
                    saveSceneState()
                    installSourceVisual(source)
                    Toast.makeText(this, "Fonte personalizada aplicada ao texto.", Toast.LENGTH_SHORT).show()
                } else Toast.makeText(this, "Não foi possível localizar a fonte de texto.", Toast.LENGTH_LONG).show()
            }
            pendingFontSourceId = 0L
            return
        }
        if (requestCode == 4201) {
            if (resultCode == RESULT_OK && data?.data != null) {
                val uri = data.data!!
                try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                addSceneSource(SceneSource("Imagem", "image", uri.toString(), 0L))
            }
            return
        }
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
            captureButton.text = "■   PARAR CAPTURA"
            status.text = "  CAPTURA ATIVA  •  RUST"
        } else {
            status.text = "  PERMISSÃO NÃO CONCEDIDA"
        }
    }

    private fun requestStreamProjection() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), requestStream)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == requestAudioPermission) {
            if (grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) requestStreamProjection()
            else Toast.makeText(this, "A permissão de áudio é necessária para capturar o som do dispositivo.", Toast.LENGTH_LONG).show()
        }
    }

    private fun showStreamDialog() {
        if (streamButton.text.toString().contains("PARAR")) {
            startService(Intent(this, RtmpStreamingService::class.java).setAction(RtmpStreamingService.ACTION_STOP))
            streamButton.text = "↗  TRANSMITIR"
            return
        }
        val server = studioInput("Servidor RTMP/RTMPS").apply {
            setSingleLine(true)
            setText("rtmps://a.rtmps.youtube.com/live2/")
        }
        val key = studioInput("Chave de transmissão do YouTube").apply { setSingleLine(true) }
        val titleInput = studioInput("Título da transmissão").apply {
            setSingleLine(true)
            setText(settingsPrefs.getString("stream_title", "Countdown até o Natal"))
        }
        val descriptionInput = studioInput("Descrição da transmissão").apply {
            minLines = 2
            maxLines = 3
            setText(settingsPrefs.getString("stream_description", "Acompanhe a contagem regressiva para o Natal ao vivo!"))
        }
        val thumbnailLabel = label(
            if (selectedStreamThumbnail == null) "Thumbnail: banner padrão do OBS Android" else "Thumbnail personalizada selecionada",
            10, muted, false
        )
        val chooseThumbnail = actionButton("ESCOLHER THUMBNAIL", panel2, white) {
            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            }
            startActivityForResult(picker, 4203)
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(titleInput, LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(8) })
            addView(descriptionInput, LinearLayout.LayoutParams(-1, dp(76)).apply { bottomMargin = dp(8) })
            addView(thumbnailLabel, LinearLayout.LayoutParams(-1, dp(26)))
            addView(chooseThumbnail, LinearLayout.LayoutParams(-1, dp(38)).apply { bottomMargin = dp(10) })
            addView(server, LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(8) })
            addView(key, LinearLayout.LayoutParams(-1, dp(44)))
        }
        showStudioDialog("Preparar transmissão", "Informe os dados e a chave RTMP do YouTube. Sem thumbnail personalizada, será usado o banner padrão do aplicativo.", form, "CONTINUAR") {
            val title = titleInput.text.toString().trim()
            val description = descriptionInput.text.toString().trim()
            val base = server.text.toString().trim().trimEnd('/')
            val streamKey = key.text.toString().trim()
            if (title.isBlank() || description.isBlank()) {
                Toast.makeText(this, "Preencha o título e a descrição.", Toast.LENGTH_LONG).show()
                return@showStudioDialog
            }
            if (!base.startsWith("rtmp", true) || streamKey.isBlank() || streamKey.contains("/")) {
                Toast.makeText(this, "Informe um servidor RTMP válido e uma chave.", Toast.LENGTH_LONG).show()
                return@showStudioDialog
            }
            val accountPrefs = getSharedPreferences("obs_google_accounts", MODE_PRIVATE)
            val youtubeEmail = accountPrefs.getString("youtube_email", null)
            if (youtubeEmail.isNullOrBlank() || !accountPrefs.getBoolean("youtube_consent_granted", false)) {
                Toast.makeText(this, "Conecte o YouTube na seção CONTAS antes de transmitir.", Toast.LENGTH_LONG).show()
                startActivity(Intent(this, AccountsActivity::class.java))
                return@showStudioDialog
            }
            val progress = ProgressDialog.show(this, "Atualizando YouTube", "Enviando título, descrição e miniatura...", true, false)
            Thread {
                try {
                    val thumbnailBytes = loadStreamThumbnail()
                    val result = YouTubeMetadataClient.updateMetadata(this, title, description, thumbnailBytes, streamKey)
                    runOnUiThread {
                        progress.dismiss()
                        if (!result.optBoolean("ok", false) || !result.optBoolean("thumbnail_uploaded", false)) {
                            Toast.makeText(this, "O YouTube não confirmou a atualização dos dados.", Toast.LENGTH_LONG).show()
                            return@runOnUiThread
                        }
                        Toast.makeText(this, "Título, descrição e miniatura atualizados no YouTube.", Toast.LENGTH_LONG).show()
                        continueStreamSetup(title, description, base, streamKey)
                    }
                } catch (error: Exception) {
                    runOnUiThread {
                        progress.dismiss()
                        Toast.makeText(this, error.message ?: "Falha ao enviar os dados ao YouTube.", Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }
    }

    private fun loadStreamThumbnail(): ByteArray {
        val customImage = !selectedStreamThumbnail.isNullOrBlank()
        val source = if (customImage) {
            contentResolver.openInputStream(Uri.parse(selectedStreamThumbnail!!))?.use { BitmapFactory.decodeStream(it) }
                ?: throw IllegalStateException("Não foi possível abrir a miniatura selecionada.")
        } else {
            BitmapFactory.decodeResource(resources, R.drawable.obs_logo)
                ?: throw IllegalStateException("Não foi possível carregar a logo padrão.")
        }
        val banner = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(banner)
        canvas.drawColor(Color.rgb(9, 12, 18))
        val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (customImage) {
            val scale = minOf(1280f / source.width, 720f / source.height)
            val width = source.width * scale
            val height = source.height * scale
            val target = RectF((1280f - width) / 2f, (720f - height) / 2f,
                (1280f + width) / 2f, (720f + height) / 2f)
            canvas.drawBitmap(source, null, target, imagePaint)
        } else {
            canvas.drawBitmap(source, null, RectF(90f, 145f, 510f, 565f), imagePaint)
            val heading = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 66f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val subtitle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(91, 142, 255)
                textSize = 39f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val detail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(180, 190, 210)
                textSize = 28f
            }
            canvas.drawText("OBS ANDROID", 570f, 300f, heading)
            canvas.drawText("COUNTDOWN ATÉ O NATAL", 575f, 380f, subtitle)
            canvas.drawText("TRANSMISSÃO AO VIVO", 578f, 445f, detail)
        }
        source.recycle()
        for (quality in listOf(88, 78, 68, 58)) {
            val output = ByteArrayOutputStream()
            banner.compress(CompressFormat.JPEG, quality, output)
            if (output.size() <= 2_000_000) {
                banner.recycle()
                return output.toByteArray()
            }
        }
        banner.recycle()
        throw IllegalStateException("A miniatura ficou maior que 2 MB. Escolha uma imagem menor.")
    }

    private fun continueStreamSetup(title: String, description: String, base: String, streamKey: String) {
        pendingStreamTitle = title
        pendingStreamDescription = description
        settingsPrefs.edit().putString("stream_title", title).putString("stream_description", description).apply()
        pendingStreamUrl = "$base/$streamKey"
        if (captureActive) {
            stopService(Intent(this, ScreenCaptureService::class.java))
            captureActive = false
            recordingActive = false
            recordingPending = false
            recordButton.isEnabled = false
            recordButton.text = "●   GRAVAR"
            previewPlaceholder.visibility = View.VISIBLE
            captureButton.text = "▶   INICIAR CAPTURA"
        }
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), requestAudioPermission)
        } else requestStreamProjection()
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
        val filter = IntentFilter().apply {
            addAction(ScreenCaptureService.ACTION_RECORDING_STATE)
            addAction(RtmpStreamingService.ACTION_STATE)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(recordingReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else {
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

    private fun studioInput(hintText: String, multiline: Boolean = false): EditText =
        EditText(this).apply {
            hint = hintText
            textSize = 13f
            setTextColor(white)
            setHintTextColor(muted)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = rounded(panel2, 10, panel3)
            if (multiline) {
                minLines = 3
                gravity = Gravity.TOP or Gravity.START
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            } else {
                isSingleLine = true
                inputType = android.text.InputType.TYPE_CLASS_TEXT
            }
        }

    private fun studioChoice(symbol: String, title: String, description: String, action: () -> Unit): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(10), dp(6))
            background = rounded(panel2, 10, panel3)
            setOnClickListener { action() }
            addView(label(symbol, 19, accent, true), LinearLayout.LayoutParams(dp(34), -1))
            val texts = LinearLayout(this@CaptureActivity).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
            texts.addView(label(title, 12, white, true))
            texts.addView(label(description, 9, muted, false))
            addView(texts, LinearLayout.LayoutParams(0, -1, 1f))
            addView(label("›", 20, muted, false))
        }

    private fun showStudioDialog(
        title: String,
        subtitle: String,
        body: View,
        positiveLabel: String? = "OK",
        onPositive: (() -> Unit)? = null
    ): Dialog {
        val dialog = Dialog(this)
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(14))
            background = rounded(panel, 18, panel3)
        }
        shell.addView(label(title, 17, white, true), LinearLayout.LayoutParams(-1, dp(30)))
        if (subtitle.isNotBlank()) shell.addView(label(subtitle, 10, muted, false), LinearLayout.LayoutParams(-1, dp(38)))
        shell.addView(body, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        val footer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        footer.addView(actionButton("CANCELAR", panel2, muted) { dialog.dismiss() },
            LinearLayout.LayoutParams(0, dp(40), 1f).apply { rightMargin = dp(7) })
        if (positiveLabel != null && onPositive != null) {
            footer.addView(actionButton(positiveLabel, accentDark, white) {
                onPositive()
                dialog.dismiss()
            }, LinearLayout.LayoutParams(0, dp(40), 1f))
        } else if (positiveLabel != null) {
            footer.addView(actionButton(positiveLabel, accentDark, white) { dialog.dismiss() },
                LinearLayout.LayoutParams(0, dp(40), 1f))
        }
        shell.addView(footer, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(14) })
        dialog.setContentView(shell)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout((resources.displayMetrics.widthPixels - dp(36)).coerceAtMost(dp(460)),
            android.view.WindowManager.LayoutParams.WRAP_CONTENT)
        return dialog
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
            typeface = Typeface.DEFAULT_BOLD
            background = rounded(color, 10)
            stateListAnimator = null
            setOnClickListener { action() }
        }

    private fun rounded(color: Int, radius: Int, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    private fun space(width: Int, height: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(width, height)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
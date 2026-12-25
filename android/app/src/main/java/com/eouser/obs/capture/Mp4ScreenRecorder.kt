package com.eouser.obs.capture

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.nio.ByteBuffer

/**
 * H.264/AVC MP4 recorder fed by the RGBA frames already produced by MediaProjection.
 * Encoding runs on the capture worker; frames are dropped rather than blocking capture
 * when the codec has no input buffer available.
 */
internal class Mp4ScreenRecorder(private val context: Context) {
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var muxerStarted = false
    private var trackIndex = -1
    private var outputUri: Uri? = null
    private var outputDescriptor: android.os.ParcelFileDescriptor? = null
    private val info = MediaCodec.BufferInfo()
    private var baseTimestampNs = -1L
    private var lastPtsUs = -1L
    private var width = 0
    private var height = 0
    private var colorFormat = 0
    private var active = false

    val isRecording: Boolean get() = active
    val savedUri: Uri? get() = outputUri

    @Synchronized
    fun start(sourceWidth: Int, sourceHeight: Int, requestedWidth: Int = 0, requestedHeight: Int = 0, fps: Int = 30, videoBitrate: Int = 4_000_000) {
        check(!active) { "A gravação já está ativa." }
        require(sourceWidth >= 2 && sourceHeight >= 2) { "Resolução de captura inválida." }
        val maxWidth = if (requestedWidth > 0 && requestedHeight > 0) requestedWidth else 1920
        val maxHeight = if (requestedWidth > 0 && requestedHeight > 0) requestedHeight else 1080
        val scale = minOf(1.0, maxWidth.toDouble() / sourceWidth, maxHeight.toDouble() / sourceHeight)
        width = (sourceWidth * scale).toInt() and -2
        height = (sourceHeight * scale).toInt() and -2
        val outputFps = fps.coerceIn(15, 60)
        val outputBitrate = videoBitrate.coerceIn(500_000, 20_000_000)
        require(width >= 2 && height >= 2) { "Resolução inválida para gravação." }

        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "OBS_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Não foi possível criar o arquivo de vídeo.")
        outputUri = uri
        try {
            outputDescriptor = context.contentResolver.openFileDescriptor(uri, "rw")
                ?: error("Não foi possível abrir o arquivo de vídeo.")
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
            val encoderInfo = findEncoder(format, outputFps)
            colorFormat = chooseColorFormat(encoderInfo)
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat)
            format.setInteger(MediaFormat.KEY_BIT_RATE, outputBitrate)
            format.setInteger(MediaFormat.KEY_FRAME_RATE, outputFps)
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            format.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)

            val mediaCodec = MediaCodec.createByCodecName(encoderInfo.name)
            codec = mediaCodec
            mediaCodec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            mediaCodec.start()
            muxer = MediaMuxer(
                outputDescriptor!!.fileDescriptor,
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            )
            active = true
        } catch (t: Throwable) {
            cleanup(deleteOutput = true)
            throw t
        }
    }

    @Synchronized
    fun encode(rgba: ByteArray, sourceWidth: Int, sourceHeight: Int, timestampNs: Long) {
        val encoder = codec ?: return
        if (!active || sourceWidth < width || sourceHeight < height) return
        val inputIndex = encoder.dequeueInputBuffer(0)
        if (inputIndex < 0) {
            drain(encoder, false)
            return
        }
        val input = encoder.getInputBuffer(inputIndex) ?: return
        input.clear()
        val needed = width.toLong() * height * 3L / 2L
        if (needed > input.capacity() || rgba.size < sourceWidth.toLong() * sourceHeight * 4L) {
            encoder.queueInputBuffer(inputIndex, 0, 0, 0, 0)
            return
        }
        convertRgbaToYuv420(rgba, sourceWidth, sourceHeight, input)
        val pts = if (baseTimestampNs < 0) {
            baseTimestampNs = timestampNs
            0L
        } else {
            ((timestampNs - baseTimestampNs).coerceAtLeast(0L) / 1000L)
        }
        val monotonicPts = maxOf(pts, lastPtsUs + 1L)
        lastPtsUs = monotonicPts
        encoder.queueInputBuffer(inputIndex, 0, needed.toInt(), monotonicPts, 0)
        drain(encoder, false)
    }

    @Synchronized
    fun stop() {
        if (!active) return
        val encoder = codec
        if (encoder != null) {
            try {
                val inputIndex = encoder.dequeueInputBuffer(10_000)
                if (inputIndex >= 0) {
                    encoder.queueInputBuffer(inputIndex, 0, 0, lastPtsUs.coerceAtLeast(0L), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                }
                drain(encoder, true)
            } catch (_: Throwable) {
            }
        }
        cleanup(deleteOutput = false)
    }

    private fun findEncoder(format: MediaFormat, fps: Int): MediaCodecInfo {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        return list.codecInfos.firstOrNull { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } &&
                try { info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities
                    .areSizeAndRateSupported(width, height, fps.toDouble()) } catch (_: Throwable) { false }
        } ?: error("Este dispositivo não oferece encoder H.264 para essa resolução.")
    }

    private fun chooseColorFormat(info: MediaCodecInfo): Int {
        val formats = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).colorFormats
        return when {
            formats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) ->
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
            formats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) ->
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
            else -> error("O encoder H.264 não aceita entrada YUV420 compatível.")
        }
    }

    private fun convertRgbaToYuv420(rgba: ByteArray, sourceWidth: Int, sourceHeight: Int, output: ByteBuffer) {
        val ySize = width * height
        val quarter = ySize / 4
        val planar = colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
        var yIndex = 0
        var uIndex = ySize
        var vIndex = if (planar) ySize + quarter else ySize + 1
        for (y in 0 until height) {
            for (x in 0 until width) {
                val sourceX = (x.toLong() * sourceWidth / width).toInt().coerceAtMost(sourceWidth - 1)
                val sourceY = (y.toLong() * sourceHeight / height).toInt().coerceAtMost(sourceHeight - 1)
                val p = (sourceY * sourceWidth + sourceX) * 4
                val r = rgba[p].toInt() and 0xff
                val g = rgba[p + 1].toInt() and 0xff
                val b = rgba[p + 2].toInt() and 0xff
                val yy = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255)
                output.put(yIndex++, yy.toByte())
                if ((x and 1) == 0 && (y and 1) == 0) {
                    val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    output.put(uIndex, u.toByte())
                    output.put(vIndex, v.toByte())
                    if (planar) {
                        uIndex++
                        vIndex++
                    } else {
                        uIndex += 2
                        vIndex += 2
                    }
                }
            }
        }
        if (!planar) {
            // Semi-planar layout is Y followed by interleaved U,V; the indexed writes above
            // already populated that layout.
        }
    }

    private fun drain(encoder: MediaCodec, endOfStream: Boolean) {
        var idle = 0
        while (true) {
            val index = encoder.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream || ++idle > 300) return
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    check(!muxerStarted) { "Formato do encoder mudou mais de uma vez." }
                    trackIndex = muxer!!.addTrack(encoder.outputFormat)
                    muxer!!.start()
                    muxerStarted = true
                }
                index >= 0 -> {
                    val encoded = encoder.getOutputBuffer(index)
                    if (encoded != null && info.size > 0 && muxerStarted &&
                        (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        encoded.position(info.offset)
                        encoded.limit(info.offset + info.size)
                        muxer!!.writeSampleData(trackIndex, encoded, info)
                    }
                    val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    encoder.releaseOutputBuffer(index, false)
                    if (eos) return
                }
            }
        }
    }

    private fun cleanup(deleteOutput: Boolean) {
        active = false
        val completed = muxerStarted && !deleteOutput
        try { codec?.stop() } catch (_: Throwable) {}
        try { codec?.release() } catch (_: Throwable) {}
        codec = null
        try { if (muxerStarted) muxer?.stop() } catch (_: Throwable) {}
        try { muxer?.release() } catch (_: Throwable) {}
        muxer = null
        muxerStarted = false
        try { outputDescriptor?.close() } catch (_: Throwable) {}
        outputDescriptor = null
        outputUri?.let { uri ->
            if (completed) {
                val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                context.contentResolver.update(uri, values, null, null)
            } else {
                context.contentResolver.delete(uri, null, null)
                outputUri = null
            }
        }
        baseTimestampNs = -1L
        lastPtsUs = -1L
    }
}

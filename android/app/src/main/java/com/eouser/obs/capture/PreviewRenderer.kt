package com.eouser.obs.capture

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

internal class PreviewRenderer : GLSurfaceView.Renderer {
    private var program = 0
    private var texture = 0
    private var positionHandle = 0
    private var uvHandle = 0
    private var samplerHandle = 0
    private var frameWidth = 0
    private var frameHeight = 0
    private var textureWidth = 0
    private var textureHeight = 0
    private val vertices: FloatBuffer = ByteBuffer.allocateDirect(16 * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 0f, 1f, 1f, -1f, 1f, 1f,
                -1f, 1f, 0f, 0f, 1f, 1f, 1f, 0f))
            position(0)
        }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0.035f, 0.039f, 0.047f, 1f)
        val vertex = compile(GLES30.GL_VERTEX_SHADER, """
            #version 300 es
            in vec2 aPosition;
            in vec2 aUv;
            out vec2 vUv;
            void main() { gl_Position = vec4(aPosition, 0.0, 1.0); vUv = aUv; }
        """.trimIndent())
        val fragment = compile(GLES30.GL_FRAGMENT_SHADER, """
            #version 300 es
            precision mediump float;
            in vec2 vUv;
            uniform sampler2D uTexture;
            out vec4 fragColor;
            void main() { fragColor = texture(uTexture, vUv); }
        """.trimIndent())
        program = GLES30.glCreateProgram().also {
            GLES30.glAttachShader(it, vertex)
            GLES30.glAttachShader(it, fragment)
            GLES30.glLinkProgram(it)
        }
        positionHandle = GLES30.glGetAttribLocation(program, "aPosition")
        uvHandle = GLES30.glGetAttribLocation(program, "aUv")
        samplerHandle = GLES30.glGetUniformLocation(program, "uTexture")
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        texture = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        val frame = NativeBridge.nativeTakeLatest()
        if (frame != null && frame.size > 8) {
            val header = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
            val width = header.int
            val height = header.int
            val expected = width.toLong() * height.toLong() * 4L
            if (width > 0 && height > 0 && expected == (frame.size - 8).toLong()) {
                frameWidth = width
                frameHeight = height
                val pixels = ByteBuffer.wrap(frame, 8, frame.size - 8)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
                if (width != textureWidth || height != textureHeight) {
                    GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA,
                        width, height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
                    textureWidth = width
                    textureHeight = height
                } else {
                    GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0,
                        width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
                }
            }
        }
        if (frameWidth == 0 || frameHeight == 0) return
        GLES30.glUseProgram(program)
        vertices.position(0)
        GLES30.glEnableVertexAttribArray(positionHandle)
        GLES30.glVertexAttribPointer(positionHandle, 2, GLES30.GL_FLOAT, false, 16, vertices)
        vertices.position(2)
        GLES30.glEnableVertexAttribArray(uvHandle)
        GLES30.glVertexAttribPointer(uvHandle, 2, GLES30.GL_FLOAT, false, 16, vertices)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(samplerHandle, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(positionHandle)
        GLES30.glDisableVertexAttribArray(uvHandle)
    }

    private fun compile(type: Int, source: String): Int =
        GLES30.glCreateShader(type).also {
            GLES30.glShaderSource(it, source)
            GLES30.glCompileShader(it)
        }
}

// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client.concealment

import android.graphics.SurfaceTexture
import android.opengl.EGL14 as EGL
import android.opengl.EGLConfig
import android.opengl.GLES20 as GL
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.view.Surface
import io.github.ivorisnoob.smoothmotion.core.GlFrame
import io.github.ivorisnoob.smoothmotion.core.MotionGl

/** 解码、历史帧和显示均留在 GPU；整个对象只由显示线程访问。 */
internal class GapEgl(private val window: Surface) : AutoCloseable {
    private val display = EGL.eglGetDisplay(EGL.EGL_DEFAULT_DISPLAY)
    private var context = EGL.EGL_NO_CONTEXT
    private var output = EGL.EGL_NO_SURFACE
    private var initialized = false
    private var external = 0
    private var copyProgram = 0
    private var showProgram = 0
    private val transform = FloatArray(16)
    lateinit var input: SurfaceTexture
        private set
    lateinit var decoderSurface: Surface
        private set
    var width = 1
        private set
    var height = 1
        private set
    val target get() = GlFrame(0, 0, width, height)

    fun open(handler: Handler, available: () -> Unit) {
        val values = IntArray(2)
        check(EGL.eglInitialize(display, values, 0, values, 1)) { "EGL 初始化失败" }
        initialized = true
        val configs = arrayOfNulls<EGLConfig>(1)
        val attrs = intArrayOf(EGL.EGL_RENDERABLE_TYPE, 0x40, EGL.EGL_SURFACE_TYPE, EGL.EGL_WINDOW_BIT,
            EGL.EGL_RED_SIZE, 8, EGL.EGL_GREEN_SIZE, 8, EGL.EGL_BLUE_SIZE, 8, EGL.EGL_NONE)
        check(EGL.eglChooseConfig(display, attrs, 0, configs, 0, 1, values, 0) && values[0] > 0)
        context = EGL.eglCreateContext(display, configs[0], EGL.EGL_NO_CONTEXT,
            intArrayOf(EGL.EGL_CONTEXT_CLIENT_VERSION, 3, EGL.EGL_NONE), 0)
        output = EGL.eglCreateWindowSurface(display, configs[0], window, intArrayOf(EGL.EGL_NONE), 0)
        check(context != EGL.EGL_NO_CONTEXT && output != EGL.EGL_NO_SURFACE &&
            EGL.eglMakeCurrent(display, output, output, context)) { "视频纹理输出不可用" }
        EGL.eglSwapInterval(display, 0)
        check(MotionGl.glesVersion() >= 31) { "运动补偿需要 GLES 3.1" }
        copyProgram = program(EXTERNAL)
        showProgram = program(TEXTURE)
        val ids = IntArray(1)
        GL.glGenTextures(1, ids, 0)
        external = ids[0]
        GL.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, external)
        GL.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL.GL_TEXTURE_MIN_FILTER, GL.GL_LINEAR)
        GL.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL.GL_TEXTURE_MAG_FILTER, GL.GL_LINEAR)
        GL.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL.GL_TEXTURE_WRAP_S, GL.GL_CLAMP_TO_EDGE)
        GL.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL.GL_TEXTURE_WRAP_T, GL.GL_CLAMP_TO_EDGE)
        input = SurfaceTexture(external)
        input.setOnFrameAvailableListener({ available() }, handler)
        decoderSurface = Surface(input)
        size()
        MotionGl.checkGlError()
    }
    fun size() {
        val value = IntArray(1)
        check(EGL.eglQuerySurface(display, output, EGL.EGL_WIDTH, value, 0))
        width = value[0].coerceAtLeast(1)
        check(EGL.eglQuerySurface(display, output, EGL.EGL_HEIGHT, value, 0))
        height = value[0].coerceAtLeast(1)
    }
    fun latch(): Long {
        input.updateTexImage()
        input.getTransformMatrix(transform)
        return input.timestamp
    }
    fun copy(target: GlFrame = this.target) {
        MotionGl.focusFramebuffer(target.fboId, target.width, target.height)
        GL.glUseProgram(copyProgram)
        GL.glActiveTexture(GL.GL_TEXTURE0)
        GL.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, external)
        GL.glUniform1i(GL.glGetUniformLocation(copyProgram, "uImage"), 0)
        GL.glUniformMatrix4fv(GL.glGetUniformLocation(copyProgram, "uTransform"), 1, false, transform, 0)
        GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
    }
    fun show(frame: GlFrame) {
        MotionGl.focusFramebuffer(0, width, height)
        GL.glUseProgram(showProgram)
        GL.glActiveTexture(GL.GL_TEXTURE0)
        GL.glBindTexture(GL.GL_TEXTURE_2D, frame.texId)
        GL.glUniform1i(GL.glGetUniformLocation(showProgram, "uImage"), 0)
        GL.glDrawArrays(GL.GL_TRIANGLES, 0, 3)
    }
    fun swap() { check(EGL.eglSwapBuffers(display, output)) { "视频显示 Surface 已失效" } }
    fun releaseInput() {
        if (::decoderSurface.isInitialized) decoderSurface.release()
        if (::input.isInitialized) input.release()
    }
    override fun close() { closeRendering(); releaseInput() }
    fun closeRendering() {
        if (!initialized) return
        if (::input.isInitialized) input.setOnFrameAvailableListener(null)
        if (EGL.eglGetCurrentContext() == context && context != EGL.EGL_NO_CONTEXT) {
            GL.glDeleteProgram(copyProgram); GL.glDeleteProgram(showProgram)
            GL.glDeleteTextures(1, intArrayOf(external), 0)
            EGL.eglMakeCurrent(display, EGL.EGL_NO_SURFACE, EGL.EGL_NO_SURFACE, EGL.EGL_NO_CONTEXT)
        }
        if (output != EGL.EGL_NO_SURFACE) EGL.eglDestroySurface(display, output)
        if (context != EGL.EGL_NO_CONTEXT) EGL.eglDestroyContext(display, context)
        EGL.eglTerminate(display); EGL.eglReleaseThread()
        initialized = false
    }
    private fun program(fragment: String): Int {
        val shaders = ArrayList<Int>()
        val result = GL.glCreateProgram()
        try {
            for ((kind, text) in listOf(GL.GL_VERTEX_SHADER to VERTEX, GL.GL_FRAGMENT_SHADER to fragment)) {
                val shader = GL.glCreateShader(kind)
                shaders += shader
                GL.glShaderSource(shader, text); GL.glCompileShader(shader)
                val status = IntArray(1)
                GL.glGetShaderiv(shader, GL.GL_COMPILE_STATUS, status, 0)
                check(status[0] != 0) { GL.glGetShaderInfoLog(shader) }
                GL.glAttachShader(result, shader)
            }
            GL.glLinkProgram(result)
            val status = IntArray(1)
            GL.glGetProgramiv(result, GL.GL_LINK_STATUS, status, 0)
            check(status[0] != 0) { GL.glGetProgramInfoLog(result) }
            return result
        } catch (error: RuntimeException) { GL.glDeleteProgram(result); throw error }
        finally { shaders.forEach(GL::glDeleteShader) }
    }
    companion object {
        private const val VERTEX = """#version 310 es
out vec2 uv;
void main() {
    uv = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    gl_Position = vec4(uv * 2.0 - 1.0, 0.0, 1.0);
}
"""
        private const val EXTERNAL = """#version 310 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES uImage;
uniform mat4 uTransform;
in vec2 uv;
out vec4 color;
void main() { color = texture(uImage, (uTransform * vec4(uv, 0.0, 1.0)).xy); }
"""
        private const val TEXTURE = """#version 310 es
precision highp float;
uniform sampler2D uImage;
in vec2 uv;
out vec4 color;
void main() { color = texture(uImage, uv); }
"""
    }
}

internal class GapTextures : AutoCloseable {
    private var images = emptyList<GlFrame>()
    val current get() = images[1]
    val previous get() = images[0]
    fun configure(width: Int, height: Int): Boolean {
        if (images.isNotEmpty() && current.width == width && current.height == height) return false
        close()
        val textures = IntArray(2); val buffers = IntArray(2)
        GL.glGenTextures(2, textures, 0); GL.glGenFramebuffers(2, buffers, 0)
        images = textures.indices.map { GlFrame(textures[it], buffers[it], width, height) }
        for (frame in images) {
            GL.glBindTexture(GL.GL_TEXTURE_2D, frame.texId)
            GLES30.glTexStorage2D(GL.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, width, height)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MIN_FILTER, GL.GL_LINEAR)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MAG_FILTER, GL.GL_LINEAR)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_S, GL.GL_CLAMP_TO_EDGE)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_T, GL.GL_CLAMP_TO_EDGE)
            GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, frame.fboId)
            GL.glFramebufferTexture2D(GL.GL_FRAMEBUFFER, GL.GL_COLOR_ATTACHMENT0, GL.GL_TEXTURE_2D, frame.texId, 0)
            check(GL.glCheckFramebufferStatus(GL.GL_FRAMEBUFFER) == GL.GL_FRAMEBUFFER_COMPLETE)
        }
        return true
    }
    fun rotate() { images = listOf(images[1], images[0]) }
    override fun close() {
        for (frame in images) {
            GL.glDeleteFramebuffers(1, intArrayOf(frame.fboId), 0)
            GL.glDeleteTextures(1, intArrayOf(frame.texId), 0)
        }
        images = emptyList()
    }
}

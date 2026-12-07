// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client.concealment

import android.graphics.Bitmap
import android.opengl.EGL14 as EGL
import android.opengl.EGLConfig
import android.opengl.GLES20 as GL
import android.opengl.GLES30
import android.opengl.GLUtils
import io.github.ivorisnoob.smoothmotion.core.ComputeMotionEngine
import io.github.ivorisnoob.smoothmotion.core.GlFrame
import io.github.ivorisnoob.smoothmotion.core.MotionGl
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 独占后台线程及离屏 EGL 上下文。只向视图交付已经完成的预乘 RGBA 快照。 */
internal class GapGpu : AutoCloseable {
    private val display = EGL.eglGetDisplay(EGL.EGL_DEFAULT_DISPLAY)
    private var context = EGL.EGL_NO_CONTEXT
    private var surface = EGL.EGL_NO_SURFACE
    private var initialized = false
    private val engine = ComputeMotionEngine()
    private val textures = IntArray(2)
    private val framebuffer = IntArray(1)
    private lateinit var current: GlFrame
    private lateinit var output: GlFrame
    private lateinit var pixels: ByteBuffer

    fun open() {
        val version = IntArray(2)
        check(EGL.eglInitialize(display, version, 0, version, 1)) { "EGL 初始化失败" }
        initialized = true
        val configs = arrayOfNulls<EGLConfig>(1)
        val attrs = intArrayOf(EGL.EGL_RENDERABLE_TYPE, 0x40, EGL.EGL_SURFACE_TYPE, EGL.EGL_PBUFFER_BIT, EGL.EGL_NONE)
        check(EGL.eglChooseConfig(display, attrs, 0, configs, 0, 1, version, 0) && version[0] > 0) { "缺少 GLES 3 配置" }
        context = EGL.eglCreateContext(display, configs[0], EGL.EGL_NO_CONTEXT,
            intArrayOf(EGL.EGL_CONTEXT_CLIENT_VERSION, 3, EGL.EGL_NONE), 0)
        surface = EGL.eglCreatePbufferSurface(display, configs[0],
            intArrayOf(EGL.EGL_WIDTH, 1, EGL.EGL_HEIGHT, 1, EGL.EGL_NONE), 0)
        check(context != EGL.EGL_NO_CONTEXT && surface != EGL.EGL_NO_SURFACE &&
            EGL.eglMakeCurrent(display, surface, surface, context)) { "无法建立离屏 GLES 上下文" }
        // 这组着色器使用 GLSL ES 3.10，实际编译和帧缓冲配置决定驱动能否运行它。
        check(MotionGl.glesVersion() >= 31) { "运动补偿需要 GLES 3.1" }
        engine.buildExtrapolator()
    }

    fun configure(width: Int, height: Int) {
        if (::current.isInitialized && current.width == width && current.height == height) return
        GL.glDeleteFramebuffers(1, framebuffer, 0)
        GL.glDeleteTextures(textures.size, textures, 0)
        engine.configure(width, height)
        GL.glGenTextures(textures.size, textures, 0)
        for (texture in textures) {
            GL.glBindTexture(GL.GL_TEXTURE_2D, texture)
            GLES30.glTexStorage2D(GL.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, width, height)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MIN_FILTER, GL.GL_LINEAR)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MAG_FILTER, GL.GL_LINEAR)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_S, GL.GL_CLAMP_TO_EDGE)
            GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_T, GL.GL_CLAMP_TO_EDGE)
        }
        GL.glGenFramebuffers(1, framebuffer, 0)
        GL.glBindFramebuffer(GL.GL_FRAMEBUFFER, framebuffer[0])
        GL.glFramebufferTexture2D(GL.GL_FRAMEBUFFER, GL.GL_COLOR_ATTACHMENT0, GL.GL_TEXTURE_2D, textures[1], 0)
        check(GL.glCheckFramebufferStatus(GL.GL_FRAMEBUFFER) == GL.GL_FRAMEBUFFER_COMPLETE) { "补帧输出不可用" }
        current = GlFrame(textures[0], 0, width, height)
        output = GlFrame(textures[1], framebuffer[0], width, height)
        pixels = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        MotionGl.checkGlError()
    }

    private fun upload(bitmap: Bitmap) {
        GL.glBindTexture(GL.GL_TEXTURE_2D, current.texId)
        GLUtils.texSubImage2D(GL.GL_TEXTURE_2D, 0, 0, 0, bitmap)
    }

    fun estimate(previous: Bitmap, latest: Bitmap) {
        configure(latest.width, latest.height)
        engine.forgetHistory()
        upload(previous)
        engine.prepareReference(current)
        upload(latest)
        engine.estimate(current)
    }

    fun predict(lead: Float): Bitmap {
        engine.extrapolate(current, output, lead)
        pixels.clear()
        GL.glReadPixels(0, 0, output.width, output.height, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, pixels)
        MotionGl.checkGlError()
        // 上传和读回都以位图首行为纹理第零行，两端方向一致。
        pixels.rewind()
        return Bitmap.createBitmap(output.width, output.height, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(pixels) }
    }

    override fun close() {
        if (!initialized) return
        if (context != EGL.EGL_NO_CONTEXT && EGL.eglGetCurrentContext() == context) {
            engine.release()
            GL.glDeleteFramebuffers(1, framebuffer, 0)
            GL.glDeleteTextures(textures.size, textures, 0)
            EGL.eglMakeCurrent(display, EGL.EGL_NO_SURFACE, EGL.EGL_NO_SURFACE, EGL.EGL_NO_CONTEXT)
        }
        if (surface != EGL.EGL_NO_SURFACE) EGL.eglDestroySurface(display, surface)
        if (context != EGL.EGL_NO_CONTEXT) EGL.eglDestroyContext(display, context)
        EGL.eglTerminate(display)
        EGL.eglReleaseThread()
        initialized = false
    }
}

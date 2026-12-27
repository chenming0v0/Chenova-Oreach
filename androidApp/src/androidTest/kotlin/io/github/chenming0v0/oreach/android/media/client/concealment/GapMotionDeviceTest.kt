// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client.concealment

import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.EGL14 as EGL
import android.opengl.EGLConfig
import android.opengl.GLES20 as GL
import android.opengl.GLUtils
import io.github.ivorisnoob.smoothmotion.core.GlFrame
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

/** 运行生产搜索和生成着色器，离屏比较后续真帧，不创建可见窗口。 */
class GapMotionDeviceTest {
    private fun shifted(dx: Int): Bitmap {
        val pixels = IntArray(W * H) { i ->
            val x = i % W - dx; val y = i / W
            val v = (125 + 50 * sin(x * 0.17 + y * 0.19) + 42 * cos(x * 0.31 - y * 0.07) +
                25 * sin(x * 0.27 + y * 0.29)).toInt().coerceIn(0, 255)
            Color.rgb(v, v, v)
        }
        return Bitmap.createBitmap(pixels, W, H, Bitmap.Config.ARGB_8888)
    }
    @Test fun forwardMotionStaticAndSceneCut() {
        val display = EGL.eglGetDisplay(EGL.EGL_DEFAULT_DISPLAY)
        val value = IntArray(2)
        assertTrue(EGL.eglInitialize(display, value, 0, value, 1))
        val config = arrayOfNulls<EGLConfig>(1)
        assertTrue(EGL.eglChooseConfig(display, intArrayOf(EGL.EGL_RENDERABLE_TYPE, 0x40,
            EGL.EGL_SURFACE_TYPE, EGL.EGL_PBUFFER_BIT, EGL.EGL_NONE), 0, config, 0, 1, value, 0))
        val context = EGL.eglCreateContext(display, config[0], EGL.EGL_NO_CONTEXT,
            intArrayOf(EGL.EGL_CONTEXT_CLIENT_VERSION, 3, EGL.EGL_NONE), 0)
        val surface = EGL.eglCreatePbufferSurface(display, config[0],
            intArrayOf(EGL.EGL_WIDTH, W, EGL.EGL_HEIGHT, H, EGL.EGL_NONE), 0)
        assertTrue(EGL.eglMakeCurrent(display, surface, surface, context))
        try {
            GapGpu().use { gpu ->
                gpu.open()
                GapTextures().use { images ->
                    images.configure(W, H)
                    fun draw(a: Bitmap, b: Bitmap): Bitmap {
                        for ((frame, bitmap) in listOf(images.previous to a, images.current to b)) {
                            GL.glBindTexture(GL.GL_TEXTURE_2D, frame.texId)
                            GLUtils.texSubImage2D(GL.GL_TEXTURE_2D, 0, 0, 0, bitmap)
                        }
                        gpu.estimate(images.previous, images.current, 0, 1, 40_000_000, 160)
                        val deadline = System.nanoTime() + 2_000_000_000
                        while (gpu.completedNs(System.nanoTime()) < 0 && System.nanoTime() < deadline) Thread.sleep(1)
                        assertTrue("GPU 工作超时", System.nanoTime() < deadline)
                        gpu.predict(images.current, images.previous, GlFrame(0, 0, W, H), 1f)
                        val data = ByteBuffer.allocateDirect(W * H * 4)
                        GL.glReadPixels(0, 0, W, H, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, data)
                        assertEquals(GL.GL_NO_ERROR, GL.glGetError())
                        assertTrue(gpu.completedNs(System.nanoTime()) >= 0)
                        return Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(data) }
                    }
                    val a = shifted(0); val b = shifted(4); val truth = shifted(8)
                    val result = draw(a, b)
                    var heldError = 0L; var generatedError = 0L
                    for (y in 16 until H - 16) for (x in 24 until W - 24) {
                        val expected = Color.red(truth.getPixel(x, y))
                        heldError += abs(Color.red(b.getPixel(x, y)) - expected)
                        generatedError += abs(Color.red(result.getPixel(x, y)) - expected)
                    }
                    assertTrue("补帧必须比保持真帧接近未来位置", generatedError < heldError * 0.65)
                    val still = draw(b, b)
                    for (y in 0 until H) for (x in 0 until W)
                        assertEquals(b.getPixel(x, y), still.getPixel(x, y))
                    val black = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
                    val white = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
                    val cut = draw(black, white)
                    for (y in 0 until H) for (x in 0 until W) assertEquals(Color.WHITE, cut.getPixel(x, y))
                }
            }
        } finally {
            EGL.eglMakeCurrent(display, EGL.EGL_NO_SURFACE, EGL.EGL_NO_SURFACE, EGL.EGL_NO_CONTEXT)
            EGL.eglDestroySurface(display, surface); EGL.eglDestroyContext(display, context)
            EGL.eglTerminate(display); EGL.eglReleaseThread()
        }
    }
    companion object { private const val W = 160; private const val H = 96 }
}

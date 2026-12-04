// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import com.limelight.binding.video.MediaCodecHelper;

/** 在调用方线程临时查询真实 GL renderer，供上游设备策略使用。 */
final class DecoderEnvironment {
    private static String renderer;
    static synchronized String initialize() {
        if (renderer == null) {
            String value = queryRenderer();
            MediaCodecHelper.initialize(DecoderInitializationProvider.context(), value);
            renderer = value;
        }
        return renderer;
    }
    private static String queryRenderer() {
        EGLDisplay previousDisplay = EGL14.eglGetCurrentDisplay();
        EGLContext previousContext = EGL14.eglGetCurrentContext();
        EGLSurface previousDraw = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW);
        EGLSurface previousRead = EGL14.eglGetCurrentSurface(EGL14.EGL_READ);
        EGLDisplay display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        EGLContext context = EGL14.EGL_NO_CONTEXT;
        EGLSurface surface = EGL14.EGL_NO_SURFACE;
        boolean initialized = false;
        try {
            int[] version = new int[2];
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) throw failure("eglInitialize");
            initialized = true;
            EGLConfig[] configs = new EGLConfig[1];
            int[] count = new int[1];
            int[] attributes = {EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE};
            if (!EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) || count[0] == 0) {
                throw failure("eglChooseConfig");
            }
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                    new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
            if (context.equals(EGL14.EGL_NO_CONTEXT)) throw failure("eglCreateContext");
            surface = EGL14.eglCreatePbufferSurface(display, configs[0],
                    new int[]{EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
            if (surface.equals(EGL14.EGL_NO_SURFACE) || !EGL14.eglMakeCurrent(display, surface, surface, context)) {
                throw failure("eglMakeCurrent");
            }
            String value = GLES20.glGetString(GLES20.GL_RENDERER);
            if (value == null) throw failure("GL_RENDERER");
            return value;
        } finally {
            if (initialized) {
                if (!previousDisplay.equals(EGL14.EGL_NO_DISPLAY)) {
                    EGL14.eglMakeCurrent(previousDisplay, previousDraw, previousRead, previousContext);
                } else {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                }
                if (!surface.equals(EGL14.EGL_NO_SURFACE)) EGL14.eglDestroySurface(display, surface);
                if (!context.equals(EGL14.EGL_NO_CONTEXT)) EGL14.eglDestroyContext(display, context);
                EGL14.eglTerminate(display);
            }
        }
    }
    private static IllegalStateException failure(String stage) {
        return new IllegalStateException("查询解码设备失败 " + stage + ": " + EGL14.eglGetError());
    }
    private DecoderEnvironment() {}
}

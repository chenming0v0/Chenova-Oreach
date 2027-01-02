// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.host;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.EGLExt;
import android.opengl.GLES20;
import android.view.Surface;
import java.nio.ByteBuffer;

/** Bounded, serial, real Surface-input probe. It neither authorizes capture nor calls JNI. */
final class EncoderProbe {
    // The default display is process-shared with Android UI/Moonlight. Never eglTerminate it.
    private static EGLDisplay display = EGL14.EGL_NO_DISPLAY;

    static boolean accepts(MediaCodecInfo info, String videoCodec, int width, int height, int fps, int bps, long overallDeadline) {
        MediaCodec codec = null;
        Surface input = null;
        EGLContext context = EGL14.EGL_NO_CONTEXT;
        EGLSurface surface = EGL14.EGL_NO_SURFACE;
        EGLDisplay previousDisplay = EGL14.eglGetCurrentDisplay();
        EGLContext previousContext = EGL14.eglGetCurrentContext();
        EGLSurface previousDraw = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW);
        EGLSurface previousRead = EGL14.eglGetCurrentSurface(EGL14.EGL_READ);
        boolean started = false;
        long deadline = Math.min(overallDeadline, System.nanoTime() + 700_000_000L);
        try {
            if (System.nanoTime() >= deadline || Thread.currentThread().isInterrupted()) return false;
            codec = MediaCodec.createByCodecName(info.getName());
            codec.configure(EncoderBridge.format(info, videoCodec, width, height, fps, bps), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            input = codec.createInputSurface();
            codec.start(); started = true;
            if (!EncoderSelection.supports(codec.getCodecInfo(), videoCodec, width, height, fps, bps)) return false;
            if (display == EGL14.EGL_NO_DISPLAY) {
                EGLDisplay candidate = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
                int[] version = new int[2];
                if (candidate == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(candidate, version, 0, version, 1)) return false;
                display = candidate;
            }
            int[] attributes = {
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT, 0x3142, 1, // EGL_RECORDABLE_ANDROID
                    EGL14.EGL_NONE};
            EGLConfig[] configs = new EGLConfig[1]; int[] count = new int[1];
            if (!EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) || count[0] == 0) return false;
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                    new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
            if (context == EGL14.EGL_NO_CONTEXT) return false;
            surface = EGL14.eglCreateWindowSurface(display, configs[0], input, new int[]{EGL14.EGL_NONE}, 0);
            if (surface == EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(display, surface, surface, context)) return false;
            if (!render(surface, width, height, 1_000_000_000L)) return false;
            EncodedAccessUnits accessUnits = new EncodedAccessUnits(videoCodec);
            MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
            int submittedFrames = 1;
            long nextFrameAt = System.nanoTime() + 50_000_000L;
            while (System.nanoTime() < deadline && !Thread.currentThread().isInterrupted()) {
                int index = codec.dequeueOutputBuffer(bufferInfo, 10_000);
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat output = codec.getOutputFormat();
                    EncoderSelection.validateOutput(output, videoCodec, width, height);
                    for (String key : new String[]{"csd-0", "csd-1", "csd-2"}) {
                        if (!output.containsKey(key)) continue;
                        ByteBuffer csd = output.getByteBuffer(key).duplicate();
                        byte[] bytes = new byte[csd.remaining()]; csd.get(bytes);
                        accessUnits.configuration(bytes);
                    }
                } else if (index >= 0) {
                    try {
                        if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_PARTIAL_FRAME) != 0) return false;
                        if (bufferInfo.size <= 0) continue;
                        ByteBuffer buffer = codec.getOutputBuffer(index).duplicate();
                        buffer.position(bufferInfo.offset); buffer.limit(bufferInfo.offset + bufferInfo.size);
                        byte[] bytes = new byte[buffer.remaining()]; buffer.get(bytes);
                        AvcAccessUnits.Unit unit = accessUnits.normalize(bytes,
                                (bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0,
                                (bufferInfo.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0);
                        if (unit != null && unit.idr && unit.bytes.length > 0) return true;
                    } finally { codec.releaseOutputBuffer(index, false); }
                }
                // A bounded trickle handles encoders that need more than one input before output.
                // Drain between swaps so the codec output queue cannot fill behind the producer.
                if (submittedFrames < 4 && System.nanoTime() >= nextFrameAt && System.nanoTime() < deadline) {
                    if (!render(surface, width, height, 1_000_000_000L + submittedFrames * (1_000_000_000L / fps))) return false;
                    submittedFrames++;
                    nextFrameAt = System.nanoTime() + 50_000_000L;
                }
            }
            return false;
        } catch (Exception | LinkageError error) {
            // Enumeration, configure, EGL, profile or real output failure removes only this mode.
            return false;
        } finally {
            if (display != EGL14.EGL_NO_DISPLAY) {
                if (previousDisplay != EGL14.EGL_NO_DISPLAY)
                    EGL14.eglMakeCurrent(previousDisplay, previousDraw, previousRead, previousContext);
                else EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface);
                if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context);
            }
            if (input != null) try { input.release(); } catch (RuntimeException ignored) { }
            if (codec != null) {
                if (started) try { codec.stop(); } catch (RuntimeException ignored) { }
                try { codec.release(); } catch (RuntimeException ignored) { }
            }
        }
    }
    private static boolean render(EGLSurface surface, int width, int height, long ptsNanos) {
        GLES20.glViewport(0, 0, width, height);
        GLES20.glClearColor(0.125f, 0.25f, 0.5f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        return GLES20.glGetError() == GLES20.GL_NO_ERROR &&
                EGLExt.eglPresentationTimeANDROID(display, surface, ptsNanos) && EGL14.eglSwapBuffers(display, surface);
    }
    private EncoderProbe() { }
}

// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.WindowManager;

/** 上游只借用 Context、显示服务和 Surface；不创建窗口，也不拥有 registry 的 Surface。 */
final class DecoderPlatform extends Activity {
    DecoderPlatform(Context context) { attachBaseContext(context); }
    @Override public Object getSystemService(String name) {
        return getBaseContext().getSystemService(name);
    }
    @Override public WindowManager getWindowManager() {
        return (WindowManager) getSystemService(Context.WINDOW_SERVICE);
    }
    static SurfaceHolder holder(Surface surface, int width, int height) {
        return new SurfaceHolder() {
            @Override public Surface getSurface() { return surface; }
            @Override public Rect getSurfaceFrame() { return new Rect(0, 0, width, height); }
            @Override public boolean isCreating() { return false; }
            @Override public void addCallback(Callback callback) { throw unsupported(); }
            @Override public void removeCallback(Callback callback) { throw unsupported(); }
            @Override public void setFixedSize(int w, int h) { throw unsupported(); }
            @Override public void setSizeFromLayout() { throw unsupported(); }
            @Override public void setFormat(int format) { throw unsupported(); }
            @Override public void setType(int type) { throw unsupported(); }
            @Override public void setKeepScreenOn(boolean keep) { throw unsupported(); }
            @Override public Canvas lockCanvas() { throw unsupported(); }
            @Override public Canvas lockCanvas(Rect dirty) { throw unsupported(); }
            @Override public void unlockCanvasAndPost(Canvas canvas) { throw unsupported(); }
            private UnsupportedOperationException unsupported() {
                return new UnsupportedOperationException("Surface 生命周期归应用 registry 管理");
            }
        };
    }
}

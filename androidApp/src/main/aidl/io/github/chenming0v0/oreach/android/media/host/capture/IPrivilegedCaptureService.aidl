// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.capture;
import android.os.IBinder;
import android.view.Surface;
interface IPrivilegedCaptureService {
    String attachOwner(IBinder owner) = 0;
    String setSurface(in Surface surface, int width, int height, int dpi, int sourceWidth, int sourceHeight) = 1;
    boolean startAudio() = 2;
    byte[] readAudio(int frames) = 3;
    void stop() = 4;
}

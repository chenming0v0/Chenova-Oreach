// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.input;

import android.os.IBinder;

interface IHostInputService {
    String attachOwner(IBinder owner) = 0;
    String probe() = 1;
    String configure(long media, long generation, long revision, int width, int height, boolean enabled) = 2;
    String submit(long media, long generation, long revision, int kind, double x, double y,
                  int action, long pointerId, int keyCode, int modifiers, int flags, double pressure) = 3;
    String release(long media, long generation) = 4;
    String grantAccessibilityRecovery() = 5;
    String submitText(long media, long generation, long revision, in byte[] text) = 6;
    IBinder captureService() = 7;
    void destroy() = 16777114;
}

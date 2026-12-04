// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.host;

/** JNI 仅投递事件；上层管理线程负责 stop/join 和 registry 注销。 */
public final class HostNativeEvents {
    private HostNativeEvents() {}
    private static native void signal(long handle, int kind, int code, String detail);
    public static void stop(long handle, String reason) {
        if (handle != 0) signal(handle, 10, 0, reason);
    }
    public static void inputFailure(long handle, String detail) {
        if (handle != 0) signal(handle, 13, -9, detail);
    }
    public static void captureFailure(long handle, String detail) {
        if (handle != 0) signal(handle, 4, -11, detail);
    }
}

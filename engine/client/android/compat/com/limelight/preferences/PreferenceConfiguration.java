// SPDX-License-Identifier: AGPL-3.0-only
package com.limelight.preferences;

/** 仅承载 renderer 实际读取的会话配置；数值与固定上游一致。 */
public final class PreferenceConfiguration {
    public enum FormatOption { AUTO, FORCE_AV1, FORCE_HEVC, FORCE_H264 }
    public static final int FRAME_PACING_MIN_LATENCY = 0;
    public static final int FRAME_PACING_BALANCED = 1;
    public static final int FRAME_PACING_CAP_FPS = 2;
    public static final int FRAME_PACING_MAX_SMOOTHNESS = 3;
    public int width, height, fps, bitrate;
    public int framePacing = FRAME_PACING_MIN_LATENCY;
    public FormatOption videoFormat = FormatOption.FORCE_H264;
    public boolean fullRange, enablePerfOverlay;
}

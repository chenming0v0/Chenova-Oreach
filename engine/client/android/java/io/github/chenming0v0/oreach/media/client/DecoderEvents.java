// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

/** 回调只投递事件；不得在回调内重入停止或销毁。 */
public interface DecoderEvents {
    void decoded(long frame, long ptsUs);
    void presented(long frame, long ptsUs, long renderTimeNs);
    void played(long frames, long monotonicNs);
    void needIdr();
    void surfaceLost();
    void failed(int status, String stage, String detail);
}

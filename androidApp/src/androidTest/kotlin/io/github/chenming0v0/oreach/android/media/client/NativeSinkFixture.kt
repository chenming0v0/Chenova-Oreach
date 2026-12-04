// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.view.Surface
import io.github.chenming0v0.oreach.media.client.NativeBridge

/** 只打入 androidTest APK，实际调用生产 sink ABI；持有测试自身的 Surface 引用。 */
object NativeSinkFixture {
    init { NativeBridge.initialize(); System.loadLibrary("oreach_android_media_test") }
    external fun open(surface: Surface, forcedCodec: String): Long
    external fun video(handle: Long, bytes: ByteArray, frame: Long, pts: Long): Int
    external fun audio(handle: Long, bytes: ByteArray): Int
    external fun stats(handle: Long): LongArray
    external fun statistics(handle: Long): String
    external fun close(handle: Long): Int
}

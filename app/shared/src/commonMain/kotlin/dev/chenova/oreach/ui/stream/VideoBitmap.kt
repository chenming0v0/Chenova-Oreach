// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.stream

import androidx.compose.ui.graphics.ImageBitmap

/** 把 RGBA8 帧转换为 Compose 位图（桌面用 Skia，Android 用 Bitmap）。 */
expect fun rgbaToImageBitmap(width: Int, height: Int, rgba: ByteArray): ImageBitmap

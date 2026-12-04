// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.scan

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal sealed interface ScanImageResult {
    data class Found(val raw: String) : ScanImageResult
    data class Failure(val message: String) : ScanImageResult
}

internal const val SCAN_IMAGE_MAX_BYTES = 24 * 1024 * 1024
internal const val SCAN_IMAGE_MAX_EDGE = 2048

/** 仅读取系统返回的单个 URI；不持久化图片、不记录二维码，也不申请相册遍历权限。 */
internal suspend fun decodeScanImage(resolver: ContentResolver, uri: Uri): ScanImageResult = withContext(Dispatchers.IO) {
    try {
        val bytes = resolver.openInputStream(uri)?.use { readScanImage(it) }
            ?: return@withContext ScanImageResult.Failure("无法读取这张图片，请重新选择")
        currentCoroutineContext().ensureActive()
        decodeScanImageBytes(bytes)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: ImageTooLarge) {
        ScanImageResult.Failure("图片超过 24 MB，请选择较小的图片")
    } catch (_: OutOfMemoryError) {
        ScanImageResult.Failure("图片过大，无法识别，请选择较小的图片")
    } catch (_: Exception) {
        ScanImageResult.Failure("无法读取这张图片，请重新选择")
    }
}

private class ImageTooLarge : Exception()

internal suspend fun readScanImage(input: InputStream): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = input.read(buffer)
        if (count < 0) break
        if (output.size().toLong() + count > SCAN_IMAGE_MAX_BYTES) throw ImageTooLarge()
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

internal fun scanImageSampleSize(width: Int, height: Int): Int {
    var sample = 1
    while ((maxOf(width, height).toLong() + sample - 1) / sample > SCAN_IMAGE_MAX_EDGE) sample *= 2
    return sample
}

internal suspend fun decodeScanImageBytes(bytes: ByteArray): ScanImageResult {
    if (bytes.size > SCAN_IMAGE_MAX_BYTES) return ScanImageResult.Failure("图片超过 24 MB，请选择较小的图片")
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return ScanImageResult.Failure("无法读取图片格式，请选择其他图片")
    val options = BitmapFactory.Options().apply {
        inSampleSize = scanImageSampleSize(bounds.outWidth, bounds.outHeight)
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    currentCoroutineContext().ensureActive()
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        ?: return ScanImageResult.Failure("无法读取图片格式，请选择其他图片")
    try {
        val orientation = try {
            ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (_: java.io.IOException) { ExifInterface.ORIENTATION_NORMAL }
        val oriented = orientScanBitmap(bitmap, orientation)
        try {
            currentCoroutineContext().ensureActive()
            val pixels = IntArray(oriented.width * oriented.height)
            oriented.getPixels(pixels, 0, oriented.width, 0, 0, oriented.width, oriented.height)
            // 下载的透明二维码按白底识别，避免透明像素被 ZXing 当作黑色。
            for (index in pixels.indices) {
                if (index % 8192 == 0) currentCoroutineContext().ensureActive()
                val pixel = pixels[index]
                val alpha = pixel ushr 24
                if (alpha < 255) {
                    val white = 255 * (255 - alpha)
                    val red = (((pixel ushr 16) and 255) * alpha + white) / 255
                    val green = (((pixel ushr 8) and 255) * alpha + white) / 255
                    val blue = ((pixel and 255) * alpha + white) / 255
                    pixels[index] = (255 shl 24) or (red shl 16) or (green shl 8) or blue
                }
            }
            val source = RGBLuminanceSource(oriented.width, oriented.height, pixels)
            val hints = mapOf(DecodeHintType.TRY_HARDER to true)
            for (candidate in listOf(source, source.invert())) {
                currentCoroutineContext().ensureActive()
                val reader = QRCodeReader()
                try {
                    val text = reader.decode(BinaryBitmap(HybridBinarizer(candidate)), hints).text
                    return if (text.isNullOrBlank()) ScanImageResult.Failure("二维码内容为空，请选择其他图片")
                        else ScanImageResult.Found(text)
                } catch (_: ReaderException) {
                    // 普通和反色两次识别均失败后给出无二维码结果。
                } finally { reader.reset() }
            }
            return ScanImageResult.Failure("未在图片中识别到二维码，请选择清晰的二维码图片")
        } finally { if (oriented !== bitmap) oriented.recycle() }
    } finally { bitmap.recycle() }
}

internal fun orientScanBitmap(bitmap: Bitmap, orientation: Int): Bitmap {
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
        else -> return bitmap
    }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, false)
}

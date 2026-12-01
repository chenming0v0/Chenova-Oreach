// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.scan

import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.chenming0v0.oreach.ui.scan.parseScanServerCode
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 在云端 Android 上执行真实 BitmapFactory / EXIF / ZXing 解码。 */
@RunWith(AndroidJUnit4::class)
class ScanImageDecoderTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun normalAndInvertedQrUseTheExistingServerParser() = runBlocking {
        for (inverted in listOf(false, true)) {
            val bitmap = ScanTestFixtures.qr(inverted = inverted)
            try {
                val found = decodeScanImageBytes(ScanTestFixtures.png(bitmap)) as ScanImageResult.Found
                assertEquals("https://scan.example.invalid", parseScanServerCode(found.raw).url)
            } finally { bitmap.recycle() }
        }
    }

    @Test fun transparentQrUsesWhiteBackground() = runBlocking {
        val original = ScanTestFixtures.qr()
        val bitmap = requireNotNull(original.copy(Bitmap.Config.ARGB_8888, true))
        original.recycle()
        try {
            for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                if (bitmap.getPixel(x, y) == Color.WHITE) bitmap.setPixel(x, y, Color.TRANSPARENT)
            }
            assertTrue(decodeScanImageBytes(ScanTestFixtures.png(bitmap)) is ScanImageResult.Found)
        } finally { bitmap.recycle() }
    }

    @Test fun largeImageIsSampledBeforeQrDecoding() = runBlocking {
        assertEquals(4, scanImageSampleSize(8000, 6000))
        assertEquals(2, scanImageSampleSize(2049, 1000))
        val bitmap = ScanTestFixtures.qr(4096)
        try { assertTrue(decodeScanImageBytes(ScanTestFixtures.png(bitmap)) is ScanImageResult.Found) }
        finally { bitmap.recycle() }
    }

    @Test fun allExifOrientationsKeepTheQrReadable() = runBlocking {
        val bitmap = ScanTestFixtures.qr(640, 480)
        val image = File.createTempFile("scan-exif-", ".jpg", context.cacheDir)
        try {
            for (orientation in 1..8) {
                image.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
                ExifInterface(image.path).apply {
                    setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                    saveAttributes()
                }
                assertTrue("EXIF 方向 $orientation", decodeScanImageBytes(image.readBytes()) is ScanImageResult.Found)
            }
        } finally { bitmap.recycle(); image.delete() }
    }

    @Test fun exifTransformsPlaceAsymmetricPixelsCorrectly() {
        val bitmap = Bitmap.createBitmap(intArrayOf(Color.RED, Color.GREEN, Color.BLUE, Color.WHITE, Color.BLACK, Color.YELLOW),
            2, 3, Bitmap.Config.ARGB_8888)
        try {
            val expectedTopLeft = listOf(Color.RED, Color.GREEN, Color.YELLOW, Color.BLACK, Color.RED, Color.BLACK, Color.YELLOW, Color.GREEN)
            for (orientation in 1..8) {
                val result = orientScanBitmap(bitmap, orientation)
                try {
                    assertEquals(expectedTopLeft[orientation - 1], result.getPixel(0, 0))
                    assertEquals(if (orientation >= 5) 3 else 2, result.width)
                    assertEquals(if (orientation >= 5) 2 else 3, result.height)
                } finally { if (result !== bitmap) result.recycle() }
            }
        } finally { bitmap.recycle() }
    }

    @Test fun blankCorruptAndUnavailableImagesReturnFailures() = runBlocking {
        val blank = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        try { assertTrue(decodeScanImageBytes(ScanTestFixtures.png(blank)) is ScanImageResult.Failure) }
        finally { blank.recycle() }
        assertTrue(decodeScanImageBytes(byteArrayOf(1, 2, 3)) is ScanImageResult.Failure)
        assertTrue(decodeScanImage(context.contentResolver, Uri.parse("content://missing.scan.fixture/image")) is ScanImageResult.Failure)
    }

    @Test fun encodedSizeLimitStopsReadingAndCancellationPropagates() = runBlocking {
        var consumed = 0
        val endless = object : InputStream() {
            override fun read(): Int { consumed++; return 0 }
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int { consumed += length; return length }
        }
        var failed = false
        try { readScanImage(endless) } catch (_: Exception) { failed = true }
        assertTrue(failed)
        assertTrue(consumed <= SCAN_IMAGE_MAX_BYTES + 16 * 1024)
        val cancellation = Job()
        var cancellationReads = 0
        val interrupted = object : InputStream() {
            override fun read(): Int = error("使用有界批量读取")
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                cancellationReads++
                cancellation.cancel()
                return length
            }
        }
        val job = async(cancellation) { readScanImage(interrupted) }
        try { job.await(); fail("读取取消必须继续抛出") } catch (_: CancellationException) { }
        assertEquals(1, cancellationReads)
    }
}

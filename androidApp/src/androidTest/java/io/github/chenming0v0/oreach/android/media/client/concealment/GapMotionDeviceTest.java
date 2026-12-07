// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client.concealment;

import android.graphics.Bitmap;
import android.graphics.Color;
import org.junit.Test;
import static org.junit.Assert.*;

/** 离屏对比外推后的画面与真实后续位置，并检查静止画面和切屏的透明度。 */
public class GapMotionDeviceTest {
    private static final int W = 160, H = 96;

    private static Bitmap shifted(int dx) {
        int[] data = new int[W * H];
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                int sx = x - dx;
                int luma = (int)(125 + 50 * Math.sin(sx * 0.17 + y * 0.19) + 42 * Math.cos(sx * 0.31 - y * 0.07)
                        + 25 * Math.sin(sx * 0.27 + y * 0.29));
                data[y * W + x] = Color.rgb(luma, luma, luma);
            }
        }
        return Bitmap.createBitmap(data, W, H, Bitmap.Config.ARGB_8888);
    }

    @Test public void predictsForwardAndRevealsUnderlyingStaticPixels() {
        try (GapGpu gpu = new GapGpu()) {
            gpu.open();
            Bitmap first = shifted(0), last = shifted(4), truth = shifted(8);
            gpu.estimate(first, last);
            Bitmap overlay = gpu.predict(1f);
            long heldError = 0, predictedError = 0;
            for (int y = 16; y < H - 16; y++) for (int x = 24; x < W - 24; x++) {
                int held = Color.red(last.getPixel(x, y)), target = Color.red(truth.getPixel(x, y));
                int pixel = overlay.getPixel(x, y), alpha = Color.alpha(pixel);
                int predicted = (alpha * Color.red(pixel) + (255 - alpha) * held + 127) / 255;
                heldError += Math.abs(held - target);
                predictedError += Math.abs(predicted - target);
            }
            System.out.println("held_error=" + heldError + " extrapolated_error=" + predictedError);
            assertTrue("外推应比保留原帧更接近真实位置", predictedError < heldError * 0.65);
            gpu.estimate(last, last);
            assertTransparent(gpu.predict(1f));
            Bitmap black = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
            Bitmap white = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
            black.eraseColor(Color.BLACK);
            white.eraseColor(Color.WHITE);
            gpu.estimate(black, white);
            assertTransparent(gpu.predict(1f));
        }
    }

    private static void assertTransparent(Bitmap overlay) {
        int[] pixels = new int[W * H];
        overlay.getPixels(pixels, 0, W, 0, 0, W, H);
        for (int pixel : pixels) assertEquals(0, Color.alpha(pixel));
    }
}

package com.auto.master.capture;

import org.junit.Test;
import java.nio.ByteBuffer;
import static org.junit.Assert.*;

public class CaptureFrameHealthTest {
    private ByteBuffer frame(int width, int height, int stride, int color) {
        ByteBuffer pixels = ByteBuffer.allocate(stride * height);
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            int offset = y * stride + x * 4;
            pixels.put(offset, (byte) color); pixels.put(offset + 1, (byte) color);
            pixels.put(offset + 2, (byte) color); pixels.put(offset + 3, (byte) 255);
        }
        return pixels;
    }
    @Test public void blackCentreDoesNotRejectNormalScreen() {
        ByteBuffer pixels = frame(120, 120, 480, 200);
        int centre = 60 * 480 + 60 * 4;
        pixels.put(centre, (byte) 0); pixels.put(centre + 1, (byte) 0); pixels.put(centre + 2, (byte) 0);
        assertFalse(CaptureFrameHealth.unusable(pixels, 120, 120, 480, 4));
    }
    @Test public void darkThemeWithVisibleContentIsUsable() {
        ByteBuffer pixels = frame(120, 120, 480, 0);
        // Visible title/content away from the centre must keep the frame usable.
        for (int y = 0; y < 16; y++) for (int x = 0; x < 120; x++) pixels.put(y * 480 + x * 4, (byte) 220);
        assertFalse(CaptureFrameHealth.unusable(pixels, 120, 120, 480, 4));
    }
    @Test public void whollyBlackOrTransparentFramesRemainUnusable() {
        assertTrue(CaptureFrameHealth.unusable(frame(120, 120, 480, 0), 120, 120, 480, 4));
        assertTrue(CaptureFrameHealth.unusable(ByteBuffer.allocate(480 * 120), 120, 120, 480, 4));
    }
    @Test public void rowPaddingAndNonzeroBufferPositionDoNotChangePixelInterpretation() {
        ByteBuffer pixels = frame(120, 120, 512, 120); pixels.position(100);
        assertFalse(CaptureFrameHealth.unusable(pixels, 120, 120, 512, 4));
        assertEquals(100, pixels.position());
    }
    @Test public void invalidLayoutOrTruncatedBufferIsRejectedWithoutOutOfBoundsRead() {
        ByteBuffer pixels = frame(120, 120, 480, 200);
        assertTrue(CaptureFrameHealth.unusable(pixels, 120, 120, 1, 4));
        assertTrue(CaptureFrameHealth.unusable(pixels, 120, 120, 480, 3));
        assertTrue(CaptureFrameHealth.unusable(pixels, Integer.MAX_VALUE, 120, 480, 4));
        pixels.limit(20);
        assertTrue(CaptureFrameHealth.unusable(pixels, 120, 120, 480, 4));
    }
}

package com.auto.master.capture;

import java.nio.ByteBuffer;

/** Small allocation-free RGBA sampling; a dark centre alone says nothing about frame health. */
public final class CaptureFrameHealth {
    private CaptureFrameHealth() {}

    public static boolean unusable(ByteBuffer pixels, int width, int height, int rowStride, int pixelStride) {
        if (pixels == null || width < 1 || height < 1 || pixelStride < 4 || rowStride < (long) width * pixelStride) return true;
        long last = (long) (height - 1) * rowStride + (long) (width - 1) * pixelStride + 3;
        if (last >= pixels.limit()) return true;
        // Entirely transparent/near-black samples remain unusable, but a single black pixel is normal.
        for (int gy = 0; gy < 16; gy++) {
            int y = (int) ((long) gy * (height - 1) / 15);
            for (int gx = 0; gx < 16; gx++) {
                int x = (int) ((long) gx * (width - 1) / 15);
                int offset = y * rowStride + x * pixelStride;
                if ((pixels.get(offset + 3) & 255) > 8
                        && ((pixels.get(offset) & 255) >= 10 || (pixels.get(offset + 1) & 255) >= 10
                        || (pixels.get(offset + 2) & 255) >= 10)) return false;
            }
        }
        return true;
    }
}

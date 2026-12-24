package com.flyingcomputer.gndfull;

/** Fit the decoded stream and TX16S LCD into the space above the controls. */
final class DisplayFit {
    final int videoWidth, videoHeight, lcdHeight;
    final boolean bothFull;

    // Allow the square sticks to shrink slightly on tall phones before reducing a display.
    static int panelBudget(int width, int free) {
        int sticks = Math.min(free / 2, Math.round(width * 0.40f));
        return Math.max(2, free - sticks);
    }

    DisplayFit(int width, int available, float aspect, boolean videoFirst, boolean rc) {
        int fullVideo = Math.max(1, Math.round(width / aspect));
        int fullLcd = Math.max(1, Math.round(width * 272f / 480f));
        bothFull = rc && fullVideo + fullLcd <= available;
        int primary = videoFirst ? fullVideo : fullLcd;
        int secondary = videoFirst ? fullLcd : fullVideo;
        int big = bothFull ? primary : Math.min(primary, Math.max(1, Math.round(available * 0.70f)));
        int small = Math.min(Math.max(1, available - big), secondary);
        videoHeight = rc ? (videoFirst ? big : small) : Math.max(1, Math.min(available, fullVideo));
        videoWidth = videoHeight == fullVideo ? width : Math.max(1, Math.min(width, Math.round(videoHeight * aspect)));
        lcdHeight = videoFirst ? small : big;
    }

    static float aspect(int width, int height, int sarWidth, int sarHeight, int rotation) {
        if (width <= 0 || height <= 0) return 16f / 9f;
        float ratio = (float) width / height;
        if (sarWidth > 0 && sarHeight > 0) ratio *= (float) sarWidth / sarHeight;
        if (rotation % 180 != 0) ratio = 1f / ratio;
        return ratio >= 0.1f && ratio <= 10f ? ratio : 16f / 9f;
    }
}

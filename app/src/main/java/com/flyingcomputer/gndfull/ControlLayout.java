package com.flyingcomputer.gndfull;

/** Content coordinates exclude system bars and cutouts. */
final class ControlLayout {
    record Box(int x, int y, int w, int h) {}
    final Box video, lcd, nav, upper, lower, left, right;
    final boolean bothFull;

    static float pixelsPerMm(float xdpi, float ydpi, float density) {
        float fallback = 160f * density;
        float average = (xdpi + ydpi) / 2;
        boolean plausible = average >= 80 && average <= 1000
                && average >= fallback * 0.55f && average <= fallback * 1.8f
                && Math.abs(xdpi - ydpi) <= average * 0.15f;
        return (plausible ? average : fallback) / 25.4f;
    }

    private static Box fit(int x, int y, int w, int h, float ratio) {
        int vh = Math.max(1, Math.min(h, Math.round(w / ratio)));
        int vw = vh == Math.round(w / ratio) ? w : Math.max(1, Math.min(w, Math.round(vh * ratio)));
        return new Box(x + (w - vw) / 2, y + (h - vh) / 2, vw, vh);
    }

    ControlLayout(int w, int h, int keys, int switches, float mm, float aspect, boolean videoFirst) {
        int target = Math.max(1, Math.round(36 * mm));
        int margin = Math.round(3 * mm);
        int stick, edge, bottom;
        if (w > h) {
            // Dedicated thumb zones. The secondary display and switches sit above the sticks.
            int rail = Math.min(Math.round(w * 0.27f), target + 2 * margin);
            rail = Math.max(rail, Math.round(w * 0.18f));
            int center = w - 2 * rail;
            int displayH = Math.max(1, h - keys);
            Box primary = fit(rail, 0, center, displayH, videoFirst ? aspect : 480f / 272);
            nav = new Box(rail, displayH, center, keys);
            int row = Math.min(switches, Math.max(1, h / 6));
            int previewH = Math.min(h / 2, Math.max(2 * row, Math.round(rail * 272f / 480)));
            Box preview = fit(0, 0, rail, previewH, videoFirst ? 480f / 272 : aspect);
            video = videoFirst ? primary : preview;
            lcd = videoFirst ? preview : primary;
            bothFull = false;
            int first = (previewH - 2 * row) / 2;
            upper = new Box(w - rail, first, rail, row);
            lower = new Box(w - rail, first + row, rail, row);
            margin = Math.min(margin, Math.min(rail, h - previewH) / 12);
            stick = Math.min(target, Math.min(rail - 2 * margin, h - previewH - 2 * margin));
            edge = margin;
            bottom = margin;
        } else {
            int free = Math.max(2, h - keys - 2 * switches);
            int reserve = Math.min(free / 2, Math.min(Math.round(w * 0.40f), target + 2 * margin));
            DisplayFit panels = new DisplayFit(w, Math.max(2, free - reserve), aspect, videoFirst, true);
            bothFull = panels.bothFull;
            video = new Box((w - panels.videoWidth) / 2, 0, panels.videoWidth, panels.videoHeight);
            lcd = fit(0, video.h(), w, panels.lcdHeight, 480f / 272);
            int y = video.h() + panels.lcdHeight;
            nav = new Box(0, y, w, keys);
            upper = new Box(0, y + keys, w, switches);
            lower = new Box(0, y + keys + switches, w, switches);
            int room = h - lower.y() - lower.h();
            stick = Math.min(target, Math.min(w / 2, room));
            edge = Math.min(margin, (w - stick * 2) / 4);
            bottom = Math.min(margin, (room - stick) / 2);
        }
        left = new Box(edge, h - bottom - stick, stick, stick);
        right = new Box(w - edge - stick, left.y(), stick, stick);
    }
}

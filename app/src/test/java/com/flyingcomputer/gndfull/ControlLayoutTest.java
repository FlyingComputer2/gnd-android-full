package com.flyingcomputer.gndfull;

import static org.junit.Assert.*;
import org.junit.Test;

public class ControlLayoutTest {
    @Test public void tabletPortraitUsesFullVideoWidth() {
        ControlLayout f = new ControlLayout(960, 1380, 56, 42, 8f, 16f/9, true);
        assertEquals(960, f.video.w());
        assertEquals(540, f.video.h());
        assertEquals(0, f.video.x());
        assertEquals(288, f.left.w());
        assertEquals(24, f.left.x());
        assertEquals(24, 960 - f.right.x() - f.right.w());
        assertEquals(160f/25.4f, ControlLayout.pixelsPerMm(0, 0, 1), 0.001f);
    }

    @Test public void sticksStayAtTheEdgesWhenPriorityChanges() {
        for (int[] size : new int[][]{{1536, 800}, {840, 330}, {720, 280}, {960, 1380}, {709, 1315}}) {
            int w = size[0], h = size[1];
            for (float ratio : new float[]{16f/9, 4f/3, 1f, 9f/16}) {
                ControlLayout a = new ControlLayout(w,h,44,34,8,ratio,true);
                ControlLayout b = new ControlLayout(w,h,44,34,8,ratio,false);
                assertEquals(a.left, b.left);
                assertEquals(a.right, b.right);
                assertEquals(a.left.x(), w - a.right.x() - a.right.w());
                for (ControlLayout f : new ControlLayout[]{a,b}) {
                    ControlLayout.Box[] boxes = {f.video,f.lcd,f.nav,f.upper,f.lower,f.left,f.right};
                    for (ControlLayout.Box x : boxes) {
                        assertTrue(x.x() >= 0 && x.y() >= 0 && x.w() > 0 && x.h() > 0);
                        assertTrue(x.x()+x.w() <= w && x.y()+x.h() <= h);
                        for (ControlLayout.Box y : boxes) if (x != y) {
                            assertTrue(x.x()+x.w() <= y.x() || y.x()+y.w() <= x.x()
                                    || x.y()+x.h() <= y.y() || y.y()+y.h() <= x.y());
                        }
                    }
                    assertTrue(Math.abs(f.video.w() - ratio * f.video.h()) <= 1);
                }
            }
        }
    }
}

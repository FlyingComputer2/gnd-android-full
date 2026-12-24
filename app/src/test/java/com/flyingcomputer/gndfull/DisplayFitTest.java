package com.flyingcomputer.gndfull;

import static org.junit.Assert.*;
import org.junit.Test;

public class DisplayFitTest {
    @Test public void narrowPortraitUsesBothFullWidthsRegardlessOfPreference() {
        // 709x1536 screenshot, 1374 usable pixels after system bars.
        for (boolean first : new boolean[]{true, false}) {
            int free = 1374 - 266;
            DisplayFit f = new DisplayFit(709, DisplayFit.panelBudget(709, free), 16f/9, first, true);
            assertTrue(f.bothFull);
            assertEquals(709, f.videoWidth);
            assertEquals(399, f.videoHeight);
            assertEquals(402, f.lcdHeight);
            assertEquals(307, free - f.videoHeight - f.lcdHeight);
        }
    }

    @Test public void useAllAvailableSpaceBeforeReducingSecondary() {
        DisplayFit full = new DisplayFit(480, 542, 16f/9, true, true);
        assertTrue(full.bothFull);
        DisplayFit almost = new DisplayFit(480, 541, 16f/9, true, true);
        assertFalse(almost.bothFull);
        assertEquals(271, almost.lcdHeight);
        DisplayFit cli = new DisplayFit(480, 120, 16f/9, false, false);
        assertEquals(120, cli.videoHeight);
        assertEquals(213, cli.videoWidth);
    }
}

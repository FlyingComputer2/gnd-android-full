package com.flyingcomputer.gndfull.ui;

import static org.junit.Assert.assertArrayEquals;

import com.flyingcomputer.gndfull.control.ControlSession;
import com.flyingcomputer.gndfull.edgetx.FakeEdgeTxAdapter;
import org.junit.After;
import org.junit.Test;

/** EdgeTX always has the stick positions the screen shows, also after input was blocked. */
public class EdgeTxUiWireTest {
    private final FakeEdgeTxAdapter adapter = new FakeEdgeTxAdapter();
    private final ControlSession session = new ControlSession(adapter);
    private final EdgeTxUiWire wire = new EdgeTxUiWire(session);
    private final GimbalPadView.Listener left = wire.gimbalListener(true);
    private final GimbalPadView.Listener right = wire.gimbalListener(false);

    @After
    public void close() {
        session.close();
    }

    private void expect(int lx, int ly, int rx, int ry) throws Exception {
        Thread.sleep(100);
        assertArrayEquals(new int[] {lx, ly, rx, ry}, adapter.lastInput().sticks());
    }

    @Test
    public void releaseWhileMenuIsOpenCentresBeforeItCloses() throws Exception {
        right.onAxis(1024, 0);
        expect(0, 0, 1024, 0);
        session.setMenuOpen(true);
        right.onRelease();
        expect(0, 0, 0, 0);
        session.setMenuOpen(false);
        expect(0, 0, 0, 0);
    }

    @Test
    public void releaseWithoutFocusCentres() throws Exception {
        right.onAxis(-700, 300);
        session.setInteractive(false);
        right.onRelease();
        session.setInteractive(true);
        expect(0, 0, 0, 0);
    }

    @Test
    public void throttleMovedWhileOffIsUsedAfterPowerOn() throws Exception {
        left.onAxis(0, 610);
        expect(0, 610, 0, 0);
        session.setRadioPower(false);
        Thread.sleep(100);
        left.onAxis(0, 0);
        session.setRadioPower(true);
        expect(0, 0, 0, 0);
    }
}

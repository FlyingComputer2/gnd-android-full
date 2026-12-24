package com.flyingcomputer.gndfull.control;

import com.flyingcomputer.gndfull.edgetx.EdgeTxAdapter;
import com.flyingcomputer.gndfull.edgetx.FakeEdgeTxAdapter;
import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class RadioContinuityTest {
    @Test public void repeatedBackgroundAndReconnectKeepOneRadioAndBlockDriving() throws Exception {
        FakeEdgeTxAdapter fake = new FakeEdgeTxAdapter();
        AtomicInteger starts = new AtomicInteger();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch pumped = new CountDownLatch(4);
        EdgeTxAdapter adapter = (EdgeTxAdapter) Proxy.newProxyInstance(
                EdgeTxAdapter.class.getClassLoader(), new Class<?>[]{EdgeTxAdapter.class},
                (proxy, method, args) -> {
                    Object value = method.invoke(fake, args);
                    if (method.getName().equals("start")) {
                        starts.incrementAndGet();
                        started.countDown();
                    }
                    if (method.getName().equals("copyMixedOutputs")) pumped.countDown();
                    return value;
                });
        try (ControlSession session = new ControlSession(adapter)) {
            assertTrue(started.await(3, TimeUnit.SECONDS));
            for (int i = 0; i < 10; i++) {
                session.onUsbConnected();
                session.requestArm();
                assertEquals(DrivingState.ARMED, session.state());
                session.setInteractive(false);
                session.setForeground(false);
                session.onUsbDisconnected();
                session.onUsbConnected();
                session.requestArm();
                assertEquals(DrivingState.INACTIVE, session.state());
                session.setForeground(true);
                session.setInteractive(true);
                assertEquals(DrivingState.READY, session.state());
            }
            session.setMenuOpen(true);
            session.setInteractive(false);
            session.setInteractive(true);
            assertEquals(DrivingState.INACTIVE, session.state());
            assertTrue(pumped.await(3, TimeUnit.SECONDS));
            assertEquals(1, starts.get());
            assertTrue(fake.radioPowered());
        }
    }
}

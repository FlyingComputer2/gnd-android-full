package com.flyingcomputer.gndfull.transport;

import com.flyingcomputer.gndfull.transport.msp.MspV2;
import com.flyingcomputer.gndfull.transport.rover.RoverParams;
import org.junit.Test;
import static org.junit.Assert.*;

public class RoverParamsTest {
    @Test public void steeringSetWire() {
        RoverParams.Request set = RoverParams.parse("set steer_limit 75");
        MspV2.Frame frame = MspV2.decode(set.wire());
        assertEquals(0x4211, frame.function());
        assertEquals('<', frame.direction());
        assertArrayEquals(new byte[] {58, 0, 0, (byte) 0x96, 0x42}, frame.payload());
        assertEquals("steer_limit=75.0", set.reply(new MspV2.Frame('>', 0x4211, frame.payload())));
        assertFalse(set.matches(new MspV2.Frame('>', 0x4211, new byte[] {6, 0, 0, 0, 0})));
        assertEquals("! rover rejected steer_limit", set.reply(new MspV2.Frame('!', 0x4211, frame.payload())));
    }
    @Test public void getAndSave() {
        RoverParams.Request get = RoverParams.parse("get steer_limit");
        assertArrayEquals(new byte[] {58}, MspV2.decode(get.wire()).payload());
        assertEquals(0x4210, get.function());
        RoverParams.Request save = RoverParams.parse("save");
        assertEquals(0x4212, save.function());
        assertArrayEquals(new byte[0], MspV2.decode(save.wire()).payload());
        assertEquals("ok (saved to NVS)", save.reply(new MspV2.Frame('>', 0x4212, new byte[] {1})));
        assertEquals("! save failed", save.reply(new MspV2.Frame('>', 0x4212, new byte[] {0})));
    }
    @Test public void rejectsInvalid() {
        for (String cmd : new String[] {"set steer_limit NaN", "set steer_limit Infinity", "get nonexistent", "set steer_limit"}) {
            try { RoverParams.parse(cmd); fail(cmd); } catch (IllegalArgumentException expected) {}
        }
    }
}

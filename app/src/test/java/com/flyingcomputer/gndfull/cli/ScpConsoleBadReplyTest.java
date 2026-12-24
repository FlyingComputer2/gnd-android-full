package com.flyingcomputer.gndfull.cli;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.flyingcomputer.gndfull.udpfs.UdpfsClient;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/** A reply without its payload is reported; it must not end the worker thread (and the app). */
public class ScpConsoleBadReplyTest {
    @Test
    public void shortReplyIsAnErrorLine() {
        ScpConsole.Link link =
                new ScpConsole.Link() {
                    private byte[] reply;

                    @Override
                    public boolean isOpen() {
                        return true;
                    }

                    @Override
                    public void drain() {}

                    @Override
                    public boolean send(byte[] request) {
                        reply = new byte[13]; // op, reqid, ret, err; no stat block
                        reply[0] = (byte) (request[0] | 0x80);
                        System.arraycopy(request, 1, reply, 1, 4);
                        return true;
                    }

                    @Override
                    public byte[] receive(long timeoutMs) {
                        byte[] r = reply;
                        reply = null;
                        return r;
                    }
                };
        List<String> out = new ArrayList<>();
        new ScpConsole(link, () -> new File("."), new UdpfsClient.Config()).run("stat /sdcard/x", out::add);
        assertEquals(1, out.size());
        assertTrue(out.get(0), out.get(0).startsWith("! stat: bad reply"));
    }
}

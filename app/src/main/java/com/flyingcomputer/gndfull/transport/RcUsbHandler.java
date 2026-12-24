package com.flyingcomputer.gndfull.transport;

import com.flyingcomputer.gndfull.UsbProxy;
import com.flyingcomputer.gndfull.transport.msp.MspV2;
import com.flyingcomputer.gndfull.transport.rover.GroundLinkFrame;
import com.flyingcomputer.gndfull.transport.rover.RoverTelemFrame;
import java.util.function.Consumer;

/**
 * USB channel 2: bidirectional {@code rc-v1} MSP v2 frames: rover telemetry (0x4220) and the
 * ground's own link frame (0x4230) down, RC up.
 */
public final class RcUsbHandler implements UsbProxy.Handler {
    public interface Listener {
        void onTelemetry(RoverTelemFrame frame);

        /** The ground's rover → ground link counters (grounds without it never call this). */
        default void onGroundLink(GroundLinkFrame frame) {}
    }

    private volatile UsbProxy.Channel channel;
    private volatile Listener listener;
    private volatile Consumer<MspV2.Frame> paramListener;

    public void setParamListener(Consumer<MspV2.Frame> listener) {
        paramListener = listener;
    }

    public boolean isOpen() { return channel != null; }
    private volatile RoverTelemFrame lastTelemetry;

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public RoverTelemFrame lastTelemetry() {
        return lastTelemetry;
    }

    @Override
    public String format() {
        return "rc-v1";
    }

    @Override
    public void onOpen(UsbProxy.Channel sender) {
        channel = sender;
    }

    @Override
    public void onPacket(UsbProxy.Lease packet, UsbProxy.Channel sender) {
        try {
            MspV2.Frame frame = MspV2.decode(packet.payload);
            if (frame == null) {
                return;
            }
            if (frame.function() == GroundLinkFrame.FUNCTION) {
                GroundLinkFrame link = GroundLinkFrame.unpack(frame.payload());
                Listener l = listener;
                if (link != null && l != null) {
                    l.onGroundLink(link);
                }
                return;
            }
            if (frame.function() != RoverTelemFrame.FUNCTION) {
                Consumer<MspV2.Frame> l = paramListener;
                if (l != null && frame.function() >= 0x4210 && frame.function() <= 0x4212) {
                    l.accept(frame);
                }
                return;
            }
            RoverTelemFrame telem = RoverTelemFrame.unpack(frame.payload());
            if (telem == null) {
                return;
            }
            lastTelemetry = telem;
            Listener l = listener;
            if (l != null) {
                l.onTelemetry(telem);
            }
        } finally {
            packet.close();
        }
    }

    @Override
    public void onClose() {
        channel = null;
        lastTelemetry = null;
    }

    /** A session's channel closed; a late one does not detach the session after it. */
    public void onClose(UsbProxy.Channel closed) {
        if (channel == closed) {
            onClose();
        }
    }

    /** RC sticks: only the newest unsent frame is kept. */
    public boolean sendRc(byte[] frame) {
        UsbProxy.Channel c = channel;
        return c != null && c.trySendLatest(frame);
    }

    /** Driving is blocked: an RC frame still waiting for USB must not go out later. */
    public void dropRc() {
        UsbProxy.Channel c = channel;
        if (c != null) {
            c.dropLatest();
        }
    }

    public boolean sendMsp(byte[] frame) {
        UsbProxy.Channel c = channel;
        return c != null && c.trySend(frame);
    }
}

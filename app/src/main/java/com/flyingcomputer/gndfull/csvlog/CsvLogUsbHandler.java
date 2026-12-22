package com.flyingcomputer.gndfull.csvlog;

import com.flyingcomputer.gndfull.UsbProxy;

/**
 * USB channel 6 {@code csv-log-v1} (receive-only): each record is one csv-logger datagram, from
 * the ground itself ({@code gnd.}) or forwarded from the rover ({@code rov.}). The file writing is
 * {@link CsvLogService}.
 */
public final class CsvLogUsbHandler implements UsbProxy.Handler {
    public static final int CHANNEL = 6;
    /** Receive window: a 2 s tick is a burst of about 50 records. */
    public static final int WINDOW = 16;

    private final CsvLogService service;

    public CsvLogUsbHandler(CsvLogService service) {
        this.service = service;
    }

    @Override
    public String format() {
        return "csv-log-v1";
    }

    @Override
    public void onPacket(UsbProxy.Lease packet, UsbProxy.Channel sender) {
        try {
            service.onDatagram(packet.payload);
            service.maintain(android.os.SystemClock.elapsedRealtime());
        } finally {
            packet.close();
        }
    }
}

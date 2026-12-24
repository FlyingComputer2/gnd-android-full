package com.flyingcomputer.gndfull;

import android.media.*;
import android.os.Build;
import android.view.Surface;
import com.flyingcomputer.gndfull.transport.SynchClient;
import com.flyingcomputer.gndfull.video.VideoMetrics;
import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.*;

/**
 * Recovered RTP/H.264 receiver -> Android H.264 decoder -> Surface.
 *
 * For the OSD it also hands each decoded frame's capture stamp to {@link VideoMetrics}: the
 * rover's packer stamps each frame's capture instant as CLOCK_REALTIME (RTP header extension id
 * 2), kept here by RTP timestamp until the AU is queued, then by PTS until the decoder outputs it
 * (ported from gnd-android 5ccf3b6).
 */
public final class VideoReceiver implements UsbProxy.Handler, AutoCloseable {
    static { System.loadLibrary("gndfull_receiver"); }
    private static final String TAG="RoverVideo";
    /** Wait this long before creating a decoder again after one failed. */
    private static final long RETRY_NANOS=1_000_000_000L;
    private final Surface surface;
    private final java.util.function.Consumer<Float> onAspect;
    // Replaced after an error, on the feed path; null while there is none. Guarded by this.
    private Decoder decoder;
    private long failedNanos;
    private boolean running=true;
    private long nativeHandle;
    private boolean needKey=true;
    private long lastPts;
    private final VideoMetrics metrics;
    private final SynchClient clock;
    // Capture CLOCK_REALTIME ns by RTP timestamp, for the AUs being assembled (feed path only).
    private final LinkedHashMap<Long,Long> captureByRtpTs=new LinkedHashMap<>(64,0.75f,false) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long,Long> e) { return size()>64; }
    };
    private long packetTs=-1, previousTs=-1;
    private boolean packetMarker;
    // Capture ns by the PTS the AU was queued with, until the decoder outputs it.
    private final ConcurrentHashMap<Long,Long> captureByPts=new ConcurrentHashMap<>();
    public VideoReceiver(Surface surface) throws Exception {
        this(surface, null, null);
    }
    public VideoReceiver(Surface surface, VideoMetrics metrics, SynchClient clock) throws Exception {
        this(surface, metrics, clock, null);
    }

    private static int value(MediaFormat f, String key, int fallback) {
        return f.containsKey(key) ? f.getInteger(key) : fallback;
    }

    private static float aspect(MediaFormat f) {
        int w = value(f, "width", 0), h = value(f, "height", 0);
        if (f.containsKey("crop-right") && f.containsKey("crop-bottom")) {
            w = f.getInteger("crop-right") - value(f, "crop-left", 0) + 1;
            h = f.getInteger("crop-bottom") - value(f, "crop-top", 0) + 1;
        }
        return DisplayFit.aspect(w, h, value(f, "sar-width", 1), value(f, "sar-height", 1),
                value(f, "rotation-degrees", 0));
    }

    public VideoReceiver(Surface surface, VideoMetrics metrics, SynchClient clock,
            java.util.function.Consumer<Float> onAspect) throws Exception {
        this.metrics = metrics;
        this.clock = clock;
        this.surface = surface;
        this.onAspect = onAspect;
        nativeHandle=nativeCreate();
        if(nativeHandle==0) throw new IllegalStateException("native receiver allocation failed");
        // Without a decoder the session still connects: RC does not depend on video.
        startDecoder();
    }

    /** One MediaCodec and the thread that shows its frames. */
    private final class Decoder {
        final MediaCodec codec;
        final Thread output;
        volatile boolean active=true, failed;
        Decoder() throws java.io.IOException {
            MediaFormat format=MediaFormat.createVideoFormat("video/avc",1920,1080);
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,4*1024*1024);
            if(Build.VERSION.SDK_INT>=30) format.setInteger(MediaFormat.KEY_LOW_LATENCY,1);
            codec=MediaCodec.createDecoderByType("video/avc");
            try { codec.configure(format,surface,null,0); codec.start(); }
            catch(RuntimeException e) { codec.release(); throw e; } // a leaked codec is never given back
            output=new Thread(this::show,"video-display");
            output.start();
        }
        private void show() {
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            while(active) {
                try {
                    int index=codec.dequeueOutputBuffer(info,10000);
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && onAspect != null)
                        onAspect.accept(aspect(codec.getOutputFormat()));
                    if(index>=0) { onDecoded(info.presentationTimeUs); codec.releaseOutputBuffer(index,true); }
                }
                catch(IllegalStateException e) {
                    if(active) android.util.Log.e(TAG,"decoder output",e);
                    failed=true; return; // the feed path replaces this decoder
                }
            }
        }
        void close() {
            active=false;
            try { output.join(1000); } catch(InterruptedException e) { Thread.currentThread().interrupt(); }
            try { codec.stop(); } catch(IllegalStateException e) { /* already in the error state */ }
            codec.release();
        }
    }

    private void startDecoder() {
        needKey=true;
        captureByPts.clear();
        try { decoder=new Decoder(); }
        catch(java.io.IOException | RuntimeException e) { decoderFailed(e); }
    }

    /** Video restarts at the next keyframe with a new decoder; the USB session and RC go on. */
    private void decoderFailed(Exception e) {
        android.util.Log.e(TAG,"video decoder failed; restarting it",e);
        Decoder d=decoder; decoder=null; failedNanos=System.nanoTime(); needKey=true;
        if(d!=null) d.close();
    }
    @Override public String format() { return "rtp-h264-v1"; }
    @Override public synchronized void onPacket(UsbProxy.Lease packet,UsbProxy.Channel sender) {
        try {
            if(metrics!=null) metrics.onRtpPacket();
            if(running && nativeHandle!=0) {
                noteRtp(packet.payload);
                nativeFeed(nativeHandle,packet.payload);
            }
        }
        finally { packet.close(); }
    }
    // RTP timestamp, marker and capture extension (one-byte header 0xBEDE, id 2, 8-byte BE ns).
    private void noteRtp(byte[] p) {
        if(p.length<12) return;
        if(metrics!=null) metrics.onRtpSequence(((p[2]&0xff)<<8)|(p[3]&0xff));
        long ts=((p[4]&0xffL)<<24)|((p[5]&0xffL)<<16)|((p[6]&0xffL)<<8)|(p[7]&0xffL);
        if(ts!=packetTs) { previousTs=packetTs; packetTs=ts; }
        packetMarker=(p[1]&0x80)!=0;
        int off=12+4*(p[0]&0x0f);
        if((p[0]&0x10)==0 || p.length<off+13) return;
        if((p[off]&0xff)!=0xbe || (p[off+1]&0xff)!=0xde) return;
        int id=(p[off+4]&0xff)>>4, len=(p[off+4]&0x0f)+1;
        if(id!=2 || len!=8) return;
        long ns=0;
        for(int i=0;i<8;i++) ns=(ns<<8)|(p[off+5+i]&0xff);
        if(ns>0) captureByRtpTs.put(ts,ns);
    }
    // The depayloader finishes an AU on its marker packet, or on the first packet of the next
    // AU when the marker was lost.
    private long completedAuTs() { return packetMarker ? packetTs : previousTs; }
    // Decoder output thread.
    private void onDecoded(long pts) {
        if(metrics==null) return;
        Long capture=captureByPts.remove(pts);
        long ground=clock==null ? Long.MIN_VALUE : clock.serverNowUs();
        metrics.onFrameDecoded(capture==null ? 0 : capture,System.nanoTime(),ground);
    }
    // Called on the serialized native feed path. Never on the USB reader.
    private void onAccessUnit(byte[] annexB,long pts,boolean key) {
        Long capture=captureByRtpTs.remove(completedAuTs());
        if(decoder!=null && decoder.failed) decoderFailed(new IllegalStateException("decoder output stopped"));
        if(needKey && !key) return;
        if(decoder==null) {
            if(System.nanoTime()-failedNanos<RETRY_NANOS) return;
            startDecoder();
            if(decoder==null) return;
        }
        try { queue(decoder.codec,annexB,pts,key,capture); }
        catch(IllegalStateException e) { decoderFailed(e); }
    }
    private void queue(MediaCodec decoder,byte[] annexB,long pts,boolean key,Long capture) {
        int index=decoder.dequeueInputBuffer(10000);
        if(index<0) { needKey=true; return; }
        ByteBuffer input=decoder.getInputBuffer(index);
        if(input==null || input.capacity()<annexB.length) {
            decoder.queueInputBuffer(index,0,0,0,0); needKey=true; return;
        }
        input.clear(); input.put(annexB);
        lastPts=Math.max(lastPts+1,pts);
        if(capture!=null) {
            if(captureByPts.size()>64) captureByPts.clear(); // decoder dropped frames
            captureByPts.put(lastPts,capture);
        }
        decoder.queueInputBuffer(index,0,annexB.length,lastPts,0); needKey=false;
        if(metrics!=null) metrics.onAccessUnit(key);
    }
    @Override public void close() {
        synchronized(this) {
            if(!running) return; running=false;
            if(nativeHandle!=0) { nativeDestroy(nativeHandle); nativeHandle=0; }
            if(decoder!=null) { decoder.close(); decoder=null; }
        }
    }
    private native long nativeCreate();
    private native void nativeFeed(long handle,byte[] bytes);
    private native void nativeDestroy(long handle);
}

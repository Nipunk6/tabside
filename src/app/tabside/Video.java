package app.tabside;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Plays the H.264 stream with the tablet's video chip, straight onto a surface. */
final class Video {
    interface Listener {
        void ack(int id, long heldMs);
        void needKey();
    }

    private static final class Frame {
        final int id;
        final boolean key;
        final byte[] b;
        final int off, len;
        final long came = SystemClock.uptimeMillis();
        Frame(int id, boolean key, byte[] b, int off, int len) { this.id = id; this.key = key; this.b = b; this.off = off; this.len = len; }
    }

    private final Listener listener;
    private final ExecutorService control = Executors.newSingleThreadExecutor();     // starts and stops happen here, in order
    private Surface surface;            // control thread only, like the next ones
    private MediaFormat format;
    private byte[] avcc;
    private int width, height, failures;
    private volatile Run run;
    volatile int shown, got;
    volatile float delay = -1;          // milliseconds from arrival to the screen

    Video(Listener l) { listener = l; }

    /** Null when the surface goes away. Returns once the decoder has let go of the old one. */
    void setSurface(Surface s) {
        Future<?> f = control.submit(() -> { surface = s; restart(); });
        if (s == null) try { f.get(1500, TimeUnit.MILLISECONDS); } catch (Exception ignored) { }
    }

    void config(int w, int h, byte[] record) {
        Run old = run;
        run = null;                 // frames from here on belong to the new stream
        control.execute(() -> { if (old != null) old.stop(); width = w; height = h; avcc = record; restart(); });
    }

    void frame(int id, boolean key, byte[] b, int off, int len) {
        got++;
        Run r = run;
        if (r == null) listener.ack(id, 0); else r.in.add(new Frame(id, key, b, off, len));
    }

    void revive() { control.execute(this::restart); }

    private void restart() {
        Run old = run;
        run = null;
        if (old != null) old.stop();
        if (surface == null || avcc == null || !surface.isValid()) return;
        // Some video chips do not know every speed option. Ask for all, then for none.
        for (int plain = failures > 3 ? 1 : 0; plain < 2; plain++) {
            MediaCodec c = null;
            try {
                c = MediaCodec.createDecoderByType("video/avc");
                c.configure(format(plain == 1), surface, null, 0);
                c.start();
                run = new Run(c);
                listener.needKey();
                return;
            } catch (Exception e) {
                Log.w("Tabside", "decoder would not start, plain " + plain, e);
                if (c != null) c.release();
            }
        }
        failures++;
    }

    private MediaFormat format(boolean plain) {
        MediaFormat f = MediaFormat.createVideoFormat("video/avc", width, height);
        byte[][] sets = parameterSets(avcc);
        f.setByteBuffer("csd-0", ByteBuffer.wrap(sets[0]));
        f.setByteBuffer("csd-1", ByteBuffer.wrap(sets[1]));
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4 << 20);
        if (plain) return f;
        f.setInteger(MediaFormat.KEY_PRIORITY, 0);                       // real time
        f.setInteger(MediaFormat.KEY_OPERATING_RATE, 120);               // keep the chip clocked up
        if (Build.VERSION.SDK_INT >= 30) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
        f.setInteger("vdec-lowlatency", 1);                              // MediaTek's own name for it, as in the Tab Plus
        return f;
    }

    /** Turns the stream's setup record into the two start-code blocks MediaCodec wants. */
    static byte[][] parameterSets(byte[] a) {
        int n = (a[6] & 255) << 8 | (a[7] & 255), at = 8 + n + 1, m = (a[at] & 255) << 8 | (a[at + 1] & 255);
        byte[] sps = new byte[4 + n], pps = new byte[4 + m];
        sps[3] = pps[3] = 1;
        System.arraycopy(a, 8, sps, 4, n);
        System.arraycopy(a, at + 2, pps, 4, m);
        return new byte[][] {sps, pps};
    }

    /** Writes one picture with start codes in place of lengths. Returns the size, or -1 if it does not fit. */
    static int toStartCodes(byte[] b, int off, int len, ByteBuffer out) {
        if (out.remaining() < len) return -1;
        int at = off, end = off + len, from = out.position();
        while (at + 4 <= end) {
            int n = (b[at] & 255) << 24 | (b[at + 1] & 255) << 16 | (b[at + 2] & 255) << 8 | (b[at + 3] & 255);
            at += 4;
            if (n < 0 || n > end - at) return -1;
            out.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 1).put(b, at, n);
            at += n;
        }
        return out.position() - from;
    }

    private final class Run {
        final MediaCodec codec;
        final LinkedBlockingQueue<Frame> in = new LinkedBlockingQueue<>();
        final long[] came = new long[64];
        final Thread feeder = new Thread(this::feed, "video-in"), drainer = new Thread(this::drain, "video-out");
        volatile boolean alive = true;

        Run(MediaCodec c) {
            codec = c;
            drainer.setPriority(Thread.MAX_PRIORITY);
            feeder.start();
            drainer.start();
        }

        void stop() {
            alive = false;
            feeder.interrupt();
            try { feeder.join(500); drainer.join(500); } catch (InterruptedException ignored) { }
            try { codec.stop(); } catch (RuntimeException ignored) { }
            codec.release();
            for (Frame f; (f = in.poll()) != null; ) listener.ack(f.id, SystemClock.uptimeMillis() - f.came);
        }

        private void failed(RuntimeException e) {
            if (!alive) return;
            alive = false;
            Log.w("Tabside", "decoder stopped", e);
            control.execute(() -> {
                if (run != this) return;
                failures++;
                SystemClock.sleep(150);
                restart();
            });
        }

        private void feed() {
            boolean waitKey = true;
            try {
                while (alive) {
                    Frame f = in.poll(200, TimeUnit.MILLISECONDS);
                    if (f == null) continue;
                    if (waitKey && !f.key) { listener.ack(f.id, 0); continue; }
                    int slot = -1;
                    while (alive && slot < 0) slot = codec.dequeueInputBuffer(20000);
                    if (slot < 0) { listener.ack(f.id, SystemClock.uptimeMillis() - f.came); return; }
                    ByteBuffer buffer = codec.getInputBuffer(slot);
                    int size = -1;
                    if (buffer != null) { buffer.clear(); size = toStartCodes(f.b, f.off, f.len, buffer); }
                    came[f.id & 63] = f.came;
                    if (size < 0) {                 // cannot happen with a sane stream; start afresh if it does
                        codec.queueInputBuffer(slot, 0, 0, f.id * 16667L, 0);
                        waitKey = true;
                        listener.needKey();
                    } else {
                        waitKey = false;
                        codec.queueInputBuffer(slot, 0, size, f.id * 16667L, f.key ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                    }
                    listener.ack(f.id, SystemClock.uptimeMillis() - f.came);
                }
            } catch (InterruptedException ignored) {
            } catch (RuntimeException e) { failed(e); }
        }

        /** Shows the newest finished picture and skips any older ones still waiting. */
        private void drain() {
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int held = -1;
            long time = 0;
            try {
                while (alive) {
                    int slot = codec.dequeueOutputBuffer(info, held >= 0 ? 0 : 20000);
                    if (slot >= 0) {
                        if (held >= 0) codec.releaseOutputBuffer(held, false);
                        held = slot;
                        time = info.presentationTimeUs;
                    } else if (slot == MediaCodec.INFO_TRY_AGAIN_LATER && held >= 0) {
                        codec.releaseOutputBuffer(held, true);
                        held = -1;
                        shown++;
                        failures = 0;
                        long at = came[(int) ((time + 8000) / 16667) & 63];
                        float d = SystemClock.uptimeMillis() - at;
                        if (at > 0 && d < 5000) delay = delay < 0 ? d : delay * 0.9f + d * 0.1f;
                    }
                }
            } catch (RuntimeException e) { failed(e); }
        }
    }

    void close() { control.execute(() -> { surface = null; restart(); }); control.shutdown(); }

}

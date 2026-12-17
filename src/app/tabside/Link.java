package app.tabside;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.ArrayDeque;

/** The connection to the Mac: an encrypted WebSocket that reconnects by itself. */
final class Link {
    interface Listener {
        /** connecting, open, offline, badcode, replaced, stopped or locked. On a background thread. */
        void onState(String state);
        void onMessage(Map<String, Object> m);
        void onFrame(int id, boolean key, byte[] b, int off, int len);
        /** Sound: 48 kHz, stereo, 16 bit. */
        void onSound(byte[] b, int off, int len);
        /** A piece of a file. */
        void onPiece(int id, byte[] b, int off, int len);
        /** Sent first on every connection; goes along with the proof that we know the code. */
        Map<String, Object> hello();
    }

    private static final int MAX_FRAME = 24 << 20;
    private static final int ASK_EVERY = 1000, GIVE_UP = 5000, SILENCE = 4000, HOLD_MOVES = 700;        // milliseconds
    private final Listener listener;
    private final SecureRandom random = new SecureRandom();
    private volatile Session session;

    Link(Listener l) { listener = l; }

    /** Tries the addresses in order, for instance the cable first and then Wi-Fi. */
    synchronized void connect(int port, String code, String... hosts) {
        stop();
        Session s = new Session(hosts, port, code);
        session = s;
        new Thread(s, "link").start();
    }

    synchronized void stop() {
        Session s = session;
        session = null;
        if (s != null) s.end();
    }

    void send(Map<String, Object> m) {
        Session s = session;
        if (s == null || !s.open) return;
        // When the connection is held up, moves would all arrive at once later on, long after they meant anything.
        if (s.late() > HOLD_MOVES && isMove(m)) return;
        // Files wait for everything else, in their own order.
        s.add(plain(m), "file".equals(m.get("t")));
    }

    /** One of many along the way: leaving it out does no harm, as the next one or the end says where things are. */
    static boolean isMove(Map<String, Object> m) {
        Object t = m.get("t"), p = m.get("p");
        return "m".equals(t) || "g".equals(t) || (("s".equals(t) || "z".equals(t)) && (p == null || "c".equals(p) || "C".equals(p)));
    }

    /** To be called often. Asks the Mac for a sign of life, and returns for how many milliseconds the answer has been missing. */
    long beat() {
        Session s = session;
        if (s == null || !s.open) return 0;
        long now = now(), late = s.late();
        if (late > GIVE_UP) { gaveUp = true; s.close(); }       // a new connection gets through sooner than a stuck one recovers
        else if (s.askedAt == 0 && now - s.lastAsked >= ASK_EVERY) {
            s.askedAt = s.lastAsked = now;
            s.add(plain(Json.of("t", "ping", "at", now)), false);
        }
        return late;
    }

    /** How long the latest question and its answer took, in milliseconds. */
    volatile float rtt;
    /** The last connection was dropped because it got stuck. */
    volatile boolean gaveUp;

    private static long now() { return System.nanoTime() / 1000000; }

    void piece(int id, byte[] b, int len) {
        Session s = session;
        if (s == null || !s.open) return;
        byte[] p = new byte[5 + len];
        p[0] = 4;
        for (int i = 0; i < 4; i++) p[1 + i] = (byte) (id >> (8 * i));
        System.arraycopy(b, 0, p, 5, len);
        s.add(p, true);
    }

    /** The address in use, or null. */
    String via() {
        Session s = session;
        return s != null && s.open ? s.host : null;
    }

    /** Drops the connection on purpose; it comes back by itself. */
    void restart() {
        Session s = session;
        if (s != null) s.close();
    }

    private final class Session implements Runnable {
        final String[] hosts;
        final String code;
        final int port;
        volatile String host;
        private final ArrayDeque<byte[]> first = new ArrayDeque<>(), bulk = new ArrayDeque<>();      // guarded by first
        volatile long askedAt, lastAsked;
        volatile boolean open, over;
        volatile Socket socket;

        Session(String[] hosts, int port, String code) { this.hosts = hosts; this.port = port; this.code = code; }

        void add(byte[] b, boolean later) { synchronized (first) { (later ? bulk : first).add(b); first.notify(); } }

        private byte[] next(boolean wait) throws InterruptedException {
            synchronized (first) {
                while (wait && first.isEmpty() && bulk.isEmpty()) first.wait();
                return first.isEmpty() ? bulk.poll() : first.poll();
            }
        }

        long late() { long at = askedAt; return at == 0 ? 0 : now() - at; }

        void close() {
            Socket s = socket;
            try { if (s != null) s.close(); } catch (IOException ignored) { }
        }

        void end() { over = true; open = false; close(); }

        void tell(String state) { if (session == this) listener.onState(state); }

        @Override public void run() {
            double wait = 400;
            while (!over) {
                tell("connecting");
                String why = "offline";
                boolean was = false;
                for (String h : hosts) {
                    host = h;
                    why = once();
                    was = open;
                    open = false;
                    close();
                    if (over) return;
                    if (was || !why.equals("offline")) break;
                }
                tell(why);
                if (why.equals("badcode") || why.equals("replaced") || why.equals("stopped")) return;
                if (was) wait = 400;
                try { Thread.sleep(why.equals("locked") ? 31000 : (long) wait); } catch (InterruptedException e) { return; }
                wait = Math.min(3000, wait * 1.6);
            }
        }

        private String once() {
            Thread writer = null;
            synchronized (first) { first.clear(); bulk.clear(); }       // meant for the connection before
            askedAt = 0;
            try (Socket s = new Socket()) {
                socket = s;
                s.setTcpNoDelay(true);
                s.setSendBufferSize(64 << 10);      // what waits in there cannot be taken back or overtaken
                s.connect(new InetSocketAddress(host, port), 3000);
                s.setSoTimeout(SILENCE);            // the Mac answers a question every second
                OutputStream o = s.getOutputStream();
                byte[] nonce = new byte[16];
                random.nextBytes(nonce);
                o.write(("GET /ws HTTP/1.1\r\nHost: " + host + ":" + port + "\r\nOrigin: http://" + host + ":" + port
                    + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: "
                    + Base64.getEncoder().encodeToString(nonce) + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 1 << 16));
                if (!line(in).contains(" 101 ")) return "offline";
                while (!line(in).isEmpty()) { }

                Crypt rx = null;
                boolean marked = false;
                while (!over) {
                    int head = in.readUnsignedByte(), op = head & 15;
                    long n = in.readUnsignedByte();
                    if (n == 126) n = in.readUnsignedShort();
                    else if (n == 127) n = in.readLong();
                    if ((head & 0x80) == 0 || n < 0 || n > MAX_FRAME) return "offline";      // the Mac never splits messages
                    byte[] b = new byte[(int) n];
                    in.readFully(b);
                    if (op == 8) {
                        int c = n >= 2 ? (b[0] & 255) << 8 | (b[1] & 255) : 0;
                        return c == 4001 ? "badcode" : c == 4002 ? "replaced" : c == 4003 ? "locked" : c == 4004 ? "stopped" : "offline";
                    }
                    if (op == 1 && rx == null) {
                        Map<String, Object> m = Json.parse(new String(b, StandardCharsets.UTF_8));
                        String hex = Json.str(m.get("salt"), "");
                        if (hex.length() != 32) return "offline";
                        marked = Json.num(m.get("clear"), 0) != 0;
                        byte[] salt = new byte[32], mine = new byte[16];
                        for (int i = 0; i < 16; i++) salt[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
                        random.nextBytes(mine);
                        System.arraycopy(mine, 0, salt, 16, 16);
                        Crypt[] pair = Crypt.pair(code, salt);
                        rx = pair[1];
                        Map<String, Object> hello = Json.of("t", "hello");
                        hello.putAll(listener.hello());
                        byte[] sealed = pair[0].seal(plain(hello)), first = Arrays.copyOf(mine, 16 + sealed.length);
                        System.arraycopy(sealed, 0, first, 16, sealed.length);
                        write(o, first);
                        Crypt tx = pair[0];
                        writer = new Thread(() -> writeLoop(o, tx), "link-out");
                        writer.start();
                    } else if (op == 2 && rx != null && n > 0) {
                        if (marked && b[0] == 1) { if (open) deliver(b, 1, b.length - 1); continue; }
                        int skip = marked ? 1 : 0;
                        byte[] p = rx.open(b, skip, b.length - skip);
                        if (!open) { open = true; tell("open"); }
                        deliver(p, 0, p.length);
                    }
                }
            } catch (IOException | GeneralSecurityException | RuntimeException e) {
                return "offline";
            } finally {
                if (writer != null) writer.interrupt();
            }
            return "offline";
        }

        private void deliver(byte[] b, int off, int len) {
            if (session != this || len < 1) return;
            if (b[off] == 1) {
                Map<String, Object> m = Json.parse(new String(b, off + 1, len - 1, StandardCharsets.UTF_8));
                if ("pong".equals(m.get("t"))) { rtt = (float) (now() - Json.num(m.get("at"), 0)); askedAt = 0; }
                else listener.onMessage(m);
            }
            else if (b[off] == 2 && len > 6) {
                int id = (b[off + 2] & 255) | (b[off + 3] & 255) << 8 | (b[off + 4] & 255) << 16 | (b[off + 5] & 255) << 24;
                listener.onFrame(id, (b[off + 1] & 1) != 0, b, off + 6, len - 6);
            } else if (b[off] == 3) listener.onSound(b, off + 1, len - 1);
            else if (b[off] == 4 && len > 5)
                listener.onPiece((b[off + 1] & 255) | (b[off + 2] & 255) << 8 | (b[off + 3] & 255) << 16 | (b[off + 4] & 255) << 24, b, off + 5, len - 5);
        }

        private void writeLoop(OutputStream o, Crypt tx) {
            try {
                // Whatever is waiting leaves together. Many tiny packets are what slow Wi-Fi copes with worst.
                ByteArrayOutputStream together = new ByteArrayOutputStream(4096);
                while (!over) {
                    together.reset();
                    for (byte[] b = next(true); b != null; b = together.size() < 4096 ? next(false) : null) write(together, tx.seal(b));
                    o.write(together.toByteArray());
                }
            } catch (InterruptedException | IOException | GeneralSecurityException e) {
                if (!(e instanceof InterruptedException)) close();
            }
        }

        private void write(OutputStream o, byte[] body) throws IOException {
            byte[] mask = new byte[4];
            random.nextBytes(mask);
            int n = body.length, h = n < 126 ? 2 : 4;
            if (n > 60000) throw new IOException("too long");
            byte[] b = new byte[h + 4 + n];
            b[0] = (byte) 0x82;
            b[1] = (byte) (0x80 | (n < 126 ? n : 126));
            if (h == 4) { b[2] = (byte) (n >> 8); b[3] = (byte) n; }
            System.arraycopy(mask, 0, b, h, 4);
            for (int i = 0; i < n; i++) b[h + 4 + i] = (byte) (body[i] ^ mask[i & 3]);
            o.write(b);
        }
    }

    static byte[] plain(Map<String, Object> m) {
        byte[] text = Json.write(m).getBytes(StandardCharsets.UTF_8), b = new byte[text.length + 1];
        b[0] = 1;
        System.arraycopy(text, 0, b, 1, text.length);
        return b;
    }

    private static String line(DataInputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int c; (c = in.readUnsignedByte()) != '\n'; ) {
            if (c != '\r') b.write(c);
            if (b.size() > 4096) throw new IOException("line too long");
        }
        return new String(b.toByteArray(), StandardCharsets.US_ASCII);
    }

    /** What people type: lower case, dashes, and letters that look like digits. */
    static String cleanCode(String s) {
        return s.toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9]", "").replace('O', '0').replace('I', '1').replace('L', '1');
    }
}

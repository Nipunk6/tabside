package app.tabside;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Sends files to the Mac and takes files from it, one at a time each way. The other half is src/Files.m on the Mac. */
final class Files {
    /** A file to send. */
    interface Source { String name() throws IOException; long size() throws IOException; InputStream open() throws IOException; }
    /** A file being received. */
    interface Target { OutputStream open() throws IOException; void keep() throws IOException; void discard(); }
    interface Host {
        void send(Map<String, Object> m);
        void piece(int id, byte[] b, int len);
        Target target(String name) throws IOException;
        /** Something to show the person. */
        void say(String text);
    }

    private static final int PIECE = 48 * 1024, AHEAD = 4 * PIECE;          // the Mac takes messages up to 64 KB

    private final Host host;
    private final ExecutorService q = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "files"); t.setDaemon(true); return t; });

    // Everything below is used on q only.
    private final ArrayDeque<Source> waiting = new ArrayDeque<>();
    private boolean linked;
    private int nextId, outId, inId;
    private Source sending;
    private InputStream out;
    private String outName, inName;
    private long outSize, sent, inSize, got, saidAt;
    private Target target;
    private OutputStream in;

    Files(Host h) { host = h; }

    void add(Source s) { q.execute(() -> { waiting.add(s); next(); }); }

    /** The link came up or went away. An interrupted file is sent again from its start. */
    void linked(boolean up) {
        q.execute(() -> {
            dropIn();
            if (sending != null) { waiting.addFirst(sending); closeOut(); }
            linked = up;
            next();
        });
    }

    void close() { linked(false); q.shutdown(); }

    private void say(String op, int id) { host.send(Json.of("t", "file", "op", op, "id", id)); }

    private void progress(String text, long done, long all) {
        long now = System.nanoTime() / 1000000;
        if (now - saidAt < 400) return;
        saidAt = now;
        host.say(text + (all > 0 ? " " + done * 100 / all + "%" : ""));
    }

    // ---------- to the Mac ----------

    private void next() {
        while (linked && sending == null && !waiting.isEmpty()) {
            Source s = waiting.poll();
            try {
                outName = s.name();
                outSize = s.size();
                out = s.open();
                if (out == null) throw new IOException("nothing there");
                sending = s;
                sent = 0;
                outId = ++nextId;
                saidAt = 0;
                progress("Sending “" + outName + "” to your Mac…", 0, 0);
                host.send(Json.of("t", "file", "op", "offer", "id", outId, "name", outName, "size", outSize));
            } catch (IOException | RuntimeException e) {
                closeOut();
                host.say("That file could not be read.");
            }
        }
    }

    private void push(long confirmed) {
        byte[] b = new byte[PIECE];
        try {
            while (sent < outSize && sent - confirmed < AHEAD) {
                int want = (int) Math.min(PIECE, outSize - sent), n = 0;
                for (int r; n < want && (r = out.read(b, n, want - n)) > 0; ) n += r;
                if (n < want) throw new IOException("shorter than it said");
                host.piece(outId, b, n);
                sent += n;
            }
            if (confirmed < outSize) progress("Sending “" + outName + "” to your Mac…", confirmed, outSize);
        } catch (IOException | RuntimeException e) {
            say("cancel", outId);
            ended("“" + outName + "” could not be read to the end.");
        }
    }

    private void closeOut() {
        try { if (out != null) out.close(); } catch (IOException ignored) { }
        out = null;
        sending = null;
    }

    private void ended(String text) { closeOut(); host.say(text); next(); }

    // ---------- from the Mac ----------

    private void offer(Map<String, Object> m, int id) {
        if (in != null) { say("no", id); return; }
        inId = id;
        inSize = (long) Json.num(m.get("size"), -1);
        inName = Json.str(m.get("name"), "").replaceAll("[/\\\\:*?\"<>|\\x00-\\x1f]", "-").replaceFirst("^\\.+", "");
        if (inName.length() > 120) inName = inName.substring(inName.length() - 120);
        if (inName.isEmpty()) inName = "From Mac";
        got = 0;
        try {
            if (inSize < 0) throw new IOException("no size");
            target = host.target(inName);
            in = target.open();
            if (in == null) throw new IOException("no room");
        } catch (IOException | RuntimeException e) { refuse(); return; }
        say("go", id);
        if (inSize == 0) finish();
    }

    void piece(int id, byte[] b, int off, int len) {
        q.execute(() -> {
            if (in == null || id != inId) return;
            try {
                if (got + len > inSize) throw new IOException("longer than it said");
                in.write(b, off, len);
                got += len;
            } catch (IOException | RuntimeException e) { refuse(); return; }
            host.send(Json.of("t", "file", "op", "got", "id", id, "n", got));
            if (got == inSize) finish(); else progress("Receiving “" + inName + "”…", got, inSize);
        });
    }

    private void finish() {
        try {
            in.close();
            in = null;
            target.keep();
            target = null;
        } catch (IOException | RuntimeException e) { refuse(); return; }
        say("done", inId);
        host.say("“" + inName + "” from your Mac is in Downloads.");
    }

    private void refuse() { dropIn(); say("no", inId); host.say("“" + inName + "” from your Mac could not be saved."); }

    private void dropIn() {
        try { if (in != null) in.close(); } catch (IOException ignored) { }
        if (target != null) target.discard();
        in = null;
        target = null;
    }

    // ---------- both ----------

    void message(Map<String, Object> m) {
        q.execute(() -> {
            String op = Json.str(m.get("op"), "");
            int id = (int) (long) Json.num(m.get("id"), 0);
            if (op.equals("offer")) offer(m, id);
            else if (op.equals("cancel")) { if (id == inId) dropIn(); }
            else if (sending == null || id != outId) return;
            else if (op.equals("go")) push(0);
            else if (op.equals("got")) push((long) Json.num(m.get("n"), 0));
            else if (op.equals("done")) ended("“" + outName + "” is in your Mac’s Downloads.");
            else if (op.equals("no")) ended("Your Mac could not save “" + outName + "”.");
        });
    }
}

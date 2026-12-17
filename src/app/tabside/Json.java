package app.tabside;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Just enough JSON for the small messages exchanged with the Mac. Numbers are always Double. */
final class Json {
    private final String s;
    private int at;

    private Json(String s) { this.s = s; }

    /** Builds a message from alternating names and values. */
    static Map<String, Object> of(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> parse(String text) {
        Json j = new Json(text);
        Object v = j.value(0);
        if (!(v instanceof Map)) throw new IllegalArgumentException("not an object");
        return (Map<String, Object>) v;
    }

    static double num(Object o, double otherwise) { return o instanceof Double ? (Double) o : otherwise; }
    static String str(Object o, String otherwise) { return o instanceof String ? (String) o : otherwise; }

    private void space() { while (at < s.length() && s.charAt(at) <= ' ') at++; }

    private char next() {
        if (at >= s.length()) throw new IllegalArgumentException("cut short");
        return s.charAt(at++);
    }

    private Object value(int depth) {
        if (depth > 20) throw new IllegalArgumentException("too deep");
        space();
        char c = next();
        if (c == '"') return string();
        if (c == '{') {
            Map<String, Object> m = new LinkedHashMap<>();
            space();
            if (at < s.length() && s.charAt(at) == '}') { at++; return m; }
            while (true) {
                space();
                if (next() != '"') throw new IllegalArgumentException("name expected");
                String k = string();
                space();
                if (next() != ':') throw new IllegalArgumentException("colon expected");
                m.put(k, value(depth + 1));
                space();
                char d = next();
                if (d == '}') return m;
                if (d != ',') throw new IllegalArgumentException("comma expected");
            }
        }
        if (c == '[') {
            List<Object> l = new ArrayList<>();
            space();
            if (at < s.length() && s.charAt(at) == ']') { at++; return l; }
            while (true) {
                l.add(value(depth + 1));
                space();
                char d = next();
                if (d == ']') return l;
                if (d != ',') throw new IllegalArgumentException("comma expected");
            }
        }
        int from = --at;
        while (at < s.length() && ",]} \t\r\n".indexOf(s.charAt(at)) < 0) at++;
        String w = s.substring(from, at);
        if (w.equals("true")) return Boolean.TRUE;
        if (w.equals("false")) return Boolean.FALSE;
        if (w.equals("null")) return null;
        return Double.valueOf(w);
    }

    private String string() {
        StringBuilder b = new StringBuilder();
        while (true) {
            char c = next();
            if (c == '"') return b.toString();
            if (c != '\\') { b.append(c); continue; }
            c = next();
            switch (c) {
                case 'n': b.append('\n'); break;
                case 't': b.append('\t'); break;
                case 'r': b.append('\r'); break;
                case 'b': b.append('\b'); break;
                case 'f': b.append('\f'); break;
                case 'u':
                    if (at + 4 > s.length()) throw new IllegalArgumentException("cut short");
                    b.append((char) Integer.parseInt(s.substring(at, at + 4), 16));
                    at += 4;
                    break;
                default: b.append(c);
            }
        }
    }

    static String write(Map<String, Object> m) {
        StringBuilder b = new StringBuilder("{");
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (b.length() > 1) b.append(',');
            quote(b, e.getKey());
            b.append(':');
            Object v = e.getValue();
            if (v instanceof Number) {
                double d = ((Number) v).doubleValue();
                if (Double.isNaN(d) || Double.isInfinite(d)) b.append('0');
                else if (d == Math.rint(d) && Math.abs(d) < 1e15) b.append((long) d);
                else b.append(d);
            } else if (v instanceof Boolean || v == null) b.append(v);
            else quote(b, v.toString());
        }
        return b.append('}').toString();
    }

    private static void quote(StringBuilder b, String s) {
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < ' ') b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        b.append('"');
    }
}

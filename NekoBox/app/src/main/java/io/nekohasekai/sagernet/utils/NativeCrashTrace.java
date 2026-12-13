package io.nekohasekai.sagernet.utils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Read only the signal and crashing thread's frames from debuggerd/proto/tombstone.proto.
 * Do not export command lines, log buffers, FD paths, registers or process memory. */
final class NativeCrashTrace {
    private static final int LIMIT = 4 * 1024 * 1024;
    static String format(InputStream input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        byte[] chunk = new byte[8192];
        int n;
        while ((n = input.read(chunk, 0, Math.min(chunk.length, LIMIT + 1 - out.size()))) > 0) {
            out.write(chunk, 0, n);
            if (out.size() > LIMIT) return "Android tombstone exceeds diagnostic size limit";
        }
        byte[] data = out.toByteArray();
        Cursor root = new Cursor(data, 0, data.length);
        long tid = -1;
        String signal = "", fdEvent = "";
        while (root.more()) {
            int tag = root.tag();
            if (tag == (6 << 3)) tid = root.number();
            else if (tag == ((10 << 3) | 2)) signal = root.slice().textField(2);
            else if (tag == ((14 << 3) | 2)) fdEvent = fdSummary(root.slice().label(false));
            else root.skip(tag);
        }
        StringBuilder report = new StringBuilder();
        if (!signal.isEmpty()) report.append("signal=").append(signal).append('\n');
        if (!fdEvent.isEmpty()) report.append(fdEvent).append('\n');
        root.pos = 0;
        while (tid >= 0 && root.more()) {
            int tag = root.tag();
            if (tag != ((16 << 3) | 2)) { root.skip(tag); continue; }
            Cursor entry = root.slice(), thread = null;
            long key = -1;
            while (entry.more()) {
                int field = entry.tag();
                if (field == 8) key = entry.number();
                else if (field == 18) thread = entry.slice();
                else entry.skip(field);
            }
            if (key != tid || thread == null) continue;
            report.append("crashingTid=").append(tid).append('\n');
            int frame = 0;
            while (thread.more() && frame < 64) {
                int field = thread.tag();
                if (field != 34) { thread.skip(field); continue; }
                Cursor bt = thread.slice();
                long pc = 0, offset = 0;
                String fn = "", module = "", build = "";
                while (bt.more()) {
                    int f = bt.tag();
                    if (f == 8) pc = bt.number();
                    else if (f == 34) fn = bt.slice().label(false);
                    else if (f == 40) offset = bt.number();
                    else if (f == 50) module = bt.slice().label(true);
                    else if (f == 66) build = bt.slice().label(false);
                    else bt.skip(f);
                }
                report.append('#').append(frame++).append(" pc ").append(Long.toHexString(pc))
                    .append(' ').append(module.isEmpty() ? "?" : module);
                if (!fn.isEmpty()) report.append(" (").append(fn).append('+').append(offset).append(')');
                if (!build.isEmpty()) report.append(" BuildId=").append(build);
                report.append('\n');
            }
            if (frame > 0) return report.toString().trim();
            break;
        }
        return report.append("No crashing-thread backtrace supplied by Android").toString();
    }

    // Only fixed AOSP owner names are exported. Do not include the abort message, pointers or paths.
    private static final String OWNER = "(?:owned by (FILE\\*|DIR\\*|unique_fd|FileInputStream|FileOutputStream|RandomAccessFile|ParcelFileDescriptor|sqlite|ART FdFile|DatagramSocketImpl|SocketImpl|ZipArchive|native_handle_t|Parcel|native object of unknown type|Java object of unknown type) 0x[0-9a-fA-F]{1,16}|unowned)";
    private static final java.util.regex.Pattern CLOSE = java.util.regex.Pattern.compile("attempted to close file descriptor [0-9]{1,10}, expected to be " + OWNER + ", actually " + OWNER);
    private static final java.util.regex.Pattern SWAP = java.util.regex.Pattern.compile("failed to exchange ownership of file descriptor: fd [0-9]{1,10} is " + OWNER + ", was expected to be " + OWNER);
    private static String owner(String s) { return s == null ? "unowned" : s; }
    private static String fdSummary(String s) {
        if (s.startsWith("fdsan: ")) s = s.substring(7);
        java.util.regex.Matcher m = CLOSE.matcher(s);
        if (m.matches()) return "fdsan=close expected=" + owner(m.group(1)) + " actual=" + owner(m.group(2));
        m = SWAP.matcher(s);
        if (m.matches()) return "fdsan=exchange expected=" + owner(m.group(2)) + " actual=" + owner(m.group(1));
        if (s.matches("double-close of file descriptor [0-9]{1,10} detected")) return "fdsan=double-close";
        return "";
    }

    /** Length-delimited views share one bounded buffer, including skipped memory-dump fields. */
    private static final class Cursor {
        final byte[] b; int pos; final int end;
        Cursor(byte[] b, int pos, int end) { this.b = b; this.pos = pos; this.end = end; }
        boolean more() { return pos < end; }
        IOException invalid() { return new IOException("Invalid Android tombstone"); }
        long number() throws IOException {
            long value = 0;
            for (int i = 0; i < 10 && pos < end; i++) {
                int c = b[pos++] & 255;
                if (i == 9 && c > 1) throw invalid();
                value |= (long)(c & 127) << (7 * i);
                if (c < 128) return value;
            }
            throw invalid();
        }
        int tag() throws IOException {
            long v = number(); if (v < 8 || v > 0xffffffffL) throw invalid(); return (int)v;
        }
        Cursor slice() throws IOException {
            long len = number(); if (len < 0 || len > end - pos) throw invalid();
            int start = pos; pos += (int)len; return new Cursor(b, start, pos);
        }
        void skip(int tag) throws IOException {
            int wire = tag & 7;
            if (wire == 0) { number(); return; }
            if (wire == 2) { slice(); return; }
            int size = wire == 1 ? 8 : wire == 5 ? 4 : -1;
            if (size < 0 || size > end - pos) throw invalid(); pos += size;
        }
        String textField(int id) throws IOException {
            while (more()) { int t = tag(); if (t == ((id << 3) | 2)) return slice().label(false); skip(t); }
            return "";
        }
        String label(boolean basename) {
            if (end - pos > 4096) return "";
            String s = new String(b, pos, end - pos, StandardCharsets.UTF_8);
            if (basename) s = s.substring(s.lastIndexOf('/') + 1);
            if (s.length() > 320) s = s.substring(0, 320);
            return s.replaceAll("[\\p{Cntrl}\\p{Cf}]", "?");
        }
    }
}

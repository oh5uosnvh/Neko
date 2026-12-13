package io.nekohasekai.sagernet.utils;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;

public class NativeCrashTraceTest {
    private static byte[] join(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.write(p, 0, p.length);
        return out.toByteArray();
    }
    private static byte[] v(int value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (value >= 128) { out.write(128 | (value & 127)); value >>>= 7; }
        out.write(value); return out.toByteArray();
    }
    private static byte[] message(int field, byte[] payload) {
        return join(v(field * 8 + 2), v(payload.length), payload);
    }
    private static byte[] str(int field, String value) { return message(field, value.getBytes(StandardCharsets.UTF_8)); }
    private static byte[] thread(int tid, String method) {
        byte[] frame = join(v(8), v(8192), str(4, method), str(6, "/private/path/libgojni.so"), str(8, "deadbeef"));
        return message(16, join(message(2, message(4, frame)), v(8), v(tid)));
    }
    @Test public void decodesOnlyCrashingThreadAndSkipsSensitiveSections() throws Exception {
        byte[] root = join(thread(99, "not_this_thread"), thread(42, "probe.run"), v(48), v(42),
            str(14, "untrusted abort message"), message(10, str(2, "SIGABRT")), str(18, "private logs"));
        assertEquals("signal=SIGABRT\ncrashingTid=42\n#0 pc 2000 libgojni.so (probe.run+0) BuildId=deadbeef",
            NativeCrashTrace.format(new ByteArrayInputStream(root)));
    }
    @Test public void exportsOwnerTypesOnlyAndRejectsFreeFormAbortData() throws Exception {
        String[] messages = {"fdsan: attempted to close file descriptor 31, expected to be unowned, actually owned by FileInputStream 0xaabb",
            "failed to exchange ownership of file descriptor: fd 42 is owned by unique_fd 0xaabb, was expected to be unowned",
            "double-close of file descriptor 19 detected",
            "attempted to close file descriptor 31, expected to be unowned, actually owned by FileInputStream 0xaabb/private"};
        String[] expected = {"fdsan=close expected=unowned actual=FileInputStream", "fdsan=exchange expected=unowned actual=unique_fd", "fdsan=double-close", ""};
        for (int i=0; i<messages.length; i++) {
            String r = NativeCrashTrace.format(new ByteArrayInputStream(str(14, messages[i])));
            assertEquals((expected[i].isEmpty() ? "" : expected[i]+"\n") + "No crashing-thread backtrace supplied by Android", r);
        }
    }
    @Test public void rejectsTruncatedInputAndBoundsLargeTrace() throws Exception {
        assertThrows(IOException.class, () -> NativeCrashTrace.format(new ByteArrayInputStream(new byte[]{82, 127})));
        assertTrue(NativeCrashTrace.format(new ByteArrayInputStream(new byte[4*1024*1024+1])).contains("size limit"));
        assertTrue(NativeCrashTrace.format(new ByteArrayInputStream(new byte[0])).contains("No crashing-thread backtrace"));
    }
}

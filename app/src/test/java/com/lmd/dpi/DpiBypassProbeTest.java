package com.lmd.dpi;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * A probe answer counts as complete only when the probe really read it all. TMDB answers with Transfer-Encoding: chunked
 * and no Content-Length (about 18 KB), so a fixed minimum used to take a full catalog answer for a cut and mark the host
 * dead; the terminating zero chunk is the sign of a whole answer.
 */
public class DpiBypassProbeTest {

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    @Test
    public void aFullChunkedAnswerBelowTheMinimumIsComplete() {
        byte[] got = bytes("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n{}\r\n0\r\n\r\n");
        assertTrue(DpiBypass.probeAnswerComplete(got, got.length - 5, -1, true));
    }

    @Test
    public void aChunkedAnswerWithoutTheZeroChunkIsCut() {
        byte[] got = bytes("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n{\"id\":1");
        assertFalse(DpiBypass.probeAnswerComplete(got, got.length - 8, -1, true));
    }

    @Test
    public void aDeclaredLengthDecidesWithoutTheChunk() {
        byte[] got = bytes("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\n{}");
        assertTrue(DpiBypass.probeAnswerComplete(got, got.length - 2, 2, false));
        assertFalse(DpiBypass.probeAnswerComplete(got, got.length - 2, 10, false));
    }

    @Test
    public void withoutAnyLengthMarkerTheMinimumIsTheFallback() {
        byte[] big = new byte[20000];
        byte[] small = new byte[18066];
        assertTrue(DpiBypass.probeAnswerComplete(big, 0, -1, false));
        assertFalse(DpiBypass.probeAnswerComplete(small, 0, -1, false));
    }
}

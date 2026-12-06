package com.lmd.dpi;

import org.junit.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Port rotation of the bypass: a front that is traded must release its number at once, a traded socks port must bring
 * a new front loop (a live loop keeps tunnelling to the number it started with), a port picked outside the standard
 * lanes must still count as ours, and a cached route that names a dead port must not be served.
 */
public class DpiBypassRotationTest {

    /** A loopback port nobody holds now; the caller binds it next. */
    private static int freePort() throws IOException {
        ServerSocket probe = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        int port = probe.getLocalPort();
        probe.close();
        return port;
    }

    @Test
    public void anEphemeralPortOfAnExhaustedLaneIsOurs() throws Exception {
        int index = 1;
        List<ServerSocket> holders = new ArrayList<ServerSocket>();
        try {
            // the whole lane of that strategy is held by "another bypass": base + index + k * STRATEGIES.length,
            // the lane algorithm must fall back to an ephemeral port
            int lanes = DpiBypass.EXTRA_PORT_SPAN / DpiBypass.STRATEGIES.length;
            for (int lane = 0; lane < lanes; lane++) {
                try {
                    holders.add(new ServerSocket(
                            DpiBypass.EXTRA_CONNECT_BASE + index + lane * DpiBypass.STRATEGIES.length,
                            1, InetAddress.getByName("127.0.0.1")));
                } catch (IOException busy) {
                    // a port held elsewhere is just as busy for the bypass
                }
            }
            int picked = DpiBypass.rotateFront(index, 0, false);
            assertNotEquals(0, picked);
            assertTrue("ephemeral " + picked + " must count as our CONNECT front", DpiBypass.isOurConnectPort(picked));
        } finally {
            for (ServerSocket holder : holders) {
                holder.close();
            }
        }
    }

    @Test
    public void aTradedPortIsReleasedAtOnce() throws Exception {
        int first = freePort();
        int second = freePort();
        while (second == first) {
            second = freePort();
        }
        int served = DpiBypass.rotateFront(-1, first, true);
        int rotated = DpiBypass.rotateFront(-1, second, true);
        assertNotEquals(served, rotated);
        // the old listener was closed by the rotation: its number must be bindable right away, not held by a ghost front
        ServerSocket rebind = new ServerSocket(served, 1, InetAddress.getByName("127.0.0.1"));
        rebind.close();
        assertTrue("a retired front is still ours", DpiBypass.isOurConnectPort(served));
    }

    @Test
    public void aRotationWithoutAChangeKeepsOneListener() throws Exception {
        int served = DpiBypass.rotateFront(-1, freePort(), true);
        ServerSocket before = DpiBypass.frontSocket(-1);
        int again = DpiBypass.rotateFront(-1, served, false);
        assertEquals(served, again);
        assertSame("the same pair must not spawn a second listener", before, DpiBypass.frontSocket(-1));
    }

    @Test
    public void aTradedSocksPortRebindsTheFront() throws Exception {
        int served = DpiBypass.rotateFront(-1, freePort(), true);
        int socks = DpiBypass.socksPort();
        ServerSocket before = DpiBypass.frontSocket(-1);
        // ciadpi is down and another bypass took its socks number meanwhile: the old front must not keep tunnelling into it
        ServerSocket foreign = null;
        try {
            foreign = new ServerSocket(socks, 1, InetAddress.getByName("127.0.0.1"));
        } catch (IOException busy) {
            // another process of this machine already holds the port: it stays a busy port all the same
        }
        try {
            int again = DpiBypass.rotateFront(-1, served, true);
            assertNotEquals("a busy socks port must be traded", socks, DpiBypass.socksPort());
            assertEquals("a healthy CONNECT front keeps its number", served, again);
            assertNotSame("the new front must tunnel to the new socks port", before, DpiBypass.frontSocket(-1));
        } finally {
            if (foreign != null) {
                foreign.close();
            }
        }
    }

    @Test
    public void aCachedDecisionWithADeadPortIsProbedAgain() throws Exception {
        boolean allowed = DpiBypass.appProxyAllowed;
        DpiBypass.appProxyAllowed = false; // the probe must stay offline and fast: no app proxy fallback
        try {
            String host = "localhost";
            DpiBypass.Decision stale = new DpiBypass.Decision(
                    new Proxy(Proxy.Type.HTTP, new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 18099)), 60000);
            DpiBypass.cacheDecision(host, stale);
            DpiBypass.Decision again = DpiBypass.decide(host);
            assertNotSame(stale, again);
            assertNull(again.proxy);
        } finally {
            DpiBypass.appProxyAllowed = allowed;
        }
    }
}

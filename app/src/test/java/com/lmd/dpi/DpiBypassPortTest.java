package com.lmd.dpi;

import org.junit.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

/**
 * The ports the bypass starts on: a standard port another app holds (its own ByeDPI) must be traded for a free one,
 * or ciadpi dies at once with 255 and the app takes the whole bypass for dead.
 */
public class DpiBypassPortTest {

    @Test
    public void aPortNobodyHoldsIsKept() throws Exception {
        ServerSocket any = new ServerSocket(0);
        int free = any.getLocalPort();
        any.close();
        assertEquals(free, DpiBypass.freePort(free, "test"));
    }

    @Test
    public void aBusyPortIsTradedForAFreeOne() throws Exception {
        ServerSocket holder = null;
        try {
            holder = new ServerSocket(18080, 1, InetAddress.getByName("127.0.0.1"));
        } catch (IOException alreadyBusy) {
            // another process of this machine already holds the port: it stays a busy port all the same
        }
        int picked = DpiBypass.freePort(18080, "test");
        if (holder != null) holder.close();
        assertNotEquals(18080, picked);
        // the picked port must be bindable right away: the front-end or ciadpi binds it next
        ServerSocket rebind = new ServerSocket(picked, 1, InetAddress.getByName("127.0.0.1"));
        rebind.close();
    }
}

package org.oss_tsukuba.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ErrorLimiterTest {

    private static final long WINDOW = 60 * 1000;

    @Test
    void limitInWindow() {
        ErrorLimiter limiter = new ErrorLimiter(3, WINDOW, 100);
        long now = 1000000;

        assertTrue(limiter.allow("192.0.2.1", now));
        assertTrue(limiter.allow("192.0.2.1", now + 1));
        assertTrue(limiter.allow("192.0.2.1", now + 2));
        assertFalse(limiter.allow("192.0.2.1", now + 3));
        assertFalse(limiter.allow("192.0.2.1", now + WINDOW - 1));
    }

    @Test
    void windowExpires() {
        ErrorLimiter limiter = new ErrorLimiter(1, WINDOW, 100);
        long now = 1000000;

        assertTrue(limiter.allow("192.0.2.1", now));
        assertFalse(limiter.allow("192.0.2.1", now + 1));
        assertTrue(limiter.allow("192.0.2.1", now + WINDOW));
        assertFalse(limiter.allow("192.0.2.1", now + WINDOW + 1));
    }

    @Test
    void addressesAreIndependent() {
        ErrorLimiter limiter = new ErrorLimiter(1, WINDOW, 100);
        long now = 1000000;

        assertTrue(limiter.allow("192.0.2.1", now));
        assertTrue(limiter.allow("192.0.2.2", now));
        assertFalse(limiter.allow("192.0.2.1", now));
        assertEquals(2, limiter.size());
    }

    @Test
    void ipv6AddressesShareThePrefix() {
        ErrorLimiter limiter = new ErrorLimiter(1, WINDOW, 100);
        long now = 1000000;

        assertTrue(limiter.allow("2001:db8:0:1::1", now));
        assertFalse(limiter.allow("2001:db8:0:1:ffff:ffff:ffff:ffff", now));
        assertTrue(limiter.allow("2001:db8:0:2::1", now));
        assertEquals(2, limiter.size());
    }

    @Test
    void keys() {
        assertEquals("192.0.2.1", ErrorLimiter.getKey("192.0.2.1"));
        assertEquals("20010db800000001/64", ErrorLimiter.getKey("2001:db8:0:1::1"));
        assertEquals("20010db800000001/64", ErrorLimiter.getKey("2001:0db8:0000:0001:0:0:0:2"));
        assertEquals("", ErrorLimiter.getKey(null));
    }

    @Test
    void maxEntries() {
        ErrorLimiter limiter = new ErrorLimiter(1, WINDOW, 2);
        long now = 1000000;

        assertTrue(limiter.allow("192.0.2.1", now));
        assertTrue(limiter.allow("192.0.2.2", now));
        // too many addresses.  a new address is not recorded
        assertFalse(limiter.allow("192.0.2.3", now + 1));
        assertEquals(2, limiter.size());
        // a known address is still counted
        assertFalse(limiter.allow("192.0.2.1", now + 1));

        // expired entries are removed
        assertTrue(limiter.allow("192.0.2.3", now + WINDOW));
        assertEquals(1, limiter.size());
    }
}

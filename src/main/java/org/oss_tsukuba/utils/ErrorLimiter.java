package org.oss_tsukuba.utils;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/*
 * Limits the number of errors recorded for each client address.
 *
 * The errors are caused by unauthenticated requests.  Without the limit,
 * anyone can fill the database and the log.  The limit does not reject
 * a request, since many users may share an address such as a login node.
 * It only stops recording.
 */
public class ErrorLimiter {

    private static class Window {
        long start;
        int count;
    }

    private final int limit;

    private final long windowMillis;

    private final int maxEntries;

    private final Map<String, Window> map = new ConcurrentHashMap<>();

    public ErrorLimiter(int limit, long windowMillis, int maxEntries) {
        this.limit = limit;
        this.windowMillis = windowMillis;
        this.maxEntries = maxEntries;
    }

    /* an IPv6 client can use any address in its /64 prefix */
    static String getKey(String ipAddr) {
        if (ipAddr == null) {
            return "";
        }
        if (ipAddr.indexOf(':') < 0) {
            return ipAddr;
        }
        try {
            /* an address literal is not looked up */
            InetAddress addr = InetAddress.getByName(ipAddr);

            if (addr instanceof Inet6Address) {
                byte[] b = addr.getAddress();
                StringBuilder sb = new StringBuilder();

                for (int i = 0; i < 8; i++) {
                    sb.append(String.format("%02x", b[i]));
                }

                return sb.append("/64").toString();
            }

            return addr.getHostAddress();
        } catch (Exception e) {
            return ipAddr;
        }
    }

    /* returns true if the error should be recorded */
    public boolean allow(String ipAddr) {
        return allow(ipAddr, System.currentTimeMillis());
    }

    boolean allow(String ipAddr, long now) {
        String key = getKey(ipAddr);

        if (map.size() >= maxEntries && !map.containsKey(key)) {
            map.entrySet().removeIf(e -> now - e.getValue().start >= windowMillis);

            if (map.size() >= maxEntries) {
                /* too many clients.  do not record until entries expire */
                return false;
            }
        }

        boolean[] allowed = new boolean[1];

        map.compute(key, (k, w) -> {
            if (w == null || now - w.start >= windowMillis) {
                w = new Window();
                w.start = now;
            }
            allowed[0] = w.count < limit;
            if (allowed[0]) {
                w.count++;
            }
            return w;
        });

        return allowed[0];
    }

    int size() {
        return map.size();
    }
}

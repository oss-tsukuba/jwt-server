package org.oss_tsukuba.utils;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

import org.springframework.stereotype.Component;

/**
 * Mutual exclusion per user for reading and updating the stored tokens.
 *
 * With refresh token rotation, a refresh token can be used only once.  The
 * sequence of reading the stored refresh token, refreshing it and storing the
 * new one has to be serialized, otherwise two requests use the same refresh
 * token and the identity provider revokes the tokens.
 */
@Component
public class UserLock {

    private static class Entry {
        final ReentrantLock lock = new ReentrantLock();
        int refs;
    }

    private final Map<String, Entry> entries = new HashMap<String, Entry>();

    public void lock(String user) {
        Entry entry;

        synchronized (entries) {
            entry = entries.computeIfAbsent(user, key -> new Entry());
            entry.refs++;
        }

        entry.lock.lock();
    }

    public void unlock(String user) {
        synchronized (entries) {
            Entry entry = entries.get(user);

            entry.lock.unlock();

            // user names come from unauthenticated requests; do not keep the entries
            if (--entry.refs == 0) {
                entries.remove(user);
            }
        }
    }
}

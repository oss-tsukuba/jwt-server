package org.oss_tsukuba.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.test.util.ReflectionTestUtils;

class UserLockTest {
    @Test
    void removesEntryAfterTheLastUnlock() {
        var userLock = new UserLock();
        var entries = assertInstanceOf(Map.class, ReflectionTestUtils.getField(userLock, "entries"));

        userLock.lock("user1");
        userLock.lock("user1");
        userLock.unlock("user1");
        assertTrue(entries.containsKey("user1"));

        userLock.unlock("user1");
        assertTrue(entries.isEmpty());
    }

    @Test
    @Timeout(30)
    void mutualExclusionForTheSameUser() throws Exception {
        UserLock userLock = new UserLock();
        int threads = 8;
        int loops = 2000;
        int[] counter = new int[1];
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger violations = new AtomicInteger();
        ExecutorService executor = Executors.newFixedThreadPool(threads);

        for (int t = 0; t < threads; t++) {
            executor.execute(() -> {
                for (int i = 0; i < loops; i++) {
                    userLock.lock("user1");
                    try {
                        if (inside.incrementAndGet() != 1) {
                            violations.incrementAndGet();
                        }
                        counter[0]++;
                        inside.decrementAndGet();
                    } finally {
                        userLock.unlock("user1");
                    }
                }
            });
        }
        executor.shutdown();

        assertTrue(executor.awaitTermination(20, TimeUnit.SECONDS));
        assertEquals(0, violations.get());
        assertEquals(threads * loops, counter[0]);
    }

    @Test
    @Timeout(30)
    void anotherUserIsNotBlocked() throws Exception {
        UserLock userLock = new UserLock();
        CountDownLatch done = new CountDownLatch(1);

        userLock.lock("user1");
        try {
            Thread thread = new Thread(() -> {
                userLock.lock("user2");
                userLock.unlock("user2");
                done.countDown();
            });
            thread.start();

            assertTrue(done.await(10, TimeUnit.SECONDS));
        } finally {
            userLock.unlock("user1");
        }
    }

    @Test
    @Timeout(30)
    void sameUserIsBlockedUntilUnlock() throws Exception {
        UserLock userLock = new UserLock();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);

        userLock.lock("user1");
        Thread thread = new Thread(() -> {
            started.countDown();
            userLock.lock("user1");
            userLock.unlock("user1");
            done.countDown();
        });
        thread.start();

        assertTrue(started.await(10, TimeUnit.SECONDS));
        assertFalse(done.await(200, TimeUnit.MILLISECONDS));

        userLock.unlock("user1");

        assertTrue(done.await(10, TimeUnit.SECONDS));
    }
}

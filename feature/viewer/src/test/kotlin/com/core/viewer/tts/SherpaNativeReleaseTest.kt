package com.core.viewer.tts

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Proves neural teardown is queued off the caller thread and does not wait
 * for a lock that synthesis may still hold. No device or native library.
 */
class SherpaNativeReleaseTest {

    @Test
    fun releaseReturnsWhileNativeLockIsHeld() {
        val nativeLock = Any()
        val lockHeld = CountDownLatch(1)
        val allowUnlock = CountDownLatch(1)
        val releaseEntered = CountDownLatch(1)
        val holder = Thread {
            synchronized(nativeLock) {
                lockHeld.countDown()
                assertTrue(allowUnlock.await(5, TimeUnit.SECONDS))
            }
        }
        holder.start()
        try {
            assertTrue(lockHeld.await(5, TimeUnit.SECONDS))
            val startedAt = System.nanoTime()
            scheduleSherpaNativeRelease(
                nativeLock = nativeLock,
                releaseEngine = { releaseEntered.countDown() }
            )
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
            assertTrue("release queued in ${elapsedMs}ms", elapsedMs < 500)
            assertFalse(releaseEntered.await(150, TimeUnit.MILLISECONDS))
        } finally {
            allowUnlock.countDown()
        }
        assertTrue(releaseEntered.await(5, TimeUnit.SECONDS))
        holder.join(5_000)
        assertFalse(holder.isAlive)
    }

    @Test
    fun releaseEngineRunsOffCallerThread() {
        val ranOn = AtomicReference<Thread>()
        val done = CountDownLatch(1)
        scheduleSherpaNativeRelease(
            nativeLock = Any(),
            releaseEngine = {
                ranOn.set(Thread.currentThread())
                done.countDown()
            }
        )
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertNotEquals(Thread.currentThread(), ranOn.get())
        assertEqualsThreadName(ranOn.get())
    }

    @Test
    fun nativeCreateWaitsUntilQueuedReleaseFinishes() {
        val nativeLock = Any()
        val releaseStarted = CountDownLatch(1)
        val allowReleaseFinish = CountDownLatch(1)
        val createEntered = CountDownLatch(1)
        scheduleSherpaNativeRelease(
            nativeLock = nativeLock,
            releaseEngine = {
                releaseStarted.countDown()
                assertTrue(allowReleaseFinish.await(5, TimeUnit.SECONDS))
            }
        )
        assertTrue(releaseStarted.await(5, TimeUnit.SECONDS))
        val creator = Thread {
            SherpaNativeGate.withLock {
                createEntered.countDown()
            }
        }
        creator.start()
        try {
            assertFalse(createEntered.await(200, TimeUnit.MILLISECONDS))
        } finally {
            allowReleaseFinish.countDown()
        }
        assertTrue(createEntered.await(5, TimeUnit.SECONDS))
        creator.join(5_000)
        assertFalse(creator.isAlive)
    }

    private fun assertEqualsThreadName(thread: Thread?) {
        assertTrue(thread?.name == "sherpa-native-teardown")
    }
}

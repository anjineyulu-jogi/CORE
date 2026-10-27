package com.core.viewer.tts

import java.util.concurrent.Executors

/**
 * Serializes sherpa-onnx create/destroy off the main thread.
 * Rotation destroys the reader activity while SherpaNeuralTtsController.release
 * is still unloading the native engine. That unload must not run on the thread
 * that is delivering the relaunch focus event.
 */
internal object SherpaNativeGate {
    private val lock = Any()
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "sherpa-native-teardown").apply { isDaemon = true }
    }

    fun enqueue(block: () -> Unit) {
        executor.execute(block)
    }

    inline fun <T> withLock(block: () -> T): T = synchronized(lock) { block() }
}

/**
 * Returns as soon as the teardown is queued. The engine release runs on the
 * sherpa teardown thread, after the native lock is acquired, so the main thread
 * does not wait for in-flight synthesis or native unload.
 */
internal fun scheduleSherpaNativeRelease(
    nativeLock: Any,
    releaseEngine: () -> Unit,
    afterNativeRelease: () -> Unit = {}
) {
    SherpaNativeGate.enqueue {
        try {
            SherpaNativeGate.withLock {
                synchronized(nativeLock) {
                    releaseEngine()
                }
            }
        } finally {
            afterNativeRelease()
        }
    }
}

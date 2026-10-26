package com.core.viewer.tts

/**
 * Audio chunks for one spoken section.
 * Synthesis appends each chunk as soon as it exists. Playback can take the first
 * chunk before later chunks have been synthesized.
 */
internal class NeuralChunkQueue {
    private val chunks = ArrayDeque<FloatArray>()
    private val lock = Any()
    private var completed = false

    @Volatile
    var sampleRate: Int = 0
        private set

    fun publish(samples: FloatArray, rate: Int) {
        if (samples.isEmpty()) return
        synchronized(lock) {
            if (rate > 0) sampleRate = rate
            chunks.addLast(samples)
        }
    }

    fun markComplete() {
        synchronized(lock) {
            completed = true
        }
    }

    fun isComplete(): Boolean = synchronized(lock) { completed }

    fun hasPending(): Boolean = synchronized(lock) { chunks.isNotEmpty() }

    fun poll(): FloatArray? = synchronized(lock) {
        if (chunks.isEmpty()) null else chunks.removeFirst()
    }

    fun isDrained(): Boolean = synchronized(lock) { completed && chunks.isEmpty() }
}

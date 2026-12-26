package com.sahaj.mobile

// Acquired and released on the main thread. The audio worker only accepts mono frames.
// Cancel freezes the count synchronously, but ownership lasts through AudioRecord.release().
internal class RecorderLease private constructor() {
    @Volatile var running = true
        private set
    @Volatile var frames = 0L
        private set

    @Synchronized fun accept(count: Int): Boolean {
        if (!running || count <= 0) return false
        frames += count
        return true
    }

    @Synchronized fun cancel(): Long {
        running = false
        return frames
    }

    fun released() {
        if (owner === this) owner = null
    }

    companion object {
        private var owner: RecorderLease? = null
        val busy get() = owner != null
        fun acquire(): RecorderLease? = if (busy) null else RecorderLease().also { owner = it }
    }
}

package com.sahaj.mobile

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal const val OUTPUT_CHUNK_BYTES = 640
internal const val OUTPUT_WINDOW = 12
internal const val OUTPUT_MAX_BYTES = 256_000

internal interface GuidanceAudioSink {
    val primingFrames: Int get() = OUTPUT_CHUNK_BYTES
    fun write(bytes: ByteArray, offset: Int): Int
    fun play()
    fun renderedFrames(): Long
    fun release(flush: Boolean)
}

/** Bounded socket ingress, with a single worker owning the audio device. */
internal class GuidancePlayer(
    private val makeSink: () -> GuidanceAudioSink = ::TrackSink,
    private val log: (String) -> Unit = {},
) {
    private data class Chunk(val sequence: Int, val bytes: ByteArray)
    private class Output(
        val binding: GuidanceBinding,
        val source: Any,
        val acceptedAt: Long,
        val ack: (Long, Int) -> Unit,
        val cancel: (Long) -> Unit,
    ) {
        var id = 0L
        var chunks = 0
        var bytes = 0
        var short = false
        var ended = false
        val queue = ArrayDeque<Chunk>()
    }

    private val gate = Any()
    private val worker = ScheduledThreadPoolExecutor(1) { work ->
        Thread(work, "SahajGuidancePlayer").apply { isDaemon = true }
    }.apply {
        setKeepAliveTime(15, TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
    }
    private var active: Output? = null
    private var scheduled = false
    // Worker-owned state
    private var owner: Output? = null
    private var sink: GuidanceAudioSink? = null
    private var pending: Chunk? = null
    private var offset = 0
    private var written = 0L
    private var playing = false
    private var firstRendered = false
    private var lastProgress = 0L

    fun arm(source: Any, binding: GuidanceBinding, ack: (Long, Int) -> Unit, cancel: (Long) -> Unit) {
        synchronized(gate) {
            active?.queue?.clear()
            active = Output(binding, source, System.nanoTime(), ack, cancel)
            schedule()
        }
    }

    fun retire() = synchronized(gate) {
        if (active == null) return@synchronized
        active?.queue?.clear()
        active = null
        schedule()
    }

    fun disconnected(source: Any) = synchronized(gate) {
        if (active?.source === source) retire()
    }

    fun start(source: Any, binding: GuidanceBinding, id: Long) = synchronized(gate) {
        val output = active?.takeIf { it.source === source && it.binding == binding } ?: return@synchronized
        if (output.id == 0L) output.id = id
    }

    fun binary(source: Any, message: ByteArray) {
        if (message.size < 10) return
        val header = ByteBuffer.wrap(message)
        val version = header.get().toInt()
        val kind = header.get().toInt()
        val id = header.int.toLong() and 0xffffffffL
        val sequence = header.int
        synchronized(gate) {
            val output = active?.takeIf { it.source === source && it.id != 0L && it.id == id } ?: return
            val size = header.remaining()
            if (version != 1 || kind != 2 || sequence != output.chunks || output.ended ||
                output.short || size !in 2..OUTPUT_CHUNK_BYTES || size % 2 != 0 ||
                output.bytes + size > OUTPUT_MAX_BYTES || output.queue.size >= OUTPUT_WINDOW
            ) {
                fail(output)
                return
            }
            output.queue.add(Chunk(sequence, message.copyOfRange(10, message.size)))
            output.chunks++
            output.bytes += size
            output.short = size < OUTPUT_CHUNK_BYTES
            schedule()
        }
    }

    fun end(source: Any, binding: GuidanceBinding, id: Long, chunks: Int, bytes: Int) = synchronized(gate) {
        val output = active?.takeIf { it.source === source && it.binding == binding && it.id == id }
            ?: return@synchronized
        if (output.ended || chunks <= 0 || output.chunks != chunks || output.bytes != bytes) {
            fail(output)
        } else {
            output.ended = true
            schedule()
        }
    }

    fun error(source: Any, binding: GuidanceBinding, id: Long?) = synchronized(gate) {
        if (active?.let { it.source === source && it.binding == binding && it.id == (id ?: 0L) } == true) retire()
    }

    // Call while holding gate.
    private fun schedule(delayMs: Long = 0) {
        if (scheduled) return
        scheduled = true
        worker.schedule(::pump, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun fail(output: Output) = synchronized(gate) {
        if (active !== output) return@synchronized
        retire()
        log("Guidance playback failed generation=${output.binding.generation}")
        if (output.id != 0L) output.cancel(output.id)
    }

    private fun current(output: Output) = synchronized(gate) { active === output }

    private fun pump() {
        val output = synchronized(gate) {
            scheduled = false
            active
        }
        if (owner !== output) clear(flush = true)
        if (output == null) return
        try {
            val ready = synchronized(gate) {
                active === output && (sink != null || output.queue.size >= 2 || output.ended)
            }
            if (!ready) return
            val target = sink ?: makeSink().also {
                sink = it
                owner = output
                lastProgress = System.nanoTime()
            }
            if (!current(output)) return
            val chunk = pending ?: synchronized(gate) { output.queue.poll() }.also { pending = it }
            if (chunk != null) {
                if (!current(output)) return
                val count = target.write(chunk.bytes, offset)
                check(count in 0..(chunk.bytes.size - offset) && count % 2 == 0)
                if (count > 0) {
                    offset += count
                    written += count / 2
                    lastProgress = System.nanoTime()
                    if (offset == chunk.bytes.size) {
                        pending = null
                        offset = 0
                        if (current(output)) output.ack(output.id, chunk.sequence)
                    }
                }
            }
            val submittedAll = synchronized(gate) {
                output.ended && output.queue.isEmpty() && pending == null
            }
            if (!playing && (written >= target.primingFrames || submittedAll && written > 0) &&
                current(output)
            ) {
                target.play()
                playing = true
            }
            val rendered = if (playing) target.renderedFrames() else 0
            if (rendered > 0 && !firstRendered && current(output)) {
                firstRendered = true
                log("Guidance playback started generation=${output.binding.generation} accepted_ms=${(System.nanoTime() - output.acceptedAt) / 1_000_000}")
            }
            if (submittedAll && rendered >= written && current(output)) {
                synchronized(gate) { if (active === output) active = null }
                clear(flush = false)
                return
            }
            if (System.nanoTime() - lastProgress > TimeUnit.SECONDS.toNanos(2)) {
                fail(output)
                return
            }
            synchronized(gate) { if (active === output) schedule(5) }
        } catch (_: RuntimeException) {
            fail(output)
        } finally {
            if (!current(output)) clear(flush = true)
        }
    }

    private fun clear(flush: Boolean) {
        val old = sink
        val binding = owner?.binding
        sink = null
        owner = null
        pending = null
        offset = 0
        written = 0L
        playing = false
        firstRendered = false
        try {
            old?.release(flush)
        } catch (_: RuntimeException) {
            log("Guidance audio device release failed")
        }
        if (old != null) log("Guidance playback ${if (flush) "flushed" else "drained"} generation=${binding?.generation}")
    }
}

private class TrackSink : GuidanceAudioSink {
    private val track: AudioTrack
    private var primedFrames = 0
    override val primingFrames: Int
        get() = if (Build.VERSION.SDK_INT >= 31) OUTPUT_CHUNK_BYTES else track.bufferSizeInFrames

    init {
        val minimum = AudioTrack.getMinBufferSize(
            16_000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        check(minimum in 1..7680)
        track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(16_000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(minimum, 1280))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        try {
            check(track.state == AudioTrack.STATE_INITIALIZED)
            if (Build.VERSION.SDK_INT >= 31) track.setStartThresholdInFrames(1)
            check(track.bufferSizeInFrames in 1..3840)
        } catch (failure: RuntimeException) {
            track.release()
            throw failure
        }
    }

    override fun write(bytes: ByteArray, offset: Int): Int {
        val count = track.write(bytes, offset, bytes.size - offset, AudioTrack.WRITE_NON_BLOCKING)
        if (count > 0 && Build.VERSION.SDK_INT < 31) primedFrames += count / 2
        return count
    }

    override fun play() {
        // Older Android versions can require a full native buffer to start a short stream.
        if (Build.VERSION.SDK_INT < 31 && primedFrames < track.bufferSizeInFrames) {
            val silence = ByteArray((track.bufferSizeInFrames - primedFrames) * 2)
            check(track.write(silence, 0, silence.size, AudioTrack.WRITE_NON_BLOCKING) == silence.size)
        }
        track.play()
    }

    override fun renderedFrames() = track.playbackHeadPosition.toLong() and 0xffffffffL

    override fun release(flush: Boolean) {
        try {
            if (flush) {
                track.pause()
                track.flush()
            }
        } finally {
            track.release()
        }
    }
}

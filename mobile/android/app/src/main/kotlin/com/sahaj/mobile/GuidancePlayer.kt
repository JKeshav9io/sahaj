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
private const val TRACK_MAX_BUFFER_BYTES = 7_680
private const val TRACK_MAX_BUFFER_FRAMES = 3_840

private fun failureCategory(error: RuntimeException): String = when (error) {
    is SecurityException -> "security"
    is UnsupportedOperationException -> "unsupported"
    is IllegalArgumentException -> "invalid_argument"
    is IllegalStateException -> "invalid_state"
    else -> "runtime"
}

internal interface GuidanceAudioSink {
    val primingFrames: Int get() = OUTPUT_CHUNK_BYTES
    fun write(bytes: ByteArray, offset: Int): Int
    fun play()
    fun renderedFrames(): Long
    fun release(flush: Boolean)
}

/** Bounded socket ingress, with a single worker owning the audio device. */
internal class GuidancePlayer(
    private val makeSink: (() -> GuidanceAudioSink)? = null,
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
        if (output.id == 0L) {
            output.id = id
            diagnostic(output, "stage=stream_start stream=$id")
        }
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
            val rejection = when {
                version != 1 || kind != 2 -> "header"
                sequence != output.chunks -> "sequence"
                output.ended -> "after_end"
                output.short -> "after_short_chunk"
                size !in 2..OUTPUT_CHUNK_BYTES || size % 2 != 0 -> "chunk_size"
                output.bytes + size > OUTPUT_MAX_BYTES -> "byte_limit"
                output.queue.size >= OUTPUT_WINDOW -> "queue_limit"
                else -> null
            }
            if (rejection != null) {
                fail(output, "stage=ingress reason=$rejection seq=$sequence expected=${output.chunks}" +
                    " bytes=$size total_bytes=${output.bytes} queued=${output.queue.size}")
                return
            }
            if (output.chunks == 0) diagnostic(output, "stage=first_chunk bytes=$size")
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
            fail(output, "stage=stream_end reason=invalid_totals chunks=$chunks bytes=$bytes" +
                " received_chunks=${output.chunks} received_bytes=${output.bytes} ended=${output.ended}")
        } else {
            output.ended = true
            schedule()
        }
    }

    fun error(source: Any, binding: GuidanceBinding, id: Long?) = synchronized(gate) {
        val output = active?.takeIf { it.source === source && it.binding == binding && it.id == (id ?: 0L) }
            ?: return@synchronized
        diagnostic(output, "stage=stream_error")
        retire()
    }

    // Call while holding gate.
    private fun schedule(delayMs: Long = 0) {
        if (scheduled) return
        scheduled = true
        worker.schedule(::pump, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun diagnostic(output: Output, detail: String) =
        log("Guidance audio diagnostic generation=${output.binding.generation} $detail")

    private fun fail(output: Output, detail: String) = synchronized(gate) {
        if (active !== output) return@synchronized
        retire()
        diagnostic(output, detail)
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
        var stage = "sink_create"
        try {
            val ready = synchronized(gate) {
                active === output && (sink != null || output.queue.size >= 2 || output.ended)
            }
            if (!ready) return
            val target = sink ?: (makeSink?.invoke() ?: TrackSink { diagnostic(output, it) }).also {
                sink = it
                owner = output
                lastProgress = System.nanoTime()
            }
            if (!current(output)) return
            val chunk = pending ?: synchronized(gate) { output.queue.poll() }.also { pending = it }
            if (chunk != null) {
                if (!current(output)) return
                stage = "write"
                val count = target.write(chunk.bytes, offset)
                if (count !in 0..(chunk.bytes.size - offset) || count % 2 != 0) {
                    fail(output, "stage=write reason=invalid_result result=$count")
                    return
                }
                if (count > 0) {
                    offset += count
                    written += count / 2
                    lastProgress = System.nanoTime()
                    if (offset == chunk.bytes.size) {
                        pending = null
                        offset = 0
                        stage = "ack"
                        if (current(output)) output.ack(output.id, chunk.sequence)
                    }
                }
            }
            val submittedAll = synchronized(gate) {
                output.ended && output.queue.isEmpty() && pending == null
            }
            stage = "priming"
            if (!playing && (written >= target.primingFrames || submittedAll && written > 0) &&
                current(output)
            ) {
                stage = "play"
                target.play()
                playing = true
            }
            stage = "playback_head"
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
                fail(output, "stage=progress reason=timeout written=$written rendered=$rendered")
                return
            }
            synchronized(gate) { if (active === output) schedule(5) }
        } catch (error: RuntimeException) {
            fail(output, "stage=$stage reason=${failureCategory(error)}")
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

private class TrackSink(diagnostic: (String) -> Unit) : GuidanceAudioSink {
    private val track = initializeTrack(diagnostic)
    private var primedFrames = 0
    override val primingFrames: Int
        get() = if (Build.VERSION.SDK_INT >= 31) OUTPUT_CHUNK_BYTES else track.bufferSizeInFrames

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

private fun initializeTrack(diagnostic: (String) -> Unit): AudioTrack {
    val started = System.nanoTime()
    var stage = "min_buffer_query"
    var minimum: Int? = null
    var requested: Int? = null
    var state: Int? = null
    var threshold: Int? = null
    var frames: Int? = null
    var built: AudioTrack? = null

    fun report(result: String, detail: String = "") = diagnostic(
        "stage=track_init step=$stage result=$result sdk=${Build.VERSION.SDK_INT}" +
            " minimum_bytes=$minimum requested_bytes=$requested state=$state" +
            " threshold_frames=$threshold buffer_frames=$frames" +
            " max_bytes=$TRACK_MAX_BUFFER_BYTES max_frames=$TRACK_MAX_BUFFER_FRAMES" +
            " elapsed_ms=${(System.nanoTime() - started) / 1_000_000}$detail",
    )

    try {
        val minBytes = AudioTrack.getMinBufferSize(
            16_000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        minimum = minBytes
        stage = when {
            minBytes <= 0 -> "min_buffer_result"
            minBytes > TRACK_MAX_BUFFER_BYTES -> "min_buffer_cap"
            else -> "attributes"
        }
        check(minBytes in 1..TRACK_MAX_BUFFER_BYTES)
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        stage = "format"
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(16_000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        stage = "builder"
        val bytes = maxOf(minBytes, 1280)
        requested = bytes
        val track = AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
            .setBufferSizeInBytes(bytes).setTransferMode(AudioTrack.MODE_STREAM).build()
        built = track
        stage = "state"
        state = track.state
        check(state == AudioTrack.STATE_INITIALIZED)
        if (Build.VERSION.SDK_INT >= 31) {
            stage = "start_threshold"
            threshold = track.setStartThresholdInFrames(1)
        }
        stage = "buffer_frames_query"
        val bufferFrames = track.bufferSizeInFrames
        frames = bufferFrames
        stage = "buffer_frames_cap"
        check(bufferFrames in 1..TRACK_MAX_BUFFER_FRAMES)
        stage = "ready"
        report("ok")
        return track
    } catch (error: RuntimeException) {
        val cleanup = if (built == null) "no_track" else try {
            built.release()
            "released"
        } catch (releaseError: RuntimeException) {
            "failed_${failureCategory(releaseError)}"
        }
        report("failed", " reason=${failureCategory(error)} cleanup=$cleanup")
        throw error
    }
}

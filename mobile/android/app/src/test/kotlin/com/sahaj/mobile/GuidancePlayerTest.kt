package com.sahaj.mobile

import java.nio.ByteBuffer
import java.util.Properties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Test

class GuidancePlayerTest {
    private val fixture = Properties().apply {
        checkNotNull(GuidancePlayerTest::class.java.getResourceAsStream("/settings-guidance-v1.properties"))
            .use(::load)
    }
    private val binding = GuidanceBinding(
        fixture.getProperty("session_id"), fixture.getProperty("epoch").toLong(),
        fixture.getProperty("turn_id").toLong(), fixture.getProperty("goal_revision").toLong(),
        fixture.getProperty("screen_revision").toLong(), fixture.getProperty("generation").toLong(),
    )
    private val source = Any()
    private val acks = LinkedBlockingQueue<Int>()
    private val cancels = LinkedBlockingQueue<Long>()
    private val short = fixture.getProperty("output_chunk_hex").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private open class Sink : GuidanceAudioSink {
        val rendered = AtomicLong(0)
        val released = LinkedBlockingQueue<Boolean>()
        override fun write(bytes: ByteArray, offset: Int) = bytes.size - offset
        override fun play() = Unit
        override fun renderedFrames() = rendered.get()
        override fun release(flush: Boolean) { released.add(flush) }
    }

    private fun arm(player: GuidancePlayer, connection: Any = source, turn: GuidanceBinding = binding) {
        player.arm(connection, turn, { _, sequence -> acks.add(sequence) }, { cancels.add(it) })
    }

    @Test fun writesInOrderAndWaitsForRenderedTailBeforeRelease() {
        val offsets = LinkedBlockingQueue<Int>()
        val sink = object : Sink() {
            var writes = 0
            override fun write(bytes: ByteArray, offset: Int): Int {
                offsets.add(offset)
                return when (writes++) {
                    0 -> 0
                    1 -> 2
                    else -> bytes.size - offset
                }
            }
        }
        val player = GuidancePlayer({ sink })
        arm(player)
        player.start(source, binding, 1)
        player.binary(source, short)
        player.end(source, binding, 1, 1, 4)
        assertEquals(0, acks.poll(1, TimeUnit.SECONDS))
        assertEquals(listOf(0, 0, 2), listOf(offsets.remove(), offsets.remove(), offsets.remove()))
        sink.rendered.set(1)
        assertNull(sink.released.poll(40, TimeUnit.MILLISECONDS))
        sink.rendered.set(2)
        assertEquals(false, sink.released.poll(1, TimeUnit.SECONDS))
    }

    @Test fun invalidationFlushesAnInFlightWriteAndBlocksOldFramesAfterReplacement() {
        val writing = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val old = object : Sink() {
            override fun write(bytes: ByteArray, offset: Int): Int {
                writing.countDown()
                check(resume.await(2, TimeUnit.SECONDS))
                return super.write(bytes, offset)
            }
        }
        val next = Sink()
        val sinks = ArrayDeque(listOf(old, next))
        val player = GuidancePlayer({ sinks.removeFirst() })
        arm(player)
        player.start(source, binding, 1)
        player.binary(source, short)
        player.end(source, binding, 1, 1, 4)
        assertTrue(writing.await(1, TimeUnit.SECONDS))
        player.retire()
        resume.countDown()
        assertEquals(true, old.released.poll(1, TimeUnit.SECONDS))
        player.binary(source, short)
        val replacement = binding.copy(generation = binding.generation + 1)
        val otherSocket = Any()
        arm(player, otherSocket, replacement)
        player.start(otherSocket, replacement, 1)
        player.binary(source, short)
        player.end(source, binding, 1, 1, 4)
        assertNull(acks.poll(40, TimeUnit.MILLISECONDS))
        player.binary(otherSocket, short)
        player.end(otherSocket, replacement, 1, 1, 4)
        assertEquals(0, acks.poll(1, TimeUnit.SECONDS))
        player.disconnected(otherSocket)
        assertEquals(true, next.released.poll(1, TimeUnit.SECONDS))
    }

    @Test fun sinkCreationFailureIsDiagnosedWithoutExceptionText() {
        val logs = LinkedBlockingQueue<String>()
        val player = GuidancePlayer(
            { throw IllegalArgumentException("test-only sensitive detail") },
            { logs.add(it) },
        )
        arm(player)
        player.start(source, binding, 1)
        player.binary(source, short)
        player.end(source, binding, 1, 1, 4)
        assertEquals(1L, cancels.poll(1, TimeUnit.SECONDS))
        assertTrue(logs.any { "stage=sink_create reason=invalid_argument" in it })
        assertTrue(logs.none { "sensitive detail" in it || "playback flushed" in it })
        assertTrue(acks.isEmpty())
    }

    @Test fun aSequenceGapCancelsCurrentOutputAndLateFramesDoNotReviveIt() {
        val logs = LinkedBlockingQueue<String>()
        val player = GuidancePlayer({ error("Invalid audio must never open the device") }, { logs.add(it) })
        val outOfOrder = ByteBuffer.wrap(short.copyOf()).putInt(6, 1).array()
        arm(player)
        player.start(source, binding, 1)
        player.binary(source, outOfOrder)
        assertEquals(1L, cancels.poll(1, TimeUnit.SECONDS))
        assertTrue(logs.any { "stage=ingress reason=sequence" in it })
        assertTrue(logs.none { "stage=sink_create" in it })
        player.binary(source, short)
        assertTrue(acks.isEmpty())
    }
}

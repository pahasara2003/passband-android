package com.example.bandscope

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class RecordingTest {
    private fun wav(bits: Int = 8, extra: Boolean = false): ByteArray {
        val b = ByteBuffer.allocate(80).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(0).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(1_024_000).putInt(0).putShort(2).putShort(bits.toShort())
        if (extra) b.put("auxi".toByteArray()).putInt(3).put(ByteArray(4)) // odd sizes are padded
        b.put("data".toByteArray()).putInt(2).put(byteArrayOf(7, 9))
        return b.array().copyOf(b.position())
    }

    @Test fun headerStopsAtTheFirstSample() {
        for (extra in listOf(false, true)) {
            val s = ByteArrayInputStream(wav(extra = extra))
            assertEquals(1_024_000, readWavHeader(s))
            assertEquals(7, s.read())
        }
    }

    @Test fun unsupportedFilesAreRefused() {
        assertThrows(IOException::class.java) { readWavHeader(ByteArrayInputStream(wav(bits = 16))) }
        assertThrows(IOException::class.java) { readWavHeader(ByteArrayInputStream(ByteArray(100))) }
        assertThrows(IOException::class.java) { readWavHeader(ByteArrayInputStream(wav().copyOf(30))) }
    }

    @Test fun centreComesFromTheFileName() {
        assertEquals(137_800_000L, recordingCenter("baseband_137800000Hz_12-00-00_01-01-2026.wav"))
        assertNull(recordingCenter("pass.wav"))
    }
}

package com.example.bandscope.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class DspTest {

    @Test
    fun fftPeaksAtToneBin() {
        val n = 1024
        val re = FloatArray(n) { cos(2 * PI * 100 * it / n).toFloat() }
        val im = FloatArray(n) { sin(2 * PI * 100 * it / n).toFloat() }
        Fft(n).transform(re, im)
        val peak = (0 until n).maxBy { re[it] * re[it] + im[it] * im[it] }
        assertEquals(100, peak)
    }

    /** Feeds 0.4 s of u8 IQ built from [phaseAt]/[ampAt] and returns the audio pitch in Hz and its peak. */
    private fun demod(mode: Mode, fs: Int, offset: Double, ampAt: (Double) -> Double, phaseAt: (Double) -> Double): Pair<Double, Float> {
        val audio = ArrayList<Float>()
        val frames = ArrayList<FloatArray>()
        val dsp = Dsp({ b, n -> for (i in 0 until n) audio += b[i] }, { f, _ -> frames += f })
        dsp.sampleRate = fs; dsp.mode = mode; dsp.bandwidth = mode.defaultBw; dsp.offsetHz = offset
        dsp.fftSize = 2048; dsp.volume = 1f
        val total = (fs * 0.4).toInt()
        val block = ByteArray(1 shl 15)
        var k = 0
        while (k < total) {
            for (j in 0 until block.size / 2) {
                val t = (k + j).toDouble() / fs
                val a = ampAt(t); val ph = phaseAt(t)
                block[2 * j] = (127.5 + 120 * a * cos(ph)).toInt().toByte()
                block[2 * j + 1] = (127.5 + 120 * a * sin(ph)).toInt().toByte()
            }
            dsp.process(block, block.size)
            k += block.size / 2
        }
        assertTrue("spectrum frames", frames.size > 5)
        val tail = audio.drop(AUDIO_RATE / 10) // skip filter and AGC settling
        var crossings = 0
        for (i in 1 until tail.size) if ((tail[i - 1] < 0) != (tail[i] < 0)) crossings++
        return crossings / 2.0 / (tail.size.toDouble() / AUDIO_RATE) to tail.maxOf { abs(it) }
    }

    @Test
    fun wfmRecoversTone() {
        val off = 300_000.0
        // phase of a carrier at +off with 50 kHz deviation by a 1 kHz tone
        val (pitch, peak) = demod(Mode.WFM, 2_400_000, off, { 1.0 }) { t -> 2 * PI * off * t + 50.0 * sin(2 * PI * 1000 * t) }
        assertEquals(1000.0, pitch, 30.0)
        assertTrue("audible: $peak", peak > 0.1f)
    }

    @Test
    fun nfmRecoversTone() {
        val off = -150_000.0
        val (pitch, _) = demod(Mode.NFM, 2_048_000, off, { 1.0 }) { t -> 2 * PI * off * t + 3.0 * sin(2 * PI * 1000 * t) }
        assertEquals(1000.0, pitch, 30.0)
    }

    @Test
    fun amRecoversTone() {
        val off = 100_000.0
        val (pitch, peak) = demod(Mode.AM, 2_400_000, off, { t -> 0.5 + 0.25 * sin(2 * PI * 800 * t) }) { t -> 2 * PI * off * t }
        assertEquals(800.0, pitch, 30.0)
        assertTrue("audible: $peak", peak > 0.1f)
    }

    @Test
    fun usbAndLsbPickTheirSide() {
        val off = 50_000.0
        val (usb, _) = demod(Mode.USB, 2_400_000, off, { 0.5 }) { t -> 2 * PI * (off + 1200) * t }
        assertEquals(1200.0, usb, 30.0)
        val (lsb, _) = demod(Mode.LSB, 2_400_000, off, { 0.5 }) { t -> 2 * PI * (off - 900) * t }
        assertEquals(900.0, lsb, 30.0)
    }
}

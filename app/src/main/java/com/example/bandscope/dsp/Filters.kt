package com.example.bandscope.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** In-place radix-2 complex FFT. */
class Fft(val n: Int) {
    init {
        require(n >= 2 && n and (n - 1) == 0) { "FFT size must be a power of two" }
    }

    private val cosT = FloatArray(n / 2) { cos(-2 * PI * it / n).toFloat() }
    private val sinT = FloatArray(n / 2) { sin(-2 * PI * it / n).toFloat() }
    private val rev = IntArray(n).also { r ->
        val bits = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) r[i] = Integer.reverse(i) ushr (32 - bits)
    }

    fun transform(re: FloatArray, im: FloatArray) {
        for (i in 0 until n) {
            val j = rev[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            var start = 0
            while (start < n) {
                var k = 0
                for (j in start until start + half) {
                    val l = j + half
                    val wr = cosT[k]; val wi = sinT[k]
                    val tr = re[l] * wr - im[l] * wi
                    val ti = re[l] * wi + im[l] * wr
                    re[l] = re[j] - tr; im[l] = im[j] - ti
                    re[j] += tr; im[j] += ti
                    k += step
                }
                start += size
            }
            size *= 2
        }
    }
}

/** Blackman-windowed sinc low-pass. [cutoff] is a fraction of the sample rate (0..0.5), [count] is odd. */
fun lowpassTaps(count: Int, cutoff: Double): FloatArray {
    val m = count - 1
    val taps = DoubleArray(count) { i ->
        val x = i - m / 2.0
        val sinc = if (x == 0.0) 2 * cutoff else sin(2 * PI * cutoff * x) / (PI * x)
        sinc * (0.42 - 0.5 * cos(2 * PI * i / m) + 0.08 * cos(4 * PI * i / m))
    }
    val sum = taps.sum()
    return FloatArray(count) { (taps[it] / sum).toFloat() }
}

/** Odd tap count near [ideal], kept inside [min]..[max]. */
fun oddTaps(ideal: Double, min: Int, max: Int): Int = ideal.toInt().coerceIn(min, max) or 1

/**
 * Complex-input FIR with optional decimation. [ti] null means real taps.
 * Zero taps are skipped, so a half-band filter costs half.
 */
class ComplexFir(private val tr: FloatArray, private val ti: FloatArray?, private val decim: Int = 1) {
    private val n = tr.size
    private val idx = (0 until n).filter { abs(tr[it]) > 1e-7f || (ti != null && abs(ti[it]) > 1e-7f) }.toIntArray()
    // Doubled delay line, so the newest n samples are always contiguous
    private val bufR = FloatArray(2 * n)
    private val bufI = FloatArray(2 * n)
    private var pos = 0
    private var phase = 0
    var outR = 0f; private set
    var outI = 0f; private set

    /** Push one sample; true when a new output is ready in [outR]/[outI]. */
    fun push(r: Float, i: Float): Boolean {
        bufR[pos] = r; bufR[pos + n] = r
        bufI[pos] = i; bufI[pos + n] = i
        if (++pos == n) pos = 0
        if (++phase < decim) return false
        phase = 0
        val base = pos + n - 1 // newest sample
        var sr = 0f
        var si = 0f
        if (ti == null) {
            for (k in idx) {
                val h = tr[k]
                sr += h * bufR[base - k]; si += h * bufI[base - k]
            }
        } else {
            for (k in idx) {
                val hr = tr[k]; val hi = ti[k]
                val xr = bufR[base - k]; val xi = bufI[base - k]
                sr += hr * xr - hi * xi; si += hr * xi + hi * xr
            }
        }
        outR = sr; outI = si
        return true
    }
}

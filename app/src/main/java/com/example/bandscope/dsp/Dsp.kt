package com.example.bandscope.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class Mode(val defaultBw: Int, val minBw: Int, val maxBw: Int, val defaultStep: Int, val ifTarget: Int) {
    WFM(200_000, 80_000, 250_000, 100_000, 200_000),
    NFM(12_500, 5_000, 25_000, 12_500, 32_000),
    AM(10_000, 3_000, 20_000, 5_000, 32_000),
    USB(2_800, 1_000, 4_000, 100, 16_000),
    LSB(2_800, 1_000, 4_000, 100, 16_000),
    CW(500, 100, 1_500, 10, 16_000),
}

const val AUDIO_RATE = 48_000
const val SQUELCH_OFF = -120f
private const val CW_PITCH = 700.0
private const val HALFBAND_TAPS = 63
private const val SPECTRUM_FPS = 30
private const val DC_ALPHA = 1e-4f

/**
 * Pure receive chain for unsigned 8-bit interleaved IQ (the rtl_tcp stream):
 * spectrum frames, plus mix to the VFO, half-band decimation, channel filter, demod and 48 kHz audio.
 * Setters are called from the UI thread; [process] runs on the network thread.
 */
class Dsp(
    private val onAudio: (FloatArray, Int) -> Unit,
    private val onSpectrum: (db: FloatArray, levelDb: Float) -> Unit,
) {
    @Volatile var sampleRate = 2_400_000
    @Volatile var offsetHz = 0.0
    @Volatile var mode = Mode.WFM
    @Volatile var bandwidth = Mode.WFM.defaultBw
    @Volatile var squelchDb = SQUELCH_OFF
    @Volatile var volume = 0.6f
    @Volatile var fftSize = 4096
    @Volatile var averaging = 0.5f
    /** Set after changing mode, bandwidth, sample rate or FFT size; the chain rebuilds at the next block. */
    @Volatile var dirty = true

    /** Spectrum frames to drop: after a retune the samples still in flight belong to the old frequency. */
    @Volatile var skipFrames = 0
    /** Drop every frame while the tuner is moving. */
    @Volatile var holdSpectrum = false

    var ifRate = 0.0; private set

    // Configured snapshot
    private var cm = Mode.WFM
    private var stages = emptyArray<ComplexFir>()
    private lateinit var channel: ComplexFir
    private lateinit var audioFir: ComplexFir
    private var fmScale = 0f
    private var deemphA = 0f
    private var agcAttack = 0f
    private var agcDecay = 0f
    private var amK = 0f
    private var levelK = 0f
    private var bfoStepC = 1f
    private var bfoStepS = 0f
    private var resStep = 1.0

    // Running state
    private var ncoC = 1f; private var ncoS = 0f
    private var dcI = 0f; private var dcQ = 0f
    private var lastR = 0f; private var lastI = 0f
    private var deemph = 0f
    private var agcPeak = 0.01f
    private var amDc = 0f
    private var levelPow = 0f
    private var bfoC = 1f; private var bfoS = 0f
    private var resT = 0.0
    private var resPrev = 0f
    private var vol = 0f
    private var sqPow = 0f
    private val out = FloatArray(1024)
    private var outN = 0

    // Spectrum
    private var fft = Fft(4096)
    private var ringR = FloatArray(0); private var ringI = FloatArray(0)
    private var ringPos = 0
    private var win = FloatArray(0)
    private var fRe = FloatArray(0); private var fIm = FloatArray(0)
    private var avg = FloatArray(0)
    private var fresh = true
    private var norm = 0f
    private var sinceFft = 0
    private var fftInterval = 1

    private fun reconfigure() {
        val fs = sampleRate.toDouble()
        cm = mode

        var rate = fs
        val half = lowpassTaps(HALFBAND_TAPS, 0.25)
        val st = ArrayList<ComplexFir>()
        while (rate / 2 >= cm.ifTarget) {
            st += ComplexFir(half, null, 2); rate /= 2
        }
        stages = st.toTypedArray()
        ifRate = rate

        val bw = bandwidth.coerceIn(cm.minBw, min(cm.maxBw, (0.8 * rate).toInt())).toDouble()
        val (lo, hi) = when (cm) {
            Mode.USB -> 0.0 to bw
            Mode.LSB -> -bw to 0.0
            else -> -bw / 2 to bw / 2
        }
        val n = oddTaps(5.5 * rate / max(bw * 0.2, 300.0), 31, 401)
        val base = lowpassTaps(n, (hi - lo) / 2 / rate)
        val shift = (lo + hi) / 2 / rate
        channel = if (shift == 0.0) ComplexFir(base, null) else {
            val mid = (n - 1) / 2.0
            ComplexFir(
                FloatArray(n) { (base[it] * cos(2 * PI * shift * (it - mid))).toFloat() },
                FloatArray(n) { (base[it] * sin(2 * PI * shift * (it - mid))).toFloat() },
            )
        }

        val audioCut = when (cm) {
            Mode.WFM -> 15_000.0
            Mode.NFM -> 4_000.0
            Mode.AM -> bw / 2
            Mode.USB, Mode.LSB -> bw
            Mode.CW -> CW_PITCH + bw / 2
        }
        val audioDecim = max(1, (rate / AUDIO_RATE).toInt())
        val audioIn = rate / audioDecim
        val cut = min(audioCut, 0.45 * min(audioIn, AUDIO_RATE.toDouble()))
        audioFir = ComplexFir(lowpassTaps(oddTaps(5.5 * rate / max(cut * 0.3, 1000.0), 31, 255), cut / rate), null, audioDecim)
        resStep = audioIn / AUDIO_RATE
        resT = 0.0

        fmScale = (rate / (2 * PI * if (cm == Mode.WFM) 75_000.0 else 5_000.0)).toFloat()
        deemphA = (1 - exp(-1 / (rate * 50e-6))).toFloat()
        agcAttack = (1 - exp(-1 / (0.002 * rate))).toFloat()
        agcDecay = exp(-1 / (0.4 * rate)).toFloat()
        amK = (1 - exp(-1 / (0.1 * rate))).toFloat()
        levelK = (1 - exp(-1 / (0.05 * rate))).toFloat()
        bfoStepC = cos(2 * PI * CW_PITCH / rate).toFloat()
        bfoStepS = sin(2 * PI * CW_PITCH / rate).toFloat()

        val nf = fftSize
        if (fft.n != nf || ringR.size != nf) {
            fft = Fft(nf)
            ringR = FloatArray(nf); ringI = FloatArray(nf); ringPos = 0
            fRe = FloatArray(nf); fIm = FloatArray(nf)
            avg = FloatArray(nf)
            win = FloatArray(nf) { (0.5 - 0.5 * cos(2 * PI * it / nf)).toFloat() }
            val sumW = win.sum()
            norm = 1f / (sumW * sumW)
        }
        fresh = true
        fftInterval = max(1, sampleRate / SPECTRUM_FPS)
    }

    /** Process [len] bytes of interleaved u8 IQ. [len] must be even. */
    fun process(buf: ByteArray, len: Int) {
        if (dirty) {
            dirty = false
            reconfigure()
        }
        vol = volume
        sqPow = if (squelchDb <= SQUELCH_OFF) 0f else 10f.pow(squelchDb / 10)
        val w = -2 * PI * offsetHz / sampleRate
        val sc = cos(w).toFloat()
        val ss = sin(w).toFloat()
        var c = ncoC
        var s = ncoS
        val mask = ringR.size - 1
        val st = stages

        sample@ for (k in 0 until len / 2) {
            var i = ((buf[2 * k].toInt() and 0xff) - 127.5f) * (1f / 127.5f)
            var q = ((buf[2 * k + 1].toInt() and 0xff) - 127.5f) * (1f / 127.5f)
            dcI += (i - dcI) * DC_ALPHA; i -= dcI
            dcQ += (q - dcQ) * DC_ALPHA; q -= dcQ

            ringR[ringPos] = i; ringI[ringPos] = q
            ringPos = (ringPos + 1) and mask
            if (++sinceFft >= fftInterval) {
                sinceFft = 0
                spectrum()
            }

            var r = i * c - q * s
            var m = i * s + q * c
            val nc = c * sc - s * ss
            s = c * ss + s * sc
            c = nc
            for (stage in st) {
                if (!stage.push(r, m)) continue@sample
                r = stage.outR; m = stage.outI
            }
            channelSample(r, m)
        }
        val mag = 1f / sqrt(c * c + s * s)
        ncoC = c * mag; ncoS = s * mag
    }

    private fun channelSample(r: Float, m: Float) {
        channel.push(r, m)
        val x = channel.outR
        val y = channel.outI
        val p = x * x + y * y
        levelPow += (p - levelPow) * levelK

        var v = when (cm) {
            Mode.WFM, Mode.NFM -> {
                val dr = x * lastR + y * lastI
                val di = y * lastR - x * lastI
                lastR = x; lastI = y
                val f = atan2(di, dr) * fmScale
                if (cm == Mode.WFM) {
                    deemph += (f - deemph) * deemphA; deemph
                } else f
            }
            Mode.AM -> {
                val env = sqrt(p)
                amDc += (env - amDc) * amK
                agc(env - amDc)
            }
            Mode.USB, Mode.LSB -> agc(x)
            Mode.CW -> {
                val nc = bfoC * bfoStepC - bfoS * bfoStepS
                bfoS = bfoC * bfoStepS + bfoS * bfoStepC
                bfoC = nc
                val g = 1f / sqrt(bfoC * bfoC + bfoS * bfoS) // keep the BFO on the unit circle
                bfoC *= g; bfoS *= g
                agc(x * bfoC - y * bfoS)
            }
        }
        if (levelPow < sqPow) v = 0f

        if (!audioFir.push(v, 0f)) return
        val a = audioFir.outR
        while (resT <= 1.0) {
            out[outN++] = ((resPrev + (a - resPrev) * resT.toFloat()) * vol).coerceIn(-1f, 1f)
            if (outN == out.size) {
                onAudio(out, outN); outN = 0
            }
            resT += resStep
        }
        resT -= 1.0
        resPrev = a
    }

    private fun agc(x: Float): Float {
        val a = abs(x)
        agcPeak = if (a > agcPeak) agcPeak + (a - agcPeak) * agcAttack else agcPeak * agcDecay
        return x / max(agcPeak, 1e-4f) * 0.3f
    }

    private fun spectrum() {
        if (holdSpectrum || skipFrames > 0) {
            if (!holdSpectrum) skipFrames--
            fresh = true // don't average across the retune
            return
        }
        val n = fRe.size
        val mask = n - 1
        var idx = ringPos // oldest sample
        for (j in 0 until n) {
            fRe[j] = ringR[idx] * win[j]; fIm[j] = ringI[idx] * win[j]
            idx = (idx + 1) and mask
        }
        fft.transform(fRe, fIm)
        val a = 1f - averaging.coerceIn(0f, 0.95f)
        val frame = FloatArray(n)
        val half = n / 2
        for (j in 0 until n) {
            val src = (j + half) and mask // index 0 is -fs/2
            val db = 10f * log10((fRe[src] * fRe[src] + fIm[src] * fIm[src]) * norm + 1e-20f) // dBFS
            avg[j] = if (fresh) db else avg[j] + (db - avg[j]) * a
            frame[j] = avg[j]
        }
        fresh = false
        onSpectrum(frame, 10f * log10(levelPow + 1e-12f))
    }
}

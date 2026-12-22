package com.example.bandscope

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.example.bandscope.dsp.AUDIO_RATE
import com.example.bandscope.dsp.Dsp
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.EOFException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import kotlin.concurrent.thread

sealed interface Link {
    data object Idle : Link
    data object Connecting : Link
    data class Connected(val tuner: String) : Link
    data class Failed(val reason: String) : Link
}

/** One FFT frame in dB, with the tuning it was captured at. */
class SpectrumFrame(val centerHz: Long, val fs: Int, val db: FloatArray)

/** One radio session: sample reader feeding [dsp], and the audio output. */
class Receiver {
    val link = MutableStateFlow<Link>(Link.Idle)
    val spectrum = MutableStateFlow<SpectrumFrame?>(null)
    val level = MutableStateFlow(-120f)

    /** Tuning asked for, and what the tuner is really on; they differ while a retune is under way. */
    @Volatile var wantedHz = 0L; private set
    @Volatile private var centerHz = 0L
    var vfoHz = 0L
        set(hz) { field = hz; placeVfo() }

    /** Also gets every block of samples, on the reader thread. */
    @Volatile var tap: ((ByteArray) -> Unit)? = null

    private var track: AudioTrack? = null
    val dsp: Dsp = Dsp(
        onAudio = { buf, n -> track?.write(buf, 0, n, AudioTrack.WRITE_NON_BLOCKING) },
        onSpectrum = { db, lvl -> frame(db, lvl) },
    )

    @Volatile private var radio: Radio? = null
    @Volatile private var running = false
    private var worker: Thread? = null
    private val commands = Executors.newSingleThreadExecutor()

    private fun frame(db: FloatArray, lvl: Float) {
        spectrum.value = SpectrumFrame(centerHz, dsp.sampleRate, db)
        level.value = lvl
    }

    @Synchronized
    private fun placeVfo() { dsp.offsetHz = (vfoHz - centerHz).toDouble() }

    fun retune(hz: Long) {
        wantedHz = hz
        commands.execute {
            if (hz == wantedHz) tune(radio, hz) // else a newer retune is already queued
        }
    }

    private fun tune(r: Radio?, hz: Long) {
        dsp.holdSpectrum = true
        runCatching { r?.command(Cmd.FREQ, hz.toInt()) }
        centerHz = hz
        placeVfo()
        dsp.skipFrames = r?.settleFrames ?: 0
        dsp.holdSpectrum = false
    }

    /** [open] runs off the UI thread; [setup] lists the commands that bring the radio to the current settings. */
    fun start(open: () -> Radio, setup: () -> List<Pair<Int, Int>>) {
        worker?.join(1000) // let a previous session finish closing
        running = true
        link.value = Link.Connecting
        worker = thread(name = "radio", priority = Thread.MAX_PRIORITY) { session(open, setup) }
    }

    fun stop() {
        running = false
        radio?.cancel() // unblocks the reader
    }

    /** Blocks until the radio is closed. */
    fun stopAndWait() {
        stop()
        worker?.join()
        link.value = Link.Idle
    }

    fun shutdown() {
        stop()
        commands.shutdown()
    }

    fun send(cmd: Int, value: Int) {
        commands.execute { runCatching { radio?.command(cmd, value) } }
    }

    private fun session(open: () -> Radio, setup: () -> List<Pair<Int, Int>>) {
        var r: Radio? = null
        try {
            r = open()
            setup().forEach { (cmd, value) -> r.command(cmd, value) }
            tune(r, wantedHz)
            track = openAudio()
            radio = r
            if (centerHz != wantedHz) retune(wantedHz) // moved while connecting
            link.value = Link.Connected(r.tuner)
            val buf = ByteArray(1 shl 14)
            var blocks = 0
            while (running) {
                r.input.readFully(buf)
                tap?.invoke(buf)
                // a recording runs many times faster than real time, so its display only samples it
                if (r.live || blocks++ % 8 == 0) dsp.process(buf, buf.size)
            }
        } catch (e: Exception) {
            if (running) link.value = Link.Failed(if (e is EOFException && r != null) r.endReason else reason(e))
        } finally {
            radio = null
            r?.close()
            track?.run { runCatching { stop() }; release() }
            track = null
            if (!running) link.value = Link.Idle
            running = false
        }
    }

    private fun openAudio(): AudioTrack {
        val min = AudioTrack.getMinBufferSize(AUDIO_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(AUDIO_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(min, AUDIO_RATE * 4 / 5)) // ~200 ms
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .also { it.play() }
    }

    private fun reason(e: Exception) = when (e) {
        is ConnectException -> "Connection refused"
        is SocketTimeoutException -> "No data from server. Is another client connected?"
        is EOFException -> "Server closed the connection"
        else -> e.message ?: "Connection lost"
    }
}

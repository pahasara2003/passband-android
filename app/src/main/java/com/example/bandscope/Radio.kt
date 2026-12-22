package com.example.bandscope

import android.hardware.usb.UsbDeviceConnection
import android.os.ParcelFileDescriptor
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import kotlin.concurrent.thread

/** rtl_tcp command ids, also used by the built-in USB driver */
object Cmd {
    const val FREQ = 0x01
    const val SAMPLE_RATE = 0x02
    const val GAIN_MODE = 0x03 // 0 auto, 1 manual
    const val GAIN = 0x04 // tenths of a dB
    const val PPM = 0x05
    const val RTL_AGC = 0x08
    const val BIAS_TEE = 0x0e
}

/** An open tuner streaming unsigned 8-bit IQ. */
interface Radio {
    val tuner: String
    val input: DataInputStream
    /** Spectrum frames to drop after a retune, while samples from the old frequency drain. */
    val settleFrames: Int
    val endReason: String
    /** False when samples come as fast as they are read, not at the pace of a tuner. */
    val live get() = true

    fun command(cmd: Int, value: Int)
    /** Ends the stream from any thread; [input] then reports end of file or fails. */
    fun cancel()
    /** Frees everything, once nobody reads [input] any more. */
    fun close()
}

class TcpRadio(host: String, port: Int) : Radio {
    private val socket = Socket()
    override val input: DataInputStream
    override val tuner: String
    override val settleFrames = 6
    override val endReason = "Server closed the connection"

    init {
        try {
            socket.connect(InetSocketAddress(host, port), 4000)
            socket.soTimeout = 5000
            socket.tcpNoDelay = true
            socket.receiveBufferSize = 1 shl 20
            input = DataInputStream(BufferedInputStream(socket.getInputStream(), 1 shl 16))
            val header = ByteArray(12)
            input.readFully(header)
            if (String(header, 0, 4, Charsets.US_ASCII) != "RTL0") throw IOException("Not an rtl_tcp server")
            tuner = tunerName(ByteBuffer.wrap(header, 4, 4).int)
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    override fun command(cmd: Int, value: Int) {
        socket.getOutputStream().write(ByteBuffer.allocate(5).put(cmd.toByte()).putInt(value).array())
    }

    override fun cancel() = close()

    override fun close() {
        runCatching { socket.close() }
    }
}

/** Plays the samples of a recording; [stream] must be just past the header (see [readWavHeader]). */
class FileRadio(stream: InputStream) : Radio {
    override val input = DataInputStream(BufferedInputStream(stream, 1 shl 18))
    override val tuner = "Recording"
    override val settleFrames = 0
    override val endReason = END
    override val live = false

    override fun command(cmd: Int, value: Int) {}
    override fun cancel() {}
    override fun close() = input.close()

    companion object {
        const val END = "End of recording"
    }
}

/** Reads up to the samples of an 8-bit I/Q wave file and returns its sample rate. */
fun readWavHeader(stream: InputStream): Int {
    val s = DataInputStream(stream)
    fun tag() = ByteArray(4).also(s::readFully).toString(Charsets.US_ASCII)
    fun int() = Integer.reverseBytes(s.readInt())
    fun short() = java.lang.Short.reverseBytes(s.readShort()).toInt()
    try {
        if (tag() != "RIFF") throw IOException("Not a WAV recording")
        int()
        if (tag() != "WAVE") throw IOException("Not a WAV recording")
        var rate = 0
        while (true) {
            val chunk = tag()
            val size = int()
            when (chunk) {
                "data" -> return if (rate > 0) rate else throw IOException("Damaged WAV header")
                "fmt " -> {
                    val format = short()
                    val channels = short()
                    rate = int()
                    int(); short()
                    val bits = short()
                    if (format != 1 || channels != 2 || bits != 8) throw IOException("Only 8-bit I/Q recordings can be opened")
                    s.skipFully(size - 16)
                }
                else -> s.skipFully(size + (size and 1))
            }
        }
    } catch (_: EOFException) {
        throw IOException("Damaged WAV header")
    }
}

private fun DataInputStream.skipFully(n: Int) = repeat(maxOf(n, 0)) { readByte() }

/** Centre frequency from a name like baseband_137800000Hz_12-00-00.wav, as SDR++ writes them. */
fun recordingCenter(name: String): Long? = Regex("""(\d{6,11})Hz""").find(name)?.groupValues?.get(1)?.toLong()

/** RTL-SDR on this phone's USB port, driven by the bundled librtlsdr (see cpp/dongle.c). */
class UsbRadio(private val connection: UsbDeviceConnection, path: String) : Radio {
    private var handle = open(connection.fileDescriptor, path)
    override val input: DataInputStream
    override val tuner: String
    override val settleFrames = 1
    override val endReason = "Dongle unplugged"
    private val stream: Thread

    init {
        if (handle == 0L) {
            connection.close()
            throw IOException("Dongle busy. Close other radio apps and replug it")
        }
        tuner = tunerName(tuner(handle))
        input = DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.adoptFd(readFd(handle))))
        val h = handle
        stream = thread(start = false, name = "dongle", priority = Thread.MAX_PRIORITY) { run(h) }
    }

    @Synchronized
    override fun command(cmd: Int, value: Int) {
        if (handle == 0L) return
        val r = control(handle, cmd, value)
        // The sample rate is the first thing set, so a dongle starved of power shows up here
        if (r < 0 && cmd == Cmd.SAMPLE_RATE) throw IOException("Dongle not responding. Replug it")
        if (cmd == Cmd.FREQ && stream.state == Thread.State.NEW) stream.start() // tuned, so samples are worth having
    }

    @Synchronized
    override fun cancel() {
        if (handle != 0L) cancel(handle)
    }

    override fun close() {
        cancel()
        stream.join()
        synchronized(this) {
            release(handle)
            handle = 0L
        }
        input.close()
        connection.close()
    }

    private external fun open(fd: Int, path: String): Long
    private external fun tuner(handle: Long): Int
    private external fun readFd(handle: Long): Int
    private external fun run(handle: Long)
    private external fun cancel(handle: Long)
    private external fun control(handle: Long, cmd: Int, value: Int): Int
    private external fun release(handle: Long)

    private companion object {
        init {
            System.loadLibrary("dongle")
        }
    }
}

private fun tunerName(type: Int) = when (type) {
    1 -> "E4000"
    2 -> "FC0012"
    3 -> "FC0013"
    4 -> "FC2580"
    5 -> "R820T"
    6 -> "R828D"
    else -> "Unknown tuner"
}

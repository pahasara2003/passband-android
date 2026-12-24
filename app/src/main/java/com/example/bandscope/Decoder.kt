package com.example.bandscope

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A signal the engine can decode live. [symbols] is its symbol rate, 0 when the engine doesn't say. */
data class Signal(val id: String, val name: String, val symbols: Double, val channels: List<Channel>) {
    /** Dongle rate that holds the signal with room for Doppler. */
    val sampleRate get() = if (symbols > 300_000) 2_400_000 else 1_024_000
    /** Tuner distance from the signal: keeps a narrow one clear of the dongle's centre spike. */
    val tunerOffset get() = if (symbols > 100_000) 0 else 100_000
    /** Width worth showing on screen. */
    val width get() = if (symbols > 0) symbols * 1.35 else 4_000.0
}

data class Channel(val label: String, val hz: Long)

data class DecodeStatus(
    val snr: Float, val peakSnr: Float, val carrierHz: Float, val ber: Float?,
    val locked: Boolean, val syncing: Boolean, val bytes: Long, val dropped: Long,
)

data class Telemetry(
    val satellite: String, val type: String, val frames: Int,
    val fields: List<Triple<String, String, String>>, val messages: List<Pair<String, String>>,
)

/** SatDump's engine (cpp/decoder). One decode at a time. */
object Decoder {
    init {
        System.loadLibrary("decoder")
    }

    private var signals: List<Signal>? = null

    /** Loads the engine; the first call after an install also unpacks its data. Slow, so never on the UI thread. */
    @Synchronized
    fun prepare(app: Context): List<Signal> = signals ?: run {
        val dir = File(app.filesDir, "satdump")
        val stamp = File(dir, "installed")
        val version = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime.toString()
        if (!stamp.exists() || stamp.readText() != version) {
            unpack(app, "satdump", dir)
            stamp.writeText(version)
        }
        init(app, dir.path, app.applicationInfo.nativeLibraryDir)
        parseSignals(String(pipelinesJson())).also { signals = it }
    }

    private fun unpack(app: Context, path: String, to: File) {
        val children = app.assets.list(path)!!
        if (children.isEmpty()) {
            app.assets.open(path).use { i -> to.outputStream().use { i.copyTo(it) } }
        } else {
            to.mkdirs()
            children.forEach { unpack(app, "$path/$it", File(to, it)) }
        }
    }

    /** Returns an error, or null once decoding. */
    fun start(id: String, rate: Int, offsetHz: Double, out: File): String? =
        String(startJson(id, rate, offsetHz, out.path)).substringBefore(" => ").ifEmpty { null }

    fun status(): DecodeStatus {
        val o = JSONObject(String(statusJson()))
        return DecodeStatus(
            snr = o.optDouble("snr", 0.0).toFloat(), peakSnr = o.optDouble("peak_snr", 0.0).toFloat(),
            carrierHz = o.optDouble("freq", 0.0).toFloat(),
            ber = if (o.has("viterbi_ber")) o.getDouble("viterbi_ber").toFloat() else null,
            locked = o.optBoolean("deframer_lock") || o.optInt("frames") > 0,
            syncing = o.optInt("viterbi_lock") == 1,
            bytes = o.optLong("bytes"), dropped = o.optLong("dropped"),
        )
    }

    fun telemetry(): Telemetry? {
        val raw = String(telemetryJson())
        if (raw.isEmpty()) return null
        val o = JSONObject(raw)
        return Telemetry(
            o.getString("satellite"), o.getString("type"), o.getInt("frames"),
            o.getJSONArray("fields").arrays().map { Triple(it.getString(0), it.getString(1), it.getString(2)) },
            o.getJSONArray("messages").arrays().map { it.getString(0) to it.getString(1) },
        )
    }

    private external fun init(context: Context, dir: String, plugins: String)
    private external fun pipelinesJson(): ByteArray
    private external fun startJson(id: String, rate: Int, offsetHz: Double, out: String): ByteArray
    private external fun statusJson(): ByteArray
    private external fun telemetryJson(): ByteArray
    external fun setOffset(hz: Double)
    external fun updateOrbits()
    external fun feed(iq: ByteArray, n: Int, wait: Boolean)
    /** Fills [iq] with recent I, Q pairs and returns how many pairs. */
    external fun constellation(iq: FloatArray): Int
    /** Newest rows of the picture as ARGB, [PICTURE_WIDTH] wide; null when nothing new came in. */
    external fun picture(rows: Int): IntArray?
    /** Ends the decode and builds its images; returns when they are written. */
    external fun finish()
    /** Builds the images of a pass that was cut short, from the data it had saved. [started] is Unix time. */
    external fun rebuild(id: String, input: String, started: Double)

    const val PICTURE_WIDTH = 784
}

private val FIRST = listOf("meteor_m2-x_lrpt", "meteor_m2-x_lrpt_80k", "funcube_telemetry", "meteor_hrpt")

/** What an RTL dongle can take in: in its tuning range, and no wider than its fastest stable sample rate. */
private fun parseSignals(json: String): List<Signal> = JSONArray(json).let { a -> (0 until a.length()).map(a::getJSONObject) }
    .map { o ->
        val f = o.getJSONArray("frequencies")
        Signal(o.getString("id"), o.getString("name").trim(), o.getDouble("symbols"), (0 until f.length()).map(f::getJSONObject)
            .map { Channel(it.getString("label"), it.getDouble("hz").toLong()) }.filter { it.hz in 24_000_000..1_766_000_000 })
    }
    .filter { it.channels.isNotEmpty() && it.symbols < 2_000_000 && !it.id.endsWith("_tcp") }
    .sortedWith(compareBy({ FIRST.indexOf(it.id).let { i -> if (i < 0) FIRST.size else i } }, { it.name.lowercase() }))

private fun JSONArray.arrays() = (0 until length()).map { getJSONArray(it) }

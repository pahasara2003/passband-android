package com.example.bandscope

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs

enum class Phase { Idle, Decoding, Building }

/** One decoded pass on disk. */
class SavedPass(val dir: File) {
    val title = File(dir, "title").runCatching { readText() }.getOrDefault(dir.name)
    val time: LocalDateTime? = runCatching { LocalDateTime.parse(dir.name.take(15), STAMP) }.getOrNull()
    /** Colour pictures first, then the single channels. */
    val images: List<File> = dir.walk().filter { it.extension == "png" || it.extension == "jpg" }
        .sortedWith(compareBy({ Regex("""-\d+$""").containsMatchIn(it.nameWithoutExtension) }, { "_rgb_" !in it.name }, { it.path })).toList()
    val signalId = dir.name.drop(16)
    val report: File? = dir.listFiles { f -> f.name.endsWith("_telemetry.txt") }?.firstOrNull()?.takeIf { it.length() > 0 }
    /** Received data that never became pictures, because the app died during the pass. */
    val unbuilt: File? = if (images.isEmpty() && report == null) dir.listFiles { f -> f.nameWithoutExtension == signalId && f.length() > 0 }?.firstOrNull() else null
    /** The gallery shows every folder as its own album. */
    val album = "$title ${time?.format(ALBUM_TIME) ?: dir.name}".replace(Regex("""[\\/:*?"<>|]"""), "-")

    companion object {
        private val ALBUM_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm")
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    }
}

data class SatState(
    val signals: List<Signal> = emptyList(), // empty until the engine is up
    val signal: Signal? = null,
    val hz: Long = 0,
    val follow: Follow? = null,
    val phase: Phase = Phase.Idle,
    val status: DecodeStatus? = null,
    val picture: Bitmap? = null,
    val telemetry: Telemetry? = null,
    val points: FloatArray = FloatArray(0), // I, Q pairs
    val progress: Float? = null, // through a recording
    val note: String? = null,
    val passes: List<SavedPass> = emptyList(),
    val open: SavedPass? = null,
)

/** Satellite mode: one decode from the radio or a recording, and the passes saved so far. */
class Satellites(private val app: Application, private val vm: SdrViewModel, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(SatState())
    val state = _state.asStateFlow()
    private val root = File(app.getExternalFilesDir(null) ?: app.filesDir, "passes")
    private var loading = false
    @Volatile private var current: File? = null // the pass being written
    @Volatile private var stopAsked = false

    fun load() {
        if (loading) return
        loading = true
        scope.launch {
            val signals = withContext(Dispatchers.IO) { Decoder.prepare(app) }
            _state.update {
                val s = it.signal?.let { want -> signals.find { s -> s.id == want.id } } ?: signals.first()
                it.copy(signals = signals, signal = s, hz = if (it.hz == 0L) s.channels.first().hz else it.hz)
            }
            rescan()
            // passes from before an update, or cut short while copying
            withContext(Dispatchers.IO) { _state.value.passes.forEach { if (it.dir != current) runCatching { saveAll(app, it) } } }
            withContext(Dispatchers.IO) { Decoder.updateOrbits() }
        }
    }

    fun choose(s: Signal) = _state.update { it.copy(signal = s, hz = s.channels.first().hz, follow = null, note = null) }
    fun chooseChannel(hz: Long) = _state.update { it.copy(hz = hz, follow = null, note = null) }
    fun open(p: SavedPass?) = if (p?.unbuilt != null) rebuild(p, p.unbuilt) else _state.update { it.copy(open = p) }

    private fun rebuild(p: SavedPass, data: File) {
        if (_state.value.phase != Phase.Idle) return
        _state.update { it.copy(phase = Phase.Building, status = null, picture = null, telemetry = null, points = FloatArray(0), progress = null, note = null, follow = null) }
        scope.launch {
            val pass = withContext(Dispatchers.IO) {
                Decoder.prepare(app)
                Decoder.rebuild(p.signalId, data.path, (p.time ?: LocalDateTime.now()).atZone(ZoneId.systemDefault()).toEpochSecond().toDouble())
                SavedPass(p.dir).also { runCatching { saveAll(app, it) } }
            }
            _state.update { it.copy(phase = Phase.Idle, open = pass) } // also when nothing came out, so it can be deleted
            rescan()
        }
    }

    /** Decode the satellite picked in tracking mode, correcting for its Doppler shift. */
    fun decode(f: Follow, signalId: String) = scope.launch {
        if (_state.value.phase != Phase.Idle) return@launch
        val signals = withContext(Dispatchers.IO) { Decoder.prepare(app) }
        val s = signals.first { it.id == signalId }
        _state.update { it.copy(signals = signals, signal = s, hz = f.hz, follow = f, note = null, open = null) }
        vm.tab.value = Tab.Satellite
        start()
    }

    fun start() {
        val s = _state.value
        val sig = s.signal ?: return
        run(sig, s.hz, sig.sampleRate, s.hz + sig.tunerOffset, null, 0)
    }

    fun openRecording(uri: Uri) = scope.launch {
        val s = _state.value
        val sig = s.signal ?: return@launch
        _state.update { it.copy(follow = null, note = null) }
        try {
            var name = ""
            var size = 0L
            withContext(Dispatchers.IO) {
                app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                    if (it.moveToFirst()) { name = it.getString(0) ?: ""; size = it.getLong(1) }
                }
            }
            val stream = withContext(Dispatchers.IO) { app.contentResolver.openInputStream(uri) } ?: throw IOException("Could not open the file")
            val rate = try {
                withContext(Dispatchers.IO) { readWavHeader(stream) }
            } catch (e: IOException) {
                stream.close()
                throw e
            }
            val center = recordingCenter(name) ?: s.hz
            // the signal may be on any of its channels
            val hz = (listOf(s.hz) + sig.channels.map { it.hz }).firstOrNull { abs(it - center) < rate / 2 }
            if (hz == null) {
                stream.close()
                throw IOException("${sig.name} is not in this recording, which is centred on %.3f MHz".format(Locale.US, center / 1e6))
            }
            _state.update { it.copy(hz = hz) }
            run(sig, hz, rate, center, stream, size)
        } catch (e: Exception) {
            _state.update { it.copy(note = e.message ?: "Could not open the file") }
        }
    }

    fun stop() { stopAsked = true }

    private fun run(sig: Signal, hz: Long, rate: Int, center: Long, recording: InputStream?, size: Long) {
        if (_state.value.phase != Phase.Idle) { recording?.close(); return }
        stopAsked = false
        _state.update {
            it.copy(phase = Phase.Decoding, status = null, picture = null, telemetry = null, points = FloatArray(0),
                progress = if (size > 0) 0f else null, note = null, open = null)
        }
        scope.launch {
            val follow = _state.value.follow
            val dir = File(root, "${LocalDateTime.now().format(SavedPass.STAMP)}_${sig.id}")
            current = dir
            var error = withContext(Dispatchers.IO) {
                dir.mkdirs()
                File(dir, "title").writeText(follow?.name ?: sig.name)
                Decoder.start(sig.id, rate, (hz - center).toDouble(), dir)
            }
            if (error == null) {
                var read = 0L
                withContext(Dispatchers.IO) {
                    vm.borrow(center, hz, rate, recording?.let(::FileRadio)) {
                        Decoder.feed(it, it.size, wait = recording != null)
                        read += it.size
                    }
                }
                error = watch(center, follow) { if (size > 0) (read.toFloat() / size).coerceAtMost(1f) else null }
                _state.update { it.copy(phase = Phase.Building) }
                withContext(Dispatchers.IO) {
                    vm.giveBack()
                    Decoder.finish()
                }
            } else recording?.close()
            val pass = withContext(Dispatchers.IO) { SavedPass(dir) }
            val empty = pass.images.isEmpty() && pass.report == null
            if (empty && (_state.value.status?.bytes ?: 0) == 0L) dir.deleteRecursively()
            // before going idle, which lets Android stop the app in the background
            val saved = withContext(Dispatchers.IO) { runCatching { saveAll(app, pass) }.isSuccess }
            current = null
            _state.update {
                it.copy(phase = Phase.Idle, open = pass.takeIf { !empty }, note = error ?: when {
                    empty -> "No picture or telemetry came out of this signal"
                    !saved -> "Could not copy the pictures to your gallery. They are still in Saved passes."
                    else -> null
                })
            }
            rescan()
        }
    }

    /** Follows a running decode until it is stopped or the radio ends; returns what went wrong. */
    private suspend fun watch(center: Long, follow: Follow?, progress: () -> Float?): String? {
        var ticks = 0
        var connected = false
        val iq = FloatArray(1024)
        while (!stopAsked) {
            delay(200)
            when (val l = vm.state.value.link) {
                is Link.Connected -> connected = true
                is Link.Failed -> return l.reason.takeIf { it != FileRadio.END }
                Link.Idle -> if (connected) return null
                Link.Connecting -> {}
            }
            withContext(Dispatchers.Default) {
                val points = iq.copyOf(Decoder.constellation(iq) * 2)
                if (ticks++ % 5 == 0) {
                    if (follow != null) vm.tracking.receivedHz(follow)?.let { Decoder.setOffset(it - center) }
                    val status = Decoder.status()
                    val picture = Decoder.picture(1000)?.let { Bitmap.createBitmap(it, Decoder.PICTURE_WIDTH, it.size / Decoder.PICTURE_WIDTH, Bitmap.Config.ARGB_8888) }
                    val telemetry = if (_state.value.signal?.id == "funcube_telemetry") Decoder.telemetry()?.takeIf { status.locked } else null
                    _state.update { it.copy(status = status, picture = picture ?: it.picture, telemetry = telemetry, progress = progress()) }
                }
                _state.update { it.copy(points = points) }
            }
        }
        return null
    }

    private suspend fun rescan() {
        val passes = withContext(Dispatchers.IO) {
            root.listFiles { f -> f.isDirectory }.orEmpty().sortedDescending().map(::SavedPass)
        }
        _state.update { it.copy(passes = passes) }
    }

    fun delete(p: SavedPass) = scope.launch {
        withContext(Dispatchers.IO) { p.dir.deleteRecursively() }
        _state.update { it.copy(open = null) }
        rescan()
    }

    /** The app is going away: let the engine write out what it has. */
    fun close() {
        if (_state.value.phase != Phase.Idle) thread { Decoder.finish() }
    }
}

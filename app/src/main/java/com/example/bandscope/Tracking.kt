package com.example.bandscope

import android.app.Application
import app.sattrack.Core
import app.sattrack.Sat
import app.sattrack.Station
import com.example.bandscope.dsp.Mode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.roundToLong

/** A satellite's downlink whose Doppler shift the radio or decoder follows. */
data class Follow(val norad: Long, val name: String, val channel: Int, val hz: Long)

data class TrackState(
    val station: Station,
    val sats: List<Sat> = emptyList(),
    val source: String = "",
    val syncing: Boolean = false,
    val error: String? = null,
)

/** Which engine signal a catalog downlink carries; null for voice and packet, which are for listening. */
fun signalFor(freqMhz: Double): String? = when (freqMhz) {
    137.9, 137.1 -> "meteor_m2-x_lrpt"
    1700.0 -> "meteor_hrpt"
    145.935 -> "funcube_telemetry"
    else -> null
}

/** The radio mode to listen in, from the catalog's modulation. */
fun listenMode(modulation: String) = when {
    modulation.startsWith("CW") -> Mode.CW
    modulation.startsWith("USB") || modulation.endsWith("(USB)") -> Mode.USB
    else -> Mode.NFM
}

/** Tracking mode: passes over the station, from sattrack's core. */
class Tracking(private val app: Application, private val vm: SdrViewModel, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(TrackState(Station.load(app)))
    val state = _state.asStateFlow()
    private var loading = false
    private var listening: Job? = null

    /** The satellite chosen on the map, kept while the screen turns. */
    val picked = MutableStateFlow<Long?>(null)

    /** Lists the passes of every satellite together instead of one satellite's. */
    val all = MutableStateFlow(false)

    fun load() {
        if (loading) return
        loading = true
        scope.launch {
            val r = JSONObject(withContext(Dispatchers.IO) { Core.init(app.cacheDir.absolutePath) })
            _state.update { it.copy(source = r.getString("source")) }
            if (r.getBoolean("needsSync")) sync(false)
            while (true) { // the pass window keeps sliding forward
                recompute()
                delay(5 * 60_000)
            }
        }
    }

    fun sync(force: Boolean) = scope.launch {
        _state.update { it.copy(syncing = true, error = null) }
        val r = JSONObject(withContext(Dispatchers.IO) { Core.sync(force) })
        if (r.getBoolean("ok")) {
            _state.update { it.copy(source = r.getString("source"), syncing = false) }
            recompute()
        } else {
            _state.update { it.copy(syncing = false, error = r.getString("error")) }
        }
    }

    fun setStation(s: Station) {
        s.save(app)
        _state.update { it.copy(station = s) }
        scope.launch { recompute() }
    }

    private suspend fun recompute() {
        val s = _state.value.station
        if (!s.isSet) return
        val sats = withContext(Dispatchers.Default) { Core.passes(s) }
        _state.update { it.copy(sats = sats) }
    }

    /** Where the signal is right now; null while the satellite is below the horizon. */
    fun receivedHz(f: Follow): Double? {
        val s = _state.value.station
        if (!s.isSet) return null
        val live = Core.live(f.norad, s) ?: return null
        return live.downlinks.getOrNull(f.channel)?.takeIf { live.el > 0 }?.let { it.rxMhz * 1e6 }
    }

    /** Listen in radio mode, following the shift until the user tunes away or stops the radio. */
    fun listen(f: Follow, mode: Mode) {
        listening?.cancel()
        vm.setMode(mode)
        if (mode == Mode.CW) vm.setBandwidth(mode.maxBw) // room for the dongle's frequency error
        var hz = receivedHz(f)?.roundToLong() ?: f.hz
        vm.setVfo(hz)
        vm.tab.value = Tab.Radio
        if (!vm.state.value.active) vm.toggleRun()
        listening = scope.launch {
            while (true) {
                delay(1000)
                val s = vm.state.value
                if (s.vfoHz != hz || s.dragging || s.link is Link.Failed || s.link == Link.Idle && !s.usb) break
                hz = receivedHz(f)?.roundToLong() ?: f.hz
                vm.setVfo(hz)
            }
        }
    }
}

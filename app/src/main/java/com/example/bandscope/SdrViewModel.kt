package com.example.bandscope

import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.bandscope.dsp.Mode
import com.example.bandscope.dsp.SQUELCH_OFF
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.sign

enum class Tab { Radio, Satellite, Track }

data class SdrState(
    val usb: Boolean = true, // dongle on this phone, else a network server
    val host: String = "192.168.1.8",
    val port: Int = 1234,
    val link: Link = Link.Idle,
    val centerHz: Long = 100_000_000,
    val vfoHz: Long = 100_000_000,
    val mode: Mode = Mode.WFM,
    val bandwidth: Int = Mode.WFM.defaultBw,
    val stepHz: Int = Mode.WFM.defaultStep,
    val squelchDb: Float = SQUELCH_OFF,
    val volume: Float = 0.6f,
    val sampleRate: Int = 2_400_000,
    val autoGain: Boolean = true,
    val gainTenths: Int = 297,
    val rtlAgc: Boolean = false,
    val ppm: Int = 0,
    val biasTee: Boolean = false,
    val fftSize: Int = 4096,
    val averaging: Float = 0.5f,
    val floorDb: Float = -80f,
    val topDb: Float = -20f,
    val viewHz: Double = centerHz.toDouble(), // middle of the screen
    val dragging: Boolean = false,
) {
    /** Middle of the visible [span]; only a drag may look past the edge of the captured band. */
    fun view(span: Double): Double {
        val room = (sampleRate - span) / 2
        return if (dragging) viewHz else viewHz.coerceIn(centerHz - room, centerHz + room)
    }

    /** What the readout shows: whole hertz are noise while a finger is moving. */
    val readoutHz get() = if (dragging) rounded(vfoHz) else vfoHz

    /** Moves band and radio together, so the needle stays put. [retune] lets the tuner follow. */
    fun dragBy(deltaHz: Double, span: Double, retune: Boolean): SdrState {
        val vfo = (vfoHz + deltaHz).roundToLong().coerceIn(MIN_HZ, MAX_HZ)
        val s = copy(vfoHz = vfo, viewHz = view(span) + (vfo - vfoHz), dragging = true)
        return if (retune) s.follow(span, sampleRate * 0.1) else s
    }

    fun dragEnd(span: Double): SdrState = copy(vfoHz = rounded(vfoHz)).follow(span, 0.0).copy(dragging = false)

    /** Retunes when the screen shows more than [slack] Hz that the tuner isn't capturing. */
    private fun follow(span: Double, slack: Double): SdrState {
        val off = viewHz - centerHz
        val room = (sampleRate - span) / 2
        if (abs(off) - room <= slack) return this
        // when zoomed in, sit ahead of the view so the next retune is further away
        return copy(centerHz = (viewHz + sign(off) * room / 2).roundToLong().coerceIn(MIN_HZ, MAX_HZ))
    }

    private fun rounded(hz: Long): Long {
        val grain = maxOf(stepHz / 100, 1)
        return (hz.toDouble() / grain).roundToLong() * grain
    }

    val source get() = if (usb) "USB dongle" else "$host:$port"
    val active get() = link is Link.Connected || link is Link.Connecting
}

const val MIN_HZ = 500_000L
const val MAX_HZ = 2_000_000_000L

private const val ACTION_USB = "com.example.bandscope.USB_PERMISSION"

class SdrViewModel(private val app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("radio", 0)
    private val usb = app.getSystemService(UsbManager::class.java)
    private val rx = Receiver()
    private val _state = MutableStateFlow(load())
    val state = _state.asStateFlow()
    val spectrum: StateFlow<SpectrumFrame?> = rx.spectrum.asStateFlow()
    val level: StateFlow<Float> = rx.level.asStateFlow()
    private var lastRetune = 0L

    val tab = MutableStateFlow(Tab.Radio)
    val tracking = Tracking(app, this, viewModelScope)
    val satellites = Satellites(app, this, viewModelScope)

    /** The user's own tuning, put aside while the decoder has the radio. */
    private var own: SdrState? = null

    private val usbAnswer = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) startUsb()
            else fail("USB access was not allowed")
        }
    }

    init {
        applyDsp(_state.value)
        ContextCompat.registerReceiver(app, usbAnswer, IntentFilter(ACTION_USB), ContextCompat.RECEIVER_NOT_EXPORTED)
        viewModelScope.launch {
            combine(state, satellites.state) { s, sat -> s.active || sat.phase != Phase.Idle }.distinctUntilChanged().collect { busy ->
                val service = Intent(app, KeepAlive::class.java)
                if (busy) runCatching { app.startService(service) } else app.stopService(service) // starting is refused from the background
            }
        }
        viewModelScope.launch {
            rx.link.collect { l ->
                _state.update { it.copy(link = l) }
                if (l is Link.Connected) {
                    delay(1500) // let averaging settle, then fit the colour range to this band
                    fitLevels()
                }
            }
        }
    }

    /** Gives the radio, or [recording] in its place, to the decoder. Blocks while an open radio closes. */
    fun borrow(centerHz: Long, hz: Long, rate: Int, recording: Radio?, tap: (ByteArray) -> Unit) {
        rx.stopAndWait()
        own = _state.value
        rx.tap = tap
        _state.update {
            it.copy(centerHz = centerHz, vfoHz = hz, viewHz = hz.toDouble(), sampleRate = rate, volume = 0f, dragging = false, link = Link.Idle)
        }
        applyDsp(_state.value)
        if (recording != null) rx.start({ recording }, { emptyList() }) else toggleRun()
    }

    /** Closes the radio and brings the user's own tuning back, keeping gain changes made meanwhile. */
    fun giveBack() {
        rx.stopAndWait()
        rx.tap = null
        val o = own ?: return
        own = null
        update {
            it.copy(
                centerHz = o.centerHz, vfoHz = o.vfoHz, viewHz = o.viewHz, sampleRate = o.sampleRate, volume = o.volume,
                floorDb = o.floorDb, topDb = o.topDb,
            )
        }
    }

    fun toggleRun() {
        val s = _state.value
        when {
            s.active -> rx.stop()
            s.usb -> startUsb()
            else -> rx.start({ TcpRadio(s.host.trim(), s.port) }, ::setup)
        }
    }

    /** The dongle was just plugged in and Android opened the app for it. */
    fun dongleAttached() {
        if (_state.value.active || own != null) return
        if (tab.value != Tab.Radio) return setUsb(true)
        setUsb(true)
        startUsb()
    }

    private fun startUsb() {
        val dongle = findDongle()
        when {
            dongle == null -> fail("No dongle found. Check the OTG adapter")
            !usb.hasPermission(dongle) -> usb.requestPermission(
                dongle,
                PendingIntent.getBroadcast(app, 0, Intent(ACTION_USB).setPackage(app.packageName), PendingIntent.FLAG_MUTABLE),
            )
            else -> rx.start({
                UsbRadio(usb.openDevice(dongle) ?: throw IOException("Android could not open the dongle"), dongle.deviceName)
            }, ::setup)
        }
    }

    private fun findDongle(): UsbDevice? {
        val known = HashSet<Pair<Int, Int>>()
        val xml = app.resources.getXml(R.xml.dongles)
        while (xml.next() != XmlPullParser.END_DOCUMENT) {
            if (xml.eventType == XmlPullParser.START_TAG && xml.name == "usb-device") {
                known += Integer.decode(xml.getAttributeValue(null, "vendor-id")) to Integer.decode(xml.getAttributeValue(null, "product-id"))
            }
        }
        return usb.deviceList.values.firstOrNull { (it.vendorId to it.productId) in known }
    }

    private fun fail(reason: String) { rx.link.value = Link.Failed(reason) }

    fun setVfo(hz: Long) {
        val s = _state.value
        val f = hz.coerceIn(MIN_HZ, MAX_HZ)
        val margin = maxOf(s.sampleRate * 0.45 - s.bandwidth, s.sampleRate * 0.2)
        var center = s.centerHz
        if (abs(f - center) > margin) {
            // retune with the VFO a little off centre, away from the RTL's DC spike
            center = (f + s.sampleRate / 8).coerceAtMost(MAX_HZ)
        }
        update { it.copy(vfoHz = f, centerHz = center, dragging = false) }
    }

    fun nudge(deltaHz: Long) = setVfo(_state.value.vfoHz + deltaHz)

    /** Tap or digit entry: jump to [hz] snapped to the step. */
    fun tuneTo(hz: Double) {
        val step = _state.value.stepHz
        setVfo((hz / step).roundToLong() * step)
    }

    /** Swipe on the spectrum: stepless, and saved only at the end of the gesture. */
    fun drag(deltaHz: Double, span: Double) {
        val settled = SystemClock.uptimeMillis() - lastRetune > if (_state.value.usb) 80 else 300
        _state.update { it.dragBy(deltaHz, span, settled) }
        applyDsp(_state.value)
    }

    fun dragEnd(span: Double) {
        if (_state.value.dragging) update { it.dragEnd(span) }
    }

    fun setView(hz: Double) = _state.update { it.copy(viewHz = hz) }

    fun setMode(m: Mode) = update { it.copy(mode = m, bandwidth = m.defaultBw, stepHz = m.defaultStep) }
    fun setBandwidth(bw: Int) = update { it.copy(bandwidth = bw) }
    fun setSquelch(db: Float) = update { it.copy(squelchDb = db) }
    fun setVolume(v: Float) = update { it.copy(volume = v) }
    fun setStep(hz: Int) = update { it.copy(stepHz = hz) }
    fun setUsb(on: Boolean) = update { it.copy(usb = on) }
    fun setHost(h: String) = update { it.copy(host = h) }
    fun setPort(p: Int) = update { it.copy(port = p) }
    fun setFftSize(n: Int) = update { it.copy(fftSize = n) }
    fun setAveraging(a: Float) = update { it.copy(averaging = a) }
    fun setLevels(floor: Float, top: Float) = update { it.copy(floorDb = floor, topDb = top) }

    fun setSampleRate(rate: Int) {
        rx.send(Cmd.SAMPLE_RATE, rate)
        update { it.copy(sampleRate = rate) }
        setVfo(_state.value.vfoHz) // retunes if the VFO fell outside the new span
    }

    fun setAutoGain(auto: Boolean) {
        update { it.copy(autoGain = auto) }
        gain(_state.value).forEach { (cmd, value) -> rx.send(cmd, value) }
    }

    fun setGain(tenths: Int) {
        update { it.copy(gainTenths = tenths) }
        rx.send(Cmd.GAIN, tenths)
    }

    fun setRtlAgc(on: Boolean) {
        update { it.copy(rtlAgc = on) }
        rx.send(Cmd.RTL_AGC, if (on) 1 else 0)
    }

    fun setPpm(ppm: Int) {
        update { it.copy(ppm = ppm) }
        rx.send(Cmd.PPM, ppm)
    }

    fun setBiasTee(on: Boolean) {
        update { it.copy(biasTee = on) }
        rx.send(Cmd.BIAS_TEE, if (on) 1 else 0)
    }

    /** Fit the display range to the current frame: floor just under the noise, top above the strongest signal. */
    fun fitLevels() {
        val frame = spectrum.value ?: return
        val sorted = frame.db.sortedArray()
        val floor = (sorted[sorted.size / 10] - 8).roundTo5()
        val top = maxOf(sorted.last() + 6, floor + 30).roundTo5()
        setLevels(floor, top)
    }

    private fun Float.roundTo5() = Math.round(this / 5f) * 5f

    private fun gain(s: SdrState) =
        listOfNotNull(Cmd.GAIN_MODE to if (s.autoGain) 0 else 1, (Cmd.GAIN to s.gainTenths).takeIf { !s.autoGain })

    private fun setup(): List<Pair<Int, Int>> {
        val s = _state.value
        return listOf(
            Cmd.SAMPLE_RATE to s.sampleRate,
            Cmd.PPM to s.ppm,
            Cmd.RTL_AGC to if (s.rtlAgc) 1 else 0,
            Cmd.BIAS_TEE to if (s.biasTee) 1 else 0,
        ) + gain(s)
    }

    private fun update(f: (SdrState) -> SdrState) {
        _state.update(f)
        val s = _state.value
        applyDsp(s)
        if (own == null) save(s)
    }

    private fun applyDsp(s: SdrState) {
        val d = rx.dsp
        val rebuild = d.mode != s.mode || d.bandwidth != s.bandwidth || d.sampleRate != s.sampleRate || d.fftSize != s.fftSize
        d.mode = s.mode
        d.bandwidth = s.bandwidth
        d.sampleRate = s.sampleRate
        d.fftSize = s.fftSize
        rx.vfoHz = s.vfoHz
        d.squelchDb = s.squelchDb
        d.volume = s.volume
        d.averaging = s.averaging
        if (rebuild) d.dirty = true
        if (rx.wantedHz != s.centerHz) {
            rx.retune(s.centerHz)
            lastRetune = SystemClock.uptimeMillis()
        }
    }

    private fun save(s: SdrState) = prefs.edit {
        putBoolean("usb", s.usb)
        putString("host", s.host); putInt("port", s.port)
        putLong("center", s.centerHz); putLong("vfo", s.vfoHz)
        putString("mode", s.mode.name); putInt("bw", s.bandwidth); putInt("step", s.stepHz)
        putFloat("squelch", s.squelchDb); putFloat("volume", s.volume)
        putInt("rate", s.sampleRate); putBoolean("autoGain", s.autoGain); putInt("gain", s.gainTenths)
        putBoolean("rtlAgc", s.rtlAgc); putInt("ppm", s.ppm); putBoolean("biasTee", s.biasTee)
        putInt("fft", s.fftSize); putFloat("avg", s.averaging)
        putFloat("floor", s.floorDb); putFloat("top", s.topDb)
    }

    private fun load(): SdrState {
        val d = SdrState()
        val p = prefs
        val center = p.getLong("center", d.centerHz)
        return SdrState(
            usb = p.getBoolean("usb", d.usb),
            host = p.getString("host", d.host) ?: d.host,
            port = p.getInt("port", d.port),
            centerHz = center,
            vfoHz = p.getLong("vfo", d.vfoHz),
            mode = runCatching { Mode.valueOf(p.getString("mode", null)!!) }.getOrDefault(d.mode),
            bandwidth = p.getInt("bw", d.bandwidth),
            stepHz = p.getInt("step", d.stepHz),
            squelchDb = p.getFloat("squelch", d.squelchDb),
            volume = p.getFloat("volume", d.volume),
            sampleRate = p.getInt("rate", d.sampleRate),
            autoGain = p.getBoolean("autoGain", d.autoGain),
            gainTenths = p.getInt("gain", d.gainTenths),
            rtlAgc = p.getBoolean("rtlAgc", d.rtlAgc),
            ppm = p.getInt("ppm", d.ppm),
            biasTee = p.getBoolean("biasTee", d.biasTee),
            fftSize = p.getInt("fft", d.fftSize),
            averaging = p.getFloat("avg", d.averaging),
            floorDb = p.getFloat("floor", d.floorDb),
            topDb = p.getFloat("top", d.topDb),
        )
    }

    override fun onCleared() {
        app.unregisterReceiver(usbAnswer)
        satellites.close()
        app.stopService(Intent(app, KeepAlive::class.java))
        rx.shutdown()
    }
}

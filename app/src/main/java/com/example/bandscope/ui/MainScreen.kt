package com.example.bandscope.ui

import androidx.compose.foundation.background
import android.content.res.Configuration
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.bandscope.Link
import com.example.bandscope.SdrState
import com.example.bandscope.SdrViewModel
import com.example.bandscope.dsp.Mode
import com.example.bandscope.dsp.SQUELCH_OFF
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun MainScreen(vm: SdrViewModel = viewModel()) {
    val s by vm.state.collectAsState()
    val frame = vm.spectrum.collectAsState()
    var showSettings by remember { mutableStateOf(false) }
    var showEntry by remember { mutableStateOf(false) }
    var showRange by remember { mutableStateOf(false) }

    // Viewport
    var zoom by remember { mutableFloatStateOf(1f) }
    val fs = s.sampleRate
    val maxZoom = (s.fftSize / 64f).coerceAtLeast(1f)
    if (zoom > maxZoom) zoom = maxZoom
    val span = fs / zoom.toDouble()
    val vfo = (s.vfoHz - s.centerHz).toDouble()
    val vp = Viewport(s.centerHz, fs, span, s.view(span) - s.centerHz)
    LaunchedEffect(s.vfoHz, s.centerHz, span) {
        if (!s.dragging && abs(vfo - vp.mid) > span / 2) vm.setView(s.vfoHz.toDouble()) // keep the needle in view
    }
    val band = passband(s.mode, s.bandwidth)

    val tick = remember { mutableIntStateOf(0) }
    val waterfall = rememberWaterfall(vm, s, tick)

    val view = LocalView.current
    DisposableEffect(s.active) {
        view.keepScreenOn = s.active
        onDispose { view.keepScreenOn = false }
    }

    val vpNow by rememberUpdatedState(vp)
    val scope = @Composable { m: Modifier ->
        Column(
            m
                .pointerInput(Unit) {
                    detectTapGestures { o ->
                        val v = vpNow
                        vm.tuneTo(v.centerHz + v.left + o.x / size.width * v.span)
                    }
                }
                .pointerInput(Unit) {
                    detectTransformGestures { centroid, pan, zoomChange, _ ->
                        val v = vpNow
                        val w = size.width
                        if (zoomChange != 1f) {
                            val fx = centroid.x / w
                            val pinned = v.left + fx * v.span // frequency under the fingers stays put
                            val z = (zoom * zoomChange).coerceIn(1f, maxZoom)
                            val newSpan = v.fs / z.toDouble()
                            zoom = z
                            vm.setView(v.centerHz + pinned - (fx - 0.5) * newSpan)
                        } else if (pan.x != 0f) {
                            vm.drag(-pan.x / w * v.span, v.span) // the band follows the finger
                        }
                    }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val e = awaitPointerEvent(PointerEventPass.Final)
                        } while (e.changes.any { it.pressed })
                        vm.dragEnd(vpNow.span)
                    }
                },
        ) {
            Box(Modifier.weight(0.4f).fillMaxWidth()) {
                Spectrum(frame, vp, vfo, band, s.floorDb, s.topDb, Modifier.fillMaxSize())
                RangeChip(s.floorDb, s.topDb, onClick = { showRange = true }, Modifier.align(Alignment.TopEnd).padding(8.dp))
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.Line))
            Waterfall(waterfall, tick, vp, vfo, band, Modifier.weight(0.6f).fillMaxWidth())
        }
    }
    val readout = @Composable {
        FrequencyReadout(s.readoutHz, vm::nudge, onEnter = { showEntry = true }, Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp))
        StatusLine(s)
        LevelBar(vm.level, s.squelchDb, connected = s.link is Link.Connected)
    }

    if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE) {
        // Band on the left, every control in one column on the right
        Row(Modifier.fillMaxSize().background(Ink.Bg).safeDrawingPadding()) {
            scope(Modifier.weight(1f).fillMaxHeight())
            Box(Modifier.width(1.dp).fillMaxHeight().background(Ink.Line))
            Column(Modifier.width(344.dp).fillMaxHeight().background(Ink.Surface).verticalScroll(rememberScrollState())) {
                TopBar(running = s.active, onSettings = { showSettings = true }, onToggle = vm::toggleRun)
                readout()
                Spacer(Modifier.height(12.dp))
                Controls(s.mode, s.bandwidth, s.squelchDb, s.volume, vm)
            }
        }
    } else {
        Column(Modifier.fillMaxSize().background(Ink.Bg).statusBarsPadding()) {
            TopBar(running = s.active, onSettings = { showSettings = true }, onToggle = vm::toggleRun)
            readout()
            scope(Modifier.weight(1f).fillMaxWidth().padding(top = 12.dp))
            Controls(s.mode, s.bandwidth, s.squelchDb, s.volume, vm)
        }
    }

    if (showSettings) SettingsSheet(s, vm, onDismiss = { showSettings = false })
    if (showEntry) FrequencyEntry(onTune = { vm.setVfo(it); showEntry = false }, onDismiss = { showEntry = false })
    if (showRange) RangeDialog(s, vm, onDismiss = { showRange = false })
}

/** Collects frames into a waterfall; [tick] counts its rows, which are written outside composition. */
@Composable
fun rememberWaterfall(vm: SdrViewModel, s: SdrState, tick: MutableIntState): WaterfallBuffer? {
    var waterfall by remember { mutableStateOf<WaterfallBuffer?>(null) }
    val levels by rememberUpdatedState(s.floorDb to s.topDb)
    LaunchedEffect(Unit) {
        vm.spectrum.collect { f ->
            if (f == null) return@collect
            val b = waterfall?.takeIf { it.bins == f.db.size && it.fs == f.fs } ?: WaterfallBuffer(f.db.size, f.fs, f.centerHz).also { waterfall = it }
            b.push(f, levels.first, levels.second)
            tick.intValue++
        }
    }
    return waterfall
}

@Composable
private fun TopBar(running: Boolean, onSettings: () -> Unit, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(52.dp).padding(start = 16.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Passband", color = Ink.Text, fontSize = 17.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        IconButton(onClick = onSettings) {
            Icon(Icons.Outlined.Tune, contentDescription = "Radio settings", tint = Ink.Text2, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(4.dp))
        Row(
            Modifier
                .height(32.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(if (running) Ink.Raised else Ink.Text)
                .clickable(onClick = onToggle)
                .padding(start = 10.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val fg = if (running) Ink.Text else Ink.Bg
            Icon(if (running) Icons.Outlined.Stop else Icons.Outlined.PlayArrow, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
            Text(if (running) "Stop" else "Start", color = fg, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun StatusLine(s: SdrState) {
    val (dot, text) = when (val l = s.link) {
        is Link.Connected -> Ink.Good to "${s.source} · ${l.tuner} · ${formatRate(s.sampleRate)}"
        Link.Connecting -> Ink.Text2 to "Connecting to ${s.source}"
        is Link.Failed -> Ink.Bad to l.reason
        Link.Idle -> Ink.Muted to "Not connected · ${s.source}"
    }
    Row(Modifier.padding(horizontal = 16.dp).height(20.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(dot))
        Text(text, color = Ink.Text2, fontSize = 12.sp, fontFamily = Mono, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
    }
}

/** Channel power with the squelch threshold marked on it. */
@Composable
private fun LevelBar(levelFlow: StateFlow<Float>, squelch: Float, connected: Boolean) {
    val level by levelFlow.collectAsState() // read here so only the meter recomposes per frame
    val lo = -100f
    val hi = -10f
    fun frac(db: Float) = ((db - lo) / (hi - lo)).coerceIn(0f, 1f)
    Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp).height(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Ink.Raised)) {
            if (connected) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(frac(level)).background(Ink.Text2))
            }
            if (squelch > SQUELCH_OFF) {
                Row(Modifier.fillMaxSize()) {
                    Spacer(Modifier.weight(frac(squelch).coerceAtLeast(0.001f)))
                    Box(Modifier.width(2.dp).fillMaxHeight().background(Ink.Text))
                    Spacer(Modifier.weight((1 - frac(squelch)).coerceAtLeast(0.001f)))
                }
            }
        }
        Text(
            if (connected) "${formatDb(level)} dBFS" else "– dBFS",
            color = Ink.Text2, fontSize = 12.sp, fontFamily = Mono, textAlign = TextAlign.End,
            modifier = Modifier.width(84.dp),
        )
    }
}

@Composable
private fun Controls(mode: Mode, bandwidth: Int, squelchDb: Float, volume: Float, vm: SdrViewModel) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Ink.Surface)
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().height(36.dp).clip(RoundedCornerShape(10.dp)).background(Ink.Bg).padding(2.dp),
        ) {
            Mode.entries.forEach { m ->
                val selected = m == mode
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) Ink.Raised else Color.Transparent)
                        .clickable { vm.setMode(m) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(m.name, color = if (selected) Ink.Text else Ink.Text2, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        val m = mode
        val grain = when {
            m.maxBw > 50_000 -> 5_000
            m.maxBw > 5_000 -> 500
            else -> 50
        }
        SliderRow("Bandwidth", bandwidth.toFloat(), m.minBw.toFloat()..m.maxBw.toFloat(), formatHz(bandwidth)) {
            vm.setBandwidth((it / grain).roundToInt() * grain)
        }
        SliderRow("Squelch", squelchDb, SQUELCH_OFF..-20f, if (squelchDb <= SQUELCH_OFF) "Off" else "${formatDb(squelchDb)} dB") {
            vm.setSquelch(it.roundToInt().toFloat())
        }
        SliderRow("Volume", volume, 0f..1f, "${(volume * 100).roundToInt()}%", vm::setVolume)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    display: String,
    onChange: (Float) -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Ink.Text2, fontSize = 13.sp, modifier = Modifier.width(84.dp))
        val colors = SliderDefaults.colors(
            thumbColor = Ink.Text,
            activeTrackColor = Ink.Text2,
            inactiveTrackColor = Ink.Raised,
        )
        Slider(
            value = value.coerceIn(range),
            onValueChange = onChange,
            valueRange = range,
            colors = colors,
            thumb = { Box(Modifier.size(16.dp).clip(CircleShape).background(Ink.Text)) },
            track = { st ->
                SliderDefaults.Track(
                    sliderState = st,
                    colors = colors,
                    drawStopIndicator = null,
                    thumbTrackGapSize = 0.dp,
                    modifier = Modifier.height(4.dp),
                )
            },
            modifier = Modifier.weight(1f),
        )
        Text(display, color = Ink.Text, fontSize = 12.sp, fontFamily = Mono, textAlign = TextAlign.End, modifier = Modifier.width(76.dp))
    }
}

/** Shows the dB range on the spectrum; tap to change it. */
@Composable
private fun RangeChip(floorDb: Float, topDb: Float, onClick: () -> Unit, modifier: Modifier) {
    Text(
        "${formatDb(floorDb)} to ${formatDb(topDb)} dB",
        color = Ink.Text2,
        fontSize = 11.sp,
        fontFamily = Mono,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Ink.Bg.copy(alpha = 0.8f))
            .border(1.dp, Ink.Line, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

@Composable
private fun RangeDialog(s: SdrState, vm: SdrViewModel, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Ink.Surface,
        title = { Text("Display range", color = Ink.Text, fontSize = 17.sp, fontWeight = FontWeight.Medium) },
        text = { Column { LevelRange(s, vm) } },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done", color = Ink.Text) } },
    )
}

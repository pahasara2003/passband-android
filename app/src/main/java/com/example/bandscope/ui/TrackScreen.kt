package com.example.bandscope.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong
import app.sattrack.*
import com.example.bandscope.Follow
import com.example.bandscope.Phase
import com.example.bandscope.SdrViewModel
import com.example.bandscope.listenMode
import com.example.bandscope.signalFor
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.outlined.EditLocation
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Tracking mode: where the satellites are right now, on the world map and in the sky over the station. */
@Composable
fun TrackScreen(vm: SdrViewModel) {
    val t by vm.tracking.state.collectAsState()
    val sat by vm.satellites.state.collectAsState()
    val ctx = LocalContext.current
    val activity = LocalActivity.current
    var settings by remember { mutableStateOf(false) }
    var show by remember { mutableIntStateOf(0) } // counts taps on names, so a second tap finds the satellite again
    val picked by vm.tracking.picked.collectAsState()
    val all by vm.tracking.all.collectAsState()
    var fromAll by remember { mutableStateOf(false) } // Back returns to the list a pass was opened from
    var pickedPass by remember { mutableStateOf<Long?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val fix = remember { mutableStateOf<Fix?>(null) }
    val lifecycle = LocalLifecycleOwner.current

    LaunchedEffect(Unit) { vm.tracking.load() }
    LaunchedEffect(t.station) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                fix.value = withContext(Dispatchers.Default) { Core.positions(t.station) }.takeIf { it.sats.isNotEmpty() }
                delay(100)
            }
        }
    }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    LaunchedEffect(t.error) { t.error?.let { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show() } }
    BackHandler(enabled = fromAll && !all) { vm.tracking.all.value = true }
    BackHandler(enabled = settings) { settings = false }

    if (settings) {
        Column { SettingsScreen(t.station, onSave = { vm.tracking.setStation(it); settings = false }, onCancel = { settings = false }) }
        return
    }

    val sorted = t.sats.sortedBy { it.nextPass(now)?.aos ?: Long.MAX_VALUE }
    val ready by remember { derivedStateOf { fix.value?.sats?.firstOrNull()?.norad } }
    val selected = picked ?: sorted.firstOrNull()?.norad ?: ready
    val tracks by produceState(emptyMap<Long, List<TrackPoint>>(), t.station, ready, t.source) {
        while (true) {
            value = withContext(Dispatchers.Default) { fix.value?.sats.orEmpty().associate { it.norad to Core.track(it.norad, t.station) } }
            delay(30_000)
        }
    }
    val here = remember(now, selected) { fix.value?.sats?.find { it.norad == selected } }
    val chosen = t.sats.find { it.norad == selected }
    val upcoming = chosen?.passes?.filter { it.los > now }.orEmpty()
    val pass = upcoming.find { it.aos == pickedPass } ?: upcoming.firstOrNull()
    val select = { n: Long ->
        vm.tracking.picked.value = n
        vm.tracking.all.value = false
        fromAll = false
        pickedPass = null
    }

    if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE) {
        // Sideways the map has the whole screen
        val turned = activity?.requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        BackHandler(enabled = turned) { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        Box(Modifier.fillMaxSize()) {
            WorldMap(fix, selected, tracks, t.station, select, show, Modifier.fillMaxSize())
            here?.let {
                Column(Modifier.align(Alignment.BottomStart).padding(12.dp).background(Ink.Bg.copy(alpha = 0.75f), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Where(it, chosen, now, t.station.isSet)
                }
            }
            if (turned) IconButton(
                onClick = { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED },
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).background(Ink.Bg.copy(alpha = 0.75f), RoundedCornerShape(8.dp)),
            ) { Icon(Icons.Outlined.FullscreenExit, "Small map", tint = Ink.Text) }
        }
        return
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Box {
                WorldMap(fix, selected, tracks, t.station, select, show, Modifier.fillMaxWidth().aspectRatio(1.125f))
                IconButton(
                    onClick = { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).size(40.dp).background(Ink.Bg.copy(alpha = 0.7f), RoundedCornerShape(8.dp)),
                ) { Icon(Icons.Outlined.Fullscreen, "Large map", tint = Ink.Text) }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (t.sats.isNotEmpty()) Chip("All", all, Ink.Lime, dot = false) { vm.tracking.all.value = true }
                (sorted.map { it.norad to it.name }.ifEmpty { fix.value?.sats.orEmpty().map { it.norad to it.name } }).forEach { (n, name) ->
                    Chip(shortName(name), !all && n == selected, tint(n), dot = true) { select(n); show++ }
                }
            }
        }
        if (all) {
            val passes = t.sats.flatMap { s -> s.passes.filter { it.los > now }.map { s to it } }.sortedBy { it.second.aos }
            items(passes, key = { (s, p) -> "${s.norad}/${p.aos}" }) { (s, p) ->
                PassRow(p, p.isLive(now), now, s) { select(s.norad); pickedPass = p.aos; fromAll = true; show++ }
            }
        } else item { Column(Modifier.padding(horizontal = 16.dp)) { here?.let { Where(it, chosen, now, t.station.isSet) } } }
        if (!all) item {
            if (t.station.isSet) SkyDome(fix, selected, pass?.sky.orEmpty(), select, Modifier.fillMaxWidth().aspectRatio(1.6f))
            else Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Set your position to see the sky above you and when satellites pass.", color = Ink.Text2, fontSize = 14.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(16.dp))
                ActionButton("Set position", null) { settings = true }
            }
        }
        if (!all && chosen != null) item { RadioLine(chosen, busy = sat.phase != Phase.Idle, vm) }
        if (!all) items(upcoming, key = { it.aos }) { p -> PassRow(p, p == pass, now) { pickedPass = p.aos } }
        item {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                val age = t.sats.maxOfOrNull { it.tleAgeDays }
                Text(
                    (if (t.station.isSet) "Passes above %.0f° in the next %d h".format(t.station.minEl, t.station.hours) else "No position set") +
                        (age?.let { "\nOrbits up to %.1f days old".format(it) } ?: ""),
                    color = Ink.Muted, fontSize = 12.sp, modifier = Modifier.weight(1f),
                )
                if (t.syncing) CircularProgressIndicator(Modifier.padding(12.dp).size(20.dp), strokeWidth = 2.dp, color = Ink.Lime)
                else IconButton(onClick = { vm.tracking.sync(true) }) { Icon(Icons.Default.Refresh, "Update orbits", tint = Ink.Text2) }
                IconButton(onClick = { settings = true }) { Icon(Icons.Outlined.EditLocation, "Position and pass limits", tint = Ink.Text2) }
            }
        }
    }
}

/** The chosen satellite in words: what it is over, and where to look for it. */
@Composable
private fun Where(p: SatPos, sat: Sat?, now: Long, stationSet: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(p.name, color = Ink.Text, fontSize = 18.sp, fontWeight = FontWeight.Medium)
    }
    if (stationSet) {
        val next = sat?.nextPass(now)
        val up = p.el > 0
        Text(
            when {
                up -> "In view, %.0f° up in the %s".format(p.el, cardinal(p.az))
                next != null -> "Rises in ${span(next.aos - now)}, up to %.0f°".format(next.maxEl)
                else -> "No pass coming up"
            },
            color = if (up) Ink.Lime else Ink.Text2, fontSize = 14.sp,
        )
    }
    Text(
        "%.1f° %s, %.1f° %s · %.0f km high · %.1f km/s".format(abs(p.lat), if (p.lat >= 0) "N" else "S", abs(p.lon), if (p.lon >= 0) "E" else "W", p.altKm, p.speedKmS),
        color = Ink.Muted, fontSize = 12.sp, fontFamily = Mono,
    )
}

/** Receiving it, kept to one line; the frequency opens the satellite's other channels. */
@Composable
private fun RadioLine(sat: Sat, busy: Boolean, vm: SdrViewModel) {
    var channel by remember(sat.norad) { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    val dl = sat.downlinks[channel]
    val follow = Follow(sat.norad, sat.name, channel, (dl.freqMhz * 1e6).roundToLong())
    val signal = signalFor(dl.freqMhz)
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Text(
                "%.3f MHz · %s".format(dl.freqMhz, dl.service), color = Ink.Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable(enabled = sat.downlinks.size > 1) { menu = true }.padding(vertical = 14.dp),
            )
            DropdownMenu(menu, { menu = false }, containerColor = Ink.Raised) {
                sat.downlinks.forEachIndexed { i, d ->
                    DropdownMenuItem({ Text("%.3f MHz · %s".format(d.freqMhz, d.service), fontSize = 13.sp) }, onClick = { channel = i; menu = false })
                }
            }
        }
        ActionButton(if (signal != null) "Decode" else "Listen", null, primary = false, enabled = !busy) {
            if (signal != null) vm.satellites.decode(follow, signal) else vm.tracking.listen(follow, listenMode(dl.modulation))
        }
    }
}

@Composable
private fun Chip(name: String, on: Boolean, color: Color, dot: Boolean, onClick: () -> Unit) = Row(
    Modifier.height(36.dp).clip(RoundedCornerShape(8.dp)).background(if (on) Ink.Raised else Color.Transparent)
        .border(1.dp, if (on) color else Ink.Line, RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    if (dot) Box(Modifier.padding(end = 8.dp).size(8.dp).background(color, CircleShape))
    Text(name, color = if (on) Ink.Text else Ink.Text2, fontSize = 13.sp)
}

/** One pass; [sat] names its satellite when several are listed together. */
@Composable
private fun PassRow(p: Pass, shown: Boolean, now: Long, sat: Sat? = null, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = onClick).background(if (shown) Ink.Surface else Color.Transparent).padding(horizontal = 16.dp, vertical = 9.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    if (sat != null) Box(Modifier.padding(end = 12.dp).size(width = 4.dp, height = 36.dp).background(tint(sat.norad), CircleShape))
    Column(Modifier.weight(1f)) {
        Text(dayTime(p.aos, now) + (sat?.let { " · ${shortName(it.name)}" } ?: ""), color = Ink.Text, fontSize = 14.sp)
        Text("${p.path} · ${duration(p.durationSecs)}", color = Ink.Muted, fontSize = 12.sp)
    }
    Text(countdown(p, now), color = if (p.isLive(now)) Ink.Lime else Ink.Text2, fontSize = 12.sp)
    Text("%.0f°".format(p.maxEl), color = if (p.maxEl >= 40) Ink.Lime else Ink.Text, fontSize = 15.sp, textAlign = TextAlign.End, modifier = Modifier.width(48.dp))
}

// ── Settings ────────────────────────────────────────────────────────────

@Composable
private fun SettingsScreen(initial: Station, onSave: (Station) -> Unit, onCancel: (() -> Unit)?) {
    val ctx = LocalContext.current
    var name by remember { mutableStateOf(initial.name.ifEmpty { "My station" }) }
    var lat by remember { mutableStateOf(if (initial.isSet) initial.lat.toString() else "") }
    var lon by remember { mutableStateOf(if (initial.isSet) initial.lon.toString() else "") }
    var alt by remember { mutableStateOf(initial.altM.toString()) }
    var minEl by remember { mutableStateOf(initial.minEl.toString()) }
    var hours by remember { mutableStateOf(initial.hours.toString()) }
    var gainVhf by remember { mutableStateOf(initial.gainVhf.toString()) }
    var gainL by remember { mutableStateOf(initial.gainL.toString()) }
    var locating by remember { mutableStateOf(false) }

    fun applyLocation(loc: Location?) {
        locating = false
        if (loc == null) {
            Toast.makeText(ctx, "No location fix. Check that location is on, or type it in.", Toast.LENGTH_LONG).show()
            return
        }
        lat = "%.4f".format(Locale.US, loc.latitude)
        lon = "%.4f".format(Locale.US, loc.longitude)
        if (loc.hasAltitude()) alt = "%.0f".format(Locale.US, loc.altitude)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.any { it }) currentLocation(ctx, ::applyLocation) else locating = false
    }
    fun locate() {
        locating = true
        val have = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (have) currentLocation(ctx, ::applyLocation)
        else permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    val parsed = run {
        val la = lat.toDoubleOrNull()?.takeIf { it in -90.0..90.0 }
        val lo = lon.toDoubleOrNull()?.takeIf { it in -180.0..180.0 }
        val al = alt.toDoubleOrNull()
        val me = minEl.toDoubleOrNull()?.takeIf { it in 0.0..89.0 }
        val h = hours.toIntOrNull()?.takeIf { it in 1..240 }
        val gv = gainVhf.toDoubleOrNull()
        val gl = gainL.toDoubleOrNull()
        if (name.isBlank() || la == null || lo == null || al == null || me == null || h == null || gv == null || gl == null) null
        else Station(name.trim(), la, lo, al, me, h, gv, gl)
    }

    TopBar {
        if (onCancel != null) IconButton(onClick = onCancel) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Ink.Text) }
        Text("Station", fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.padding(start = 8.dp))
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!initial.isSet) Text("Set where your antenna is to predict passes.", color = Ink.Text2)
        OutlinedButton(onClick = ::locate, enabled = !locating, modifier = Modifier.fillMaxWidth()) {
            Text(if (locating) "Finding location…" else "Use phone location")
        }
        StationField("Name", name, KeyboardType.Text) { name = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StationField("Latitude °", lat, KeyboardType.Decimal, Modifier.weight(1f), lat.toDoubleOrNull()?.let { it !in -90.0..90.0 } ?: lat.isNotEmpty()) { lat = it }
            StationField("Longitude °", lon, KeyboardType.Decimal, Modifier.weight(1f), lon.toDoubleOrNull()?.let { it !in -180.0..180.0 } ?: lon.isNotEmpty()) { lon = it }
        }
        StationField("Altitude (m)", alt, KeyboardType.Decimal) { alt = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StationField("Lowest peak °", minEl, KeyboardType.Decimal, Modifier.weight(1f)) { minEl = it }
            StationField("Look ahead (h)", hours, KeyboardType.Number, Modifier.weight(1f)) { hours = it }
        }
        Text("Receive antenna gain", color = Ink.Text2, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StationField("VHF/UHF dBi", gainVhf, KeyboardType.Decimal, Modifier.weight(1f)) { gainVhf = it }
            StationField("L-band dBi", gainL, KeyboardType.Decimal, Modifier.weight(1f)) { gainL = it }
        }
        Text("2 dBi suits a dipole, QFH or turnstile; 20 dBi a small dish.", color = Ink.Muted, fontSize = 12.sp)
        ActionButton("Save", null, Modifier.fillMaxWidth(), enabled = parsed != null) { parsed?.let(onSave) }
    }
}

@SuppressLint("MissingPermission") // only called once a location permission is granted
private fun currentLocation(ctx: Context, done: (Location?) -> Unit) {
    val lm = ctx.getSystemService(LocationManager::class.java)
    val provider = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
        .firstOrNull { lm.isProviderEnabled(it) }
        ?: return done(null)
    LocationManagerCompat.getCurrentLocation(lm, provider, null as android.os.CancellationSignal?, ContextCompat.getMainExecutor(ctx)) { loc ->
        done(loc ?: lm.getLastKnownLocation(provider))
    }
}

@Composable
private fun StationField(
    label: String, value: String, type: KeyboardType, modifier: Modifier = Modifier.fillMaxWidth(),
    isError: Boolean = false, onChange: (String) -> Unit,
) = OutlinedTextField(
    value, onChange, modifier, label = { Text(label) }, singleLine = true, isError = isError,
    keyboardOptions = KeyboardOptions(keyboardType = type),
)

// ── Shared pieces ───────────────────────────────────────────────────────

@Composable
private fun TopBar(content: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().background(Ink.Bg).padding(horizontal = 8.dp, vertical = 4.dp).heightIn(min = 48.dp),
    verticalAlignment = Alignment.CenterVertically, content = content,
)

@Composable
fun Card(onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxWidth()
        .background(Ink.Surface, RoundedCornerShape(10.dp))
        .border(1.dp, Ink.Line, RoundedCornerShape(10.dp))
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(14.dp),
    content = content,
)

private fun cardinal(az: Double): String {
    val dirs = listOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")
    return dirs[(((az % 360 + 360) % 360 + 11.25) / 22.5).toInt() % 16]
}

private fun duration(secs: Long) = "%dm %02ds".format(secs / 60, secs % 60)

private fun span(ms: Long): String {
    val s = abs(ms) / 1000
    return when {
        s >= 3600 -> "%dh %02dm".format(s / 3600, s / 60 % 60)
        else -> "%dm %02ds".format(s / 60, s % 60)
    }
}

private fun countdown(p: Pass, now: Long) =
    if (p.isLive(now)) "LIVE · ${span(p.los - now)} left" else "in ${span(p.aos - now)}"

private val clockFmt = DateTimeFormatter.ofPattern("HH:mm")
private val dayFmt = DateTimeFormatter.ofPattern("EEE HH:mm")

private fun dayTime(ms: Long, now: Long): String {
    val z = ZoneId.systemDefault()
    val d = Instant.ofEpochMilli(ms).atZone(z)
    return if (d.toLocalDate() == Instant.ofEpochMilli(now).atZone(z).toLocalDate()) "Today ${d.format(clockFmt)}" else d.format(dayFmt)
}

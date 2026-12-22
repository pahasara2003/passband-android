package com.example.bandscope.ui

import android.content.ContentValues
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.SatelliteAlt
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.bandscope.Link
import com.example.bandscope.Phase
import com.example.bandscope.SatState
import com.example.bandscope.SavedPass
import com.example.bandscope.SdrViewModel
import com.example.bandscope.Signal
import com.example.bandscope.Telemetry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun SatelliteScreen(vm: SdrViewModel) {
    val s by vm.satellites.state.collectAsState()
    LaunchedEffect(Unit) { vm.satellites.load() }
    val view = LocalView.current
    DisposableEffect(s.phase) {
        view.keepScreenOn = s.phase != Phase.Idle // Android pauses the app once the screen goes off
        onDispose { view.keepScreenOn = false }
    }
    val open = s.open
    when {
        s.phase != Phase.Idle -> DecodeView(s, vm)
        open != null -> PassView(open, onBack = { vm.satellites.open(null) }, onDelete = { vm.satellites.delete(open) })
        else -> StartView(s, vm)
    }
}

// ── Choosing what to decode ─────────────────────────────────────────────

@Composable
private fun StartView(s: SatState, vm: SdrViewModel) {
    val radio by vm.state.collectAsState()
    var picking by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm.satellites::openRecording) }
    val signal = s.signal

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp)) {
        item {
            Row(Modifier.fillMaxWidth().height(52.dp).padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Satellite", color = Ink.Text, fontSize = 17.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                IconButton(onClick = { settings = true }) { Icon(Icons.Outlined.Tune, "Radio settings", tint = Ink.Text2, modifier = Modifier.size(20.dp)) }
            }
        }
        item {
            Card {
                if (signal == null || s.signals.isEmpty()) {
                    Row(Modifier.height(120.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Ink.Lime)
                        Text("Loading decoders", color = Ink.Text2, fontSize = 14.sp, modifier = Modifier.padding(start = 12.dp))
                    }
                    return@Card
                }
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { picking = true }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(signal.name, color = Ink.Text, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                        Text("%.3f MHz".format(Locale.US, s.hz / 1e6), color = Ink.Sky, fontSize = 14.sp, fontFamily = Mono)
                    }
                    Icon(Icons.Outlined.ExpandMore, "Choose signal", tint = Ink.Text2)
                }
                if (signal.channels.size > 1) {
                    Spacer(Modifier.height(12.dp))
                    Choices(signal.channels.map { it.hz }, s.hz, { hz -> signal.channels.first { it.hz == hz }.let { "${it.label} ${formatHz(hz).removeSuffix(" MHz")}" } }, vm.satellites::chooseChannel)
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton("Decode", Icons.Outlined.SatelliteAlt, Modifier.weight(1f), onClick = vm.satellites::start)
                    ActionButton("Recording", Icons.Outlined.FolderOpen, Modifier.weight(1f), primary = false) { file.launch(arrayOf("audio/*", "application/octet-stream")) }
                }
                if (radio.biasTee) Text("Bias tee is on", color = Ink.Orange, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
                s.note?.let { Text(it, color = Ink.Bad, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp)) }
            }
        }
        item { Text("Saved passes", color = Ink.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 4.dp, top = 24.dp, bottom = 8.dp)) }
        if (s.passes.isEmpty()) item { Text("Pictures and telemetry appear here after a decode.", color = Ink.Muted, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp)) }
        items(s.passes, key = { it.dir.name }) { p -> PassRow(p) { vm.satellites.open(p) } }
    }
    if (picking) SignalPicker(s.signals, onPick = { vm.satellites.choose(it); picking = false }, onDismiss = { picking = false })
    if (settings) SettingsSheet(radio, vm, onDismiss = { settings = false })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SignalPicker(signals: List<Signal>, onPick: (Signal) -> Unit, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Ink.Surface) {
        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true,
            placeholder = { Text("Satellite or frequency", color = Ink.Muted) }, shape = RoundedCornerShape(10.dp),
        )
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(0.8f).padding(top = 8.dp)) {
            val shown = signals.filter { s -> query.isBlank() || s.name.contains(query.trim(), true) || s.channels.any { "%.3f %s".format(Locale.US, it.hz / 1e6, it.label).contains(query.trim(), true) } }
            items(shown, key = { it.id }) { s ->
                Row(Modifier.fillMaxWidth().clickable { onPick(s) }.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(s.name, color = Ink.Text, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Text("%.3f MHz".format(Locale.US, s.channels.first().hz / 1e6), color = Ink.Sky, fontSize = 13.sp, fontFamily = Mono)
                }
            }
        }
    }
}

// ── Decoding ────────────────────────────────────────────────────────────

@Composable
private fun DecodeView(s: SatState, vm: SdrViewModel) {
    val building = s.phase == Phase.Building
    val head = @Composable {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp).height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(s.follow?.name ?: s.signal?.name ?: "", color = Ink.Text, fontSize = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("%.3f MHz".format(Locale.US, s.hz / 1e6) + if (s.follow != null) " · Doppler corrected" else "", color = Ink.Sky, fontSize = 12.sp, fontFamily = Mono, maxLines = 1)
            }
            if (!building) ActionButton("Stop", Icons.Outlined.Stop, primary = false, onClick = vm.satellites::stop)
        }
        s.progress?.let { LinearProgressIndicator({ it }, Modifier.fillMaxWidth().height(2.dp), color = Ink.Lime, trackColor = Ink.Raised, drawStopIndicator = {}, gapSize = 0.dp) }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Figures(s, vm, Modifier.weight(1f))
            Constellation(s.points, Modifier.size(96.dp))
        }
    }
    val result = @Composable { m: Modifier ->
        Box(m.fillMaxWidth().clipToBounds(), contentAlignment = Alignment.Center) {
            val pic = s.picture
            val tel = s.telemetry
            when {
                pic != null -> BoxWithConstraints(Modifier.fillMaxSize()) {
                    // grows from the top, then scrolls so the newest rows stay in view
                    val full = maxWidth * pic.height / pic.width > maxHeight
                    Image(pic.asImageBitmap(), "Picture so far", Modifier.fillMaxSize(), alignment = if (full) Alignment.BottomCenter else Alignment.TopCenter, contentScale = ContentScale.FillWidth)
                }
                tel != null -> TelemetryList(tel)
                else -> Text(if (s.status?.locked == true) "Receiving data" else "Waiting for the signal", color = Ink.Muted, fontSize = 14.sp)
            }
            if (building) Row(
                Modifier.clip(RoundedCornerShape(10.dp)).background(Ink.Bg.copy(alpha = 0.9f)).padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Ink.Lime)
                Text("Building the results", color = Ink.Text, fontSize = 14.sp, modifier = Modifier.padding(start = 12.dp))
            }
        }
    }
    if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE) {
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxHeight()) { head(); if (!building) SignalScope(s, vm, Modifier.weight(1f)) }
            result(Modifier.weight(1f).fillMaxHeight())
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            head()
            if (!building) SignalScope(s, vm, Modifier.height(190.dp))
            result(Modifier.weight(1f))
        }
    }
}

/** Spectrum and waterfall of just the signal's neighbourhood. */
@Composable
private fun SignalScope(s: SatState, vm: SdrViewModel, modifier: Modifier) {
    val r by vm.state.collectAsState()
    val frame = vm.spectrum.collectAsState()
    val tick = remember { mutableIntStateOf(0) }
    val waterfall = rememberWaterfall(vm, r, tick)
    val width = s.signal?.width ?: 0.0
    val span = (width * 2.5).coerceIn(40_000.0, r.sampleRate.toDouble())
    val vfo = (s.hz - r.centerHz).toDouble()
    val room = (r.sampleRate - span) / 2
    val vp = Viewport(r.centerHz, r.sampleRate, span, vfo.coerceIn(-room, room))
    val band = -width / 2 to width / 2
    Column(modifier) {
        Spectrum(frame, vp, vfo, band, r.floorDb, r.topDb, Modifier.weight(0.5f).fillMaxWidth())
        Waterfall(waterfall, tick, vp, vfo, band, Modifier.weight(0.5f).fillMaxWidth())
    }
}

@Composable
private fun Figures(s: SatState, vm: SdrViewModel, modifier: Modifier) {
    val st = s.status
    val link = vm.state.collectAsState().value.link
    val (word, tint) = when {
        s.phase == Phase.Building -> "Signal ended" to Ink.Text2
        link is Link.Connecting || link is Link.Idle -> "Connecting" to Ink.Text2
        st?.locked == true -> "Locked" to Ink.Lime
        st?.syncing == true -> "Syncing" to Ink.Orange
        else -> "Searching" to Ink.Text2
    }
    Column(modifier) {
        Text(word, color = tint, fontSize = 22.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Figure("SNR", "%.1f dB".format(Locale.US, st?.snr ?: 0f), Ink.Text)
            Figure("Best", "%.1f dB".format(Locale.US, st?.peakSnr ?: 0f), Ink.Text)
            Figure("Data", formatBytes(st?.bytes ?: 0), Ink.Text)
        }
        if ((st?.dropped ?: 0) > 0) Text("Phone can't keep up, samples lost", color = Ink.Bad, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun Figure(label: String, value: String, color: Color) = Column {
    Text(label, color = Ink.Muted, fontSize = 11.sp)
    Text(value, color = color, fontSize = 14.sp, fontFamily = Mono)
}

private fun formatBytes(n: Long) = when {
    n >= 1_000_000 -> "%.1f MB".format(Locale.US, n / 1e6)
    else -> "${n / 1000} kB"
}

@Composable
private fun Constellation(iq: FloatArray, modifier: Modifier) = Canvas(modifier.border(1.dp, Ink.Line, RoundedCornerShape(8.dp)).clipToBounds()) {
    val c = size.width / 2
    drawLine(Ink.Line, Offset(c, 0f), Offset(c, size.height))
    drawLine(Ink.Line, Offset(0f, c), Offset(size.width, c))
    val scale = c / 1.6f
    drawPoints(List(iq.size / 2) { Offset(c + iq[2 * it] * scale, c - iq[2 * it + 1] * scale) }, PointMode.Points, Ink.Pink, 2.dp.toPx(), alpha = 0.7f)
}

@Composable
private fun TelemetryList(t: Telemetry) = LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
    item {
        Text(t.satellite, color = Ink.Text, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        Text("${t.type} · frame ${t.frames}", color = Ink.Text2, fontSize = 13.sp)
    }
    items(t.messages) { (slot, text) ->
        Text(slot, color = Ink.Pink, fontSize = 13.sp, modifier = Modifier.padding(top = 16.dp))
        Text(text, color = Ink.Text, fontSize = 14.sp)
    }
    val tints = listOf(Ink.Sky, Ink.Orange, Ink.Violet, Ink.Pink, Ink.Lime)
    t.fields.groupBy { it.first }.entries.forEachIndexed { i, (group, fields) ->
        item { Text(group, color = tints[i % tints.size], fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)) }
        items(fields) { (_, name, value) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Text(name, color = Ink.Text2, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text(value, color = Ink.Text, fontSize = 13.sp, fontFamily = Mono)
            }
        }
    }
}

// ── Saved passes ────────────────────────────────────────────────────────

private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm")

private fun summary(p: SavedPass) = listOfNotNull(
    p.time?.format(DATE),
    p.images.size.takeIf { it > 0 }?.let { if (it == 1) "1 picture" else "$it pictures" },
    if (p.report != null) "telemetry" else null,
).joinToString(" · ")

/** Loads a picture no larger than it is needed. */
@Composable
private fun rememberPicture(file: File, maxSide: Int): Bitmap? = produceState<Bitmap?>(null, file) {
    value = withContext(Dispatchers.IO) {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        var n = 1
        while (maxOf(o.outWidth, o.outHeight) / n > maxSide) n *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = n })
    }
}.value

@Composable
private fun PassRow(p: SavedPass, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(vertical = 8.dp, horizontal = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Box(Modifier.size(64.dp).clip(RoundedCornerShape(8.dp)).background(Ink.Raised), contentAlignment = Alignment.Center) {
        val pic = p.images.firstOrNull()?.let { rememberPicture(it, 400) }
        if (pic != null) Image(pic.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Outlined.SatelliteAlt, null, tint = Ink.Muted)
    }
    Column(Modifier.padding(start = 12.dp)) {
        Text(p.title, color = Ink.Text, fontSize = 15.sp)
        Text(summary(p), color = Ink.Text2, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun PassView(p: SavedPass, onBack: () -> Unit, onDelete: () -> Unit) {
    var shown by remember(p.dir) { mutableStateOf<File?>(null) }
    var confirm by remember { mutableStateOf(false) }
    BackHandler { if (shown != null) shown = null else onBack() }
    shown?.let { return PictureView(it) { shown = null } }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Ink.Text) }
            Column(Modifier.weight(1f)) {
                Text(p.title, color = Ink.Text, fontSize = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(summary(p), color = Ink.Text2, fontSize = 12.sp)
            }
            IconButton(onClick = { confirm = true }) { Icon(Icons.Outlined.Delete, "Delete pass", tint = Ink.Text2) }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            items(p.images, key = { it.path }) { f ->
                Column(Modifier.fillMaxWidth().clickable { shown = f }) {
                    val pic = rememberPicture(f, 1600)
                    if (pic != null) Image(pic.asImageBitmap(), pictureName(f), Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.FillWidth)
                    else Box(Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(8.dp)).background(Ink.Raised))
                    Text(pictureName(f), color = Ink.Text2, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                }
            }
            p.report?.let { r -> item { Text(remember(r) { r.readText().take(60_000) }, color = Ink.Text, fontSize = 12.sp, fontFamily = Mono) } }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false }, containerColor = Ink.Surface,
        title = { Text("Delete this pass?", color = Ink.Text, fontSize = 17.sp, fontWeight = FontWeight.Medium) },
        text = { Text("Its pictures and data are removed from the phone. Copies in your gallery stay.", color = Ink.Text2) },
        confirmButton = { TextButton(onClick = { confirm = false; onDelete() }) { Text("Delete", color = Ink.Bad) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Keep", color = Ink.Text) } },
    )
}

/** SatDump's file name without the instrument it repeats: MSU-MR/msu_mr_rgb_MCIR_map.png is "MCIR map". */
private fun pictureName(f: File) =
    f.nameWithoutExtension.removePrefix(f.parentFile!!.name.lowercase().replace('-', '_') + "_").removePrefix("rgb_").replace('_', ' ')

@Composable
private fun PictureView(f: File, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.fillMaxSize().background(Ink.Bg)) {
        rememberPicture(f, 4096)?.let {
            Image(
                it.asImageBitmap(), pictureName(f),
                Modifier.fillMaxSize().clipToBounds().pointerInput(Unit) {
                    detectTransformGestures { centroid, move, change, _ ->
                        val z = (zoom * change).coerceIn(1f, 12f)
                        val c = Offset(size.width / 2f, size.height / 2f)
                        val room = Offset(size.width * (z - 1) / 2, size.height * (z - 1) / 2)
                        val p = (pan - (centroid - c)) * (z / zoom) + (centroid - c) + move // the point between the fingers stays put
                        pan = Offset(p.x.coerceIn(-room.x, room.x), p.y.coerceIn(-room.y, room.y))
                        zoom = z
                    }
                }.graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y },
                contentScale = ContentScale.Fit,
            )
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            ActionButton("Back", Icons.AutoMirrored.Filled.ArrowBack, primary = false, onClick = onBack)
            ActionButton("Save to gallery", Icons.Outlined.Download, primary = false) {
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { runCatching { saveToGallery(ctx, f) }.isSuccess }
                    Toast.makeText(ctx, if (ok) "Saved to Pictures/Passband" else "Could not save the picture", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

private fun saveToGallery(ctx: Context, f: File) {
    val uri = ctx.contentResolver.insert(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, f.name)
            put(MediaStore.Images.Media.MIME_TYPE, if (f.extension == "png") "image/png" else "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Passband")
        },
    )!!
    ctx.contentResolver.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
}

// ── Shared ──────────────────────────────────────────────────────────────

@Composable
fun ActionButton(text: String, icon: ImageVector?, modifier: Modifier = Modifier, primary: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) {
    val fg = when { !enabled -> Ink.Muted; primary -> Ink.Bg; else -> Ink.Text }
    Row(
        modifier.height(44.dp).clip(RoundedCornerShape(10.dp)).background(if (primary && enabled) Ink.Lime else Ink.Raised)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) Icon(icon, null, tint = fg, modifier = Modifier.size(18.dp))
        if (icon != null) Spacer(Modifier.width(8.dp))
        Text(text, color = fg, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

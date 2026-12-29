package com.example.bandscope.ui

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import app.sattrack.Fix
import app.sattrack.Station
import app.sattrack.TrackPoint
import java.io.DataInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.math.*

private val Ocean = Color(0xFF0A1420)
private val Land = Color(0xFF24384A)
private val Coast = Color(0xFF4B6C86)
private val SunTint = Color(0xFFFFD54A)

private val TINTS = mapOf(
    59051L to Ink.Sky, 57166L to Ink.Violet, 25544L to Ink.Orange, 27607L to Ink.Pink, 39444L to Color(0xFF2FE0B5),
    44909L to Color(0xFFFFB3A7), 61781L to Color(0xFF8C9EFF), 69935L to Color(0xFFD7E8A0),
)
fun tint(norad: Long) = TINTS[norad] ?: Ink.Text
fun shortName(name: String) = name.substringBefore(" (")

/** Coastlines in map degrees: x is longitude + 180, y is 90 - latitude. */
private class Coastlines(ctx: Context) {
    val land = Path().apply { fillType = PathFillType.EvenOdd }
    val coast = Path()

    init {
        DataInputStream(ctx.assets.open("land.bin").buffered()).use { s ->
            while (s.available() > 0) {
                var px = 0f
                var py = 0f
                repeat(s.readShort().toInt()) { i ->
                    val x = s.readShort() / 100f + 180
                    val y = 90 - s.readShort() / 100f
                    if (i == 0) land.moveTo(x, y) else land.lineTo(x, y)
                    // the edges that only close a shape along the map's border are no coast
                    val border = abs(x - px) > 180 || y > 179.8f && py > 179.8f || (x < .1f || x > 359.9f) && x == px
                    if (i == 0 || border) coast.moveTo(x, y) else coast.lineTo(x, y)
                    px = x; py = y
                }
                land.close()
            }
        }
    }
}

/** Night half of the map, in map degrees. */
private fun nightPath(sunLat: Double, sunLon: Double) = Path().apply {
    val decl = Math.toRadians(if (abs(sunLat) < .1) .1 else sunLat)
    val dark = if (decl > 0) 180f else 0f // the pole in darkness
    moveTo(0f, dark)
    for (x in 0..360 step 2) {
        val lat = Math.toDegrees(atan(-cos(Math.toRadians(x - 180 - sunLon)) / tan(decl)))
        lineTo(x.toFloat(), (90 - lat).toFloat())
    }
    lineTo(360f, dark)
    close()
}

/** The map around [mid], drawn once at [k] pixels a degree and half as large again as the view, so dragging only slides it. */
private class Backdrop(val image: ImageBitmap, val mid: Offset, val k: Float, val night: Path?)

private fun backdrop(lines: Coastlines, night: Path?, view: Size, mid: Offset, k: Float, line: Float): Backdrop {
    val image = ImageBitmap((view.width * 1.5f).toInt(), (view.height * 1.5f).toInt())
    Canvas(image).run {
        translate(image.width / 2 - mid.x * k, image.height / 2 - mid.y * k)
        scale(k, k)
        drawPath(lines.land, Paint().apply { color = Land })
        drawPath(lines.coast, Paint().apply { color = Coast; style = PaintingStyle.Stroke; strokeWidth = line / k })
        night?.let { drawPath(it, Paint().apply { color = Color.Black.copy(alpha = 0.42f) }) }
    }
    return Backdrop(image, mid, k, night)
}

/** The edge of the area that sees a satellite, as latitude and longitude. */
fun footprint(lat: Double, lon: Double, altKm: Double): List<Pair<Double, Double>> {
    val a = acos(6371.0 / (6371.0 + altKm))
    val la = Math.toRadians(lat)
    return (0..120).map {
        val b = 2 * PI * it / 120
        val la2 = asin(sin(la) * cos(a) + cos(la) * sin(a) * cos(b))
        val lo2 = Math.toRadians(lon) + atan2(sin(b) * sin(a) * cos(la), cos(a) - sin(la) * sin(la2))
        Math.toDegrees(la2) to (Math.toDegrees(lo2) + 540) % 360 - 180
    }
}

/**
 * World map with every satellite where it is now, opening on the station. It fills the view and the rest is a drag
 * away; pinch to look closer, tap a satellite to pick it. Each change of [show] brings the picked one into view.
 */
@Composable
fun WorldMap(fix: State<Fix?>, selected: Long?, tracks: Map<Long, List<TrackPoint>>, station: Station, onSelect: (Long) -> Unit, show: Int, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val coastlines = remember { Coastlines(ctx) }
    val measurer = rememberTextMeasurer(cacheSize = 32)
    var zoom by remember { mutableFloatStateOf(1f) }
    var mid by remember { mutableStateOf(Offset((station.lon + 180).toFloat(), 90f)) } // map degrees at the middle
    val sun = fix.value?.let { (it.sunLat * 20).roundToInt() / 20.0 to (it.sunLon * 5).roundToInt() / 5.0 }
    val night = remember(sun) { sun?.let { nightPath(it.first, it.second) } }
    val pick by rememberUpdatedState(onSelect)

    fun scale(s: Size) = max(s.width / 360, s.height / 180) * zoom
    fun held(p: Offset, s: Size): Offset { // keeps the map over the whole view
        val k = scale(s)
        val hx = min(s.width / 2 / k, 180f)
        val hy = min(s.height / 2 / k, 90f)
        return Offset(p.x.coerceIn(hx, 360 - hx), p.y.coerceIn(hy, 180 - hy))
    }

    var view by remember { mutableStateOf(Size.Zero) }
    var back by remember { mutableStateOf<Backdrop?>(null) }
    val line = with(LocalDensity.current) { 1.dp.toPx() }
    LaunchedEffect(view, night) {
        if (view.minDimension > 0) snapshotFlow { held(mid, view) to scale(view) }.conflate().collect { (m, k) ->
            val b = back
            val off = b?.let { (m - it.mid) * k }
            if (b == null || off == null || b.k != k || b.night !== night || abs(off.x) > view.width * .08f || abs(off.y) > view.height * .08f)
                back = withContext(Dispatchers.Default) { backdrop(coastlines, night, view, m, k, line) }
        }
    }
    LaunchedEffect(show) {
        if (show == 0) return@LaunchedEffect // starts on the station
        val s = snapshotFlow { fix.value?.sats?.find { it.norad == selected } }.filterNotNull().first()
        val p = Offset((s.lon + 180).toFloat(), (90 - s.lat).toFloat())
        val d = (p - held(mid, view)) * scale(view)
        if (abs(d.x) > view.width * .45f || abs(d.y) > view.height * .48f) mid = held(p, view)
    }

    Canvas(
        modifier.clipToBounds().onSizeChanged { view = it.toSize() }
            .pointerInput(Unit) {
                val view = Size(size.width.toFloat(), size.height.toFloat())
                detectTransformGestures { centroid, pan, change, _ ->
                    val c = Offset(view.width / 2, view.height / 2)
                    val pinned = held(mid, view) + (centroid - c) / scale(view) // stays under the fingers
                    zoom = (zoom * change).coerceIn(1f, 24f)
                    mid = held(pinned - (centroid + pan - c) / scale(view), view)
                }
            }
            .pointerInput(Unit) {
                val view = Size(size.width.toFloat(), size.height.toFloat())
                detectTapGestures(
                    onDoubleTap = { o ->
                        val at = held(mid, view) + (o - Offset(view.width / 2, view.height / 2)) / scale(view)
                        zoom = if (zoom > 1.5f) 1f else 3f
                        mid = held(at, view)
                    },
                ) { o ->
                    val m = held(mid, view)
                    val k = scale(view)
                    fix.value?.sats?.map { s ->
                        s to (Offset((s.lon + 180).toFloat() - m.x, (90 - s.lat).toFloat() - m.y) * k + Offset(view.width / 2, view.height / 2) - o).getDistance()
                    }?.minByOrNull { it.second }?.takeIf { it.second < 36.dp.toPx() }?.let { pick(it.first.norad) }
                }
            },
    ) {
        val k = scale(size)
        val m = held(mid, size)
        val org = Offset(size.width / 2 - m.x * k, size.height / 2 - m.y * k)
        fun at(lat: Double, lon: Double) = Offset(org.x + (lon + 180).toFloat() * k, org.y + (90 - lat).toFloat() * k)

        drawRect(Ocean)
        back?.let { b ->
            val z = k / b.k
            withTransform({ translate(org.x + b.mid.x * k - b.image.width / 2 * z, org.y + b.mid.y * k - b.image.height / 2 * z); scale(z, z, Offset.Zero) }) { drawImage(b.image) }
        }
        for (lon in -150..150 step 30) at(0.0, lon.toDouble()).x.let { drawLine(Ink.Line, Offset(it, 0f), Offset(it, size.height)) }
        for (lat in -60..60 step 30) at(lat.toDouble(), 0.0).y.let { drawLine(Ink.Line, Offset(0f, it), Offset(size.width, it)) }

        val f = fix.value ?: return@Canvas
        at(f.sunLat, f.sunLon).let {
            drawCircle(SunTint, 9.dp.toPx(), it, alpha = 0.2f)
            drawCircle(SunTint, 3.5.dp.toPx(), it)
        }

        val chosen = f.sats.find { it.norad == selected }
        if (chosen != null) {
            val c = tint(chosen.norad)
            val ring = footprint(chosen.lat, chosen.lon, chosen.altKm)
            polyline(ring, ::at)?.let { drawPath(it, c, alpha = 0.7f, style = Stroke(1.2.dp.toPx())) }
            val future = tracks[chosen.norad].orEmpty().filter { it.t > f.now }
            polyline(listOf(chosen.lat to chosen.lon) + future.map { it.lat to it.lon }, ::at)?.let { drawPath(it, c, alpha = 0.5f, style = Stroke(1.4.dp.toPx())) }
            // arrows stay put on the path, one every 10 minutes
            future.zipWithNext { a, b -> if (a.t / 600_000 != b.t / 600_000 && abs(b.lon - a.lon) < 180) arrow(at(a.lat, a.lon), at(b.lat, b.lon), 5.dp.toPx(), c) }
        }
        // Tails: bright at the satellite, fading out behind it
        for (s in f.sats) {
            val span = if (s.norad == selected) 30 * 60_000f else 15 * 60_000f
            val tail = tracks[s.norad].orEmpty().filter { it.t < f.now && it.t > f.now - span } + TrackPoint(f.now, s.lat, s.lon)
            tail.zipWithNext { a, b ->
                val fresh = 1 - (f.now - b.t) / span
                if (abs(b.lon - a.lon) < 180) drawLine(tint(s.norad), at(a.lat, a.lon), at(b.lat, b.lon), (1 + 3.5f * fresh).dp.toPx(), alpha = 0.95f * fresh)
            }
        }

        val used = ArrayList<Rect>()
        f.sats.forEach { used += Rect(at(it.lat, it.lon), 7.dp.toPx()) }
        if (station.isSet) {
            val s = at(station.lat, station.lon)
            chosen?.takeIf { it.el > 0 && abs(it.lon - station.lon) < 180 }?.let { drawLine(Ink.Lime, s, at(it.lat, it.lon), 1.5.dp.toPx()) }
            drawCircle(Ink.Bg, 5.dp.toPx(), s)
            drawCircle(Ink.Text, 3.5.dp.toPx(), s)
            used += Rect(s, 6.dp.toPx())
        }
        for (s in f.sats.sortedBy { it.norad == selected }) marker(at(s.lat, s.lon), s.norad, s.norad == selected, station.isSet && s.el > 0)
        // the chosen one gets its name first, when there is not room for all
        for (s in f.sats.sortedByDescending { it.norad == selected }) label(measurer, shortName(s.name), at(s.lat, s.lon), if (s.norad == selected) Ink.Text else Ink.Text2, used)
        label(measurer, "Sun", at(f.sunLat, f.sunLon), SunTint, used)
    }
}

/** Solid arrowhead at [a], pointing to [b]. */
private fun DrawScope.arrow(a: Offset, b: Offset, size: Float, color: Color) {
    val d = (b - a).let { if (it.getDistance() > 0) it / it.getDistance() else return } * size
    drawPath(Path().apply {
        moveTo(a.x + d.x, a.y + d.y); lineTo(a.x - d.x * .6f - d.y * .8f, a.y - d.y * .6f + d.x * .8f)
        lineTo(a.x - d.x * .6f + d.y * .8f, a.y - d.y * .6f - d.x * .8f); close()
    }, color)
}

private fun DrawScope.marker(p: Offset, norad: Long, chosen: Boolean, inView: Boolean) {
    val c = tint(norad)
    drawCircle(c, (if (chosen) 12 else 8).dp.toPx(), p, alpha = 0.28f)
    if (inView) drawCircle(Ink.Lime, 8.dp.toPx(), p, style = Stroke(1.6.dp.toPx()))
    drawCircle(c, (if (chosen) 5 else 4).dp.toPx(), p)
    if (chosen) drawCircle(Color.White, 2.dp.toPx(), p)
}

/** Name beside a point, on whichever side is free. */
private fun DrawScope.label(measurer: TextMeasurer, text: String, p: Offset, color: Color, used: MutableList<Rect>) {
    val t = measurer.measure(text, TextStyle(color = color, fontSize = 11.sp))
    val pad = 4.dp.toPx()
    val gap = 9.dp.toPx()
    val s = Size(t.size.width + 2 * pad, t.size.height + pad / 2)
    val spots = listOf(
        Offset(p.x + gap, p.y - s.height / 2), Offset(p.x - gap - s.width, p.y - s.height / 2),
        Offset(p.x - s.width / 2, p.y - gap - s.height), Offset(p.x - s.width / 2, p.y + gap),
    ).map { Rect(it, s) }
    if (!Rect(Offset.Zero, size).inflate(gap).contains(p)) return
    val r = spots.firstOrNull { r -> r.left >= 0 && r.top >= 0 && r.right <= size.width && r.bottom <= size.height && used.none(r::overlaps) } ?: return
    used += r
    drawRoundRect(Ink.Bg, r.topLeft, r.size, CornerRadius(pad), alpha = 0.65f)
    drawText(t, topLeft = r.topLeft + Offset(pad, pad / 4))
}

/** Joins points on the map, lifting the pen where the line leaves one side and enters the other. */
private fun polyline(points: List<Pair<Double, Double>>, at: (Double, Double) -> Offset): Path? {
    if (points.size < 2) return null
    return Path().apply {
        points.forEachIndexed { i, (lat, lon) ->
            val o = at(lat, lon)
            if (i == 0 || abs(lon - points[i - 1].second) > 180) moveTo(o.x, o.y) else lineTo(o.x, o.y)
        }
    }
}

/**
 * The sky over the station, straight up in the middle and the horizon at the rim. Satellites that are up are drawn
 * where they are; the others sit just outside the rim, in the direction they are below it.
 */
@Composable
fun SkyDome(fix: State<Fix?>, selected: Long?, path: List<app.sattrack.SkyPoint>, onSelect: (Long) -> Unit, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val pick by rememberUpdatedState(onSelect)
    fun place(s: Size, az: Double, el: Double, rim: Float): Offset {
        val r = min(s.width, s.height) / 2 - 2 * rim
        val rr = if (el >= 0) r * ((90 - el) / 90).toFloat() else r + rim * 0.75f
        val a = Math.toRadians(az)
        return Offset(s.width / 2 + rr * sin(a).toFloat(), s.height / 2 - rr * cos(a).toFloat())
    }
    Canvas(
        modifier.pointerInput(Unit) {
            detectTapGestures { o ->
                val s = Size(size.width.toFloat(), size.height.toFloat())
                fix.value?.sats?.map { it to (place(s, it.az, it.el, 12.dp.toPx()) - o).getDistance() }
                    ?.minByOrNull { it.second }?.takeIf { it.second < 36.dp.toPx() }?.let { pick(it.first.norad) }
            }
        },
    ) {
        val rim = 12.dp.toPx()
        val c = Offset(size.width / 2, size.height / 2)
        val r = min(size.width, size.height) / 2 - 2 * rim
        drawCircle(Ocean, r, c)
        for (el in listOf(0, 30, 60)) drawCircle(if (el == 0) Coast else Ink.Line, r * (90 - el) / 90f, c, style = Stroke(1.dp.toPx()))
        drawLine(Ink.Line, c - Offset(r, 0f), c + Offset(r, 0f))
        drawLine(Ink.Line, c - Offset(0f, r), c + Offset(0f, r))
        val used = ArrayList<Rect>()
        for ((txt, az) in listOf("N" to 0.0, "E" to 90.0, "S" to 180.0, "W" to 270.0)) {
            val t = measurer.measure(txt, TextStyle(color = Ink.Text2, fontSize = 12.sp))
            val a = Math.toRadians(az)
            val p = Offset(c.x + (r - rim) * sin(a).toFloat(), c.y - (r - rim) * cos(a).toFloat())
            drawText(t, topLeft = Offset(p.x - t.size.width / 2, p.y - t.size.height / 2))
            used += Rect(p, 8.dp.toPx())
        }
        val f = fix.value ?: return@Canvas
        if (path.size > 1 && selected != null) {
            // brightens the way the satellite crosses
            path.zipWithNext().forEachIndexed { i, (a, b) ->
                drawLine(tint(selected), place(size, a.az, max(a.el, 0.0), rim), place(size, b.az, max(b.el, 0.0), rim), 3.dp.toPx(), alpha = 0.1f + 0.9f * (i + 1) / path.size)
            }
            val half = path.size / 2
            if (half < path.lastIndex) arrow(place(size, path[half].az, path[half].el, rim), place(size, path[half + 1].az, path[half + 1].el, rim), 7.dp.toPx(), tint(selected))
        }
        if (f.sats.none { it.el > 0 }) {
            val t = measurer.measure("Nothing up now", TextStyle(color = Ink.Text2, fontSize = 12.sp))
            drawText(t, topLeft = Offset(c.x - t.size.width / 2, c.y - t.size.height / 2))
        }
        f.sats.forEach { used += Rect(place(size, it.az, it.el, rim), 6.dp.toPx()) }
        for (s in f.sats.sortedBy { it.norad == selected }) {
            val p = place(size, s.az, s.el, rim)
            if (s.el > 0) {
                marker(p, s.norad, s.norad == selected, true)
                label(measurer, shortName(s.name), p, Ink.Text, used)
            } else {
                drawCircle(tint(s.norad), (if (s.norad == selected) 5f else 3.5f).dp.toPx(), p, alpha = if (s.norad == selected) 1f else 0.6f, style = Stroke(1.6.dp.toPx()))
            }
        }
    }
}

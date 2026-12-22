package com.example.bandscope.ui

import kotlin.math.roundToLong
import kotlin.math.roundToInt
import kotlin.math.min
import kotlin.math.abs
import com.example.bandscope.SpectrumFrame
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.bandscope.dsp.Mode
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/** The visible slice of the band. Offsets are Hz relative to the tuner centre. */
class Viewport(val centerHz: Long, val fs: Int, val span: Double, val mid: Double) {
    val left = mid - span / 2
    fun x(offset: Double, w: Float) = ((offset - left) / span * w).toFloat()
}

/** Passband edges relative to the VFO. */
fun passband(mode: Mode, bw: Int): Pair<Double, Double> = when (mode) {
    Mode.USB -> 0.0 to bw.toDouble()
    Mode.LSB -> -bw.toDouble() to 0.0
    else -> -bw / 2.0 to bw / 2.0
}

private fun DrawScope.needleAndBand(vp: Viewport, vfo: Double, band: Pair<Double, Double>, bandAlpha: Float, needleAlpha: Float) {
    val w = size.width
    val x0 = vp.x(vfo + band.first, w)
    val x1 = max(vp.x(vfo + band.second, w), x0 + 1f)
    drawRect(Ink.Text.copy(alpha = bandAlpha), Offset(x0, 0f), Size(x1 - x0, size.height))
    val xv = vp.x(vfo, w)
    drawLine(Ink.Needle.copy(alpha = needleAlpha), Offset(xv, 0f), Offset(xv, size.height), 1.5.dp.toPx())
}

@Composable
fun Spectrum(
    frame: State<SpectrumFrame?>,
    vp: Viewport,
    vfo: Double,
    band: Pair<Double, Double>,
    floorDb: Float,
    topDb: Float,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val label = remember { TextStyle(color = Ink.Muted, fontSize = 10.sp, fontFamily = Mono) }
    Canvas(modifier.clipToBounds()) {
        val w = size.width
        val h = size.height
        val range = max(topDb - floorDb, 1f)
        fun y(db: Float) = h - (db - floorDb) / range * h
        val pad = 4.dp.toPx()

        // Level grid every 10 dB
        var g = floor(floorDb / 10f) * 10f + 10f // the floor itself gets no label
        while (g < topDb) {
            val yy = y(g)
            drawLine(Ink.Line, Offset(0f, yy), Offset(w, yy), 1f)
            drawText(measurer.measure(formatDb(g), label), topLeft = Offset(pad, yy + 2f))
            g += 10f
        }

        // Frequency grid at 1-2-5 steps, labelled in MHz
        val raw = vp.span / 4
        val pow10 = 10.0.pow(floor(log10(raw)))
        val step = listOf(1.0, 2.0, 5.0, 10.0).first { it * pow10 >= raw } * pow10
        val decimals = ceil(-log10(step / 1e6)).toInt().coerceIn(0, 6)
        val absLeft = vp.centerHz + vp.left
        var f = ceil(absLeft / step) * step
        while (f < absLeft + vp.span) {
            val x = vp.x(f - vp.centerHz, w)
            drawLine(Ink.Line, Offset(x, 0f), Offset(x, h), 1f)
            drawText(measurer.measure(String.format(Locale.US, "%.${decimals}f", f / 1e6), label), topLeft = Offset(x + pad, h - 14.dp.toPx()))
            f += step
        }

        needleAndBand(vp, vfo, band, 0.08f, 0f)

        val fr = frame.value
        // Placed by the frequency it was captured at, which trails the tuner right after a retune
        val lo = if (fr == null) 0.0 else fr.centerHz - vp.centerHz - fr.fs / 2.0
        val start = max(vp.x(lo, w), 0f)
        val end = if (fr == null) 0f else min(vp.x(lo + fr.fs, w), w)
        if (fr != null && start < end) {
            val data = fr.db
            val n = data.size
            val binHz = fr.fs.toDouble() / n
            fun bin(offset: Double) = ((offset - lo) / binHz).toInt().coerceIn(0, n - 1)
            val line = Path()
            val stepPx = 2f
            var x = start
            while (x <= end) {
                val b0 = bin(vp.left + x / w * vp.span)
                val b1 = max(b0, bin(vp.left + (x + stepPx) / w * vp.span) - 1)
                var peak = data[b0]
                for (b in b0 + 1..b1) if (data[b] > peak) peak = data[b]
                val yy = y(peak).coerceIn(0f, h)
                if (x == start) line.moveTo(x, yy) else line.lineTo(x, yy)
                x += stepPx
            }
            val fill = Path().apply {
                addPath(line); lineTo(x - stepPx, h); lineTo(start, h); close()
            }
            // Same colour scale as the waterfall: a level's height and its waterfall colour match
            drawPath(fill, Brush.verticalGradient(List(9) { viridis(1 - it / 8f) }, 0f, h), alpha = 0.35f)
            // the line starts at mid-blue so the noise floor stays readable on the dark background
            drawPath(line, Brush.verticalGradient(List(9) { viridis(1 - it / 8f * 0.65f) }, 0f, h), style = Stroke(width = 1.25.dp.toPx()))
        }

        val xv = vp.x(vfo, w)
        drawLine(Ink.Needle, Offset(xv, 0f), Offset(xv, h), 1.5.dp.toPx())
    }
}

/**
 * Ring of waterfall rows; [head] is the newest row. Frames wider than [width] are max-decimated,
 * which keeps the bitmap small enough to re-upload to the GPU every frame.
 */
class WaterfallBuffer(val bins: Int, val fs: Int, centerHz: Long, val height: Int = 256) {
    val width = minOf(bins, MAX_WIDTH)
    private val bitmap: Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Ink.Bg.toArgb()) }
    val image = bitmap.asImageBitmap()
    var head = 0; private set
    private val row = IntArray(width)

    /** Frequency of the middle column. */
    var centerHz = centerHz.toDouble(); private set
    private val moved by lazy { IntArray(width * height) }

    /** Slides the history sideways after a retune, so old rows stay at their own frequency. */
    private fun moveTo(hz: Long) {
        val colHz = fs.toDouble() / width
        val cols = ((hz - centerHz) / colHz).roundToLong()
        if (cols == 0L) return
        centerHz += cols * colHz
        val keep = (width - abs(cols)).toInt()
        val src = max(cols, 0L).toInt()
        val dst = max(-cols, 0L).toInt()
        if (keep > 0) bitmap.getPixels(moved, 0, width, src, 0, keep, height)
        bitmap.eraseColor(Ink.Bg.toArgb())
        if (keep > 0) bitmap.setPixels(moved, 0, width, dst, 0, keep, height)
    }

    fun push(f: SpectrumFrame, floorDb: Float, topDb: Float) {
        moveTo(f.centerHz)
        val frame = f.db
        val per = bins / width
        val k = 255f / max(topDb - floorDb, 1f)
        for (i in 0 until width) {
            var peak = frame[i * per]
            for (j in 1 until per) peak = max(peak, frame[i * per + j])
            row[i] = VIRIDIS[((peak - floorDb) * k).toInt().coerceIn(0, 255)]
        }
        head = (head - 1 + height) % height
        bitmap.setPixels(row, 0, width, 0, head, width, 1)
    }

    companion object {
        const val MAX_WIDTH = 2048

        val VIRIDIS: IntArray = IntArray(256) { viridis(it / 255f).toArgb() }
    }
}

@Composable
fun Waterfall(
    buffer: WaterfallBuffer?,
    tick: State<Int>,
    vp: Viewport,
    vfo: Double,
    band: Pair<Double, Double>,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier.clipToBounds()) {
        tick.value // redraw on every new row
        val b = buffer ?: return@Canvas
        val w = size.width
        val h = size.height
        val x0 = vp.x(b.centerHz - vp.centerHz - b.fs / 2.0, w).roundToInt()
        val fullW = (b.fs / vp.span * w).roundToInt()
        val rowsA = b.height - b.head
        val hA = (h * rowsA / b.height).toInt()
        drawImage(b.image, IntOffset(0, b.head), IntSize(b.width, rowsA), IntOffset(x0, 0), IntSize(fullW, hA))
        if (b.head > 0) {
            drawImage(b.image, IntOffset(0, 0), IntSize(b.width, b.head), IntOffset(x0, hA), IntSize(fullW, h.toInt() - hA))
        }
        needleAndBand(vp, vfo, band, 0.06f, 0.8f)
    }
}

/** matplotlib's viridis, sampled at 11 points: dark purple through blue and teal to yellow. */
private val VIRIDIS_STOPS = listOf(
    0xFF440154, 0xFF482475, 0xFF414487, 0xFF355F8D, 0xFF2A788E, 0xFF21918C,
    0xFF22A884, 0xFF44BF70, 0xFF7AD151, 0xFFBDDF26, 0xFFFDE725,
).map { Color(it) }

fun viridis(t: Float): Color {
    val x = t.coerceIn(0f, 1f) * (VIRIDIS_STOPS.size - 1)
    val i = x.toInt().coerceAtMost(VIRIDIS_STOPS.size - 2)
    return lerp(VIRIDIS_STOPS[i], VIRIDIS_STOPS[i + 1], x - i)
}

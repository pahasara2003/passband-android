package com.example.bandscope.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.example.bandscope.MAX_HZ
import com.example.bandscope.MIN_HZ
import kotlin.math.roundToLong

private val DigitSize = 32.sp

/** VFO readout in Hz. Tap to type a frequency; swipe a digit up or down to turn it like a dial. */
@Composable
fun FrequencyReadout(hz: Long, onStep: (Long) -> Unit, onEnter: () -> Unit, modifier: Modifier = Modifier) {
    val digits = hz.coerceIn(0, 9_999_999_999).toString().padStart(10, '0')
    val firstSignificant = digits.indexOfFirst { it != '0' }.let { if (it < 0) 9 else it }
    Row(modifier, verticalAlignment = Alignment.Bottom) {
        digits.forEachIndexed { i, ch ->
            var place = 1L
            repeat(9 - i) { place *= 10 }
            Digit(ch, dim = i < firstSignificant, place = place, onStep = onStep, onEnter = onEnter)
            if (i == 0 || i == 3 || i == 6) {
                Text(
                    ".",
                    color = if (i < firstSignificant) Ink.Muted else Ink.Text2,
                    fontSize = DigitSize,
                    fontFamily = Mono,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.width(10.dp), // narrower than a digit, like a dial's group mark
                )
            }
        }
        Text(
            "Hz",
            color = Ink.Muted,
            fontSize = 13.sp,
            modifier = Modifier.padding(start = 6.dp, bottom = 8.dp),
        )
    }
}

@Composable
private fun Digit(ch: Char, dim: Boolean, place: Long, onStep: (Long) -> Unit, onEnter: () -> Unit) {
    var active by remember { mutableStateOf(false) }
    val step by rememberUpdatedState(onStep)
    val enter by rememberUpdatedState(onEnter)
    Box(
        Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(if (active) Ink.Raised else Color.Transparent)
            .pointerInput(place) {
                detectTapGestures(
                    onPress = {
                        active = true
                        tryAwaitRelease()
                        active = false
                    },
                    onTap = { enter() },
                )
            }
            .pointerInput(place) {
                val unit = 14.dp.toPx()
                var acc = 0f
                detectVerticalDragGestures(
                    onDragStart = { active = true; acc = 0f },
                    onDragEnd = { active = false },
                    onDragCancel = { active = false },
                ) { change, dy ->
                    change.consume()
                    acc -= dy
                    while (acc >= unit) { step(place); acc -= unit }
                    while (acc <= -unit) { step(-place); acc += unit }
                }
            },
    ) {
        Text(
            ch.toString(),
            color = when {
                active -> Ink.Needle
                dim -> Ink.Muted
                else -> Ink.Text
            },
            fontSize = DigitSize,
            fontFamily = Mono,
        )
    }
}

/** Type a frequency in MHz, e.g. 90 or 101.7 */
@Composable
fun FrequencyEntry(onTune: (Long) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val hz = text.replace(',', '.').toDoubleOrNull()?.let { (it * 1e6).roundToLong() }
    val valid = hz != null && hz in MIN_HZ..MAX_HZ
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Ink.Surface,
        title = { Text("Frequency", color = Ink.Text, fontSize = 17.sp, fontWeight = FontWeight.Medium) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { v -> text = v.filter { it.isDigit() || it == '.' || it == ',' } },
                singleLine = true,
                placeholder = { Text("101.7", color = Ink.Muted, fontFamily = Mono) },
                suffix = { Text("MHz", color = Ink.Text2) },
                supportingText = if (text.isNotEmpty() && !valid) {
                    { Text("0.5 to 2000 MHz", color = Ink.Bad) }
                } else null,
                textStyle = TextStyle(fontFamily = Mono, fontSize = 20.sp, color = Ink.Text),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (valid) onTune(hz!!) }),
                shape = RoundedCornerShape(10.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Ink.Muted,
                    unfocusedBorderColor = Ink.Line,
                    cursorColor = Ink.Text,
                ),
                modifier = Modifier.focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(onClick = { onTune(hz!!) }, enabled = valid) { Text("Tune", color = if (valid) Ink.Text else Ink.Muted) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = Ink.Text2) }
        },
    )
}

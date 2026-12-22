package com.example.bandscope.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.bandscope.SdrState
import com.example.bandscope.SdrViewModel
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val SAMPLE_RATES = listOf(250_000, 1_024_000, 1_536_000, 2_048_000, 2_400_000)
private val FFT_SIZES = listOf(1024, 2048, 4096, 8192)
private val STEPS = listOf(10, 100, 1_000, 5_000, 6_250, 12_500, 25_000, 100_000)

/** R820T/R828D gain table in tenths of a dB; rtl_tcp snaps other tuners to their nearest step. */
private val GAINS = intArrayOf(0, 9, 14, 27, 37, 77, 87, 125, 144, 157, 166, 197, 207, 229, 254, 280, 297, 328, 338, 364, 372, 386, 402, 421, 434, 439, 445, 480, 496)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(s: SdrState, vm: SdrViewModel, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Ink.Surface,
    ) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
        ) {
            Section("Source") {
                Choices(listOf(true, false), s.usb, { if (it) "USB dongle" else "Network" }, vm::setUsb)
                if (!s.usb) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(s.host, vm::setHost, "Host", KeyboardType.Uri, Modifier.weight(1f))
                    Field(s.port.toString(), { it.toIntOrNull()?.let(vm::setPort) }, "Port", KeyboardType.Number, Modifier.width(96.dp))
                }
                if (s.active) Hint("Applies the next time you press Start")
            }

            Section("Sample rate") {
                Choices(SAMPLE_RATES, s.sampleRate, { formatRate(it).removeSuffix(" MS/s") }, vm::setSampleRate)
                Hint("Million samples per second. Wider shows more band, narrower is lighter on the network")
            }

            Section("Gain") {
                SwitchRow("Tuner automatic gain", s.autoGain, vm::setAutoGain)
                if (!s.autoGain) {
                    val i = GAINS.indices.minBy { abs(GAINS[it] - s.gainTenths) }
                    SliderRow("Gain", i.toFloat(), 0f..GAINS.lastIndex.toFloat(), String.format(Locale.US, "%.1f dB", GAINS[i] / 10f)) {
                        vm.setGain(GAINS[it.roundToInt()])
                    }
                }
                SwitchRow("RTL2832 digital AGC", s.rtlAgc, vm::setRtlAgc)
                SwitchRow("Bias tee", s.biasTee, vm::setBiasTee)
            }

            Section("Frequency correction") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Offset", color = Ink.Text2, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    IconButton(onClick = { vm.setPpm(s.ppm - 1) }) {
                        Icon(Icons.Outlined.Remove, contentDescription = "Decrease ppm", tint = Ink.Text2, modifier = Modifier.size(18.dp))
                    }
                    Text("${s.ppm} ppm", color = Ink.Text, fontSize = 13.sp, fontFamily = Mono, textAlign = TextAlign.Center, modifier = Modifier.width(72.dp))
                    IconButton(onClick = { vm.setPpm(s.ppm + 1) }) {
                        Icon(Icons.Outlined.Add, contentDescription = "Increase ppm", tint = Ink.Text2, modifier = Modifier.size(18.dp))
                    }
                }
            }

            Section("Tuning step") {
                Choices(STEPS, s.stepHz, { formatHz(it) }, vm::setStep)
            }

            Section("Display") {
                Choices(FFT_SIZES, s.fftSize, { "$it" }, vm::setFftSize)
                Hint("FFT bins. More bins resolve closer signals")
                Spacer(Modifier.height(8.dp))
                SliderRow("Averaging", s.averaging, 0f..0.95f, if (s.averaging < 0.01f) "Off" else "${(s.averaging * 100).roundToInt()}%", vm::setAveraging)
                LevelRange(s, vm)
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Text(title, color = Ink.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 20.dp, bottom = 8.dp))
    content()
}

@Composable
private fun Hint(text: String) {
    Text(text, color = Ink.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
}

@Composable
fun <T> Choices(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o ->
            val on = o == selected
            Box(
                Modifier
                    .height(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (on) Ink.Raised else Color.Transparent)
                    .border(1.dp, if (on) Ink.Muted else Ink.Line, RoundedCornerShape(8.dp))
                    .clickable { onSelect(o) }
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label(o), color = if (on) Ink.Text else Ink.Text2, fontSize = 13.sp, fontFamily = Mono)
            }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Ink.Text2, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Ink.Bg,
                checkedTrackColor = Ink.Text,
                uncheckedThumbColor = Ink.Muted,
                uncheckedTrackColor = Ink.Raised,
                uncheckedBorderColor = Ink.Line,
            ),
        )
    }
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: String, type: KeyboardType, modifier: Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        textStyle = TextStyle(fontFamily = Mono, fontSize = 14.sp, color = Ink.Text),
        keyboardOptions = KeyboardOptions(keyboardType = type),
        shape = RoundedCornerShape(10.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Ink.Muted,
            unfocusedBorderColor = Ink.Line,
            focusedLabelColor = Ink.Text2,
            unfocusedLabelColor = Ink.Muted,
            cursorColor = Ink.Text,
        ),
        modifier = modifier,
    )
}

/** Min and max dB of the spectrum and waterfall colour scale, kept at least 10 dB apart. */
@Composable
fun LevelRange(s: SdrState, vm: SdrViewModel) {
    SliderRow("Max dB", s.topDb, -120f..20f, formatDb(s.topDb)) {
        val top = it.roundToInt().toFloat()
        vm.setLevels(minOf(s.floorDb, top - 10), top)
    }
    SliderRow("Min dB", s.floorDb, -150f..0f, formatDb(s.floorDb)) {
        val floor = it.roundToInt().toFloat()
        vm.setLevels(floor, maxOf(s.topDb, floor + 10))
    }
    Text(
        "Fit to band",
        color = Ink.Text,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .padding(top = 4.dp)
            .clip(RoundedCornerShape(8.dp))
            .border(BorderStroke(1.dp, Ink.Line), RoundedCornerShape(8.dp))
            .clickable(onClick = vm::fitLevels)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

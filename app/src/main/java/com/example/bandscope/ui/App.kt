package com.example.bandscope.ui

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material.icons.outlined.SatelliteAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.bandscope.Phase
import com.example.bandscope.SdrViewModel
import com.example.bandscope.Tab

@Composable
fun App(vm: SdrViewModel) {
    val tab by vm.tab.collectAsState()
    val sat by vm.satellites.state.collectAsState()
    val radio by vm.state.collectAsState()
    val activity = LocalActivity.current
    LaunchedEffect(tab) { if (tab != Tab.Track) activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED } // the large map turns the screen
    BackHandler(enabled = radio.active || sat.phase != Phase.Idle) { activity?.moveTaskToBack(true) } // leaving must not end the reception
    val screen = @Composable { m: Modifier ->
        Box(m) {
            CompositionLocalProvider(LocalContentColor provides Ink.Text) {
                when (tab) {
                    Tab.Radio -> if (sat.phase == Phase.Idle) MainScreen(vm) else RadioBusy { vm.tab.value = Tab.Satellite }
                    Tab.Satellite -> Box(Modifier.fillMaxSize().statusBarsPadding()) { SatelliteScreen(vm) }
                    Tab.Track -> Box(Modifier.fillMaxSize().statusBarsPadding()) { TrackScreen(vm) }
                }
            }
        }
    }
    val items = @Composable { m: Modifier -> Tab.entries.forEach { t -> ModeItem(t, t == tab, m) { vm.tab.value = t } } }
    if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE) {
        Row(Modifier.fillMaxSize().background(Ink.Bg)) {
            Column(
                Modifier.fillMaxHeight().background(Ink.Surface).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical)).width(72.dp).selectableGroup(),
                verticalArrangement = Arrangement.Center,
            ) { items(Modifier.fillMaxWidth().height(72.dp)) }
            screen(
                Modifier.weight(1f).fillMaxHeight().consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Start))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.End + WindowInsetsSides.Bottom)),
            )
        }
    } else {
        Column(Modifier.fillMaxSize().background(Ink.Bg)) {
            screen(Modifier.weight(1f).fillMaxWidth().consumeWindowInsets(WindowInsets.navigationBars))
            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.Line))
            Row(Modifier.fillMaxWidth().background(Ink.Surface).navigationBarsPadding().height(60.dp).selectableGroup()) {
                items(Modifier.weight(1f).fillMaxHeight())
            }
        }
    }
}

@Composable
private fun ModeItem(t: Tab, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val tint = if (selected) Ink.Lime else Ink.Text2
    Column(
        modifier.selectable(selected, role = Role.Tab, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            when (t) {
                Tab.Radio -> Icons.Outlined.Radio
                Tab.Satellite -> Icons.Outlined.SatelliteAlt
                Tab.Track -> Icons.Outlined.Explore
            },
            contentDescription = null, tint = tint, modifier = Modifier.size(22.dp),
        )
        Text(t.name, color = tint, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun RadioBusy(onOpen: () -> Unit) = Column(
    Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
) {
    Text("The radio is receiving a satellite", color = Ink.Text, fontSize = 17.sp)
    Spacer(Modifier.height(16.dp))
    ActionButton("Show decode", Icons.Outlined.SatelliteAlt, onClick = onOpen)
}

package com.indi3d.tvremote.ui

import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.indi3d.tvremote.data.SavedTv
import com.indi3d.tvremote.protocol.ConnectionState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteScreen(vm: AppViewModel, tv: SavedTv) {
    val connection by vm.connection.collectAsStateWithLifecycle()
    val status by vm.tvStatus.collectAsStateWithLifecycle()
    val tvField by vm.textField.collectAsStateWithLifecycle()
    var showKeyboard by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.keyboardRequests.collect { showKeyboard = true } }

    // Connect while visible; disconnect (and release any held key) when backgrounded.
    LifecycleStartEffect(tv.host) {
        vm.startRemote(tv)
        onStopOrDispose { vm.stopRemote() }
    }
    BackHandler { vm.backToList() }

    Scaffold(topBar = {
        TopAppBar(
            title = {
                Column {
                    Text(tv.name)
                    val sub = when (connection) {
                        ConnectionState.Connected -> buildString {
                            append("Connected")
                            status.volume?.let { v -> append(" · Volume $v"); status.volumeMax?.let { append("/$it") } }
                            if (status.muted == true) append(" · Muted")
                        }
                        ConnectionState.Connecting -> "Connecting…"
                        ConnectionState.NeedsPairing -> "Needs pairing"
                        else -> "Reconnecting…"
                    }
                    Text(sub, style = MaterialTheme.typography.bodySmall,
                        color = if (connection == ConnectionState.Connected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            navigationIcon = { IconButton(onClick = vm::backToList) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "TVs") } },
            actions = {
                IconButton(onClick = { showKeyboard = true }) { Icon(Icons.Default.Keyboard, "Keyboard") }
            },
        )
    }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceEvenly,
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                RoundKey(Icons.Default.PowerSettingsNew, "Power", tint = MaterialTheme.colorScheme.error) { vm.tap(KeyEvent.KEYCODE_POWER) }
                RoundKey(Icons.AutoMirrored.Filled.VolumeOff, "Mute") { vm.tap(KeyEvent.KEYCODE_VOLUME_MUTE) }
            }

            DPad(vm)

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                RoundKey(Icons.AutoMirrored.Filled.Undo, "Back") { vm.tap(KeyEvent.KEYCODE_BACK) }
                RoundKey(Icons.Default.Home, "Home") { vm.tap(KeyEvent.KEYCODE_HOME) }
                RoundKey(Icons.Default.Menu, "Menu") { vm.tap(KeyEvent.KEYCODE_MENU) }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                Rocker("VOL", up = KeyEvent.KEYCODE_VOLUME_UP, down = KeyEvent.KEYCODE_VOLUME_DOWN, vm = vm)
                Rocker("CH", up = KeyEvent.KEYCODE_CHANNEL_UP, down = KeyEvent.KEYCODE_CHANNEL_DOWN, vm = vm)
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                RoundKey(Icons.Default.Keyboard, "Keyboard") { showKeyboard = true }
                RoundKey(Icons.Default.FastRewind, "Rewind") { vm.tap(KeyEvent.KEYCODE_MEDIA_REWIND) }
                RoundKey(Icons.Default.PlayArrow, "Play/Pause", size = 64.dp) { vm.tap(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) }
                RoundKey(Icons.Default.FastForward, "Fast forward") { vm.tap(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) }
            }
        }
    }

    if (showKeyboard) {
        KeyboardSheet(
            tvField = tvField,
            onType = vm::typeText,
            onSubmit = vm::submitText,
            onDismiss = { showKeyboard = false },
        )
    }
}

/** A key that supports holding: tap = SHORT, hold = START_LONG … END_LONG. */
private fun Modifier.holdKey(vm: AppViewModel, key: Int, haptic: () -> Unit) = pointerInput(key) {
    detectTapGestures(onPress = {
        haptic()
        vm.press(key)
        if (tryAwaitRelease()) vm.release(key) else vm.cancelPress()
    })
}

@Composable
private fun rememberHaptic(): () -> Unit {
    val view = LocalView.current
    return { view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) }
}

@Composable
private fun DPad(vm: AppViewModel) {
    val haptic = rememberHaptic()
    val ring = MaterialTheme.colorScheme.surfaceVariant
    Box(
        Modifier.fillMaxWidth(0.8f).aspectRatio(1f).clip(CircleShape).background(ring),
        contentAlignment = Alignment.Center,
    ) {
        @Composable
        fun Arrow(icon: ImageVector, desc: String, key: Int, align: Alignment) = Box(
            Modifier.align(align).fillMaxSize(0.33f).clip(CircleShape).holdKey(vm, key, haptic),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, desc, Modifier.size(40.dp)) }

        Arrow(Icons.Default.KeyboardArrowUp, "Up", KeyEvent.KEYCODE_DPAD_UP, Alignment.TopCenter)
        Arrow(Icons.Default.KeyboardArrowDown, "Down", KeyEvent.KEYCODE_DPAD_DOWN, Alignment.BottomCenter)
        Arrow(Icons.Default.KeyboardArrowLeft, "Left", KeyEvent.KEYCODE_DPAD_LEFT, Alignment.CenterStart)
        Arrow(Icons.Default.KeyboardArrowRight, "Right", KeyEvent.KEYCODE_DPAD_RIGHT, Alignment.CenterEnd)
        Surface(
            Modifier.fillMaxSize(0.38f).holdKey(vm, KeyEvent.KEYCODE_DPAD_CENTER, haptic),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text("OK", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

@Composable
private fun RoundKey(
    icon: ImageVector,
    desc: String,
    size: Dp = 56.dp,
    tint: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    val haptic = rememberHaptic()
    Surface(
        onClick = { haptic(); onClick() },
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.size(size),
    ) { Box(contentAlignment = Alignment.Center) { Icon(icon, desc, tint = tint) } }
}

@Composable
private fun Rocker(label: String, up: Int, down: Int, vm: AppViewModel) {
    val haptic = rememberHaptic()
    val shape: Shape = RoundedCornerShape(28.dp)
    Column(
        Modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceVariant).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(56.dp).clip(CircleShape).holdKey(vm, up, haptic), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.KeyboardArrowUp, "$label up")
        }
        Text(label, style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(2.dp))
        Box(Modifier.size(56.dp).clip(CircleShape).holdKey(vm, down, haptic), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.KeyboardArrowDown, "$label down")
        }
    }
}

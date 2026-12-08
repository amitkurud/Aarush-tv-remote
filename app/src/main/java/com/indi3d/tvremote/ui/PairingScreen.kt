package com.indi3d.tvremote.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.indi3d.tvremote.data.SavedTv
import com.indi3d.tvremote.protocol.PairingSecret

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairingScreen(vm: AppViewModel, tv: SavedTv) {
    val state by vm.pairing.collectAsStateWithLifecycle()
    var code by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }

    LaunchedEffect(tv.host) { vm.ensurePairing(tv) }
    BackHandler { vm.backToList() }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Pair with ${tv.name}") },
            navigationIcon = { IconButton(onClick = vm::backToList) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
        )
    }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (val s = state) {
                PairingUi.Connecting -> {
                    CircularProgressIndicator()
                    Text("Connecting to the TV…")
                }
                is PairingUi.Failed -> {
                    Text("Pairing failed: ${s.message}", color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                    Text("Make sure the TV is on and on the same Wi‑Fi.", textAlign = TextAlign.Center)
                    Button(onClick = { code = ""; vm.startPairing(tv) }) { Text("Try again") }
                }
                else -> {
                    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                    Text("Enter the code shown on your TV", style = MaterialTheme.typography.titleMedium)
                    val normalized = PairingSecret.normalizeCode(code)
                    val submit = { if (normalized != null && state != PairingUi.Submitting) vm.submitCode(tv, normalized) }
                    OutlinedTextField(
                        value = code,
                        onValueChange = { v -> code = v.uppercase().filter { it.isLetterOrDigit() }.take(6) },
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        singleLine = true,
                        textStyle = MaterialTheme.typography.headlineMedium.copy(
                            fontFamily = FontFamily.Monospace, letterSpacing = 8.sp, textAlign = TextAlign.Center),
                        isError = state == PairingUi.InvalidCode || (code.length == 6 && normalized == null),
                        supportingText = {
                            when {
                                state == PairingUi.InvalidCode -> Text("That code doesn't match. Enter the code the TV is showing now.")
                                code.length == 6 && normalized == null -> Text("Codes use only 0–9 and A–F.")
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { submit() }),
                    )
                    Button(
                        onClick = submit,
                        enabled = normalized != null && state != PairingUi.Submitting,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (state == PairingUi.Submitting) "Pairing…" else "Pair") }
                }
            }
        }
    }
}

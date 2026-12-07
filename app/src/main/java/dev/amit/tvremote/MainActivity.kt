package dev.amit.tvremote

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.amit.tvremote.ui.AppViewModel
import dev.amit.tvremote.ui.PairingScreen
import dev.amit.tvremote.ui.RemoteScreen
import dev.amit.tvremote.ui.Screen
import dev.amit.tvremote.ui.TvListScreen

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val dark = isSystemInDarkTheme()
            val ctx = LocalContext.current
            val colors = when {
                Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
                dark -> darkColorScheme()
                else -> lightColorScheme()
            }
            MaterialTheme(colorScheme = colors) {
                val screen by vm.screen.collectAsStateWithLifecycle()
                when (val s = screen) {
                    Screen.TvList -> TvListScreen(vm)
                    is Screen.Pairing -> PairingScreen(vm, s.tv)
                    is Screen.Remote -> RemoteScreen(vm, s.tv)
                }
            }
        }
    }
}

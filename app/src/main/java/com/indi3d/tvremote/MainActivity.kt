package com.indi3d.tvremote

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
import com.indi3d.tvremote.ui.AppViewModel
import com.indi3d.tvremote.ui.PairingScreen
import com.indi3d.tvremote.ui.RemoteScreen
import com.indi3d.tvremote.ui.Screen
import com.indi3d.tvremote.ui.TvListScreen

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

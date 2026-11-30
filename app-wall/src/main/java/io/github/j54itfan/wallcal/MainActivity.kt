package io.github.monthbirdapp.wallcal

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.monthbirdapp.wallcal.ui.CalendarScreen
import io.github.monthbirdapp.wallcal.ui.FeedsScreen
import io.github.monthbirdapp.wallcal.ui.WallCalViewModel
import io.github.monthbirdapp.wallcal.ui.theme.Skin
import io.github.monthbirdapp.wallcal.ui.theme.WallCalTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hideSystemBars()
        setContent {
            WallCalScreen()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    /** Kiosk mode: immersive sticky, status + navigation bars hidden. */
    private fun hideSystemBars() {
        val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
    }
}

@Composable
private fun WallCalScreen(vm: WallCalViewModel = viewModel()) {
    val skin by vm.skin.collectAsState()
    WallCalTheme(skin = Skin.from(skin)) {
        val keepScreenOn by vm.keepScreenOn.collectAsState()
        val brightness by vm.brightness.collectAsState()
        val context = LocalContext.current
        LaunchedEffect(keepScreenOn) {
            val window = (context as? Activity)?.window ?: return@LaunchedEffect
            if (keepScreenOn) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        // Brightness is app-level (window attribute): no system permission needed,
        // and the LAN protocol / on-device settings both drive it through the ViewModel.
        LaunchedEffect(brightness) {
            val window = (context as? Activity)?.window ?: return@LaunchedEffect
            window.attributes = window.attributes.apply {
                screenBrightness = brightness / 100f
            }
        }
        CalendarTabs(vm)
    }
}
@Composable
private fun CalendarTabs(vm: WallCalViewModel) {
    var screen by rememberSaveable { mutableStateOf("calendar") }

    Scaffold(        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = screen == "calendar",
                    onClick = { screen = "calendar" },
                    icon = { Icon(Icons.Filled.DateRange, contentDescription = null) },
                    label = { Text("Calendar") },
                )
                NavigationBarItem(
                    selected = screen == "feeds",
                    onClick = { screen = "feeds" },
                    icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                    label = { Text("Settings") },
                )
            }
        }
    ) { padding ->
        Box(Modifier.padding(padding)) {
            if (screen == "calendar") {
                CalendarScreen(vm)
            } else {
                FeedsScreen(vm)
            }
        }
    }
}

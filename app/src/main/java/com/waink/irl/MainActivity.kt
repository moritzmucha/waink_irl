package com.waink.irl

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.waink.irl.ui.garage.GarageScreen
import com.waink.irl.ui.garage.GarageViewModel
import com.waink.irl.ui.scanner.ScannerScreen
import com.waink.irl.ui.scanner.ScannerViewModel
import com.waink.irl.ui.settings.SettingsScreen
import com.waink.irl.ui.settings.SettingsViewModel
import com.waink.irl.ui.theme.WainkIrlTheme

/**
 * Generic bridge for standard Android hardware camera keys ([KeyEvent.KEYCODE_CAMERA] full-press
 * shutter and [KeyEvent.KEYCODE_FOCUS] half-press autofocus).
 */
interface HardwareCameraKeyHost {
    fun registerHandlers(
        onFocus: () -> Boolean,
        onShutter: () -> Boolean
    )

    fun clearHandlers()
}

val LocalHardwareCameraKeyHost = staticCompositionLocalOf<HardwareCameraKeyHost?> { null }

class MainActivity : ComponentActivity(), HardwareCameraKeyHost {

    private var hardwareFocusHandler: (() -> Boolean)? = null
    private var hardwareShutterHandler: (() -> Boolean)? = null

    override fun registerHandlers(
        onFocus: () -> Boolean,
        onShutter: () -> Boolean
    ) {
        hardwareFocusHandler = onFocus
        hardwareShutterHandler = onShutter
    }

    override fun clearHandlers() {
        hardwareFocusHandler = null
        hardwareShutterHandler = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            WainkIrlTheme {
                CompositionLocalProvider(LocalHardwareCameraKeyHost provides this) {
                    WainkNavHost()
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_CAMERA -> {
                val handler = hardwareShutterHandler ?: return super.onKeyDown(keyCode, event)
                if (event == null || event.repeatCount == 0) {
                    handler()
                }
                true
            }
            KeyEvent.KEYCODE_FOCUS -> {
                val handler = hardwareFocusHandler ?: return super.onKeyDown(keyCode, event)
                if (event == null || event.repeatCount == 0) {
                    handler()
                }
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_CAMERA -> if (hardwareShutterHandler != null) true else super.onKeyUp(keyCode, event)
            KeyEvent.KEYCODE_FOCUS -> if (hardwareFocusHandler != null) true else super.onKeyUp(keyCode, event)
            else -> super.onKeyUp(keyCode, event)
        }
    }
}

private object Routes {
    const val SCANNER = "scanner"
    const val GARAGE = "garage"
    const val SETTINGS = "settings"
}

@Composable
private fun WainkNavHost() {
    val navController = rememberNavController()
    val application = LocalContext.current.applicationContext as WainkApplication

    NavHost(
        navController = navController,
        startDestination = Routes.SCANNER
    ) {
        composable(Routes.SCANNER) {
            val viewModel: ScannerViewModel = viewModel(
                factory = ScannerViewModel.factory(application)
            )
            ScannerScreen(
                viewModel = viewModel,
                onOpenGarage = { navController.navigate(Routes.GARAGE) },
                onOpenSettings = { navController.navigate(Routes.SETTINGS) }
            )
        }

        composable(Routes.GARAGE) {
            val viewModel: GarageViewModel = viewModel(
                factory = GarageViewModel.factory(application)
            )
            GarageScreen(
                viewModel = viewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable(Routes.SETTINGS) {
            val viewModel: SettingsViewModel = viewModel(
                factory = SettingsViewModel.factory(application)
            )
            SettingsScreen(
                viewModel = viewModel,
                onBack = { navController.popBackStack() }
            )
        }
    }
}

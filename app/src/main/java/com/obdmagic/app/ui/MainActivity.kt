package com.obdmagic.app.ui

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.graphics.vector.ImageVector

class MainActivity : ComponentActivity() {
    /** Bumped when the activity is (re)opened for a regeneration, to jump to the Dashboard. */
    private val showDashboard = androidx.compose.runtime.mutableIntStateOf(0)

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_DASHBOARD, false)) showDashboard.intValue++
    }

    companion object {
        const val EXTRA_DASHBOARD = "dashboard"
        fun dashboardIntent(ctx: android.content.Context) =
            android.content.Intent(ctx, MainActivity::class.java)
                .putExtra(EXTRA_DASHBOARD, true)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
    }

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // In automatic mode, opening the app also (re)starts the background connection.
        val app = com.obdmagic.app.ObdApp.instance
        if (app.config.current.startOnBoot && app.config.current.adapterAddress != null && !app.session.isRunning) {
            runCatching { com.obdmagic.app.service.ObdService.start(this) }
        }
        // Car display: never let the screen go dark while the dashboard is shown.
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        permissions.launch(arrayOf(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.POST_NOTIFICATIONS,
        ))
        setContent {
            val cfg by com.obdmagic.app.ObdApp.instance.config.flow.collectAsStateWithLifecycle()
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density * cfg.uiScale, base.fontScale)) {
            ObdTheme {
                var tab by rememberSaveable { mutableIntStateOf(0) }
                val jump = showDashboard.intValue
                androidx.compose.runtime.LaunchedEffect(jump) { if (jump > 0) tab = 0 }
                val tabs: List<Pair<String, ImageVector>> = listOf(
                    "Dashboard" to Icons.Default.Speed,
                    "Startup" to Icons.Default.PlayArrow,
                    "PIDs" to Icons.Default.List,
                    "Config" to Icons.Default.Tune,
                    "Console" to Icons.Default.Build,
                    "Settings" to Icons.Default.Settings,
                )
                Scaffold(bottomBar = {
                    NavigationBar {
                        tabs.forEachIndexed { i, (label, icon) ->
                            NavigationBarItem(selected = tab == i, onClick = { tab = i },
                                icon = { Icon(icon, label) }, label = { Text(label) })
                        }
                    }
                }) { pad ->
                    Box(Modifier.padding(pad)) {
                        when (tab) {
                            0 -> DashboardScreen()
                            1 -> ActionsScreen()
                            2 -> PidsScreen()
                            3 -> ConfigScreen()
                            4 -> ConsoleScreen()
                            else -> SettingsScreen()
                        }
                    }
                }
            }
            }
        }
    }
}

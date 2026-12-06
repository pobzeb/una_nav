package com.relevantidea.watchnav

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.relevantidea.watchnav.ui.MainActions
import com.relevantidea.watchnav.ui.MainScreen
import com.relevantidea.watchnav.ui.SettingsActions
import com.relevantidea.watchnav.ui.SettingsScreen
import com.relevantidea.watchnav.ui.WatchNavTheme

/**
 * Pick a destination and start navigating: the route is planned here and
 * followed by the watch. Places shared from Google Maps (and geo: or Maps
 * links) arrive here too. Settings live on their own screen.
 */
class MainActivity : ComponentActivity() {

    private companion object {
        const val REQUEST_PERMISSIONS = 1
        const val KEY_SIGNUP_URL = "https://account.heigit.org/signup"
        val PERMISSIONS = arrayOf(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS,
        )
    }

    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (PERMISSIONS.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            vm.loadWatches()
        } else {
            requestPermissions(PERMISSIONS, REQUEST_PERMISSIONS)
        }
        if (savedInstanceState == null) vm.handleShared(intent)
        val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()

        setContent {
            WatchNavTheme {
                val ui by vm.ui.collectAsStateWithLifecycle()
                val nav by vm.nav.collectAsStateWithLifecycle()
                var showSettings by rememberSaveable { mutableStateOf(false) }
                if (showSettings) {
                    BackHandler { showSettings = false }
                    SettingsScreen(
                        ui.settings, ui.watches, version,
                        SettingsActions(
                            back = { showSettings = false },
                            update = vm::updateSettings,
                            openBluetoothSettings = { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
                            openKeySignup = { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(KEY_SIGNUP_URL))) },
                        ),
                    )
                } else {
                    MainScreen(
                        ui, nav,
                        MainActions(
                            openSettings = { vm.loadWatches(); showSettings = true },
                            setQuery = vm::setQuery,
                            search = vm::search,
                            pick = vm::pick,
                            clearDestination = vm::clearDestination,
                            setProfile = vm::setProfile,
                            start = vm::start,
                            stop = vm::stop,
                            dismissMessage = vm::dismissMessage,
                        ),
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.loadWatches()   // a watch may have been paired meanwhile
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, perms, grants)
        vm.loadWatches()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        vm.handleShared(intent)
    }
}

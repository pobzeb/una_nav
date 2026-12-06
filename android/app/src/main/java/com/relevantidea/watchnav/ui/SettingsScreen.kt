package com.relevantidea.watchnav.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.relevantidea.watchnav.AppSettings
import com.relevantidea.watchnav.PairedWatch
import com.relevantidea.watchnav.Units

/** What the settings screen can ask for. */
class SettingsActions(
    val back: () -> Unit,
    val update: ((AppSettings) -> AppSettings) -> Unit,
    val openBluetoothSettings: () -> Unit,
    val openKeySignup: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(settings: AppSettings, watches: List<PairedWatch>, version: String, actions: SettingsActions) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = actions.back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Section("Watch")
            WatchPicker(settings, watches, actions)

            Section("Routing")
            ApiKeyField(settings.apiKey) { key -> actions.update { it.copy(apiKey = key) } }
            TextButton(onClick = actions.openKeySignup) { Text("Get a free key at account.heigit.org") }

            Text("Distances", style = MaterialTheme.typography.bodyMedium)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                Units.entries.forEachIndexed { i, u ->
                    SegmentedButton(
                        selected = settings.units == u,
                        onClick = { actions.update { it.copy(units = u) } },
                        shape = SegmentedButtonDefaults.itemShape(index = i, count = Units.entries.size),
                    ) { Text(if (u == Units.IMPERIAL) "Miles" else "Kilometres") }
                }
            }

            Section("While navigating")
            SwitchRow("Send map to watch", "Uses mobile data: a few MB per route.", settings.sendMap) { on ->
                actions.update { it.copy(sendMap = on) }
            }
            SwitchRow("Start Google Maps navigation too", "Google Maps guides on the phone; the watch follows its own route.",
                settings.openGoogleMaps) { on -> actions.update { it.copy(openGoogleMaps = on) } }

            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text(
                "Watch Nav $version\nMap data © OpenStreetMap contributors. Routing by openrouteservice.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WatchPicker(settings: AppSettings, watches: List<PairedWatch>, actions: SettingsActions) {
    if (watches.isEmpty()) {
        Text("No paired watch yet. Pair your UNA Watch in Android's Bluetooth settings, then come back.",
            style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = actions.openBluetoothSettings) { Text("Open Bluetooth settings") }
        return
    }
    var expanded by remember { mutableStateOf(false) }
    val current = watches.firstOrNull { it.address == settings.deviceAddress }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = current?.name ?: "Pick your watch",
            onValueChange = {},
            readOnly = true,
            label = { Text("Paired watch") },
            supportingText = current?.let { { Text(it.address) } },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            watches.forEach { w ->
                DropdownMenuItem(
                    text = { Column { Text(w.name); Text(w.address, style = MaterialTheme.typography.bodySmall) } },
                    onClick = { actions.update { it.copy(deviceAddress = w.address) }; expanded = false },
                )
            }
        }
    }
}

@Composable
private fun ApiKeyField(key: String, onChange: (String) -> Unit) {
    var shown by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        value = key,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text("OpenRouteService API key") },
        singleLine = true,
        visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = { TextButton(onClick = { shown = !shown }) { Text(if (shown) "Hide" else "Show") } },
    )
}

@Composable
private fun SwitchRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(detail) },
        trailingContent = { Switch(checked = checked, onCheckedChange = onChange) },
    )
}

package com.relevantidea.watchnav.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.relevantidea.watchnav.MainUiState
import com.relevantidea.watchnav.NavUiState
import com.relevantidea.watchnav.Place
import com.relevantidea.watchnav.Profile

/** What the main screen can ask for. */
class MainActions(
    val openSettings: () -> Unit,
    val setQuery: (String) -> Unit,
    val search: () -> Unit,
    val pick: (Place) -> Unit,
    val clearDestination: () -> Unit,
    val setProfile: (Profile) -> Unit,
    val start: () -> Unit,
    val stop: () -> Unit,
    val dismissMessage: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(ui: MainUiState, nav: NavUiState, actions: MainActions) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Watch Nav") },
                actions = {
                    IconButton(onClick = actions.openSettings) { Icon(Icons.Filled.Settings, contentDescription = "Settings") }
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
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (!ui.settings.isComplete) SetupCard(actions.openSettings)
            if (nav.running) {
                NavigationCard(nav, actions.stop)
            } else {
                if (nav.status == "Arrived") NoticeCard(Icons.Filled.CheckCircle, "You have arrived.")
                PlanTrip(ui, actions)
            }
            ui.message?.let { MessageRow(it, actions.dismissMessage) }
            if (nav.log.isNotEmpty()) Details(nav.log)
        }
    }
}

@Composable
private fun SetupCard(openSettings: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp)) {
            Text("Finish setting up", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text("Pick your watch and add your OpenRouteService API key.", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            Button(onClick = openSettings) { Text("Open settings") }
        }
    }
}

@Composable
private fun PlanTrip(ui: MainUiState, actions: MainActions) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = ui.query,
        onValueChange = actions.setQuery,
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Where to?") },
        placeholder = { Text("A place or an address") },
        singleLine = true,
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = {
            if (ui.query.isNotEmpty()) {
                IconButton(onClick = { actions.setQuery("") }) { Icon(Icons.Filled.Clear, contentDescription = "Clear") }
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); actions.search() }),
    )
    if (ui.busy) LinearProgressIndicator(Modifier.fillMaxWidth())

    if (ui.results.isNotEmpty()) {
        ElevatedCard {
            ui.results.forEachIndexed { i, r ->
                if (i > 0) HorizontalDivider()
                ListItem(
                    headlineContent = { Text(r.place.label) },
                    supportingContent = r.distance?.let { { Text(it) } },
                    leadingContent = { Icon(Icons.Filled.Place, contentDescription = null) },
                    modifier = Modifier.clickable { focus.clearFocus(); actions.pick(r.place) },
                )
            }
        }
    }

    ui.destination?.let { dest ->
        Card {
            ListItem(
                overlineContent = { Text("Destination") },
                headlineContent = { Text(dest.label) },
                leadingContent = { Icon(Icons.Filled.Place, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                trailingContent = {
                    IconButton(onClick = actions.clearDestination) { Icon(Icons.Filled.Clear, contentDescription = "Clear destination") }
                },
            )
        }
    }

    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        Profile.entries.forEachIndexed { i, p ->
            SegmentedButton(
                selected = ui.settings.profile == p,
                onClick = { actions.setProfile(p) },
                shape = SegmentedButtonDefaults.itemShape(index = i, count = Profile.entries.size),
            ) { Text(p.label) }
        }
    }

    Button(
        onClick = actions.start,
        enabled = ui.destination != null && ui.settings.isComplete && !ui.busy,
        modifier = Modifier.fillMaxWidth().height(56.dp),
    ) { Text("Start navigation", style = MaterialTheme.typography.titleMedium) }
}

@Composable
private fun NavigationCard(nav: NavUiState, stop: () -> Unit) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(nav.status, style = MaterialTheme.typography.headlineSmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Place, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(nav.destination, style = MaterialTheme.typography.bodyLarge)
            }
            if (nav.mapStatus.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(mapIcon(nav.mapStatus), contentDescription = null, modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(8.dp))
                    Text(nav.mapStatus, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(4.dp))
            OutlinedButton(
                onClick = stop,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text("Stop navigation") }
        }
    }
}

private fun mapIcon(status: String): ImageVector = when {
    status.startsWith("Map on the watch") -> Icons.Filled.CheckCircle
    status.startsWith("No map") || status.contains("failed") || status.contains("busy") -> Icons.Filled.Warning
    else -> Icons.Filled.Info
}

@Composable
private fun NoticeCard(icon: ImageVector, text: String) {
    Card {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Text(text, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun MessageRow(text: String, dismiss: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        IconButton(onClick = dismiss) { Icon(Icons.Filled.Clear, contentDescription = "Dismiss") }
    }
}

/** The service's log, folded away: for troubleshooting. */
@Composable
private fun Details(log: List<String>) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column {
        TextButton(onClick = { open = !open }) { Text(if (open) "Hide details" else "Show details") }
        AnimatedVisibility(open) {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                Text(
                    log.joinToString("\n"),
                    Modifier.padding(12.dp).fillMaxWidth(),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

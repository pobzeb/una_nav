package com.relevantidea.watchnav

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

/** A watch paired with the phone. */
data class PairedWatch(val name: String, val address: String)

/** A search result and how far away it is, in the chosen units. */
data class SearchResult(val place: Place, val distance: String?)

/** What the main and settings screens show (the navigation itself is NavService.state). */
data class MainUiState(
    val settings: AppSettings,
    val watches: List<PairedWatch> = emptyList(),
    val query: String = "",
    val results: List<SearchResult> = emptyList(),
    val destination: Place? = null,
    val message: String? = null,
    val busy: Boolean = false,
)

/**
 * The phone app's screen logic: settings, finding a destination (typed, or
 * shared from Google Maps), and starting or stopping the navigation.
 */
class MainViewModel(app: Application) : AndroidViewModel(app) {

    private companion object {
        const val GOOGLE_MAPS = "com.google.android.apps.maps"
        /** A shared place farther than this never starts navigation by itself. */
        const val SHARED_MAX_KM = 200.0
        const val KM_PER_MILE = 1.609344
    }

    private val context get() = getApplication<Application>()
    private val _ui = MutableStateFlow(MainUiState(AppSettings.load(app)))
    val ui: StateFlow<MainUiState> = _ui.asStateFlow()
    val nav: StateFlow<NavUiState> = NavService.state

    // --- settings ----------------------------------------------------------

    fun updateSettings(change: (AppSettings) -> AppSettings) {
        val s = change(_ui.value.settings)
        s.save(context)
        _ui.update { it.copy(settings = s) }
    }

    /** The phone's paired Bluetooth devices, likely watches first. */
    @SuppressLint("MissingPermission") // checked first
    fun loadWatches() {
        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
        val bonded = context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
        val watches = bonded.map { PairedWatch(it.name ?: it.address, it.address) }
            .sortedWith(compareBy({ !it.name.contains("una", ignoreCase = true) }, { it.name }))
        _ui.update { it.copy(watches = watches) }
        // First run: pick the watch if there is an obvious one.
        if (_ui.value.settings.deviceAddress == null) {
            watches.firstOrNull { it.name.contains("una", ignoreCase = true) }?.let { w ->
                updateSettings { it.copy(deviceAddress = w.address) }
            }
        }
    }

    // --- destination -------------------------------------------------------

    fun setQuery(q: String) = _ui.update { it.copy(query = q) }

    fun search() {
        val text = _ui.value.query.trim()
        if (text.isEmpty()) return
        val key = _ui.value.settings.apiKey.trim()
        if (key.isEmpty()) return say("Add your OpenRouteService API key in Settings first.")
        _ui.update { it.copy(busy = true, message = null, results = emptyList()) }
        viewModelScope.launch {
            try {
                val here = Locator.current(context)
                val found = PlaceSearch(context, OrsClient(key)).search(text, here)
                _ui.update { it.copy(results = found.map { p -> SearchResult(p, distanceText(here, p.position)) },
                    message = if (found.isEmpty()) "Nothing found for \"$text\"." else null) }
            } catch (e: Exception) {
                say("Search failed: ${e.message}")
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }

    fun pick(place: Place) = _ui.update { it.copy(destination = place, results = emptyList(), message = null) }

    fun clearDestination() = _ui.update { it.copy(destination = null) }

    // --- navigation --------------------------------------------------------

    fun setProfile(p: Profile) = updateSettings { it.copy(profile = p) }

    /** Navigate to the destination; a running navigation is replaced. */
    fun start() {
        val s = _ui.value.settings
        val dest = _ui.value.destination ?: return say("Pick a destination first.")
        val device = s.deviceAddress ?: return say("Pick your watch in Settings.")
        if (s.apiKey.isBlank()) return say("Add your OpenRouteService API key in Settings.")
        _ui.update { it.copy(busy = true, message = "Finding your location...") }
        viewModelScope.launch {
            val here = Locator.currentFix(context)
            _ui.update { it.copy(busy = false, message = null) }
            if (here == null) return@launch say("Could not get your location. Is location on?")
            NavService.start(context, device, s.apiKey.trim(), s.profile, s.units, dest, here.position, here.headingDeg, s.sendMap)
            if (s.openGoogleMaps) openGoogleMapsNavigation(dest, s.profile)
        }
    }

    fun stop() = NavService.stop(context)

    /** Google Maps' own turn-by-turn to the same place, on the phone (the watch follows its own route). */
    private fun openGoogleMapsNavigation(dest: Place, profile: Profile) {
        val mode = when (profile) { Profile.WALK -> "w"; Profile.CYCLE -> "b"; Profile.DRIVE -> "d" }
        val uri = Uri.parse("google.navigation:q=${dest.position.lat},${dest.position.lon}&mode=$mode")
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(GOOGLE_MAPS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            say("Google Maps is not installed.")
        }
    }

    // --- shared places -----------------------------------------------------

    /**
     * A place shared from Google Maps, or a geo:/Maps link. With exact coordinates it becomes the
     * destination and navigation starts (unless it is far away); a name or address alone is
     * looked up and listed to pick from.
     */
    fun handleShared(intent: Intent?) {
        intent ?: return
        val shared = SharedPlaces.fromIntent(
            intent.action, intent.dataString,
            intent.getStringExtra(Intent.EXTRA_TEXT), intent.getStringExtra(Intent.EXTRA_SUBJECT),
        ) ?: return
        intent.action = Intent.ACTION_MAIN   // handled: not again on a configuration change
        _ui.update { it.copy(busy = true, message = "Finding the shared place...", results = emptyList()) }
        viewModelScope.launch {
            try {
                val here = Locator.current(context)
                val exact = exactShared(shared)
                if (exact != null) {
                    _ui.update { it.copy(destination = exact, busy = false, message = null) }
                    val km = here?.let { PlaceSearch.distanceKm(it, exact.position) }
                    if (km != null && km > SHARED_MAX_KM) {
                        say("The shared place is ${distanceText(here, exact.position)} away: tap Start if that is right.")
                    } else if (_ui.value.settings.isComplete) {
                        start()
                    }
                    return@launch
                }
                val search = shared.searchText.ifEmpty {
                    shared.link?.let { SharedPlaces.searchTextFromUrl(SharedPlaces.expandLink(it)) }.orEmpty()
                }
                if (search.isEmpty()) return@launch say("Could not find the shared place.")
                val key = _ui.value.settings.apiKey.trim()
                if (key.isEmpty()) return@launch say("Add your OpenRouteService API key in Settings to look up \"$search\".")
                val found = PlaceSearch(context, OrsClient(key)).search(search, here)
                _ui.update { it.copy(query = search, results = found.map { p -> SearchResult(p, distanceText(here, p.position)) },
                    message = if (found.isEmpty()) "Nothing found for \"$search\"." else "Pick the shared place.") }
            } catch (e: Exception) {
                say("Could not find the shared place: ${e.message}")
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }

    /** The shared place when its coordinates are known exactly (in the link or after expanding it). */
    private suspend fun exactShared(shared: SharedPlace): Place? {
        fun label(pos: LatLon, name: String) = name.ifEmpty { String.format(Locale.US, "%.5f, %.5f", pos.lat, pos.lon) }
        shared.position?.let { return Place(label(it, shared.label), it) }
        val link = shared.link ?: return null
        val full = SharedPlaces.expandLink(link)
        val pos = SharedPlaces.coordinatesFromUrl(full) ?: return null
        return Place(label(pos, shared.label.ifEmpty { SharedPlaces.searchTextFromUrl(full).orEmpty() }), pos)
    }

    // --- helpers -----------------------------------------------------------

    private fun say(text: String) = _ui.update { it.copy(message = text) }

    fun dismissMessage() = _ui.update { it.copy(message = null) }

    private fun distanceText(here: LatLon?, to: LatLon): String? {
        here ?: return null
        val km = PlaceSearch.distanceKm(here, to)
        return if (_ui.value.settings.units == Units.IMPERIAL) {
            String.format(Locale.US, "%.1f mi", km / KM_PER_MILE)
        } else {
            String.format(Locale.US, "%.1f km", km)
        }
    }
}

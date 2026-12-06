package com.relevantidea.watchnav

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Pick a destination and a mode, then start navigating: the route is planned
 * here and followed by the watch. Settings (watch, API key, mode, units) are
 * kept between launches.
 */
@SuppressLint("MissingPermission", "SetTextI18n")
class MainActivity : Activity() {

    private companion object {
        const val PREFS = "settings"
        const val PREF_KEY = "orsKey"
        const val PREF_DEVICE = "device"
        const val PREF_PROFILE = "profile"
        const val PREF_UNITS = "units"
        const val PREF_SEND_MAP = "sendMap"
        const val PREF_OPEN_MAPS = "openGoogleMaps"
        const val GOOGLE_MAPS = "com.google.android.apps.maps"
        /** A shared place farther than this never starts navigation by itself. */
        const val SHARED_MAX_KM = 200.0
        const val KM_PER_MILE = 1.609344
        const val REQUEST_PERMISSIONS = 1
        const val LOCATION_TIMEOUT_MS = 20_000L
        val PERMISSIONS = arrayOf(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS,
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    private var devices: List<BluetoothDevice> = emptyList()
    private var results: List<Place> = emptyList()
    private var selected: Place? = null

    private lateinit var deviceSpinner: Spinner
    private lateinit var keyEdit: EditText
    private lateinit var profileSpinner: Spinner
    private lateinit var unitsSpinner: Spinner
    private lateinit var sendMapBox: CheckBox
    private lateinit var openMapsBox: CheckBox
    private lateinit var searchEdit: EditText
    private lateinit var resultsList: ListView
    private lateinit var selectedText: TextView
    private lateinit var startButton: Button
    private lateinit var speedButton: Button
    private lateinit var statusText: TextView
    private lateinit var logText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        if (PERMISSIONS.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            loadBondedDevices()
        } else {
            requestPermissions(PERMISSIONS, REQUEST_PERMISSIONS)
        }
        if (savedInstanceState == null) handleShared(intent)
        scope.launch {
            NavService.state.collect { s ->
                statusText.text = if (s.running) "${s.status}\nTo: ${s.destination}" else s.status
                startButton.text = if (s.running) "Stop" else "Start navigation"
                logText.text = s.log.joinToString("\n")
            }
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, perms, grants)
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            loadBondedDevices()
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            statusText.text = "Location permission is needed to plan a route from where you are."
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShared(intent)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // --- UI ------------------------------------------------------------------

    private fun buildUi() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }

        deviceSpinner = Spinner(this)
        keyEdit = EditText(this).apply {
            hint = "OpenRouteService API key"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setText(prefs.getString(PREF_KEY, ""))
        }
        profileSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                Profile.entries.map { it.label })
            setSelection(Profile.entries.indexOfFirst { it.name == prefs.getString(PREF_PROFILE, Profile.CYCLE.name) }
                .coerceAtLeast(0))
        }
        val defaultUnits = if (Locale.getDefault().country in setOf("US", "LR", "MM", "GB")) Units.IMPERIAL else Units.METRIC
        unitsSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                Units.entries.map { it.label })
            setSelection(Units.entries.indexOfFirst { it.name == prefs.getString(PREF_UNITS, defaultUnits.name) }
                .coerceAtLeast(0))
        }
        sendMapBox = CheckBox(this).apply {
            text = "Send map to watch (uses mobile data)"
            isChecked = prefs.getBoolean(PREF_SEND_MAP, true)
        }
        openMapsBox = CheckBox(this).apply {
            text = "Start Google Maps navigation too"
            isChecked = prefs.getBoolean(PREF_OPEN_MAPS, true)
        }
        searchEdit = EditText(this).apply {
            hint = "Where to?"
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_SEARCH) { search(); true } else false }
        }
        val searchButton = Button(this).apply { text = "Search"; setOnClickListener { search() } }
        resultsList = ListView(this).apply {
            onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
                selected = results.getOrNull(pos)
                selectedText.text = "Destination: ${selected?.label}"
                visibility = View.GONE
            }
        }
        selectedText = TextView(this).apply { text = "No destination yet" }
        startButton = Button(this).apply { text = "Start navigation"; setOnClickListener { startOrStop() } }
        speedButton = Button(this).apply { text = "BLE speed test"; setOnClickListener { speedTest() } }
        statusText = TextView(this).apply { textSize = 16f }
        logText = TextView(this).apply { textSize = 12f; typeface = android.graphics.Typeface.MONOSPACE }

        fun label(t: String) = TextView(this).apply { text = t; setPadding(0, pad / 2, 0, 0) }
        root.addView(label("Watch"))
        root.addView(deviceSpinner)
        root.addView(label("Routing"))
        root.addView(keyEdit)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(profileSpinner, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(unitsSpinner, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(row)
        root.addView(sendMapBox)
        root.addView(openMapsBox)
        root.addView(label("Destination"))
        val searchRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        searchRow.addView(searchEdit, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        searchRow.addView(searchButton)
        root.addView(searchRow)
        root.addView(resultsList, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (220 * resources.displayMetrics.density).toInt()))
        resultsList.visibility = View.GONE
        root.addView(selectedText)
        root.addView(startButton)
        root.addView(speedButton)
        root.addView(statusText)
        root.addView(logText)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun loadBondedDevices() {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        devices = adapter?.bondedDevices?.sortedBy { it.name ?: "" } ?: emptyList()
        deviceSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            devices.map { "${it.name ?: "?"}  ${it.address}" })
        val saved = prefs.getString(PREF_DEVICE, null)
        val index = devices.indexOfFirst { it.address == saved }.takeIf { it >= 0 }
            ?: devices.indexOfFirst { it.name?.contains("una", ignoreCase = true) == true }
        if (index >= 0) deviceSpinner.setSelection(index)
    }

    private fun saveSettings() {
        prefs.edit()
            .putString(PREF_KEY, keyEdit.text.toString().trim())
            .putString(PREF_PROFILE, Profile.entries[profileSpinner.selectedItemPosition].name)
            .putString(PREF_UNITS, Units.entries[unitsSpinner.selectedItemPosition].name)
            .putBoolean(PREF_SEND_MAP, sendMapBox.isChecked)
            .putBoolean(PREF_OPEN_MAPS, openMapsBox.isChecked)
            .putString(PREF_DEVICE, devices.getOrNull(deviceSpinner.selectedItemPosition)?.address)
            .apply()
    }

    // --- actions ---------------------------------------------------------------

    private fun search() {
        val text = searchEdit.text.toString().trim()
        val key = keyEdit.text.toString().trim()
        if (text.isEmpty()) return
        if (key.isEmpty()) { statusText.text = "Enter your OpenRouteService API key first."; return }
        saveSettings()
        statusText.text = "Searching..."
        scope.launch {
            try {
                val here = currentLocation()
                showResults(PlaceSearch(this@MainActivity, OrsClient(key)).search(text, here), here)
                statusText.text = if (results.isEmpty()) "Nothing found." else "Pick a destination."
            } catch (e: Exception) {
                statusText.text = "Search failed: ${e.message}"
            }
        }
    }

    /** Results in the list, each with its distance from [here] in the chosen units. */
    private fun showResults(places: List<Place>, here: LatLon?) {
        results = places
        val miles = Units.entries[unitsSpinner.selectedItemPosition] == Units.IMPERIAL
        resultsList.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, places.map { p ->
            if (here == null) p.label else {
                val km = PlaceSearch.distanceKm(here, p.position)
                String.format(Locale.US, "%s (%.1f %s)", p.label, if (miles) km / KM_PER_MILE else km, if (miles) "mi" else "km")
            }
        })
        resultsList.visibility = if (places.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun startOrStop() {
        if (NavService.state.value.running) {
            NavService.stop(this)
            return
        }
        startNavigation()
    }

    /** Navigate to [selected]; a running navigation is replaced. */
    private fun startNavigation() {
        val device = devices.getOrNull(deviceSpinner.selectedItemPosition)
        val key = keyEdit.text.toString().trim()
        val dest = selected
        when {
            device == null -> { statusText.text = "Pick your watch."; return }
            key.isEmpty() -> { statusText.text = "Enter your OpenRouteService API key."; return }
            dest == null -> { statusText.text = "Search for and pick a destination."; return }
        }
        saveSettings()
        statusText.text = "Finding your location..."
        scope.launch {
            val here = currentLocation()
            if (here == null) {
                statusText.text = "Could not get your location."
                return@launch
            }
            NavService.start(
                this@MainActivity, device!!.address, key,
                Profile.entries[profileSpinner.selectedItemPosition],
                Units.entries[unitsSpinner.selectedItemPosition],
                dest!!, here, sendMapBox.isChecked,
            )
            if (openMapsBox.isChecked) openGoogleMapsNavigation(dest, Profile.entries[profileSpinner.selectedItemPosition])
        }
    }

    /** Google Maps' own turn-by-turn to the same place, on the phone (the watch follows its own route). */
    private fun openGoogleMapsNavigation(dest: Place, profile: Profile) {
        val mode = when (profile) { Profile.WALK -> "w"; Profile.CYCLE -> "b"; Profile.DRIVE -> "d" }
        val uri = Uri.parse("google.navigation:q=${dest.position.lat},${dest.position.lon}&mode=$mode")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(GOOGLE_MAPS))
        } catch (e: ActivityNotFoundException) {
            statusText.text = "Google Maps is not installed."
        }
    }

    /**
     * A place shared from Google Maps, or a geo:/Maps link: make it the
     * destination and start navigating to it.
     */
    private fun handleShared(intent: Intent?) {
        intent ?: return
        val shared = SharedPlaces.fromIntent(
            intent.action, intent.dataString,
            intent.getStringExtra(Intent.EXTRA_TEXT), intent.getStringExtra(Intent.EXTRA_SUBJECT),
        ) ?: return
        intent.action = Intent.ACTION_MAIN   // handled: not again on a configuration change
        statusText.text = "Finding the shared place..."
        scope.launch {
            try {
                val here = currentLocation()
                val exact = exactShared(shared)
                if (exact != null) {
                    selected = exact
                    selectedText.text = "Destination: ${exact.label}"
                    resultsList.visibility = View.GONE
                    val km = here?.let { PlaceSearch.distanceKm(it, exact.position) }
                    if (km != null && km > SHARED_MAX_KM) {
                        statusText.text = String.format(Locale.US, "The shared place is %.0f km away: tap Start navigation if that is right.", km)
                    } else {
                        startNavigation()
                    }
                    return@launch
                }
                // Only a name or address: show the matches (near you first) and let you pick.
                val search = shared.searchText.ifEmpty { shared.link?.let { SharedPlaces.searchTextFromUrl(SharedPlaces.expandLink(it)) }.orEmpty() }
                if (search.isEmpty()) {
                    statusText.text = "Could not find the shared place."
                    return@launch
                }
                val key = keyEdit.text.toString().trim()
                if (key.isEmpty()) {
                    statusText.text = "Enter your OpenRouteService API key to look up \"$search\"."
                    return@launch
                }
                showResults(PlaceSearch(this@MainActivity, OrsClient(key)).search(search, here), here)
                searchEdit.setText(search)
                statusText.text = if (results.isEmpty()) "Nothing found for \"$search\"." else "Pick the shared place, then tap Start navigation."
            } catch (e: Exception) {
                statusText.text = "Could not find the shared place: ${e.message}"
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


    /** Spike: time 200 KB writes to the watch (SpeedTest). Not while navigating: one connection at a time. */
    private fun speedTest() {
        if (NavService.state.value.running) { statusText.text = "Stop navigation first."; return }
        val device = devices.getOrNull(deviceSpinner.selectedItemPosition)
            ?: run { statusText.text = "Pick your watch."; return }
        saveSettings()
        speedButton.isEnabled = false
        val lines = mutableListOf<String>()
        fun show(line: String) {
            lines += line
            android.util.Log.i("WatchNavSpeed", line)
            runOnUiThread { statusText.text = lines.joinToString("\n") }
        }
        scope.launch {
            val fts = FtsClient(this@MainActivity, device) { msg -> show(msg) }
            try {
                fts.connect()
                val results = SpeedTest(fts) { msg -> show(msg) }.run()
                show("--- results ---")
                results.forEach { show(it.toString()) }
            } catch (e: Exception) {
                show("speed test failed: ${e.message}")
            } finally {
                fts.close()
                speedButton.isEnabled = true
            }
        }
    }

    private suspend fun currentLocation(): LatLon? {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        val lm = getSystemService(LocationManager::class.java) ?: return null
        val provider = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .firstOrNull { lm.isProviderEnabled(it) } ?: return null
        val fresh: Location? = withTimeoutOrNull(LOCATION_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                lm.getCurrentLocation(provider, null, mainExecutor) { cont.resume(it) }
            }
        }
        val loc = fresh ?: lm.getLastKnownLocation(provider)
        return loc?.let { LatLon(it.latitude, it.longitude) }
    }
}

package com.relevantidea.watchnav

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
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
                results = OrsClient(key).search(text, currentLocation())
                resultsList.adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_list_item_1,
                    results.map { it.label })
                resultsList.visibility = if (results.isEmpty()) View.GONE else View.VISIBLE
                statusText.text = if (results.isEmpty()) "Nothing found." else "Pick a destination."
            } catch (e: Exception) {
                statusText.text = "Search failed: ${e.message}"
            }
        }
    }

    private fun startOrStop() {
        if (NavService.state.value.running) {
            NavService.stop(this)
            return
        }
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
        }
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

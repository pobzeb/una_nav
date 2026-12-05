package com.relevantidea.navspike

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.text.method.ScrollingMovementMethod
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Data-path spike, phone side. Once a second it writes "#N HH:mm:ss" to
 * <folder>/nav.txt on the watch over the File Transfer Service, then reads
 * <folder>/ack.txt until the watch app echoes the same text. The time from
 * starting the write to seeing the echo is the round trip: an upper bound on
 * how stale a navigation instruction would be on the watch.
 */
@SuppressLint("MissingPermission", "SetTextI18n")
class MainActivity : Activity() {

    private companion object {
        const val DEFAULT_FOLDER = "/Apps/NavSpike"
        const val INBOX = "nav.txt"
        const val ACK = "ack.txt"
        const val PERIOD_MS = 1_000L
        const val ACK_TIMEOUT_MS = 5_000L
        const val ACK_POLL_MS = 100L
        const val REQUEST_BT = 1
        const val MAX_LOG_CHARS = 8_000
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var client: FtsClient? = null
    private var loop: Job? = null
    private var devices: List<BluetoothDevice> = emptyList()

    private lateinit var deviceSpinner: Spinner
    private lateinit var folderEdit: EditText
    private lateinit var connectButton: Button
    private lateinit var listButton: Button
    private lateinit var runButton: Button
    private lateinit var statsText: TextView
    private lateinit var logText: TextView

    private val stats = Stats()
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            loadBondedDevices()
        } else {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQUEST_BT)
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (code == REQUEST_BT && results.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            loadBondedDevices()
        } else {
            log("Bluetooth permission denied")
        }
    }

    override fun onDestroy() {
        scope.cancel()
        client?.close()
        super.onDestroy()
    }

    private fun buildUi() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        deviceSpinner = Spinner(this)
        folderEdit = EditText(this).apply { setText(DEFAULT_FOLDER); isSingleLine = true }
        connectButton = Button(this).apply { text = "Connect"; setOnClickListener { connect() } }
        listButton = Button(this).apply { text = "List folder"; isEnabled = false; setOnClickListener { listFolder() } }
        runButton = Button(this).apply { text = "Start"; isEnabled = false; setOnClickListener { toggleRun() } }
        statsText = TextView(this).apply { textSize = 16f; text = stats.render() }
        logText = TextView(this).apply {
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            movementMethod = ScrollingMovementMethod()
        }

        root.addView(TextView(this).apply { text = "Paired watch" })
        root.addView(deviceSpinner)
        root.addView(TextView(this).apply { text = "App folder on the watch" })
        root.addView(folderEdit)
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(connectButton, listButton, runButton).forEach {
            buttons.addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(buttons)
        root.addView(statsText)
        root.addView(logText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun loadBondedDevices() {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        devices = adapter?.bondedDevices?.sortedBy { it.name ?: "" } ?: emptyList()
        deviceSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            devices.map { "${it.name ?: "?"}  ${it.address}" },
        )
        devices.indexOfFirst { it.name?.contains("una", ignoreCase = true) == true }
            .takeIf { it >= 0 }?.let { deviceSpinner.setSelection(it) }
        log("${devices.size} bonded device(s)")
    }

    private fun connect() {
        val device = devices.getOrNull(deviceSpinner.selectedItemPosition) ?: return log("no device selected")
        connectButton.isEnabled = false
        client?.close()
        val c = FtsClient(this, device) { msg -> runOnUiThread { log(msg) } }
        client = c
        scope.launch {
            try {
                c.connect()
                listButton.isEnabled = true
                runButton.isEnabled = true
            } catch (e: Exception) {
                log("connect failed: ${e.message}")
                c.close()
            } finally {
                connectButton.isEnabled = true
            }
        }
    }

    private fun folder() = folderEdit.text.toString().trimEnd('/')

    private fun listFolder() {
        val c = client ?: return
        scope.launch {
            try {
                val path = folder()
                log("$path: " + c.listDir(path).joinToString(", ").ifEmpty { "(empty)" })
            } catch (e: Exception) {
                log("list failed: ${e.message}")
            }
        }
    }

    private fun toggleRun() {
        if (loop?.isActive == true) {
            loop?.cancel()
            runButton.text = "Start"
            return
        }
        val c = client ?: return
        stats.reset()
        runButton.text = "Stop"
        loop = scope.launch {
            var seq = 0
            while (isActive) {
                val tickStart = SystemClock.elapsedRealtime()
                seq++
                runOnce(c, "#$seq ${clock.format(Date())}")
                statsText.text = stats.render()
                delay((PERIOD_MS - (SystemClock.elapsedRealtime() - tickStart)).coerceAtLeast(0))
            }
        }
    }

    private suspend fun runOnce(c: FtsClient, text: String) {
        val dir = folder()
        val t0 = SystemClock.elapsedRealtime()
        try {
            c.writeFile("$dir/$INBOX", text.toByteArray(Charsets.UTF_8))
        } catch (e: Exception) {
            stats.writeFailures++
            log("write failed: ${e.message}")
            return
        }
        val writeMs = SystemClock.elapsedRealtime() - t0
        stats.write.add(writeMs)

        while (SystemClock.elapsedRealtime() - t0 < ACK_TIMEOUT_MS) {
            val ack = try {
                c.readFile("$dir/$ACK")?.toString(Charsets.UTF_8)
            } catch (e: Exception) {
                log("ack read failed: ${e.message}")
                null
            }
            if (ack == text) {
                val rtt = SystemClock.elapsedRealtime() - t0
                stats.ack.add(rtt)
                log("$text  write ${writeMs}ms  ack ${rtt}ms")
                return
            }
            delay(ACK_POLL_MS)
        }
        stats.ackTimeouts++
        log("$text  write ${writeMs}ms  no ack within ${ACK_TIMEOUT_MS}ms")
    }

    private fun log(msg: String) {
        val line = "${clock.format(Date())} $msg\n"
        val current = logText.text.toString()
        logText.text = (line + current).take(MAX_LOG_CHARS)
    }

    private class Series {
        var count = 0; var sum = 0L; var max = 0L; var last = 0L
        fun add(ms: Long) { count++; sum += ms; max = maxOf(max, ms); last = ms }
        fun render() = if (count == 0) "-" else "last $last  avg ${sum / count}  max $max ms"
    }

    private class Stats {
        val write = Series()
        val ack = Series()
        var writeFailures = 0
        var ackTimeouts = 0
        fun reset() {
            write.count = 0; write.sum = 0; write.max = 0; write.last = 0
            ack.count = 0; ack.sum = 0; ack.max = 0; ack.last = 0
            writeFailures = 0; ackTimeouts = 0
        }
        fun render() = "writes ok ${write.count}, failed $writeFailures, no ack $ackTimeouts\n" +
            "write: ${write.render()}\nround trip: ${ack.render()}"
    }
}

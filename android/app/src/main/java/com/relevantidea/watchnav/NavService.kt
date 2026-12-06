package com.relevantidea.watchnav

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.CRC32

/** What the screen shows about the running navigation. */
data class NavUiState(
    val running: Boolean = false,
    val destination: String = "",
    val status: String = "Not navigating",
    /** Where the route's map is: "" when not navigating. */
    val mapStatus: String = "",
    val log: List<String> = emptyList(),
)

/**
 * Keeps a navigation going while the phone is in a pocket: a foreground
 * service that holds the Bluetooth link to the watch, delivers the route,
 * watches the watch's status and fetches a new route when it is off route.
 * The watch does the turn-by-turn itself with its own GPS.
 */
@SuppressLint("MissingPermission") // the activity obtains the permissions before starting this
class NavService : Service() {

    companion object {
        private const val EXTRA_DEVICE = "device"
        private const val EXTRA_KEY = "key"
        private const val EXTRA_PROFILE = "profile"
        private const val EXTRA_UNITS = "units"
        private const val EXTRA_DEST_LABEL = "destLabel"
        private const val EXTRA_DEST_LAT = "destLat"
        private const val EXTRA_DEST_LON = "destLon"
        private const val EXTRA_FROM_LAT = "fromLat"
        private const val EXTRA_FROM_LON = "fromLon"
        private const val EXTRA_FROM_HEADING = "fromHeading"
        private const val EXTRA_SEND_MAP = "sendMap"
        private const val ACTION_STOP = "stop"

        private const val CHANNEL = "navigation"
        private const val NOTIFICATION_ID = 1
        private const val STATUS_POLL_MS = 5_000L
        private const val REROUTE_MIN_GAP_MS = 20_000L
        private const val MAX_LOG = 60
        private const val MAP_SEND_TRIES = 3
        private const val MAP_BUILD_TRIES = 3
        private const val MAP_BUILD_RETRY_MS = 60_000L
        private const val PRIORITY_SETTLE_MS = 500L
        /** The last map sent, kept on the phone (app storage) so it can be checked with tools/maptiles. */
        private const val MAP_COPY = "routemap-last.bin"
        /** The last routes sent, kept on the phone (app storage) for checking. */
        private const val ROUTE_COPIES = "routes"
        private const val ROUTE_COPIES_KEPT = 10

        private val _state = MutableStateFlow(NavUiState())
        val state: StateFlow<NavUiState> = _state

        fun start(
            context: Context, deviceAddress: String, apiKey: String, profile: Profile, units: Units,
            destination: Place, from: LatLon, headingDeg: Int?, sendMap: Boolean,
        ) {
            val i = Intent(context, NavService::class.java)
                .putExtra(EXTRA_DEVICE, deviceAddress)
                .putExtra(EXTRA_KEY, apiKey)
                .putExtra(EXTRA_PROFILE, profile.name)
                .putExtra(EXTRA_UNITS, units.name)
                .putExtra(EXTRA_DEST_LABEL, destination.label)
                .putExtra(EXTRA_DEST_LAT, destination.position.lat)
                .putExtra(EXTRA_DEST_LON, destination.position.lon)
                .putExtra(EXTRA_FROM_LAT, from.lat)
                .putExtra(EXTRA_FROM_LON, from.lon)
                .putExtra(EXTRA_FROM_HEADING, headingDeg ?: -1)
                .putExtra(EXTRA_SEND_MAP, sendMap)
            context.startForegroundService(i)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, NavService::class.java).setAction(ACTION_STOP))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var session: Job? = null
    private var client: FtsClient? = null
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopNavigation()
            return START_NOT_STICKY
        }
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(
            NOTIFICATION_ID, notification("Starting navigation"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        val destination = Place(
            intent.getStringExtra(EXTRA_DEST_LABEL).orEmpty(),
            LatLon(intent.getDoubleExtra(EXTRA_DEST_LAT, 0.0), intent.getDoubleExtra(EXTRA_DEST_LON, 0.0)),
        )
        val from = LatLon(intent.getDoubleExtra(EXTRA_FROM_LAT, 0.0), intent.getDoubleExtra(EXTRA_FROM_LON, 0.0))
        val fromHeading = intent.getIntExtra(EXTRA_FROM_HEADING, -1).takeIf { it in 0..359 }
        session?.cancel()
        session = scope.launch {
            runSession(
                intent.getStringExtra(EXTRA_DEVICE).orEmpty(),
                OrsClient(intent.getStringExtra(EXTRA_KEY).orEmpty()),
                Profile.valueOf(intent.getStringExtra(EXTRA_PROFILE) ?: Profile.WALK.name),
                Units.valueOf(intent.getStringExtra(EXTRA_UNITS) ?: Units.IMPERIAL.name),
                destination, from, fromHeading, intent.getBooleanExtra(EXTRA_SEND_MAP, true),
            )
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        client?.close()
        super.onDestroy()
    }

    // --- the session -------------------------------------------------------

    private suspend fun runSession(
        address: String, ors: OrsClient, profile: Profile, units: Units, destination: Place, from: LatLon,
        fromHeading: Int?, sendMap: Boolean,
    ) {
        _state.update {
            NavUiState(running = true, destination = destination.label, status = "Planning route",
                mapStatus = if (sendMap) "" else "Map off", log = it.log)
        }
        val device = getSystemService(BluetoothManager::class.java)?.adapter?.getRemoteDevice(address)
        if (device == null) {
            fail("watch not found")
            return
        }

        var routeId = 0L
        var pending: String? = null     // route.txt still to be delivered
        var lastRerouteAt = 0L
        var arrived = false
        // The route's map: built in the background after each route, sent once route.txt is out.
        val builder = RouteMapBuilder(OverpassClient()) { msg -> log(msg) }
        var mapJob: Job? = null
        var mapReady: Pair<Long, ByteArray>? = null
        var mapTries = 0

        fun buildMap(id: Long, route: Route) {
            mapJob?.cancel()
            mapReady = null
            mapTries = 0
            setMap("Preparing the map")
            mapJob = scope.launch {
                for (attempt in 1..MAP_BUILD_TRIES) {
                    try {
                        val r = builder.build(id, route.points)
                        if (id != routeId) return@launch   // a newer route replaced it meanwhile
                        mapReady = id to r.bytes
                        log("map: ${r.tiles} tiles, ${r.bytes.size / 1024} KB, built in ${r.millis / 1000.0} s")
                        setMap("Map ready (${r.bytes.size / 1024} KB)")
                        try {
                            File(getExternalFilesDir(null), MAP_COPY).writeBytes(r.bytes)
                        } catch (e: Exception) {
                            // the copy is only for checking; the watch's map does not depend on it
                        }
                        return@launch
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: RouteMapBuilder.TooLongException) {
                        log("no map: ${e.message}")
                        setMap("No map: route too long")
                        return@launch
                    } catch (e: Exception) {
                        val again = attempt < MAP_BUILD_TRIES
                        log("map not built: ${e.message}" + if (again) " (trying again in a minute)" else "")
                        setMap(if (again) "Map servers busy: trying again" else "No map: map servers busy")
                        if (again) delay(MAP_BUILD_RETRY_MS)
                    }
                }
            }
        }

        fun nextId(): Long {
            routeId = maxOf(routeId + 1, System.currentTimeMillis() / 1000)
            return routeId
        }

        suspend fun plan(origin: LatLon, heading: Int?, why: String): Boolean = try {
            val route = ors.route(profile, origin, destination.position, heading) { why -> log("heading not used: $why") }
            val text = WatchFiles.encodeRoute(nextId(), route, profile, units)
            pending = text
            keepRouteCopy(routeId, heading, text)
            log("$why: ${route.steps.size} steps, ${route.distanceM.toInt()} m" + (heading?.let { ", heading $it°" } ?: ""))
            if (sendMap) buildMap(routeId, route)
            true
        } catch (e: Exception) {
            log("route failed: ${e.message}")
            false
        }

        if (!plan(from, fromHeading, "route")) {
            fail("could not plan the route")
            return
        }

        val fts = FtsClient(this, device) { msg -> log(msg) }
        client = fts
        while (scope.isActive && !arrived) {
            val tickStart = SystemClock.elapsedRealtime()
            try {
                if (!fts.isReady) {
                    setStatus("Connecting to the watch")
                    fts.close()
                    fts.connect()
                }
                pending?.let { text ->
                    fts.writeFile(WatchFiles.ROUTE, text.toByteArray(Charsets.US_ASCII))
                    pending = null
                    log("route $routeId sent to the watch")
                }
                val map = mapReady
                if (map != null && pending == null && map.first == routeId) {
                    mapReady = null
                    setStatus("Sending the map to the watch")
                    setMap("Sending the map")
                    if (!sendRouteMap(fts, map.second) && ++mapTries < MAP_SEND_TRIES) mapReady = map
                }
                val status = WatchFiles.parseStatus(fts.readFile(WatchFiles.STATUS)?.toString(Charsets.US_ASCII))
                when {
                    status == null -> setStatus("Waiting for the watch app (open Navigate on the watch)")
                    status.routeId != routeId -> setStatus("Waiting for the watch to load the route")
                    status.state == WatchState.NOFIX -> setStatus("Watch is waiting for GPS")
                    status.state == WatchState.ON -> setStatus("Navigating: step ${status.step}")
                    status.state == WatchState.ARRIVED -> {
                        setStatus("Arrived")
                        log("arrived at ${destination.label}")
                        arrived = true
                    }
                    status.state == WatchState.OFF -> {
                        setStatus("Off route: rerouting")
                        val now = SystemClock.elapsedRealtime()
                        val at = status.position
                        if (at != null && now - lastRerouteAt >= REROUTE_MIN_GAP_MS) {
                            lastRerouteAt = now
                            plan(at, status.headingDeg, "reroute")
                        }
                    }
                    else -> setStatus("Watch is idle")
                }
            } catch (e: Exception) {
                log("watch: ${e.message}")
                if (!fts.isReady) setStatus("Watch out of reach: retrying")
            }
            delay((STATUS_POLL_MS - (SystemClock.elapsedRealtime() - tickStart)).coerceAtLeast(0))
        }
        mapJob?.cancel()
        if (arrived) finish()
    }

    /**
     * Write routemap.bin, then have the watch check its CRC. Only this one file
     * of the app's own is written; nothing is deleted or moved. On a failure
     * the caller retries; a throw (link lost) leaves it for the next connection.
     */
    private suspend fun sendRouteMap(fts: FtsClient, bytes: ByteArray): Boolean {
        val start = SystemClock.elapsedRealtime()
        val fast = fts.protocolVersion >= FtsClient.FAST_TRANSFER_VERSION
        fts.setHighPriority(true)
        delay(PRIORITY_SETTLE_MS)
        try {
            val ok = if (fast) {
                val rewinds = fts.writeFileWindowed(WatchFiles.ROUTE_MAP, bytes)
                if (rewinds > 0) log("map: $rewinds resends")
                val crc = CRC32().apply { update(bytes) }.value
                fts.digest(WatchFiles.ROUTE_MAP) == (bytes.size to crc)
            } else {
                fts.writeFile(WatchFiles.ROUTE_MAP, bytes)
                true
            }
            val seconds = (SystemClock.elapsedRealtime() - start) / 1000.0
            log(if (ok) "map sent: ${bytes.size / 1024} KB in $seconds s" else "map check failed after $seconds s")
            setMap(if (ok) "Map on the watch (${bytes.size / 1024} KB)" else "Map check failed: resending")
            return ok
        } finally {
            fts.setHighPriority(false)
        }
    }

    private fun stopNavigation() {
        val fts = client
        session?.cancel()
        scope.launch {
            try {
                if (fts != null && fts.isReady) {
                    fts.writeFile(WatchFiles.ROUTE, WatchFiles.encodeNoRoute(System.currentTimeMillis() / 1000,
                        Units.METRIC).toByteArray(Charsets.US_ASCII))
                    log("navigation stopped")
                }
            } catch (e: Exception) {
                log("could not clear the watch: ${e.message}")
            }
            finish()
        }
    }

    private fun finish() {
        client?.close()
        client = null
        _state.update { it.copy(running = false, status = if (it.status == "Arrived") "Arrived" else "Not navigating", mapStatus = "") }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun fail(why: String) {
        log(why)
        _state.update { it.copy(status = "Stopped: $why") }
        finish()
    }

    // --- state and notification ---------------------------------------------

    private fun setStatus(text: String) {
        if (_state.value.status == text) return
        _state.update { it.copy(status = text) }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
    }

    /**
     * Keep the last few routes sent, in the app's own storage, so a route that seemed wrong can be
     * looked at afterwards (adb pull, then tools/maptiles). The heading used goes in the name.
     */
    private fun keepRouteCopy(id: Long, heading: Int?, text: String) {
        try {
            val dir = File(getExternalFilesDir(null), ROUTE_COPIES).apply { mkdirs() }
            File(dir, "route-$id" + (heading?.let { "-heading$it" } ?: "") + ".txt").writeText(text)
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(ROUTE_COPIES_KEPT)?.forEach { it.delete() }
        } catch (e: Exception) {
            // only for checking afterwards; navigation does not depend on it
        }
    }

    private fun setMap(text: String) {
        _state.update { it.copy(mapStatus = text) }
    }

    private fun log(msg: String) {
        val line = "${clock.format(Date())} $msg"
        _state.update { it.copy(log = (listOf(line) + it.log).take(MAX_LOG)) }
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Navigation", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_directions)
            .setContentTitle("Watch Nav")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }
}

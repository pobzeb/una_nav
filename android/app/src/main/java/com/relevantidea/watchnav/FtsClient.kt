package com.relevantidea.watchnav

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Minimal client for the UNA Watch BLE File Transfer Service, as documented in
 * the UNA SDK's Docs/BLE-File-Transfer-Service.md: the classic protocol
 * version 4 operations, plus windowed writes and DIGEST from version 5. Every
 * call is serialised: one GATT operation and one FTS command at a time.
 */
@SuppressLint("MissingPermission") // the activity holds BLUETOOTH_CONNECT before creating this
class FtsClient(
    private val context: Context,
    private val device: BluetoothDevice,
    private val log: (String) -> Unit,
) {
    companion object {
        val SERVICE: UUID = UUID.fromString("0000FEBB-0000-1000-8000-00805F9B34FB")
        val VERSION: UUID = UUID.fromString("ADAF0001-4669-6C65-5472-616E73666572")
        val RAW: UUID = UUID.fromString("ADAF0002-4669-6C65-5472-616E73666572")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

        private const val REQUESTED_MTU = 247
        private const val GATT_TIMEOUT_MS = 15_000L
        private const val FTS_TIMEOUT_MS = 5_000L

        private const val CMD_READ = 0x10
        private const val CMD_READ_DATA = 0x11
        private const val CMD_READ_PACING = 0x12
        private const val CMD_WRITE = 0x20
        private const val CMD_WRITE_PACING = 0x21
        private const val CMD_WRITE_DATA = 0x22
        private const val CMD_DELETE = 0x30
        private const val CMD_DELETE_STATUS = 0x31
        private const val CMD_LISTDIR = 0x50
        private const val CMD_LISTDIR_ENTRY = 0x51
        private const val CMD_DIGEST = 0x70
        private const val CMD_DIGEST_STATUS = 0x71

        /** First protocol version with windowed writes and DIGEST. */
        const val FAST_TRANSFER_VERSION = 5
        /** Unacknowledged bytes allowed in a windowed write (the SDK's recommendation). */
        const val DEFAULT_WRITE_WINDOW = 2048
        /** No ACK progress for this long in a windowed write: a chunk was lost, resend from the last ACK. */
        private const val WRITE_STALL_MS = 400L
        private const val MAX_REWINDS = 50

        private const val STATUS_OK = 0x01
        private const val STATUS_NO_FILE = 0x03

        private const val READ_DATA_HEADER = 16
        private const val WRITE_DATA_HEADER = 12
        private const val ATT_OVERHEAD = 3
    }

    class FtsException(message: String) : Exception(message)

    var mtu = 23
        private set
    var protocolVersion = 0
        private set

    private var gatt: BluetoothGatt? = null
    private var raw: BluetoothGattCharacteristic? = null
    private val notifications = Channel<ByteArray>(Channel.UNLIMITED)
    private val mutex = Mutex()

    // The one GATT operation in flight, completed from the callback.
    @Volatile private var pending: CompletableDeferred<Any?>? = null
    @Volatile private var connected: CompletableDeferred<Unit>? = null
    @Volatile var isConnected = false
        private set
    @Volatile private var setUp = false

    /**
     * Connected and fully set up (service found, notifications on): ready for
     * file operations. A link that came up but failed setup is not ready, and
     * has been closed, so the next connect() starts afresh.
     */
    val isReady: Boolean get() = isConnected && setUp

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            log("connection state $newState (status $status)")
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                isConnected = true
                connected?.complete(Unit)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                isConnected = false
                setUp = false
                val err = FtsException("disconnected (status $status)")
                connected?.completeExceptionally(err)
                pending?.completeExceptionally(err)
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) {
            mtu = newMtu
            pending?.complete(status)
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            pending?.complete(status)
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int,
        ) {
            pending?.complete(if (status == BluetoothGatt.GATT_SUCCESS) value else null)
        }

        @Deprecated("Pre-API 33 callback")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                pending?.complete(if (status == BluetoothGatt.GATT_SUCCESS) c.value else null)
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            pending?.complete(status)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            pending?.complete(status)
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray,
        ) {
            notifications.trySend(value.copyOf())
        }

        @Deprecated("Pre-API 33 callback")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                notifications.trySend(c.value.copyOf())
            }
        }
    }

    /**
     * Connect, raise the MTU, find the service, read its version, enable
     * notifications. If any step fails the link is closed before the error is
     * thrown: a half-set-up link would otherwise look connected forever.
     */
    suspend fun connect() = mutex.withLock {
        try {
            setUpLink()
            setUp = true
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    private suspend fun setUpLink() {
        val wait = CompletableDeferred<Unit>().also { connected = it }
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        withTimeout(GATT_TIMEOUT_MS) { wait.await() }
        val g = gatt ?: throw FtsException("connectGatt returned null")

        gattOp { g.requestMtu(REQUESTED_MTU) }
        log("MTU $mtu")

        val discovered = gattOp { g.discoverServices() } as Int
        if (discovered != BluetoothGatt.GATT_SUCCESS) throw FtsException("discovery failed: $discovered")
        val service = g.getService(SERVICE) ?: throw FtsException("File Transfer Service not found")
        val versionChar = service.getCharacteristic(VERSION) ?: throw FtsException("no Version characteristic")
        raw = service.getCharacteristic(RAW) ?: throw FtsException("no Raw Transfer characteristic")

        val v = gattOp { g.readCharacteristic(versionChar) } as ByteArray?
            ?: throw FtsException("Version read rejected (link not encrypted / not bonded?)")
        protocolVersion = ByteBuffer.wrap(v).order(ByteOrder.LITTLE_ENDIAN).int
        log("FTS protocol version $protocolVersion")

        val rawChar = raw!!
        g.setCharacteristicNotification(rawChar, true)
        val cccd = rawChar.getDescriptor(CCCD) ?: throw FtsException("no CCCD on Raw Transfer")
        val enable = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        val st = gattOp {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(cccd, enable) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                cccd.value = enable
                @Suppress("DEPRECATION")
                g.writeDescriptor(cccd)
            }
        } as Int
        if (st != BluetoothGatt.GATT_SUCCESS) throw FtsException("enabling notifications failed: $st")
        log("connected to ${device.address}")
    }

    /** Ask Android for a short connection interval (faster transfers, more power) or the balanced default. */
    fun setHighPriority(high: Boolean): Boolean {
        val g = gatt ?: return false
        return g.requestConnectionPriority(
            if (high) BluetoothGatt.CONNECTION_PRIORITY_HIGH else BluetoothGatt.CONNECTION_PRIORITY_BALANCED
        )
    }

    fun close() {
        gatt?.close()
        gatt = null
        raw = null
        isConnected = false
        setUp = false
    }

    /** Write a whole file, replacing it. */
    suspend fun writeFile(path: String, data: ByteArray) = mutex.withLock {
        drainNotifications()
        val p = path.toByteArray(Charsets.UTF_8)
        val header = le(20 + p.size)
            .put(CMD_WRITE.toByte()).put(0)
            .putShort(p.size.toShort())
            .putInt(0)                                       // offset: fresh write
            .putLong(System.currentTimeMillis() * 1_000_000) // mtime, ns
            .putInt(data.size)
            .put(p)
        send(header.array())

        val maxChunk = mtu - ATT_OVERHEAD - WRITE_DATA_HEADER
        var pacing = awaitResponse(CMD_WRITE_PACING)
        while (true) {
            val status = pacing[1].toInt() and 0xFF
            if (status != STATUS_OK) throw FtsException("write $path: status $status")
            val freeSpace = le(pacing).getInt(16)
            if (freeSpace == 0) return@withLock
            val offset = data.size - freeSpace
            val n = minOf(maxChunk, freeSpace)
            val chunk = le(WRITE_DATA_HEADER + n)
                .put(CMD_WRITE_DATA.toByte()).put(STATUS_OK.toByte()).putShort(0)
                .putInt(offset).putInt(n)
                .put(data, offset, n)
            send(chunk.array())
            pacing = awaitResponse(CMD_WRITE_PACING)
        }
    }

    /**
     * Write a whole file with the version 5 credit window: chunks go out back to back while at most
     * [window] bytes are unacknowledged. A stall rewinds to the last ACK (go-back-N). Returns how
     * many times it had to rewind.
     */
    suspend fun writeFileWindowed(path: String, data: ByteArray, window: Int = DEFAULT_WRITE_WINDOW): Int =
        mutex.withLock {
            drainNotifications()
            val p = path.toByteArray(Charsets.UTF_8)
            send(
                le(20 + p.size)
                    .put(CMD_WRITE.toByte()).put(0)
                    .putShort(p.size.toShort())
                    .putInt(0)
                    .putLong(System.currentTimeMillis() * 1_000_000)
                    .putInt(data.size)
                    .put(p).array()
            )
            val total = data.size
            var acked = total - pacingFreeSpace(awaitResponse(CMD_WRITE_PACING), path)
            var sent = acked
            var rewinds = 0
            val maxChunk = mtu - ATT_OVERHEAD - WRITE_DATA_HEADER
            while (acked < total) {
                if (sent < acked) sent = acked   // a late ACK overtook a rewind
                while (sent < total && sent - acked < window) {
                    val n = minOf(maxChunk, total - sent)
                    send(
                        le(WRITE_DATA_HEADER + n)
                            .put(CMD_WRITE_DATA.toByte()).put(STATUS_OK.toByte()).putShort(0)
                            .putInt(sent).putInt(n)
                            .put(data, sent, n).array()
                    )
                    sent += n
                    // Take any ACKs that have arrived without waiting.
                    while (true) {
                        val r = notifications.tryReceive().getOrNull() ?: break
                        if ((r[0].toInt() and 0xFF) == CMD_WRITE_PACING) {
                            acked = maxOf(acked, total - pacingFreeSpace(r, path))
                        }
                    }
                }
                if (acked >= total) break
                val r = withTimeoutOrNull(WRITE_STALL_MS) {
                    var ack: ByteArray
                    do { ack = notifications.receive() } while ((ack[0].toInt() and 0xFF) != CMD_WRITE_PACING)
                    ack
                }
                val before = acked
                if (r != null) acked = maxOf(acked, total - pacingFreeSpace(r, path))
                if (r == null && acked == before) {
                    sent = acked   // nothing moved: a chunk or its ACK was lost, resend from the last ACK
                    rewinds++
                    if (rewinds > MAX_REWINDS) throw FtsException("write $path: no progress at $acked of $total")
                }
            }
            drainNotifications()   // late duplicates of the terminal ACK
            rewinds
        }

    /** Size and CRC-32 of a file as the watch computes them (version 5), or null when it does not exist. */
    suspend fun digest(path: String): Pair<Int, Long>? = mutex.withLock {
        drainNotifications()
        val p = path.toByteArray(Charsets.UTF_8)
        send(le(4 + p.size).put(CMD_DIGEST.toByte()).put(0).putShort(p.size.toShort()).put(p).array())
        val r = awaitResponse(CMD_DIGEST_STATUS)
        val status = r[1].toInt() and 0xFF
        if (status == STATUS_NO_FILE) return@withLock null
        if (status != STATUS_OK) throw FtsException("digest $path: status $status")
        val b = le(r)
        b.getInt(4) to (b.getInt(8).toLong() and 0xFFFFFFFFL)
    }

    /** Delete a file. False if it did not exist. */
    suspend fun delete(path: String): Boolean = mutex.withLock {
        drainNotifications()
        val p = path.toByteArray(Charsets.UTF_8)
        send(le(4 + p.size).put(CMD_DELETE.toByte()).put(0).putShort(p.size.toShort()).put(p).array())
        val status = awaitResponse(CMD_DELETE_STATUS)[1].toInt() and 0xFF
        if (status == STATUS_NO_FILE) return@withLock false
        if (status != STATUS_OK) throw FtsException("delete $path: status $status")
        true
    }

    /** Read a whole file, or null when it does not exist. */
    suspend fun readFile(path: String): ByteArray? = mutex.withLock {
        drainNotifications()
        val p = path.toByteArray(Charsets.UTF_8)
        val maxChunk = mtu - ATT_OVERHEAD - READ_DATA_HEADER
        send(
            le(12 + p.size)
                .put(CMD_READ.toByte()).put(0).putShort(p.size.toShort())
                .putInt(0).putInt(maxChunk)
                .put(p).array()
        )
        var out = ByteArray(0)
        while (true) {
            val r = awaitResponse(CMD_READ_DATA)
            val status = r[1].toInt() and 0xFF
            if (status == STATUS_NO_FILE) return@withLock null
            if (status != STATUS_OK) throw FtsException("read $path: status $status")
            val b = le(r)
            val chunkOffset = b.getInt(4)
            val total = b.getInt(8)
            val len = minOf(b.getInt(12), r.size - READ_DATA_HEADER) // never trust beyond what arrived
            if (out.size != total) out = out.copyOf(total)
            System.arraycopy(r, READ_DATA_HEADER, out, chunkOffset, len)
            val next = chunkOffset + len
            if (next >= total) return@withLock out
            send(
                le(12).put(CMD_READ_PACING.toByte()).put(STATUS_OK.toByte()).putShort(0)
                    .putInt(next).putInt(maxChunk).array()
            )
        }
        @Suppress("UNREACHABLE_CODE") null
    }

    /** Names in a directory, with a trailing "/" on sub-directories. */
    suspend fun listDir(path: String): List<String> = mutex.withLock {
        drainNotifications()
        val p = path.toByteArray(Charsets.UTF_8)
        send(le(4 + p.size).put(CMD_LISTDIR.toByte()).put(0).putShort(p.size.toShort()).put(p).array())
        val names = mutableListOf<String>()
        while (true) {
            val r = awaitResponse(CMD_LISTDIR_ENTRY)
            val status = r[1].toInt() and 0xFF
            if (status != STATUS_OK) throw FtsException("listdir $path: status $status")
            val b = le(r)
            val nameLen = b.getShort(2).toInt() and 0xFFFF
            val entry = b.getInt(4)
            val total = b.getInt(8)
            if (nameLen == 0 && entry == total) return@withLock names
            val isDir = (b.getInt(12) and 1) != 0
            names += String(r, 28, nameLen, Charsets.UTF_8) + if (isDir) "/" else ""
        }
        @Suppress("UNREACHABLE_CODE") names
    }

    // --- helpers -----------------------------------------------------------

    private suspend fun gattOp(start: () -> Boolean): Any? {
        val d = CompletableDeferred<Any?>().also { pending = it }
        if (!start()) throw FtsException("GATT operation refused to start")
        return withTimeout(GATT_TIMEOUT_MS) { d.await() }.also { pending = null }
    }

    private suspend fun send(bytes: ByteArray) {
        val g = gatt ?: throw FtsException("not connected")
        val c = raw ?: throw FtsException("not connected")
        if (bytes.size > mtu - ATT_OVERHEAD) throw FtsException("request of ${bytes.size} B exceeds MTU $mtu")
        val type = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        gattOp {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(c, bytes, type) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                c.value = bytes
                c.writeType = type
                @Suppress("DEPRECATION")
                g.writeCharacteristic(c)
            }
        }
    }

    private suspend fun awaitResponse(command: Int): ByteArray = withTimeout(FTS_TIMEOUT_MS) {
        while (true) {
            val n = notifications.receive()
            if (n.isNotEmpty() && (n[0].toInt() and 0xFF) == command) return@withTimeout n
            log("ignored notification 0x%02x (%d B)".format(n.firstOrNull() ?: 0, n.size))
        }
        @Suppress("UNREACHABLE_CODE") ByteArray(0)
    }

    private fun pacingFreeSpace(pacing: ByteArray, path: String): Int {
        val status = pacing[1].toInt() and 0xFF
        if (status != STATUS_OK) throw FtsException("write $path: status $status")
        return le(pacing).getInt(16)
    }

    private fun drainNotifications() {
        while (notifications.tryReceive().isSuccess) { /* drop stale responses */ }
    }

    private fun le(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
    private fun le(bytes: ByteArray): ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
}

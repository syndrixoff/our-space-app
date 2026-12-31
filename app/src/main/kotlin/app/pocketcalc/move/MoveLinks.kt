package app.pocketcalc.move

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.ParcelUuid
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** How the two phones reached each other. */
enum class MoveWay { WIFI, BLUETOOTH }

/** An open line, before anything is sealed. Closing it ends whatever waits on it. */
class MoveLink(val way: MoveWay, val input: InputStream, val output: OutputStream, private val socket: Closeable) : Closeable {
    override fun close() {
        runCatching { socket.close() }
    }
}

/**
 * The ways between two phones in one room. Neither uses Tor or the internet: it's this phone talking to the one beside it,
 * only while a move is on the screen, and only sealed blocks go across (MoveChannel).
 */
internal object MoveLinks {
    private const val CONNECT_MS = 4_000
    private const val FIND_S = 20L

    // Wi-Fi, or a hotspot either phone makes

    fun wifi(socket: Socket) = MoveLink(MoveWay.WIFI, socket.getInputStream(), socket.getOutputStream(), socket)

    /** This phone's own addresses on the networks around it, for the code. */
    fun addresses() = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            // Not the mobile network, nor a VPN: the other phone can't come in that way.
            .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && NOT_LOCAL.none { name -> it.name.startsWith(name) } }
            .flatMap { it.inetAddresses.toList() }.filter(MoveCode::nearby).sortedBy { it.address.size }.take(MoveCode.MAX_ADDRESSES)
    }.getOrDefault(emptyList())

    private val NOT_LOCAL = listOf("rmnet", "ccmni", "pdp", "tun", "ppp", "v4-", "clat")

    fun overWifi(context: Context, code: MoveCode): MoveLink? {
        if (code.port == 0) return null
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        // Through the Wi-Fi itself: with one that has no internet, Android would send this out over mobile data.
        @Suppress("DEPRECATION")
        val wifi = connectivity?.allNetworks?.firstOrNull {
            connectivity.getNetworkCapabilities(it)?.run { hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !hasTransport(NetworkCapabilities.TRANSPORT_VPN) } == true
        }
        for (address in code.addresses) for (network in listOfNotNull(wifi) + null) {
            val socket = runCatching { network?.socketFactory?.createSocket() ?: Socket() }.getOrNull() ?: continue
            if (runCatching { socket.connect(InetSocketAddress(address, code.port), CONNECT_MS) }.isSuccess) return wifi(socket)
            runCatching { socket.close() }
        }
        return null
    }

    // Bluetooth, straight from phone to phone (Android 10 or later). No pairing of the phones: the code already did that.

    /** What Android must allow for it, for the new phone (which calls out) and the old one (which looks for it). */
    fun bluetoothPermissions(new: Boolean): List<String> = when {
        Build.VERSION.SDK_INT >= 31 -> listOf(Manifest.permission.BLUETOOTH_CONNECT, if (new) Manifest.permission.BLUETOOTH_ADVERTISE else Manifest.permission.BLUETOOTH_SCAN)
        // Before Android 12, looking for Bluetooth devices counted as looking for a place.
        new -> emptyList()
        else -> listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    fun hasBluetooth(context: Context): Boolean = Build.VERSION.SDK_INT >= 29 && context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)

    fun bluetoothAllowed(context: Context, new: Boolean): Boolean =
        hasBluetooth(context) && bluetoothPermissions(new).all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun adapter(context: Context) = context.getSystemService(BluetoothManager::class.java)?.adapter

    fun bluetoothOn(context: Context): Boolean = runCatching { adapter(context)?.isEnabled == true }.getOrDefault(false)

    /** The new phone's end: listening, and calling out a number made for this move so the old one can find it. */
    class Beacon(val code: MoveCode.Bluetooth, private val server: BluetoothServerSocket, private val quiet: () -> Unit) : Closeable {
        /** Waits for a phone. Throws once this is closed. */
        fun accept(): MoveLink = server.accept().let { MoveLink(MoveWay.BLUETOOTH, it.inputStream, it.outputStream, it) }

        override fun close() {
            runCatching { quiet() }
            runCatching { server.close() }
        }
    }

    @SuppressLint("MissingPermission")
    fun beacon(context: Context): Beacon? {
        if (Build.VERSION.SDK_INT < 29 || !bluetoothAllowed(context, new = true) || !bluetoothOn(context)) return null
        return runCatching {
            val adapter = adapter(context) ?: return null
            val advertiser = adapter.bluetoothLeAdvertiser ?: return null
            // "Insecure" is Android's word for not asking to pair the phones. What goes across is sealed by MoveChannel.
            val server = adapter.listenUsingInsecureL2capChannel()
            val service = UUID.randomUUID()
            val callback = object : AdvertiseCallback() {}
            val settings = AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY).setConnectable(true).setTimeout(0).build()
            // Only the number: no name of the phone or the app.
            val data = AdvertiseData.Builder().setIncludeDeviceName(false).addServiceUuid(ParcelUuid(service)).build()
            advertiser.startAdvertising(settings, data, callback)
            Beacon(MoveCode.Bluetooth(service, server.psm), server) { advertiser.stopAdvertising(callback) }
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    fun overBluetooth(context: Context, code: MoveCode): MoveLink? {
        val there = code.bluetooth ?: return null
        if (Build.VERSION.SDK_INT < 29 || !bluetoothAllowed(context, new = false) || !bluetoothOn(context)) return null
        return runCatching {
            val scanner = adapter(context)?.bluetoothLeScanner ?: return null
            val found = AtomicReference<ScanResult?>()
            val seen = CountDownLatch(1)
            val callback = object : ScanCallback() {
                override fun onScanResult(type: Int, result: ScanResult) {
                    if (found.compareAndSet(null, result)) seen.countDown()
                }

                override fun onScanFailed(error: Int) = seen.countDown()
            }
            val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(there.service)).build()
            scanner.startScan(listOf(filter), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            try {
                seen.await(FIND_S, TimeUnit.SECONDS)
            } finally {
                runCatching { scanner.stopScan(callback) }
            }
            val device = found.get()?.device ?: return null
            val socket = device.createInsecureL2capChannel(there.psm)
            try {
                socket.connect()
            } catch (failed: Exception) {
                runCatching { socket.close() }
                throw failed
            }
            MoveLink(MoveWay.BLUETOOTH, socket.inputStream, socket.outputStream, socket)
        }.getOrNull()
    }

    fun listen(): ServerSocket = ServerSocket(0, 4)
}

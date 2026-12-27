package com.example.windbro.vpn

/*
 * Android VpnService that runs the sing-box engine (libbox) on the TUN fd.
 * Kill switch: no direct route exists while the engine runs. If the engine dies,
 * the service stops and the system drops the VPN (no silent fallback to direct).
 *
 * NOTE: libbox's Kotlin API changes between sing-box releases. The calls marked
 * "libbox API" below must be matched to the libbox.aar version you use.
 */

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.windbro.api.ProxyCreds
import com.example.windbro.ui.MainActivity
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.BoxService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.net.InetAddress

class WindBroVpnService : VpnService(), PlatformInterface {

    companion object {
        const val ACTION_START = "com.example.windbro.START"
        const val ACTION_STOP = "com.example.windbro.STOP"
        const val EXTRA_HOSTNAMES = "hostnames"
        const val EXTRA_USER = "user"
        const val EXTRA_PASS = "pass"
        const val CHANNEL_ID = "windbro_vpn"
        const val NOTIF_ID = 1
        private const val TAG = "WindBroVpn"

        /** Observable state for the UI. */
        @Volatile var isRunning = false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var box: BoxService? = null
    private var tunFd: ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopTunnel(); return START_NOT_STICKY }
            ACTION_START -> {
                val hostnames = intent.getStringArrayExtra(EXTRA_HOSTNAMES)?.toList().orEmpty()
                val creds = ProxyCreds(intent.getStringExtra(EXTRA_USER).orEmpty(), intent.getStringExtra(EXTRA_PASS).orEmpty())
                startForegroundCompat()
                scope.launch { startTunnel(hostnames, creds) }
            }
        }
        return START_NOT_STICKY
    }

    private fun startTunnel(hostnames: List<String>, creds: ProxyCreds) {
        try {
            // Resolve before the tunnel is up, so these lookups don't go through the VPN.
            val resolved = hostnames.mapNotNull { h ->
                runCatching { ResolvedHost(h, InetAddress.getByName(h).hostAddress!!) }.getOrNull()
            }
            if (resolved.isEmpty()) throw IllegalStateException("Could not resolve any proxy host.")

            val config = buildConfig(resolved, creds.username, creds.password)
            // libbox API: start the engine with the config and the platform callbacks.
            val service = Libbox.newService(config, this)
            service.start()
            box = service
            isRunning = true
            Log.i(TAG, "Engine started")
        } catch (e: Exception) {
            Log.e(TAG, "Start failed", e)
            stopTunnel()
        }
    }

    fun stopTunnel() {
        isRunning = false
        runCatching { box?.close() }
        box = null
        runCatching { tunFd?.close() }
        tunFd = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() = stopTunnel() // user turned off VPN from system UI

    override fun onDestroy() {
        stopTunnel()
        scope.coroutineContext[SupervisorJob]?.cancel()
        super.onDestroy()
    }

    // ---------- PlatformInterface (libbox calls these) ----------

    /** libbox asks for the TUN device. Build it with the same addresses as the config. */
    override fun openTun(options: io.nekohasekai.libbox.TunOptions): Int {
        val builder = Builder()
            .setSession("WindBro")
            .setMtu(9000)
            .addAddress(TUN_V4, 30)
            .addAddress(TUN_V6, 126)
            .addRoute("0.0.0.0", 0)
            .addRoute("::", 0)
            .addDnsServer(TUN_V4)
            .setBlocking(false)
        // Keep this app's own API calls and UI outside the tunnel (like the Windows version).
        runCatching { builder.addDisallowedApplication(packageName) }
        val pfd = builder.establish() ?: throw IllegalStateException("VPN permission not granted.")
        tunFd = pfd
        return pfd.fd
    }

    override fun autoDetectInterfaceControl(fd: Int) {
        protect(fd) // keep the engine's own sockets out of the tunnel
    }

    override fun usePlatformAutoDetectInterfaceControl() = true

    override fun findConnectionOwner(ipProtocol: Int, srcIp: String, srcPort: Int, dstIp: String, dstPort: Int): Int = -1

    override fun writeLog(message: String) {
        Log.d("sing-box", message)
    }

    // ---------- foreground notification ----------

    private fun startForegroundCompat() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "WindBro status", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, WindBroVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("WindBro is protecting your traffic")
            .setContentIntent(open)
            .addAction(0, "Disconnect", stop)
            .setOngoing(true)
            .build()
        startForeground(NOTIF_ID, notif)
    }
}

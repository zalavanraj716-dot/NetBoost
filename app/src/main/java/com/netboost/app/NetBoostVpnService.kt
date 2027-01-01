package com.netboost.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean

enum class VpnMode {
    OFF, FIREWALL_BLOCKLIST, FIREWALL_GAMING, FAST_DNS
}

object VpnStateHolder {
    private const val PREFS = "netboost_vpn_prefs"
    private const val KEY_BLOCKED = "blocked_pkgs"
    private const val KEY_WHITELIST = "gaming_whitelist_pkgs"
    private const val KEY_DNS_IP = "dns_ip"
    private const val KEY_DNS_NAME = "dns_name"

    private val loaded = AtomicBoolean(false)

    private val _activeMode = MutableStateFlow(VpnMode.OFF)
    val activeMode: StateFlow<VpnMode> = _activeMode.asStateFlow()

    private val _blockedPackages = MutableStateFlow<Set<String>>(emptySet())
    val blockedPackages: StateFlow<Set<String>> = _blockedPackages.asStateFlow()

    private val _gamingWhitelist = MutableStateFlow<Set<String>>(emptySet())
    val gamingWhitelist: StateFlow<Set<String>> = _gamingWhitelist.asStateFlow()

    private val _selectedDnsIp = MutableStateFlow("1.1.1.1")
    val selectedDnsIp: StateFlow<String> = _selectedDnsIp.asStateFlow()

    private val _selectedDnsName = MutableStateFlow("Cloudflare DNS")
    val selectedDnsName: StateFlow<String> = _selectedDnsName.asStateFlow()

    fun ensureLoaded(context: Context) {
        if (loaded.compareAndSet(false, true)) {
            val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            _blockedPackages.value = sp.getStringSet(KEY_BLOCKED, emptySet())?.toSet() ?: emptySet()
            _gamingWhitelist.value = sp.getStringSet(KEY_WHITELIST, emptySet())?.toSet() ?: emptySet()
            _selectedDnsIp.value = sp.getString(KEY_DNS_IP, "1.1.1.1") ?: "1.1.1.1"
            _selectedDnsName.value = sp.getString(KEY_DNS_NAME, "Cloudflare DNS") ?: "Cloudflare DNS"
        }
    }

    fun setBlocked(context: Context, pkgs: Set<String>) {
        ensureLoaded(context)
        val copy = pkgs.toSet()
        _blockedPackages.value = copy
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putStringSet(KEY_BLOCKED, copy).apply()
    }

    fun toggleBlocked(context: Context, pkg: String) {
        ensureLoaded(context)
        val cur = _blockedPackages.value.toMutableSet()
        if (cur.contains(pkg)) cur.remove(pkg) else cur.add(pkg)
        setBlocked(context, cur)
    }

    fun setWhitelist(context: Context, pkgs: Set<String>) {
        ensureLoaded(context)
        val copy = pkgs.toSet()
        _gamingWhitelist.value = copy
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putStringSet(KEY_WHITELIST, copy).apply()
    }

    fun toggleWhitelist(context: Context, pkg: String) {
        ensureLoaded(context)
        val cur = _gamingWhitelist.value.toMutableSet()
        if (cur.contains(pkg)) cur.remove(pkg) else cur.add(pkg)
        setWhitelist(context, cur)
    }

    fun setDns(context: Context, name: String, ip: String) {
        ensureLoaded(context)
        _selectedDnsName.value = name
        _selectedDnsIp.value = ip
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_DNS_NAME, name).putString(KEY_DNS_IP, ip).apply()
    }

    internal fun updateActiveMode(mode: VpnMode) {
        _activeMode.value = mode
    }
}

class NetBoostVpnService : VpnService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var vpnInterface: ParcelFileDescriptor? = null
    private var workerJob: Job? = null
    private val writeLock = Any()

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        VpnStateHolder.ensureLoaded(applicationContext)
        when (intent?.action) {
            ACTION_START_FIREWALL -> startBlocklistFirewall()
            ACTION_START_GAMING -> startGamingWhitelistFirewall()
            ACTION_START_DNS -> startFastDns()
            ACTION_STOP -> {
                stopVpn()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun promoteForeground(title: String, desc: String) {
        val notif = buildNotification(title, desc)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Exception) {
            try { startForeground(NOTIF_ID, notif) } catch (_: Exception) {}
        }
    }

    private fun startBlocklistFirewall() {
        stopVpn()
        val blocked = VpnStateHolder.blockedPackages.value
        if (blocked.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        val builder = Builder()
            .setSession("NetBoost Firewall")
            .addAddress("10.8.0.2", 32)
            .addRoute("0.0.0.0", 0)

        try {
            builder.addAddress("fd00:1::2", 128)
            builder.addRoute("::", 0)
        } catch (_: Exception) {
        }

        var addedCount = 0
        for (pkg in blocked) {
            if (pkg == packageName) continue
            try {
                builder.addAllowedApplication(pkg)
                addedCount++
            } catch (_: Exception) {
            }
        }

        if (addedCount == 0) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        val pfd = builder.establish() ?: run {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        vpnInterface = pfd
        VpnStateHolder.updateActiveMode(VpnMode.FIREWALL_BLOCKLIST)
        promoteForeground("NetBoost Firewall ON", "$addedCount apps blocked")
        drainBlackhole(pfd)
    }

    private fun startGamingWhitelistFirewall() {
        stopVpn()
        val allowed = VpnStateHolder.gamingWhitelist.value
        val dnsIp = VpnStateHolder.selectedDnsIp.value.ifBlank { "1.1.1.1" }
        val builder = Builder()
            .setSession("NetBoost Gaming Boost")
            .addAddress("10.9.0.2", 32)
            .addDnsServer(dnsIp)
            .addRoute("0.0.0.0", 0)

        try {
            builder.addAddress("fd00:2::2", 128)
            builder.addRoute("::", 0)
        } catch (_: Exception) {
        }

        try { builder.addDisallowedApplication(packageName) } catch (_: Exception) {}
        var allowedCount = 0
        for (pkg in allowed) {
            try {
                builder.addDisallowedApplication(pkg)
                allowedCount++
            } catch (_: Exception) {
            }
        }

        val pfd = builder.establish() ?: run {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        vpnInterface = pfd
        VpnStateHolder.updateActiveMode(VpnMode.FIREWALL_GAMING)
        promoteForeground("Gaming Boost ON", "Full speed for $allowedCount selected apps")
        drainBlackhole(pfd)
    }

    private fun drainBlackhole(pfd: ParcelFileDescriptor) {
        workerJob = scope.launch {
            val input = FileInputStream(pfd.fileDescriptor)
            val buf = ByteArray(32767)
            try {
                while (isActive) {
                    val len = input.read(buf)
                    if (len < 0) break
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun ipv6FallbackFor(ipv4: String): String = when (ipv4) {
        "1.1.1.1" -> "2606:4700:4700::1111"
        "8.8.8.8" -> "2001:4860:4860::8888"
        "94.140.14.14" -> "2a10:50c0::ad1:ff"
        "9.9.9.9" -> "2620:fe::fe"
        "45.90.28.0" -> "2a07:a8c0::"
        "208.67.222.222" -> "2620:119:35::35"
        else -> "2606:4700:4700::1111"
    }

    private fun startFastDns() {
        stopVpn()
        val upstreamIp = VpnStateHolder.selectedDnsIp.value
        val dnsName = VpnStateHolder.selectedDnsName.value
        val builder = Builder()
            .setSession("NetBoost Fast DNS ($upstreamIp)")
            .addAddress("10.10.0.2", 32)
            .addDnsServer("10.10.0.1")
            .addRoute("10.10.0.1", 32)

        try { builder.addDisallowedApplication(packageName) } catch (_: Exception) {}

        val pfd = builder.establish() ?: run {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        vpnInterface = pfd
        VpnStateHolder.updateActiveMode(VpnMode.FAST_DNS)
        promoteForeground("NetBoost Fast DNS ON", "$dnsName ($upstreamIp)")

        workerJob = scope.launch {
            val input = FileInputStream(pfd.fileDescriptor)
            val output = FileOutputStream(pfd.fileDescriptor)
            val upstreamV4 = try { InetAddress.getByName(upstreamIp) } catch (_: Exception) { null }
            val upstreamV6 = try { InetAddress.getByName(ipv6FallbackFor(upstreamIp)) } catch (_: Exception) { null }
            val buf = ByteArray(4096)

            try {
                while (isActive) {
                    val len = input.read(buf)
                    if (len <= 0) continue
                    val packetCopy = buf.copyOf(len)
                    launch { handleDnsPacket(packetCopy, upstreamV4, upstreamV6, output) }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun queryUpstream(query: ByteArray, addr: InetAddress?, respBuf: ByteArray): Int {
        if (addr == null) return -1
        return try {
            DatagramSocket().use { sock ->
                protect(sock)
                sock.soTimeout = 2000
                sock.send(DatagramPacket(query, query.size, addr, 53))
                val recv = DatagramPacket(respBuf, respBuf.size)
                sock.receive(recv)
                recv.length
            }
        } catch (_: Exception) {
            -1
        }
    }

    private fun handleDnsPacket(
        pkt: ByteArray,
        upstreamV4: InetAddress?,
        upstreamV6: InetAddress?,
        output: FileOutputStream
    ) {
        if (pkt.size < 28) return
        val version = (pkt[0].toInt() ushr 4) and 0x0F
        if (version != 4) return
        val ihl = (pkt[0].toInt() and 0x0F) * 4
        if (ihl < 20 || pkt.size < ihl + 8) return
        val protocol = pkt[9].toInt() and 0xFF
        if (protocol != 17) return

        val srcPort = ((pkt[ihl].toInt() and 0xFF) shl 8) or (pkt[ihl + 1].toInt() and 0xFF)
        val dstPort = ((pkt[ihl + 2].toInt() and 0xFF) shl 8) or (pkt[ihl + 3].toInt() and 0xFF)
        if (dstPort != 53) return

        val udpLen = ((pkt[ihl + 4].toInt() and 0xFF) shl 8) or (pkt[ihl + 5].toInt() and 0xFF)
        val payloadLen = udpLen - 8
        if (payloadLen <= 0 || ihl + 8 + payloadLen > pkt.size) return

        val dnsQuery = pkt.copyOfRange(ihl + 8, ihl + 8 + payloadLen)
        val respBuf = ByteArray(2048)

        // Try IPv6 first on Jio IPv6 networks, fallback to IPv4 (or vice versa)
        var respLen = queryUpstream(dnsQuery, upstreamV6, respBuf)
        if (respLen <= 0) {
            respLen = queryUpstream(dnsQuery, upstreamV4, respBuf)
        }
        if (respLen <= 0) return

        val totalLen = 20 + 8 + respLen
        val reply = ByteArray(totalLen)
        reply[0] = 0x45.toByte()
        reply[1] = 0x00
        reply[2] = ((totalLen ushr 8) and 0xFF).toByte()
        reply[3] = (totalLen and 0xFF).toByte()
        reply[4] = 0x00
        reply[5] = 0x00
        reply[6] = 0x40.toByte()
        reply[7] = 0x00
        reply[8] = 64.toByte()
        reply[9] = 17.toByte()
        reply[10] = 0x00
        reply[11] = 0x00

        System.arraycopy(pkt, 16, reply, 12, 4)
        System.arraycopy(pkt, 12, reply, 16, 4)

        val ipChecksum = calculateIpChecksum(reply, 20)
        reply[10] = ((ipChecksum ushr 8) and 0xFF).toByte()
        reply[11] = (ipChecksum and 0xFF).toByte()

        val replyUdpLen = 8 + respLen
        reply[20] = ((dstPort ushr 8) and 0xFF).toByte()
        reply[21] = (dstPort and 0xFF).toByte()
        reply[22] = ((srcPort ushr 8) and 0xFF).toByte()
        reply[23] = (srcPort and 0xFF).toByte()
        reply[24] = ((replyUdpLen ushr 8) and 0xFF).toByte()
        reply[25] = (replyUdpLen and 0xFF).toByte()
        reply[26] = 0x00
        reply[27] = 0x00

        System.arraycopy(respBuf, 0, reply, 28, respLen)

        val udpChecksum = calculateUdpChecksum(reply, 20, replyUdpLen)
        reply[26] = ((udpChecksum ushr 8) and 0xFF).toByte()
        reply[27] = (udpChecksum and 0xFF).toByte()

        synchronized(writeLock) {
            try { output.write(reply) } catch (_: Exception) {}
        }
    }

    private fun calculateIpChecksum(buf: ByteArray, len: Int): Int {
        var sum = 0
        var i = 0
        while (i < len) {
            val word = ((buf[i].toInt() and 0xFF) shl 8) or (if (i + 1 < len) (buf[i + 1].toInt() and 0xFF) else 0)
            sum += word
            i += 2
        }
        while ((sum ushr 16) != 0) sum = (sum and 0xFFFF) + (sum ushr 16)
        return sum.inv() and 0xFFFF
    }

    private fun calculateUdpChecksum(pkt: ByteArray, udpOffset: Int, udpLen: Int): Int {
        var sum = 0
        // Pseudo-header: src IP + dst IP
        for (i in 12 until 20 step 2) {
            sum += ((pkt[i].toInt() and 0xFF) shl 8) or (pkt[i + 1].toInt() and 0xFF)
        }
        sum += 17 // UDP protocol
        sum += udpLen
        var i = udpOffset
        val end = udpOffset + udpLen
        while (i < end) {
            val high = pkt[i].toInt() and 0xFF
            val low = if (i + 1 < end) (pkt[i + 1].toInt() and 0xFF) else 0
            sum += (high shl 8) or low
            i += 2
        }
        while ((sum ushr 16) != 0) sum = (sum and 0xFFFF) + (sum ushr 16)
        val res = sum.inv() and 0xFFFF
        return if (res == 0) 0xFFFF else res
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "NetBoost Firewall & DNS", NotificationManager.IMPORTANCE_LOW)
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(title: String, desc: String): Notification {
        val openPi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getService(
            this, 2, Intent(this, NetBoostVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(title)
            .setContentText(desc)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPi)
            .addAction(0, "Bandh Karo", stopPi)
            .build()
    }

    private fun stopVpn() {
        workerJob?.cancel()
        workerJob = null
        try { vpnInterface?.close() } catch (_: Exception) {}
        vpnInterface = null
        VpnStateHolder.updateActiveMode(VpnMode.OFF)
    }

    override fun onRevoke() {
        stopVpn()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpn()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "netboost_vpn"
        private const val NOTIF_ID = 1003
        const val ACTION_START_FIREWALL = "com.netboost.app.START_FIREWALL"
        const val ACTION_START_GAMING = "com.netboost.app.START_GAMING"
        const val ACTION_START_DNS = "com.netboost.app.START_DNS"
        const val ACTION_STOP = "com.netboost.app.STOP_VPN"

        fun sendAction(context: Context, action: String) {
            val intent = Intent(context, NetBoostVpnService::class.java).setAction(action)
            try {
                if (action == ACTION_STOP) context.startService(intent)
                else ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
                try { context.startService(intent) } catch (_: Exception) {}
            }
        }
    }
}

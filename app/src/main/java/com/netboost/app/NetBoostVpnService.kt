package com.netboost.app

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

enum class VpnMode {
    OFF, FIREWALL, FAST_DNS
}

object VpnStateHolder {
    private const val PREFS = "netboost_vpn_prefs"
    private const val KEY_BLOCKED = "blocked_pkgs"
    private const val KEY_DNS_IP = "dns_ip"
    private const val KEY_DNS_NAME = "dns_name"

    private val _activeMode = MutableStateFlow(VpnMode.OFF)
    val activeMode: StateFlow<VpnMode> = _activeMode.asStateFlow()

    private val _blockedPackages = MutableStateFlow<Set<String>>(emptySet())
    val blockedPackages: StateFlow<Set<String>> = _blockedPackages.asStateFlow()

    private val _selectedDnsIp = MutableStateFlow("1.1.1.1")
    val selectedDnsIp: StateFlow<String> = _selectedDnsIp.asStateFlow()

    private val _selectedDnsName = MutableStateFlow("Cloudflare DNS")
    val selectedDnsName: StateFlow<String> = _selectedDnsName.asStateFlow()

    fun load(context: Context) {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _blockedPackages.value = sp.getStringSet(KEY_BLOCKED, emptySet())?.toSet() ?: emptySet()
        _selectedDnsIp.value = sp.getString(KEY_DNS_IP, "1.1.1.1") ?: "1.1.1.1"
        _selectedDnsName.value = sp.getString(KEY_DNS_NAME, "Cloudflare DNS") ?: "Cloudflare DNS"
    }

    fun setBlocked(context: Context, pkgs: Set<String>) {
        _blockedPackages.value = pkgs
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putStringSet(KEY_BLOCKED, pkgs).apply()
    }

    fun togglePackage(context: Context, pkg: String) {
        val cur = _blockedPackages.value.toMutableSet()
        if (cur.contains(pkg)) cur.remove(pkg) else cur.add(pkg)
        setBlocked(context, cur)
    }

    fun setDns(context: Context, name: String, ip: String) {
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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        VpnStateHolder.load(applicationContext)
        when (intent?.action) {
            ACTION_START_FIREWALL -> startFirewall()
            ACTION_START_DNS -> startFastDns()
            ACTION_STOP -> {
                stopVpn()
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun startFirewall() {
        stopVpn()
        val blocked = VpnStateHolder.blockedPackages.value
        if (blocked.isEmpty()) {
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
            stopSelf()
            return
        }

        val pfd = builder.establish() ?: run {
            stopSelf()
            return
        }
        vpnInterface = pfd
        VpnStateHolder.updateActiveMode(VpnMode.FIREWALL)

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

    private fun startFastDns() {
        stopVpn()
        val upstreamIp = VpnStateHolder.selectedDnsIp.value
        val builder = Builder()
            .setSession("NetBoost Fast DNS ($upstreamIp)")
            .addAddress("10.10.0.2", 32)
            .addDnsServer("10.10.0.1")
            .addRoute("10.10.0.1", 32)

        try {
            builder.addDisallowedApplication(packageName)
        } catch (_: Exception) {
        }

        val pfd = builder.establish() ?: run {
            stopSelf()
            return
        }
        vpnInterface = pfd
        VpnStateHolder.updateActiveMode(VpnMode.FAST_DNS)

        workerJob = scope.launch {
            val input = FileInputStream(pfd.fileDescriptor)
            val output = FileOutputStream(pfd.fileDescriptor)
            val upstreamAddr = InetAddress.getByName(upstreamIp)
            val buf = ByteArray(4096)

            try {
                while (isActive) {
                    val len = input.read(buf)
                    if (len <= 0) continue
                    val packetCopy = buf.copyOf(len)
                    launch {
                        handleDnsPacket(packetCopy, upstreamAddr, output)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun handleDnsPacket(pkt: ByteArray, upstreamAddr: InetAddress, output: FileOutputStream) {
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

        val respLen = try {
            DatagramSocket().use { sock ->
                protect(sock)
                sock.soTimeout = 3000
                sock.send(DatagramPacket(dnsQuery, dnsQuery.size, upstreamAddr, 53))
                val recv = DatagramPacket(respBuf, respBuf.size)
                sock.receive(recv)
                recv.length
            }
        } catch (_: Exception) {
            return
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

        // Swap src and dst IP
        System.arraycopy(pkt, 16, reply, 12, 4)
        System.arraycopy(pkt, 12, reply, 16, 4)

        val ipChecksum = calculateIpChecksum(reply, 20)
        reply[10] = ((ipChecksum ushr 8) and 0xFF).toByte()
        reply[11] = (ipChecksum and 0xFF).toByte()

        // UDP header (swap ports, checksum 0 is valid for IPv4)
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

        synchronized(writeLock) {
            try {
                output.write(reply)
            } catch (_: Exception) {
            }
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
        while ((sum ushr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        return sum.inv() and 0xFFFF
    }

    private fun stopVpn() {
        workerJob?.cancel()
        workerJob = null
        try {
            vpnInterface?.close()
        } catch (_: Exception) {
        }
        vpnInterface = null
        VpnStateHolder.updateActiveMode(VpnMode.OFF)
    }

    override fun onRevoke() {
        stopVpn()
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpn()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START_FIREWALL = "com.netboost.app.START_FIREWALL"
        const val ACTION_START_DNS = "com.netboost.app.START_DNS"
        const val ACTION_STOP = "com.netboost.app.STOP_VPN"

        fun sendAction(context: Context, action: String) {
            val intent = Intent(context, NetBoostVpnService::class.java).setAction(action)
            context.startService(intent)
        }
    }
}

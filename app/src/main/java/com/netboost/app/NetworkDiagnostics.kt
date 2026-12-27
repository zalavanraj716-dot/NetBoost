package com.netboost.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import android.telephony.TelephonyManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

data class NetworkStatusInfo(
    val transportLabel: String = "ઓફલાઈન",
    val operatorName: String = "ઉપલબ્ધ નથી",
    val radioGen: String = "Unknown",
    val signalLevel: Int = 0, // 0..4
    val signalDbm: Int? = null,
    val ipv4: String = "-",
    val ipv6: String = "-",
    val linkDownMbps: Int = 0,
    val hasPhonePermission: Boolean = false
)

data class SpeedTestState(
    val isRunning: Boolean = false,
    val phase: String = "ટેસ્ટ કરવા માટે તૈયાર",
    val liveMbps: Double = 0.0,
    val peakMbps: Double = 0.0,
    val pingMs: Long = 0L,
    val jitterMs: Long = 0L,
    val progress: Float = 0f,
    val error: String? = null
)

object SpeedTestEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow(SpeedTestState())
    val state: StateFlow<SpeedTestState> = _state.asStateFlow()
    private var activeJob: Job? = null

    fun startTest() {
        if (_state.value.isRunning) return
        activeJob = scope.launch {
            _state.value = SpeedTestState(isRunning = true, phase = "પિંગ અને જિટર મપાઈ રહ્યું છે...", progress = 0.1f)
            try {
                val pings = mutableListOf<Long>()
                repeat(5) {
                    val p = measureTcpPing("1.1.1.1", 443)
                    if (p > 0) pings.add(p)
                    delay(80)
                }
                val avgPing = if (pings.isNotEmpty()) pings.average().toLong() else -1L
                val jitter = if (pings.size >= 2) {
                    (1 until pings.size).map { abs(pings[it] - pings[it - 1]) }.average().toLong()
                } else 0L

                _state.value = _state.value.copy(
                    pingMs = avgPing.coerceAtLeast(0L),
                    jitterMs = jitter,
                    phase = "4-થ્રેડ ડાઉનલોડ સ્પીડ ટેસ્ટ ચાલુ છે...",
                    progress = 0.25f
                )

                val totalTarget = 10_000_000L // 10 MB (4 x 2.5 MB)
                val downloaded = AtomicLong(0L)
                val startTime = System.currentTimeMillis()
                var peak = 0.0

                val ticker = launch {
                    while (isActive) {
                        delay(200)
                        val elapsedSec = ((System.currentTimeMillis() - startTime).coerceAtLeast(150L)) / 1000.0
                        val bytes = downloaded.get()
                        val mbps = (bytes * 8.0) / (elapsedSec * 1_000_000.0)
                        if (mbps > peak) peak = mbps
                        val prog = 0.25f + (bytes.toFloat() / totalTarget.toFloat()).coerceIn(0f, 1f) * 0.75f
                        _state.value = _state.value.copy(liveMbps = mbps, peakMbps = peak, progress = prog)
                    }
                }

                try {
                    (1..4).map {
                        async(Dispatchers.IO) {
                            val req = Request.Builder()
                                .url("https://speed.cloudflare.com/__down?bytes=2500000")
                                .header("Cache-Control", "no-cache")
                                .build()
                            client.newCall(req).execute().use { resp ->
                                val input = resp.body?.byteStream() ?: return@async
                                val buf = ByteArray(16 * 1024)
                                while (isActive) {
                                    val r = input.read(buf)
                                    if (r == -1) break
                                    downloaded.addAndGet(r.toLong())
                                }
                            }
                        }
                    }.awaitAll()
                } finally {
                    ticker.cancel()
                }

                val elapsedSec = ((System.currentTimeMillis() - startTime).coerceAtLeast(150L)) / 1000.0
                val finalMbps = (downloaded.get() * 8.0) / (elapsedSec * 1_000_000.0)
                if (finalMbps > peak) peak = finalMbps
                _state.value = _state.value.copy(
                    isRunning = false,
                    phase = "ટેસ્ટ પૂર્ણ થયું",
                    liveMbps = finalMbps,
                    peakMbps = peak,
                    progress = 1f,
                    error = null
                )
            } catch (ce: CancellationException) {
                _state.value = _state.value.copy(isRunning = false, phase = "ટેસ્ટ બંધ કર્યું", progress = 0f)
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    isRunning = false,
                    phase = "ટેસ્ટ ફેલ થયું",
                    error = e.message ?: "ઇન્ટરનેટ ચેક કરો"
                )
            }
        }
    }

    fun stopTest() {
        activeJob?.cancel()
    }
}

fun measureTcpPing(ip: String, port: Int): Long = try {
    val start = System.currentTimeMillis()
    Socket().use { it.connect(InetSocketAddress(ip, port), 2000) }
    System.currentTimeMillis() - start
} catch (_: Exception) { -1L }

fun readNetworkStatus(context: Context): NetworkStatusInfo {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val active = cm.activeNetwork
    val caps = if (active != null) cm.getNetworkCapabilities(active) else null

    val transport = when {
        caps == null -> "ઓફલાઈન"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi કનેક્ટેડ"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "મોબાઈલ ડેટા"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        else -> "કનેક્ટેડ"
    }
    val linkDownMbps = (caps?.linkDownstreamBandwidthKbps ?: 0) / 1000

    val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
    var operator = "અજ્ઞાત"
    var radioGen = if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) "Wi-Fi" else "મોબાઈલ"
    var level = 0
    var dbm: Int? = null

    try {
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        val op = tm.networkOperatorName
        if (!op.isNullOrBlank()) operator = op

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val ss = tm.signalStrength
            if (ss != null) {
                level = ss.level.coerceIn(0, 4)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val cellSs = ss.cellSignalStrengths.firstOrNull()
                    if (cellSs != null && cellSs.dbm in -140..-40) {
                        dbm = cellSs.dbm
                    }
                }
            }
        }

        if (hasPerm) {
            val type = try { tm.dataNetworkType } catch (_: SecurityException) { TelephonyManager.NETWORK_TYPE_UNKNOWN }
            radioGen = when (type) {
                TelephonyManager.NETWORK_TYPE_NR -> "5G NR"
                TelephonyManager.NETWORK_TYPE_LTE -> "4G LTE"
                TelephonyManager.NETWORK_TYPE_HSPAP,
                TelephonyManager.NETWORK_TYPE_HSPA,
                TelephonyManager.NETWORK_TYPE_UMTS -> "3G"
                TelephonyManager.NETWORK_TYPE_EDGE,
                TelephonyManager.NETWORK_TYPE_GPRS -> "2G"
                else -> if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) "Wi-Fi" else "4G / 5G"
            }
        }
    } catch (_: Exception) {
    }

    var ipv4 = "-"
    var ipv6 = "-"
    try {
        val ifaces = Collections.list(NetworkInterface.getNetworkInterfaces())
        for (intf in ifaces) {
            if (!intf.isUp || intf.isLoopback || intf.name.startsWith("tun")) continue
            for (addr in Collections.list(intf.inetAddresses)) {
                if (addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                val host = addr.hostAddress?.substringBefore("%") ?: continue
                if (addr is Inet4Address && ipv4 == "-") ipv4 = host
                if (addr is Inet6Address && ipv6 == "-") ipv6 = host
            }
        }
    } catch (_: Exception) {
    }

    return NetworkStatusInfo(
        transportLabel = transport,
        operatorName = operator,
        radioGen = radioGen,
        signalLevel = level,
        signalDbm = dbm,
        ipv4 = ipv4,
        ipv6 = ipv6,
        linkDownMbps = linkDownMbps,
        hasPhonePermission = hasPerm
    )
}

fun openRadioInfoSafe(context: Context) {
    val intents = listOf(
        Intent(Intent.ACTION_MAIN).setClassName("com.android.phone", "com.android.phone.settings.RadioInfo"),
        Intent(Intent.ACTION_MAIN).setClassName("com.android.settings", "com.android.settings.RadioInfo"),
        Intent(Intent.ACTION_MAIN).setClassName("com.samsung.android.app.telephonyui", "com.samsung.android.app.telephonyui.netsettings.ui.simcardmanager.SimCardMgrActivity"),
        Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS),
        Intent(Settings.ACTION_DATA_ROAMING_SETTINGS),
        Intent(Settings.ACTION_WIRELESS_SETTINGS)
    )
    for ((idx, i) in intents.withIndex()) {
        try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
            if (idx >= 2) {
                Toast.makeText(context, "આ ફોનમાં Hidden RadioInfo લોક છે, Network Settings ખોલ્યું છે", Toast.LENGTH_LONG).show()
            }
            return
        } catch (_: Exception) {
        }
    }
    Toast.makeText(context, "સેટિંગ્સ ખોલવામાં તકલીફ આવી", Toast.LENGTH_SHORT).show()
}

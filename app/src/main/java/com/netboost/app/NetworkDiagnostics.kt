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

data class NetworkModeOption(
    val id: String,
    val title: String,
    val subtitle: String,
    val radioInfoLabel: String,
    val rootModeCode: Int,
    val isPrimary: Boolean = false
)

data class BandOption(
    val id: String,
    val code: String,
    val freq: String,
    val speedTag: String,
    val is5G: Boolean,
    val isDefault: Boolean = false
)

val ALL_NETWORK_MODES = listOf(
    NetworkModeOption("nr_only", "NR only", "Only 5G Lock", "NR only", 23, isPrimary = true),
    NetworkModeOption("nr_lte", "NR/LTE", "5G + 4G Fast", "NR/LTE", 24, isPrimary = true),
    NetworkModeOption("lte_only", "LTE only", "Only 4G Lock", "LTE only", 11, isPrimary = true),
    NetworkModeOption("default_auto", "Default (Auto)", "NR/LTE/GSM/WCDMA", "NR/LTE/GSM/WCDMA", 26, isPrimary = true),
    NetworkModeOption("nr_lte_wcdma", "NR/LTE/WCDMA", "5G + 4G + 3G", "NR/LTE/WCDMA", 28),
    NetworkModeOption("nr_lte_td", "NR/LTE/TDSCDMA", "5G + 4G + TD", "NR/LTE/TDSCDMA", 29),
    NetworkModeOption("nr_lte_td_gsm", "NR/LTE/TDSCDMA/GSM", "5G/4G/TD/2G", "NR/LTE/TDSCDMA/GSM", 30),
    NetworkModeOption("nr_lte_td_wcdma", "NR/LTE/TDSCDMA/WCDMA", "5G/4G/TD/3G", "NR/LTE/TDSCDMA/WCDMA", 31),
    NetworkModeOption("nr_lte_all", "NR/LTE/TDSCDMA/GSM/WCDMA", "All Modes", "NR/LTE/TDSCDMA/GSM/WCDMA", 32),
    NetworkModeOption("lte_wcdma", "LTE/WCDMA", "4G + 3G", "LTE/WCDMA", 12),
    NetworkModeOption("lte_gsm_wcdma", "LTE/GSM/WCDMA", "4G Auto", "LTE/GSM/WCDMA", 9)
)

val HIGH_MBPS_BANDS = listOf(
    BandOption("band_default", "Default (Auto)", "All 5G + 4G Bands", "Auto CA", is5G = true, isDefault = true),
    BandOption("n78", "5G n78", "3500 MHz", "Ultra High Mbps", is5G = true),
    BandOption("n28", "5G n28", "700 MHz", "Strong Indoor 5G", is5G = true),
    BandOption("n77", "5G n77", "3700 MHz", "High Speed C-Band", is5G = true),
    BandOption("n41", "5G n41", "2500 MHz", "Fast Mid-Band", is5G = true),
    BandOption("n258", "5G n258", "26 GHz", "mmWave Max", is5G = true),
    BandOption("b40", "4G Band 40", "2300 MHz", "High Mbps 4G", is5G = false),
    BandOption("b3", "4G Band 3", "1800 MHz", "Fast Balanced", is5G = false),
    BandOption("b41", "4G Band 41", "2500 MHz", "High Speed TDD", is5G = false),
    BandOption("b1", "4G Band 1", "2100 MHz", "Fast FDD", is5G = false),
    BandOption("b5", "4G Band 5", "850 MHz", "Indoor Range", is5G = false),
    BandOption("b8", "4G Band 8", "900 MHz", "Wide Coverage", is5G = false)
)

data class NetworkStatusInfo(
    val transportLabel: String = "Offline",
    val operatorName: String = "Unknown",
    val radioGen: String = "Unknown",
    val signalLevel: Int = 0,
    val signalDbm: Int? = null,
    val ipv4: String = "-",
    val ipv6: String = "-",
    val linkDownMbps: Int = 0,
    val hasPhonePermission: Boolean = false
)

data class SpeedTestState(
    val isRunning: Boolean = false,
    val phase: String = "Ready for test",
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
            _state.value = SpeedTestState(isRunning = true, phase = "Testing Ping & Jitter...", progress = 0.1f)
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
                    phase = "4-Thread Download Test...",
                    progress = 0.25f
                )

                val totalTarget = 10_000_000L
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
                    phase = "Test Completed",
                    liveMbps = finalMbps,
                    peakMbps = peak,
                    progress = 1f,
                    error = null
                )
            } catch (ce: CancellationException) {
                _state.value = _state.value.copy(isRunning = false, phase = "Stopped", progress = 0f)
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    isRunning = false,
                    phase = "Test Failed",
                    error = e.message ?: "Check internet"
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
        caps == null -> "Offline"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile Data"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        else -> "Connected"
    }
    val linkDownMbps = (caps?.linkDownstreamBandwidthKbps ?: 0) / 1000

    val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
    var operator = "Unknown"
    var radioGen = if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) "Wi-Fi" else "Mobile"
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

        if (dbm != null) {
            val dbmLevel = when {
                dbm >= -85 -> 4
                dbm >= -98 -> 3
                dbm >= -108 -> 2
                else -> 1
            }
            if (dbmLevel > level) level = dbmLevel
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

fun tryRootApplyMode(modeCode: Int): Boolean {
    return try {
        val proc = Runtime.getRuntime().exec(
            arrayOf(
                "su", "-c",
                "settings put global preferred_network_mode $modeCode && settings put global preferred_network_mode1 $modeCode"
            )
        )
        proc.waitFor() == 0
    } catch (_: Exception) {
        false
    }
}

fun applyNetworkModeQuick(context: Context, option: NetworkModeOption) {
    context.getSharedPreferences("netboost_5g", Context.MODE_PRIVATE)
        .edit().putString("selected_mode_id", option.id).apply()

    // Try silent root apply first if device is rooted
    if (tryRootApplyMode(option.rootModeCode)) {
        Toast.makeText(context, "${option.title} Root thi apply thai gayu!", Toast.LENGTH_SHORT).show()
        return
    }

    val autoEnabled = ModeAutoClicker.isServiceEnabled(context)
    if (autoEnabled) {
        ModeAutoClicker.arm(option.radioInfoLabel)
        Toast.makeText(context, "Auto-Select: ${option.radioInfoLabel}...", Toast.LENGTH_SHORT).show()
    } else {
        Toast.makeText(context, "Dropdown mathi '${option.radioInfoLabel}' select karo", Toast.LENGTH_LONG).show()
    }
    openRadioInfoSafe(context)
}

fun openBandSelectionMenu(context: Context, band: BandOption) {
    context.getSharedPreferences("netboost_5g", Context.MODE_PRIVATE)
        .edit().putString("selected_band_id", band.id).apply()

    val msg = if (band.isDefault) {
        "Band menu mathi 'Automatic / All Bands' select karo"
    } else {
        "Target Band: ${band.code} (${band.freq} - ${band.speedTag})"
    }

    val bandIntents = listOf(
        Intent(Intent.ACTION_MAIN).setClassName("com.samsung.android.app.telephonyui", "com.samsung.android.app.telephonyui.hiddennetworksetting.MainActivity"),
        Intent(Intent.ACTION_MAIN).setClassName("com.samsung.android.app.telephonyui", "com.samsung.android.app.telephonyui.netsettings.ui.BandSelectionActivity"),
        Intent(Intent.ACTION_MAIN).setClassName("com.mediatek.engineermode", "com.mediatek.engineermode.bandselect.BandSelect"),
        Intent(Intent.ACTION_MAIN).setClassName("com.mediatek.engineermode", "com.mediatek.engineermode.EngineerMode"),
        Intent(Intent.ACTION_MAIN).setClassName("com.android.settings", "com.android.settings.BandMode")
    )

    for (intent in bandIntents) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            return
        } catch (_: Exception) {
        }
    }

    Toast.makeText(context, "$msg (Band Menu lock che -> RadioInfo khulyu)", Toast.LENGTH_LONG).show()
    openRadioInfoSafe(context)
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
                Toast.makeText(context, "Hidden RadioInfo lock che, Network Settings khulyu", Toast.LENGTH_LONG).show()
            }
            return
        } catch (_: Exception) {
        }
    }
    Toast.makeText(context, "Settings kholvama taklif aavi", Toast.LENGTH_SHORT).show()
}

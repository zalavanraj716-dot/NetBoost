package com.netboost.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import kotlinx.coroutines.*

object AutoLaunchBoost {
    private const val PREFS = "netboost_auto_prefs"
    private const val KEY_AUTO_DNS = "auto_connect_on_launch"
    private const val KEY_SMART_NETWORK = "smart_strong_network"
    private const val KEY_LAST_STATUS = "last_auto_status"

    const val ACTION_AUTO_BOOST = "com.netboost.app.ACTION_AUTO_BOOST"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var running = false

    fun isAutoDnsEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_DNS, true)

    fun setAutoDnsEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTO_DNS, enabled).apply()
    }

    fun isSmartNetworkEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_SMART_NETWORK, true)

    fun setSmartNetworkEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_SMART_NETWORK, enabled).apply()
    }

    fun lastStatus(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST_STATUS, "તૈયાર") ?: "તૈયાર"

    private fun saveStatus(context: Context, text: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LAST_STATUS, text).apply()
    }

    fun runOnLaunch(
        activity: Activity,
        vpnLauncher: ActivityResultLauncher<Intent>,
        force: Boolean = false,
        onNeedPermission: () -> Unit
    ) {
        val appCtx = activity.applicationContext
        if (!force && !isAutoDnsEnabled(appCtx)) return
        if (running) return
        running = true

        scope.launch {
            try {
                val info = readNetworkStatus(appCtx)
                val candidates = listOf(
                    Triple("Cloudflare DNS", "1.1.1.1", "one.one.one.one"),
                    Triple("Google DNS", "8.8.8.8", "dns.google"),
                    Triple("AdGuard DNS", "94.140.14.14", "dns.adguard-dns.com"),
                    Triple("Quad9 DNS", "9.9.9.9", "dns.quad9.net"),
                    Triple("NextDNS", "45.90.28.0", "dns.nextdns.io"),
                    Triple("OpenDNS", "208.67.222.222", "doh.opendns.com")
                )

                val best = candidates.map { (name, ip, _) ->
                    async { Triple(name, ip, measureTcpPing(ip, 53)) }
                }.awaitAll()
                    .filter { it.third > 0 }
                    .minByOrNull { it.third }

                val chosenName = best?.first ?: "Cloudflare DNS"
                val chosenIp = best?.second ?: "1.1.1.1"
                val pingText = best?.third?.let { "${it}ms" } ?: "fallback"

                VpnStateHolder.ensureLoaded(appCtx)
                VpnStateHolder.setDns(appCtx, chosenName, chosenIp)

                val smartNote = if (isSmartNetworkEnabled(appCtx)) {
                    val dbm = info.signalDbm
                    when {
                        info.radioGen == "5G NR" && (dbm == null || dbm >= -105) -> "5G Strong"
                        info.radioGen == "5G NR" -> "5G Weak (NR/LTE)"
                        info.transportLabel == "Wi-Fi" -> "Wi-Fi Strong"
                        else -> "Auto Mode"
                    }
                } else "Manual"

                val statusMsg = "$chosenName ($pingText) • $smartNote"
                saveStatus(appCtx, statusMsg)

                withContext(Dispatchers.Main) {
                    val prep = VpnService.prepare(appCtx)
                    if (prep != null) {
                        onNeedPermission()
                        vpnLauncher.launch(prep)
                    } else {
                        if (VpnStateHolder.activeMode.value != VpnMode.FIREWALL_GAMING) {
                            NetBoostVpnService.sendAction(appCtx, NetBoostVpnService.ACTION_START_DNS)
                            Toast.makeText(appCtx, "Auto Fast DNS: $statusMsg", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } finally {
                running = false
            }
        }
    }
}

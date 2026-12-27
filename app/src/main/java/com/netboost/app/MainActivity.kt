package com.netboost.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.net.TrafficStats
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Calendar

data class DnsServer(val name: String, val ip: String, val privateHost: String, val pingMs: Long? = null)
data class InstalledApp(
    val name: String,
    val packageName: String,
    val isSystem: Boolean,
    val isGame: Boolean,
    val icon: ImageBitmap?
)

data class GlassPalette(
    val isDark: Boolean,
    val bgTop: Color,
    val bgMid: Color,
    val bgBot: Color,
    val cardBg: Color,
    val cardBorder: Color,
    val navBg: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val accent: Color,
    val accentGlow: Color,
    val success: Color,
    val warning: Color,
    val danger: Color
)

private val DarkGlassPalette = GlassPalette(
    isDark = true,
    bgTop = Color(0xFF060A13),
    bgMid = Color(0xFF0E172A),
    bgBot = Color(0xFF050811),
    cardBg = Color(0x1EFFFFFF),
    cardBorder = Color(0x33FFFFFF),
    navBg = Color(0xF0090F1E),
    textPrimary = Color(0xFFF8FAFC),
    textSecondary = Color(0xFF94A3B8),
    accent = Color(0xFF38BDF8),
    accentGlow = Color(0x3338BDF8),
    success = Color(0xFF4ADE80),
    warning = Color(0xFFFACC15),
    danger = Color(0xFFF87171)
)

private val LightGlassPalette = GlassPalette(
    isDark = false,
    bgTop = Color(0xFFE0F2FE),
    bgMid = Color(0xFFF1F5F9),
    bgBot = Color(0xFFE2E8F0),
    cardBg = Color(0xCCFFFFFF),
    cardBorder = Color(0xFFFFFFFF),
    navBg = Color(0xF0FFFFFF),
    textPrimary = Color(0xFF0F172A),
    textSecondary = Color(0xFF475569),
    accent = Color(0xFF0284C7),
    accentGlow = Color(0x280284C7),
    success = Color(0xFF16A34A),
    warning = Color(0xFFD97706),
    danger = Color(0xFFDC2626)
)

val LocalGlass = staticCompositionLocalOf { DarkGlassPalette }

object SharedLinkBus {
    val incomingUrl = MutableStateFlow<String?>(null)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        VpnStateHolder.ensureLoaded(applicationContext)
        handleIncomingIntent(intent)
        setContent { NetBoostProApp() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val shared = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
            val match = Regex("https?://\\S+").find(shared)?.value
            if (!match.isNullOrBlank()) {
                SharedLinkBus.incomingUrl.value = match
            }
        }
    }
}

@Composable
fun NetBoostProApp() {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val sp = remember { context.getSharedPreferences("netboost_ui", Context.MODE_PRIVATE) }
    var isDark by remember { mutableStateOf(sp.getBoolean("dark_mode", true)) }
    val palette = if (isDark) DarkGlassPalette else LightGlassPalette

    var selectedTab by remember { mutableIntStateOf(0) }
    val sharedUrl by SharedLinkBus.incomingUrl.collectAsState()

    LaunchedEffect(sharedUrl) {
        if (!sharedUrl.isNullOrBlank()) {
            selectedTab = 2 // Jump to IDM tab automatically
        }
    }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val tabs = listOf(
        Triple("Home", Icons.Rounded.Speed, 0),
        Triple("Ping", Icons.Rounded.Dns, 1),
        Triple("IDM", Icons.Rounded.Download, 2),
        Triple("Firewall", Icons.Rounded.Shield, 3),
        Triple("5G", Icons.Rounded.SignalCellularAlt, 4)
    )

    CompositionLocalProvider(LocalGlass provides palette) {
        MaterialTheme(
            colorScheme = if (isDark) {
                darkColorScheme(primary = palette.accent, background = palette.bgTop, surface = Color(0xFF111827))
            } else {
                lightColorScheme(primary = palette.accent, background = palette.bgTop, surface = Color.White)
            }
        ) {
            val bgBrush = Brush.verticalGradient(listOf(palette.bgTop, palette.bgMid, palette.bgBot))
            Scaffold(
                containerColor = Color.Transparent,
                topBar = {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(palette.accentGlow),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.Bolt, null, tint = palette.accent, modifier = Modifier.size(22.dp))
                            }
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text("NetBoost Pro", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = palette.textPrimary)
                                Text("v2.0 • Network & Speed Suite", fontSize = 10.sp, color = palette.textSecondary)
                            }
                        }
                        IconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                isDark = !isDark
                                sp.edit().putBoolean("dark_mode", isDark).apply()
                            },
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(palette.cardBg)
                        ) {
                            Icon(
                                if (isDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                                contentDescription = "Theme",
                                tint = palette.accent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                },
                bottomBar = {
                    NavigationBar(containerColor = palette.navBg, tonalElevation = 0.dp) {
                        tabs.forEach { (label, icon, index) ->
                            NavigationBarItem(
                                selected = selectedTab == index,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    selectedTab = index
                                },
                                icon = { Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp)) },
                                label = { Text(label, fontSize = 10.sp, fontWeight = if (selectedTab == index) FontWeight.Bold else FontWeight.Normal) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = palette.accent,
                                    selectedTextColor = palette.accent,
                                    indicatorColor = palette.accentGlow,
                                    unselectedIconColor = palette.textSecondary,
                                    unselectedTextColor = palette.textSecondary
                                )
                            )
                        }
                    }
                }
            ) { innerPadding ->
                Box(Modifier.fillMaxSize().background(bgBrush).padding(innerPadding)) {
                    when (selectedTab) {
                        0 -> DashboardScreen(onOpenTab = { selectedTab = it })
                        1 -> PingAndDnsScreen()
                        2 -> IdmDownloaderScreen()
                        3 -> FirewallScreen()
                        4 -> FiveGToolsScreen()
                    }
                }
            }
        }
    }
}

@Composable
fun GlassCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val g = LocalGlass.current
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = g.cardBg),
        border = BorderStroke(1.dp, g.cardBorder),
        elevation = CardDefaults.cardElevation(defaultElevation = if (g.isDark) 0.dp else 2.dp)
    ) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

@Composable
fun DashboardScreen(onOpenTab: (Int) -> Unit) {
    val context = LocalContext.current
    val g = LocalGlass.current
    val speedTest by SpeedTestEngine.state.collectAsState()
    val isNotifOn by SpeedMonitorState.isNotificationActive.collectAsState()
    val isOverlayOn by SpeedMonitorState.isOverlayActive.collectAsState()
    val vpnMode by VpnStateHolder.activeMode.collectAsState()

    var liveDown by remember { mutableLongStateOf(0L) }
    var liveUp by remember { mutableLongStateOf(0L) }
    var speedHistory by remember { mutableStateOf(List(24) { 0L }) }
    var netInfo by remember { mutableStateOf(readNetworkStatus(context)) }

    LaunchedEffect(Unit) {
        var lastRx = TrafficStats.getTotalRxBytes().coerceAtLeast(0L)
        var lastTx = TrafficStats.getTotalTxBytes().coerceAtLeast(0L)
        var ticks = 0
        while (true) {
            delay(1000)
            val nowRx = TrafficStats.getTotalRxBytes().coerceAtLeast(0L)
            val nowTx = TrafficStats.getTotalTxBytes().coerceAtLeast(0L)
            liveDown = (nowRx - lastRx).coerceAtLeast(0L)
            liveUp = (nowTx - lastTx).coerceAtLeast(0L)
            lastRx = nowRx
            lastTx = nowTx
            speedHistory = speedHistory.drop(1) + liveDown
            ticks++
            if (ticks % 4 == 0) netInfo = readNetworkStatus(context)
        }
    }

    val gaugeValue = if (speedTest.isRunning || speedTest.liveMbps > 0.0) {
        speedTest.liveMbps.toFloat()
    } else {
        ((liveDown * 8.0) / 1_000_000.0).toFloat()
    }
    val animatedSweep by animateFloatAsState(
        targetValue = (gaugeValue / 150f).coerceIn(0f, 1f) * 240f,
        animationSpec = tween(450),
        label = "gauge"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Premium Speedometer Card
        GlassCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (netInfo.radioGen == "Wi-Fi") Icons.Rounded.Wifi else Icons.Rounded.SignalCellularAlt,
                        null, tint = g.accent, modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("${netInfo.operatorName} • ${netInfo.radioGen}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = g.textPrimary)
                }
                val vpnBadge = when (vpnMode) {
                    VpnMode.OFF -> "VPN OFF"
                    VpnMode.FIREWALL_BLOCKLIST -> "Firewall ON"
                    VpnMode.FIREWALL_GAMING -> "Gaming ON"
                    VpnMode.FAST_DNS -> "Fast DNS ON"
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (vpnMode == VpnMode.OFF) g.cardBorder else g.success.copy(alpha = 0.2f))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(vpnBadge, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (vpnMode == VpnMode.OFF) g.textSecondary else g.success)
                }
            }

            Spacer(Modifier.height(10.dp))

            Box(Modifier.fillMaxWidth().height(175.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(170.dp)) {
                    val stroke = Stroke(width = 16.dp.toPx(), cap = StrokeCap.Round)
                    val topLeft = Offset(14.dp.toPx(), 14.dp.toPx())
                    val arcSize = Size(size.width - 28.dp.toPx(), size.height - 28.dp.toPx())
                    drawArc(
                        color = g.cardBorder,
                        startAngle = 150f,
                        sweepAngle = 240f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = stroke
                    )
                    drawArc(
                        brush = Brush.sweepGradient(listOf(g.accent, g.success, g.accent)),
                        startAngle = 150f,
                        sweepAngle = animatedSweep,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = stroke
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        String.format("%.1f", gaugeValue),
                        fontSize = 34.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = g.textPrimary
                    )
                    Text("Mbps", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = g.accent)
                    Spacer(Modifier.height(4.dp))
                    Text(speedTest.phase, fontSize = 10.sp, color = g.textSecondary)
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                MetricMini("લાઈવ ↓", "${formatBytes(liveDown)}/s", g.accent)
                MetricMini("લાઈવ ↑", "${formatBytes(liveUp)}/s", g.success)
                MetricMini("Ping", if (speedTest.pingMs > 0) "${speedTest.pingMs} ms" else "--", g.warning)
                MetricMini("Jitter", if (speedTest.jitterMs > 0) "${speedTest.jitterMs} ms" else "--", g.textPrimary)
            }

            Spacer(Modifier.height(14.dp))
            Button(
                onClick = {
                    if (speedTest.isRunning) SpeedTestEngine.stopTest() else SpeedTestEngine.startTest()
                },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = if (speedTest.isRunning) g.danger else g.accent)
            ) {
                Icon(if (speedTest.isRunning) Icons.Rounded.Close else Icons.Rounded.Speed, null, tint = Color(0xFF070B14))
                Spacer(Modifier.width(8.dp))
                Text(
                    if (speedTest.isRunning) "સ્પીડ ટેસ્ટ બંધ કરો" else "અસલી 5G/4G સ્પીડ ટેસ્ટ કરો",
                    color = Color(0xFF070B14),
                    fontWeight = FontWeight.Bold
                )
            }
            if (!speedTest.error.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text("એરર: ${speedTest.error}", fontSize = 11.sp, color = g.danger)
            }
        }

        // Live Sparkline Graph
        GlassCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("લાઈવ ટ્રાફિક ગ્રાફ", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = g.textPrimary)
                Text("Peak: ${String.format("%.1f", speedTest.peakMbps)} Mbps", fontSize = 11.sp, color = g.accent)
            }
            Spacer(Modifier.height(10.dp))
            Canvas(Modifier.fillMaxWidth().height(64.dp)) {
                val maxVal = (speedHistory.maxOrNull() ?: 1L).coerceAtLeast(1024L).toFloat()
                val stepX = size.width / (speedHistory.size - 1).coerceAtLeast(1)
                val path = Path()
                speedHistory.forEachIndexed { i, v ->
                    val x = i * stepX
                    val y = size.height - ((v.toFloat() / maxVal) * (size.height - 8f)) - 4f
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, color = g.accent, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
            }
        }

        // Floating Speed Pill & Notification Monitor
        GlassCard {
            Text("સ્પીડ મોનિટર ટૂલ્સ", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = g.textPrimary)
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Floating Speed Pill", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = g.textPrimary)
                    Text("ગેમ કે બ્રાઉઝર પર ડ્રેગ કરી શકાય તેવું લાઈવ સ્પીડ મીટર", fontSize = 11.sp, color = g.textSecondary)
                }
                Switch(
                    checked = isOverlayOn,
                    onCheckedChange = { want ->
                        if (want && !Settings.canDrawOverlays(context)) {
                            Toast.makeText(context, "પહેલા 'Appear on top' પરવાનગી ચાલુ કરો", Toast.LENGTH_LONG).show()
                            val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                            try { context.startActivity(i) } catch (_: Exception) {}
                        } else {
                            SpeedMonitorService.toggleOverlay(context, want)
                        }
                    }
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Status Bar Speed Meter", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = g.textPrimary)
                    Text("નોટિફિકેશન બારમાં લાઈવ સ્પીડ અને સેશન ડેટા બતાવે", fontSize = 11.sp, color = g.textSecondary)
                }
                Switch(
                    checked = isNotifOn,
                    onCheckedChange = { SpeedMonitorService.toggleNotification(context, it) }
                )
            }
        }

        // Quick Shortcuts Row
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassCard(modifier = Modifier.weight(1f).clickable { onOpenTab(2) }) {
                Icon(Icons.Rounded.Download, null, tint = g.accent)
                Spacer(Modifier.height(6.dp))
                Text("IDM Pro", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = g.textPrimary)
                Text("16x ડાઉનલોડર", fontSize = 11.sp, color = g.textSecondary)
            }
            GlassCard(modifier = Modifier.weight(1f).clickable { onOpenTab(3) }) {
                Icon(Icons.Rounded.SportsEsports, null, tint = g.success)
                Spacer(Modifier.height(6.dp))
                Text("Gaming Boost", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = g.textPrimary)
                Text("બેકગ્રાઉન્ડ બ્લોક", fontSize = 11.sp, color = g.textSecondary)
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
fun MetricMini(label: String, value: String, color: Color) {
    val g = LocalGlass.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontSize = 10.sp, color = g.textSecondary)
        Text(value, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = color)
    }
}

@Composable
fun PingAndDnsScreen() {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val g = LocalGlass.current
    val scope = rememberCoroutineScope()
    val activeMode by VpnStateHolder.activeMode.collectAsState()
    val selectedDnsIp by VpnStateHolder.selectedDnsIp.collectAsState()

    var pendingDnsStart by remember { mutableStateOf(false) }
    val vpnLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK && pendingDnsStart) {
            NetBoostVpnService.sendAction(context, NetBoostVpnService.ACTION_START_DNS)
        }
        pendingDnsStart = false
    }

    fun startDnsVpn(name: String, ip: String) {
        VpnStateHolder.setDns(context, name, ip)
        val prep = VpnService.prepare(context)
        if (prep != null) {
            pendingDnsStart = true
            vpnLauncher.launch(prep)
        } else {
            NetBoostVpnService.sendAction(context, NetBoostVpnService.ACTION_START_DNS)
        }
    }

    var isTesting by remember { mutableStateOf(false) }
    var servers by remember {
        mutableStateOf(
            listOf(
                DnsServer("Cloudflare DNS (ગેમિંગ)", "1.1.1.1", "one.one.one.one"),
                DnsServer("AdGuard DNS (એડ બ્લોક)", "94.140.14.14", "dns.adguard-dns.com"),
                DnsServer("Google DNS (સ્ટેબલ)", "8.8.8.8", "dns.google"),
                DnsServer("Quad9 DNS (સિક્યોર)", "9.9.9.9", "dns.quad9.net"),
                DnsServer("NextDNS", "45.90.28.0", "dns.nextdns.io"),
                DnsServer("OpenDNS", "208.67.222.222", "doh.opendns.com")
            )
        )
    }
    val best = servers.filter { (it.pingMs ?: -1L) > 0 }.minByOrNull { it.pingMs!! }

    fun runTest() {
        if (isTesting) return
        isTesting = true
        scope.launch {
            servers = withContext(Dispatchers.IO) {
                servers.map { srv -> async { srv.copy(pingMs = measureTcpPing(srv.ip, 53)) } }.awaitAll()
            }
            isTesting = false
        }
    }

    LaunchedEffect(Unit) { runTest() }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 6.dp)) {
        val isDnsOn = activeMode == VpnMode.FAST_DNS
        GlassCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (isDnsOn) "Fast DNS ચાલુ છે ($selectedDnsIp)" else "લાઈવ DNS પિંગ અને ટનલ",
                        fontSize = 15.sp, fontWeight = FontWeight.Bold,
                        color = if (isDnsOn) g.success else g.textPrimary
                    )
                    Text(
                        if (best != null) "સૌથી ફાસ્ટ: ${best.name} (${best.pingMs} ms)" else "પિંગ મપાઈ રહ્યું છે...",
                        fontSize = 12.sp, color = g.textSecondary
                    )
                }
                if (isDnsOn) {
                    Button(
                        onClick = { NetBoostVpnService.sendAction(context, NetBoostVpnService.ACTION_STOP) },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = g.danger)
                    ) {
                        Text("બંધ", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                } else if (best != null) {
                    Button(
                        onClick = { startDnsVpn(best.name, best.ip) },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = g.accent)
                    ) {
                        Text("Best લગાવો", color = Color(0xFF070B14), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(servers) { srv ->
                val activeThis = isDnsOn && selectedDnsIp == srv.ip
                val pingText = when (srv.pingMs) {
                    null -> "..."
                    -1L -> "Timeout"
                    else -> "${srv.pingMs} ms"
                }
                val pingColor = when {
                    srv.pingMs == null -> g.textSecondary
                    srv.pingMs < 0 -> g.danger
                    srv.pingMs < 60 -> g.success
                    srv.pingMs < 120 -> g.warning
                    else -> g.danger
                }
                Card(
                    modifier = Modifier.fillMaxWidth().clickable { startDnsVpn(srv.name, srv.ip) },
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = if (activeThis) g.accentGlow else g.cardBg),
                    border = BorderStroke(1.dp, if (activeThis) g.accent else g.cardBorder)
                ) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(srv.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = g.textPrimary)
                            Text("${srv.ip} • ${srv.privateHost}", fontSize = 11.sp, color = g.textSecondary)
                        }
                        Text(pingText, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = pingColor)
                        IconButton(onClick = {
                            clipboard.setText(AnnotatedString(srv.privateHost))
                            Toast.makeText(context, "${srv.privateHost} કોપી થઈ ગયું!", Toast.LENGTH_SHORT).show()
                        }) {
                            Icon(Icons.Rounded.ContentCopy, "Copy", tint = g.accent, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
            item {
                OutlinedButton(
                    onClick = {
                        try { context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
                        catch (_: Exception) { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, g.accent)
                ) {
                    Text("Phone Private DNS સેટિંગ્સ ખોલો (Firewall સાથે વાપરવા)", fontSize = 12.sp, color = g.accent)
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Button(
            onClick = { runTest() },
            enabled = !isTesting,
            modifier = Modifier.fillMaxWidth().height(46.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = g.accent)
        ) {
            Icon(Icons.Rounded.Refresh, null, tint = Color(0xFF070B14))
            Spacer(Modifier.width(8.dp))
            Text(if (isTesting) "ટેસ્ટ ચાલુ છે..." else "ફરીથી પિંગ ટેસ્ટ કરો", color = Color(0xFF070B14), fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun IdmDownloaderScreen() {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val g = LocalGlass.current
    var urlInput by remember { mutableStateOf("") }
    var selectedThreads by remember { mutableIntStateOf(8) }
    var showScheduleDialog by remember { mutableStateOf(false) }
    val downloads by DownloadManagerEngine.downloads.collectAsState()
    val incoming by SharedLinkBus.incomingUrl.collectAsState()

    LaunchedEffect(incoming) {
        if (!incoming.isNullOrBlank()) {
            urlInput = incoming!!
            SharedLinkBus.incomingUrl.value = null
            Toast.makeText(context, "શેર કરેલી લિંક ઉમેરાઈ ગઈ!", Toast.LENGTH_SHORT).show()
        }
    }

    if (showScheduleDialog) {
        AlertDialog(
            onDismissRequest = { showScheduleDialog = false },
            title = { Text("ઓટો-ડાઉનલોડ ટાઈમર", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("વધેલો ડેટા વાપરવા માટે ડાઉનલોડ ક્યારે શરૂ કરવું?", fontSize = 13.sp)
                    listOf(
                        Pair("15 મિનિટ પછી", 15L * 60_000L),
                        Pair("1 કલાક પછી", 60L * 60_000L),
                        Pair("રાત્રે 11:15 PM વાગ્યે", millisUntilTime(23, 15))
                    ).forEach { (label, delayMs) ->
                        OutlinedButton(
                            onClick = {
                                val trimmed = urlInput.trim()
                                if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                                    DownloadManagerEngine.startDownload(context, trimmed, selectedThreads, delayMs)
                                    urlInput = ""
                                    showScheduleDialog = false
                                    Toast.makeText(context, "$label માટે શેડ્યૂલ થયું!", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(context, "પહેલા સાચી લિંક પેસ્ટ કરો", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(label)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showScheduleDialog = false }) { Text("રદ કરો") }
            }
        )
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 6.dp)) {
        GlassCard {
            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                placeholder = { Text("https://... લિંક પેસ્ટ કરો અથવા Share કરો", fontSize = 12.sp, color = g.textSecondary) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                trailingIcon = {
                    if (urlInput.isNotEmpty()) {
                        IconButton(onClick = { urlInput = "" }) { Icon(Icons.Rounded.Close, "Clear", tint = g.textSecondary) }
                    } else {
                        IconButton(onClick = {
                            val clip = clipboard.getText()?.text
                            if (!clip.isNullOrBlank()) urlInput = clip.trim()
                        }) { Icon(Icons.Rounded.ContentPaste, "Paste", tint = g.accent) }
                    }
                }
            )

            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(4, 8, 16).forEach { count ->
                    val isSelected = selectedThreads == count
                    OutlinedButton(
                        onClick = { selectedThreads = count },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, if (isSelected) g.accent else g.cardBorder),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = if (isSelected) g.accentGlow else Color.Transparent,
                            contentColor = if (isSelected) g.accent else g.textSecondary
                        )
                    ) { Text("${count}x", fontWeight = FontWeight.Bold) }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val trimmed = urlInput.trim()
                        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                            DownloadManagerEngine.startDownload(context, trimmed, selectedThreads)
                            urlInput = ""
                        } else {
                            Toast.makeText(context, "સાચી http/https લિંક નાખો", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = g.accent)
                ) {
                    Icon(Icons.Rounded.Download, null, tint = Color(0xFF070B14))
                    Spacer(Modifier.width(6.dp))
                    Text("ડાઉનલોડ", color = Color(0xFF070B14), fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = { showScheduleDialog = true },
                    modifier = Modifier.height(46.dp),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, g.accent)
                ) {
                    Icon(Icons.Rounded.Schedule, null, tint = g.accent)
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = { urlInput = "https://speed.cloudflare.com/__down?bytes=10485760" },
                    modifier = Modifier.weight(1f)
                ) { Text("+ 10MB ટેસ્ટ લિંક", fontSize = 11.sp, color = g.accent) }
                TextButton(
                    onClick = { urlInput = "https://speed.cloudflare.com/__down?bytes=52428800" },
                    modifier = Modifier.weight(1f)
                ) { Text("+ 50MB ટેસ્ટ લિંક", fontSize = 11.sp, color = g.accent) }
            }
        }

        Spacer(Modifier.height(10.dp))

        if (downloads.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("હજી કોઈ ડાઉનલોડ નથી • Downloads/NetBoost", color = g.textSecondary, fontSize = 13.sp)
            }
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(downloads, key = { it.id }) { item ->
                    DownloadItemCard(
                        item = item,
                        onPause = { DownloadManagerEngine.pauseDownload(item.id) },
                        onResume = {
                            if (item.status == DownloadStatus.SCHEDULED) DownloadManagerEngine.startNow(context, item.id)
                            else DownloadManagerEngine.resumeDownload(context, item.id)
                        },
                        onDelete = { DownloadManagerEngine.removeDownload(item.id) },
                        onOpen = {
                            val uriStr = item.savedUriString
                            if (!uriStr.isNullOrBlank()) {
                                try {
                                    val open = Intent(Intent.ACTION_VIEW).apply {
                                        setDataAndType(Uri.parse(uriStr), "*/*")
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(open, "ફાઈલ ખોલો"))
                                } catch (_: Exception) {
                                    Toast.makeText(context, "ફાઈલ મેનેજરમાં જુઓ: ${item.savedPath}", Toast.LENGTH_LONG).show()
                                }
                            } else {
                                Toast.makeText(context, "સેવ લોકેશન: ${item.savedPath}", Toast.LENGTH_LONG).show()
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun DownloadItemCard(
    item: DownloadItem,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
    onOpen: () -> Unit
) {
    val g = LocalGlass.current
    val progress = if (item.totalBytes > 0) (item.downloadedBytes.toFloat() / item.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
    val percent = (progress * 100).toInt()
    val statusColor = when (item.status) {
        DownloadStatus.DOWNLOADING -> g.accent
        DownloadStatus.COMPLETED -> g.success
        DownloadStatus.PAUSED, DownloadStatus.SCHEDULED -> g.warning
        DownloadStatus.ERROR -> g.danger
        DownloadStatus.CONNECTING -> g.textSecondary
    }

    GlassCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(item.fileName, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = g.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val badge = if (item.status == DownloadStatus.SCHEDULED) {
                    val remMin = ((item.scheduledAtMillis - System.currentTimeMillis()).coerceAtLeast(0L) / 60000L) + 1
                    "SCHEDULED • ${remMin}m બાકી"
                } else "${item.status.name} • ${item.threads}x"
                Text(badge, fontSize = 11.sp, color = statusColor, fontWeight = FontWeight.Medium)
            }
            Row {
                if (item.status == DownloadStatus.COMPLETED) {
                    IconButton(onClick = onOpen) { Icon(Icons.Rounded.OpenInNew, "Open", tint = g.success) }
                } else if (item.status == DownloadStatus.DOWNLOADING) {
                    IconButton(onClick = onPause) { Icon(Icons.Rounded.Pause, "Pause", tint = g.warning) }
                } else {
                    IconButton(onClick = onResume) { Icon(Icons.Rounded.PlayArrow, "Start", tint = g.success) }
                }
                IconButton(onClick = onDelete) { Icon(Icons.Rounded.Delete, "Delete", tint = g.danger) }
            }
        }

        Spacer(Modifier.height(6.dp))
        if (item.status == DownloadStatus.CONNECTING || (item.status == DownloadStatus.DOWNLOADING && item.totalBytes <= 0)) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(6.dp), color = g.accent, trackColor = g.cardBorder)
        } else {
            LinearProgressIndicator(
                progress = { if (item.status == DownloadStatus.COMPLETED) 1f else progress },
                modifier = Modifier.fillMaxWidth().height(6.dp),
                color = statusColor,
                trackColor = g.cardBorder
            )
        }

        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val sizeText = if (item.totalBytes > 0) "${formatBytes(item.downloadedBytes)} / ${formatBytes(item.totalBytes)} ($percent%)" else formatBytes(item.downloadedBytes)
            Text(sizeText, fontSize = 11.sp, color = g.textSecondary)
            if (item.status == DownloadStatus.DOWNLOADING) {
                Text("${formatBytes(item.speedBytesPerSec)}/s", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = g.accent)
            }
        }

        if (!item.savedPath.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text("સેવ: ${item.savedPath}", fontSize = 11.sp, color = g.success)
        }
        if (!item.errorMessage.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text("એરર: ${item.errorMessage}", fontSize = 11.sp, color = g.danger)
        }
    }
}

@Composable
fun FirewallScreen() {
    val context = LocalContext.current
    val g = LocalGlass.current
    val activeMode by VpnStateHolder.activeMode.collectAsState()
    val blockedPackages by VpnStateHolder.blockedPackages.collectAsState()
    val gamingWhitelist by VpnStateHolder.gamingWhitelist.collectAsState()

    var modeTab by remember { mutableIntStateOf(0) } // 0 = Blocklist, 1 = Gaming Whitelist
    var pendingAction by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var showSystemApps by remember { mutableStateOf(false) }
    var installedApps by remember { mutableStateOf<List<InstalledApp>>(emptyList()) }
    var isLoadingApps by remember { mutableStateOf(true) }

    val vpnLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            pendingAction?.let { NetBoostVpnService.sendAction(context, it) }
        } else {
            Toast.makeText(context, "VPN પરવાનગી જરૂરી છે", Toast.LENGTH_SHORT).show()
        }
        pendingAction = null
    }

    fun requestAction(action: String) {
        if (action == NetBoostVpnService.ACTION_START_FIREWALL && blockedPackages.isEmpty()) {
            Toast.makeText(context, "પહેલા બ્લોક કરવા માટે એપ્સ પસંદ કરો", Toast.LENGTH_SHORT).show()
            return
        }
        if (action == NetBoostVpnService.ACTION_START_GAMING && gamingWhitelist.isEmpty()) {
            Toast.makeText(context, "પહેલા તમારી ગેમ અથવા ચાલુ રાખવાની એપ પસંદ કરો", Toast.LENGTH_SHORT).show()
            return
        }
        val prep = VpnService.prepare(context)
        if (prep != null) {
            pendingAction = action
            vpnLauncher.launch(prep)
        } else {
            NetBoostVpnService.sendAction(context, action)
        }
    }

    LaunchedEffect(Unit) {
        installedApps = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            pm.getInstalledApplications(0)
                .filter { it.packageName != context.packageName }
                .map { info ->
                    val label = try { pm.getApplicationLabel(info).toString() } catch (_: Exception) { info.packageName }
                    val isSys = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    val isGame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        info.category == ApplicationInfo.CATEGORY_GAME
                    } else false
                    val bmp = try { drawableToImageBitmap(pm.getApplicationIcon(info)) } catch (_: Exception) { null }
                    InstalledApp(label, info.packageName, isSys, isGame, bmp)
                }
                .sortedWith(compareByDescending<InstalledApp> { it.isGame }.thenBy { it.name.lowercase() })
        }
        isLoadingApps = false
    }

    val isBlockOn = activeMode == VpnMode.FIREWALL_BLOCKLIST
    val isGamingOn = activeMode == VpnMode.FIREWALL_GAMING

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { modeTab = 0 },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, if (modeTab == 0) g.accent else g.cardBorder),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (modeTab == 0) g.accentGlow else Color.Transparent,
                    contentColor = if (modeTab == 0) g.accent else g.textSecondary
                )
            ) { Text("Blocklist (${blockedPackages.size})", fontSize = 12.sp, fontWeight = FontWeight.Bold) }

            OutlinedButton(
                onClick = { modeTab = 1 },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, if (modeTab == 1) g.success else g.cardBorder),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (modeTab == 1) g.success.copy(alpha = 0.2f) else Color.Transparent,
                    contentColor = if (modeTab == 1) g.success else g.textSecondary
                )
            ) { Text("Gaming Mode (${gamingWhitelist.size})", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
        }

        Spacer(Modifier.height(10.dp))

        if (modeTab == 0) {
            Button(
                onClick = {
                    if (isBlockOn) NetBoostVpnService.sendAction(context, NetBoostVpnService.ACTION_STOP)
                    else requestAction(NetBoostVpnService.ACTION_START_FIREWALL)
                },
                modifier = Modifier.fillMaxWidth().height(46.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = if (isBlockOn) g.danger else g.accent)
            ) {
                Icon(Icons.Rounded.PowerSettingsNew, null, tint = Color(0xFF070B14))
                Spacer(Modifier.width(8.dp))
                Text(
                    if (isBlockOn) "Blocklist Firewall બંધ કરો" else "Blocklist ચાલુ કરો (${blockedPackages.size} એપ બ્લોક)",
                    color = Color(0xFF070B14), fontWeight = FontWeight.Bold
                )
            }
        } else {
            Button(
                onClick = {
                    if (isGamingOn) NetBoostVpnService.sendAction(context, NetBoostVpnService.ACTION_STOP)
                    else requestAction(NetBoostVpnService.ACTION_START_GAMING)
                },
                modifier = Modifier.fillMaxWidth().height(46.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = if (isGamingOn) g.danger else g.success)
            ) {
                Icon(Icons.Rounded.SportsEsports, null, tint = Color(0xFF070B14))
                Spacer(Modifier.width(8.dp))
                Text(
                    if (isGamingOn) "Gaming Boost બંધ કરો" else "Gaming Boost ચાલુ (માત્ર ${gamingWhitelist.size} એપને નેટ)",
                    color = Color(0xFF070B14), fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "જે ગેમ કે એપ ON કરશો માત્ર તેને જ 100% નેટ મળશે, બાકી બધી એપ્સનું નેટ બંધ થશે.",
                fontSize = 11.sp, color = g.textSecondary
            )
        }

        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("એપ કે ગેમ શોધો...", fontSize = 12.sp, color = g.textSecondary) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            leadingIcon = { Icon(Icons.Rounded.Search, null, tint = g.textSecondary) }
        )

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = showSystemApps, onCheckedChange = { showSystemApps = it })
                Text("System Apps", fontSize = 12.sp, color = g.textSecondary)
            }
            TextButton(onClick = {
                if (modeTab == 0) {
                    VpnStateHolder.setBlocked(context, emptySet())
                    if (isBlockOn) NetBoostVpnService.sendAction(context, NetBoostVpnService.ACTION_STOP)
                } else {
                    VpnStateHolder.setWhitelist(context, emptySet())
                    if (isGamingOn) NetBoostVpnService.sendAction(context, NetBoostVpnService.ACTION_STOP)
                }
            }) { Text("બધું ક્લિયર કરો", fontSize = 12.sp, color = g.danger) }
        }

        val filtered = installedApps.filter { app ->
            (showSystemApps || !app.isSystem) &&
                (searchQuery.isBlank() || app.name.contains(searchQuery, ignoreCase = true) || app.packageName.contains(searchQuery, ignoreCase = true))
        }

        if (isLoadingApps) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = g.accent)
            }
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(filtered, key = { it.packageName }) { app ->
                    val checked = if (modeTab == 0) blockedPackages.contains(app.packageName) else gamingWhitelist.contains(app.packageName)
                    GlassCard {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                if (app.icon != null) {
                                    Image(
                                        bitmap = app.icon,
                                        contentDescription = app.name,
                                        modifier = Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
                                    )
                                } else {
                                    Box(
                                        Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(g.accentGlow),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(app.name.take(1).uppercase(), fontWeight = FontWeight.Bold, color = g.accent)
                                    }
                                }
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(app.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = g.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (app.isGame) {
                                            Spacer(Modifier.width(6.dp))
                                            Text("GAME", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = g.success)
                                        }
                                    }
                                    val sub = if (modeTab == 0) {
                                        if (checked) "નેટ બ્લોક (Blocked)" else app.packageName
                                    } else {
                                        if (checked) "ફુલ સ્પીડ Allowed" else "Gaming Mode માં બ્લોક રહેશે"
                                    }
                                    Text(
                                        sub,
                                        fontSize = 11.sp,
                                        color = if (checked) (if (modeTab == 0) g.danger else g.success) else g.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Switch(
                                checked = checked,
                                onCheckedChange = {
                                    if (modeTab == 0) {
                                        VpnStateHolder.toggleBlocked(context, app.packageName)
                                        if (activeMode == VpnMode.FIREWALL_BLOCKLIST) {
                                            if (VpnStateHolder.blockedPackages.value.isEmpty()) NetBoostVpnService.sendAction(context, NetBoostVpnService.ACTION_STOP)
                                            else NetBoostVpnService.sendAction(context, NetBoostVpnService.ACTION_START_FIREWALL)
                                        }
                                    } else {
                                        VpnStateHolder.toggleWhitelist(context, app.packageName)
                                        if (activeMode == VpnMode.FIREWALL_GAMING) {
                                            if (VpnStateHolder.gamingWhitelist.value.isEmpty()) NetBoostVpnService.sendAction(context, NetBoostVpnService.ACTION_STOP)
                                            else NetBoostVpnService.sendAction(context, NetBoostVpnService.ACTION_START_GAMING)
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun FiveGToolsScreen() {
    val context = LocalContext.current
    val g = LocalGlass.current
    var info by remember { mutableStateOf(readNetworkStatus(context)) }

    val phonePermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        info = readNetworkStatus(context)
    }

    LaunchedEffect(Unit) {
        while (true) {
            info = readNetworkStatus(context)
            delay(3000)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        GlassCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Text("લાઈવ સિગ્નલ અને નેટવર્ક", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = g.textPrimary)
                    Text("${info.operatorName} • ${info.transportLabel}", fontSize = 12.sp, color = g.textSecondary)
                }
                Box(
                    Modifier.clip(RoundedCornerShape(12.dp)).background(g.accentGlow).padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(info.radioGen, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold, color = g.accent)
                }
            }

            Spacer(Modifier.height(14.dp))
            val qualityText = when (info.signalLevel) {
                4 -> "Excellent (શ્રેષ્ઠ)"
                3 -> "Good (સારું)"
                2 -> "Moderate (મધ્યમ)"
                1 -> "Weak (નબળું)"
                else -> "અજ્ઞાત"
            }
            val sigColor = when (info.signalLevel) {
                4, 3 -> g.success
                2 -> g.warning
                else -> g.danger
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("સિગ્નલ ગુણવત્તા: $qualityText", fontSize = 13.sp, color = sigColor, fontWeight = FontWeight.SemiBold)
                Text(if (info.signalDbm != null) "${info.signalDbm} dBm" else "${info.signalLevel}/4 બાર", fontSize = 13.sp, color = g.textPrimary, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { (info.signalLevel / 4f).coerceIn(0.1f, 1f) },
                modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(50)),
                color = sigColor,
                trackColor = g.cardBorder
            )

            Spacer(Modifier.height(12.dp))
            Text("Link Bandwidth: ${info.linkDownMbps} Mbps", fontSize = 12.sp, color = g.textSecondary)
            Text("IPv4: ${info.ipv4}", fontSize = 12.sp, color = g.textSecondary)
            Text("IPv6: ${info.ipv6}", fontSize = 11.sp, color = g.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)

            if (!info.hasPhonePermission) {
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { phonePermLauncher.launch(Manifest.permission.READ_PHONE_STATE) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, g.accent)
                ) {
                    Text("ચોક્કસ 5G NR / 4G LTE જોવા પરવાનગી આપો", fontSize = 12.sp, color = g.accent)
                }
            }
        }

        GlassCard {
            Text("5G / LTE Network Lock", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = g.textPrimary)
            Spacer(Modifier.height(6.dp))
            Text(
                "• Hidden RadioInfo ખૂલે તો 'Set Preferred Network Type' માં 'NR Only' (માત્ર 5G) અથવા 'NR/LTE' પસંદ કરો.\n" +
                    "• જો Jio 5G અટકી જાય તો Airplane Mode 5 સેકન્ડ ON-OFF કરવાથી નવું 5G ટાવર સિગ્નલ મળી જાય છે.",
                fontSize = 12.sp,
                color = g.textSecondary,
                lineHeight = 18.sp
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { openRadioInfoSafe(context) },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = g.accent)
            ) {
                Icon(Icons.Rounded.SignalCellularAlt, null, tint = Color(0xFF070B14))
                Spacer(Modifier.width(8.dp))
                Text("5G Lock / RadioInfo ખોલો", color = Color(0xFF070B14), fontWeight = FontWeight.Bold)
            }
        }

        GlassCard {
            Text("ક્વિક નેટવર્ક શોર્ટકટ્સ", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = g.textPrimary)
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        try { context.startActivity(Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS)) }
                        catch (_: Exception) { context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, g.accent)
                ) { Text("SIM / Network", fontSize = 12.sp, color = g.accent) }

                OutlinedButton(
                    onClick = {
                        try { context.startActivity(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)) }
                        catch (_: Exception) { context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, g.accent)
                ) { Text("Signal Reset", fontSize = 12.sp, color = g.accent) }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

private fun drawableToImageBitmap(drawable: Drawable): ImageBitmap? = try {
    val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    drawable.setBounds(0, 0, canvas.width, canvas.height)
    drawable.draw(canvas)
    bmp.asImageBitmap()
} catch (_: Exception) {
    null
}

private fun millisUntilTime(hour24: Int, minute: Int): Long {
    val now = Calendar.getInstance()
    val target = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, hour24)
        set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        if (!after(now)) add(Calendar.DAY_OF_MONTH, 1)
    }
    return (target.timeInMillis - now.timeInMillis).coerceAtLeast(60_000L)
}

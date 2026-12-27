package com.netboost.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.net.InetSocketAddress
import java.net.Socket

data class DnsServer(val name: String, val ip: String, val pingMs: Long? = null)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { NetBoostApp() }
    }
}

@Composable
fun NetBoostApp() {
    val bgBrush = Brush.verticalGradient(
        listOf(Color(0xFF070B14), Color(0xFF10192D), Color(0xFF070B14))
    )
    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf(
        Triple("Ping", Icons.Rounded.Speed, 0),
        Triple("5G Lock", Icons.Rounded.SignalCellularAlt, 1),
        Triple("IDM", Icons.Rounded.Download, 2),
        Triple("Firewall", Icons.Rounded.Shield, 3)
    )

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF38BDF8),
            background = Color(0xFF070B14),
            surface = Color(0xFF111827)
        )
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            bottomBar = {
                NavigationBar(containerColor = Color(0xEE0B1221), tonalElevation = 0.dp) {
                    tabs.forEach { (label, icon, index) ->
                        NavigationBarItem(
                            selected = selectedTab == index,
                            onClick = { selectedTab = index },
                            icon = { Icon(icon, contentDescription = label) },
                            label = { Text(label, fontSize = 11.sp) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Color(0xFF38BDF8),
                                selectedTextColor = Color(0xFF38BDF8),
                                indicatorColor = Color(0x2838BDF8),
                                unselectedIconColor = Color(0xFF94A3B8),
                                unselectedTextColor = Color(0xFF94A3B8)
                            )
                        )
                    }
                }
            }
        ) { innerPadding ->
            Box(Modifier.fillMaxSize().background(bgBrush).padding(innerPadding)) {
                when (selectedTab) {
                    0 -> PingTesterScreen()
                    1 -> FiveGLockScreen()
                    2 -> ModuleReadyScreen("IDM Downloader", "સ્ટેપ ૨ માં 8-16 થ્રેડ ફાસ્ટ ડાઉનલોડર ઉમેરાશે.", Icons.Rounded.Download)
                    3 -> ModuleReadyScreen("Firewall & DNS", "સ્ટેપ ૩ માં નો-રૂટ ફાયરવોલ અને કસ્ટમ DNS ઉમેરાશે.", Icons.Rounded.Shield)
                }
            }
        }
    }
}

@Composable
fun GlassCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0x18FFFFFF)),
        border = BorderStroke(1.dp, Color(0x28FFFFFF))
    ) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

@Composable
fun PingTesterScreen() {
    val scope = rememberCoroutineScope()
    var isTesting by remember { mutableStateOf(false) }
    var servers by remember {
        mutableStateOf(
            listOf(
                DnsServer("Cloudflare DNS", "1.1.1.1"),
                DnsServer("Google DNS", "8.8.8.8"),
                DnsServer("AdGuard DNS", "94.140.14.14"),
                DnsServer("Quad9 DNS", "9.9.9.9"),
                DnsServer("OpenDNS", "208.67.222.222")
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

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("NetBoost Toolkit", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White)
        Text("લાઈવ DNS પિંગ ટેસ્ટર", fontSize = 13.sp, color = Color(0xFF94A3B8))
        Spacer(Modifier.height(14.dp))

        if (best != null) {
            GlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.CheckCircle, null, tint = Color(0xFF4ADE80), modifier = Modifier.size(28.dp))
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("સૌથી ફાસ્ટ સર્વર", fontSize = 12.sp, color = Color(0xFF94A3B8))
                        Text("${best.name} (${best.ip}) - ${best.pingMs} ms", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF4ADE80))
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(servers) { srv ->
                val text = when (srv.pingMs) {
                    null -> "..."
                    -1L -> "Timeout"
                    else -> "${srv.pingMs} ms"
                }
                val color = when {
                    srv.pingMs == null -> Color(0xFF94A3B8)
                    srv.pingMs < 0 -> Color(0xFFF87171)
                    srv.pingMs < 60 -> Color(0xFF4ADE80)
                    srv.pingMs < 120 -> Color(0xFFFACC15)
                    else -> Color(0xFFF87171)
                }
                GlassCard {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column {
                            Text(srv.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text(srv.ip, fontSize = 12.sp, color = Color(0xFF94A3B8))
                        }
                        Text(text, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = color)
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { runTest() },
            enabled = !isTesting,
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF38BDF8))
        ) {
            Text(if (isTesting) "ટેસ્ટ ચાલુ છે..." else "ફરીથી પિંગ ટેસ્ટ કરો", color = Color(0xFF070B14), fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun FiveGLockScreen() {
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("5G / LTE Network Lock", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White)
        GlassCard {
            Text("Set Preferred Network Type માં જઈને 'NR Only' (5G) અથવા 'NR/LTE' પસંદ કરો.", fontSize = 13.sp, color = Color(0xFFCBD5E1))
            Spacer(Modifier.height(14.dp))
            Button(
                onClick = { openRadioInfo(context) },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF38BDF8))
            ) {
                Text("Hidden RadioInfo ખોલો", color = Color(0xFF070B14), fontWeight = FontWeight.Bold)
            }
        }
        GlassCard {
            OutlinedButton(
                onClick = {
                    try { context.startActivity(Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS)) }
                    catch (_: Exception) { context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, Color(0xFF38BDF8))
            ) {
                Text("Mobile Network Settings ખોલો", color = Color(0xFF38BDF8))
            }
        }
    }
}

@Composable
fun ModuleReadyScreen(title: String, subtitle: String, icon: ImageVector) {
    Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
        GlassCard {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(icon, null, tint = Color(0xFF38BDF8), modifier = Modifier.size(50.dp))
                Spacer(Modifier.height(12.dp))
                Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Spacer(Modifier.height(6.dp))
                Text(subtitle, fontSize = 14.sp, color = Color(0xFFCBD5E1))
            }
        }
    }
}

private fun measureTcpPing(ip: String, port: Int): Long = try {
    val start = System.currentTimeMillis()
    Socket().use { it.connect(InetSocketAddress(ip, port), 2000) }
    System.currentTimeMillis() - start
} catch (_: Exception) { -1L }

private fun openRadioInfo(context: Context) {
    val intents = listOf(
        Intent(Intent.ACTION_MAIN).setClassName("com.android.phone", "com.android.phone.settings.RadioInfo"),
        Intent(Intent.ACTION_MAIN).setClassName("com.android.settings", "com.android.settings.RadioInfo")
    )
    for (i in intents) {
        try { i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); context.startActivity(i); return } catch (_: Exception) {}
    }
    Toast.makeText(context, "RadioInfo લોક છે, Network Settings ખોલીએ છીએ", Toast.LENGTH_LONG).show()
    try { context.startActivity(Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS)) }
    catch (_: Exception) { context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
}

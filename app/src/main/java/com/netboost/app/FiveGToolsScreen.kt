package com.netboost.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

@Composable
fun FiveGToolsScreen() {
    val context = LocalContext.current
    val g = LocalGlass.current
    val prefs = remember { context.getSharedPreferences("netboost_5g", Context.MODE_PRIVATE) }

    var selectedModeId by remember { mutableStateOf(prefs.getString("selected_mode_id", "default_auto") ?: "default_auto") }
    var selectedBandId by remember { mutableStateOf(prefs.getString("selected_band_id", "band_default") ?: "band_default") }
    var showAllModes by remember { mutableStateOf(false) }
    var autoSelectEnabled by remember { mutableStateOf(ModeAutoClicker.isServiceEnabled(context)) }
    var info by remember { mutableStateOf(readNetworkStatus(context)) }

    val phonePermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        info = readNetworkStatus(context)
    }

    LaunchedEffect(Unit) {
        while (true) {
            info = readNetworkStatus(context)
            autoSelectEnabled = ModeAutoClicker.isServiceEnabled(context)
            delay(2000)
        }
    }

    val primaryModes = remember { ALL_NETWORK_MODES.filter { it.isPrimary } }
    val extraModes = remember { ALL_NETWORK_MODES.filterNot { it.isPrimary } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. TOP QUICK NETWORK MODE BUTTONS (NR, LTE, Default & All Modes)
        GlassCard {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Network Mode Quick Lock", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = g.textPrimary)
                    Text("NR, LTE, Default - 1-Tap Switch", fontSize = 11.sp, color = g.textSecondary)
                }
                Box(
                    Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(g.accentGlow)
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(info.radioGen, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, color = g.accent)
                }
            }

            Spacer(Modifier.height(10.dp))

            // Auto-Select Helper Status Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (autoSelectEnabled) g.success.copy(alpha = 0.14f) else g.accentGlow.copy(alpha = 0.18f))
                    .clickable {
                        try {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            Toast.makeText(context, "Installed apps -> 'NetBoost 5G Auto-Select' ON karo", Toast.LENGTH_LONG).show()
                        } catch (_: Exception) {
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        if (autoSelectEnabled) Icons.Rounded.CheckCircle else Icons.Rounded.TouchApp,
                        null,
                        tint = if (autoSelectEnabled) g.success else g.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (autoSelectEnabled) "1-Tap Auto-Select: ON" else "1-Tap Auto-Select ON karo (Optional)",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (autoSelectEnabled) g.success else g.textPrimary
                    )
                }
                Text(
                    if (autoSelectEnabled) "Active" else "Enable",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (autoSelectEnabled) g.success else g.accent
                )
            }

            Spacer(Modifier.height(12.dp))

            // Primary 4 buttons: NR only, NR/LTE, LTE only, Default
            primaryModes.chunked(2).forEach { rowItems ->
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rowItems.forEach { mode ->
                        val isSel = selectedModeId == mode.id
                        val isDefault = mode.id == "default_auto"
                        val borderCol = when {
                            isSel && isDefault -> g.success
                            isSel -> g.accent
                            else -> g.cardBorder
                        }
                        val fillCol = when {
                            isSel && isDefault -> g.success.copy(alpha = 0.22f)
                            isSel -> g.accentGlow
                            else -> Color.Transparent
                        }
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    selectedModeId = mode.id
                                    applyNetworkModeQuick(context, mode)
                                },
                            shape = RoundedCornerShape(14.dp),
                            color = fillCol,
                            border = BorderStroke(1.2.dp, borderCol)
                        ) {
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                                Text(
                                    mode.title,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isSel) (if (isDefault) g.success else g.accent) else g.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    mode.subtitle,
                                    fontSize = 10.sp,
                                    color = g.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            // Expand / Collapse all RadioInfo modes
            TextButton(
                onClick = { showAllModes = !showAllModes },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    if (showAllModes) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    null, tint = g.accent, modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    if (showAllModes) "Extra Modes Chhupavo" else "Baki Badha Modes Batavo (${extraModes.size})",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = g.accent
                )
            }

            if (showAllModes) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    extraModes.forEach { mode ->
                        val isSel = selectedModeId == mode.id
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedModeId = mode.id
                                    applyNetworkModeQuick(context, mode)
                                },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSel) g.accentGlow else Color.Transparent,
                            border = BorderStroke(1.dp, if (isSel) g.accent else g.cardBorder)
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    mode.title,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isSel) g.accent else g.textPrimary,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(mode.subtitle, fontSize = 10.sp, color = g.textSecondary)
                            }
                        }
                    }
                }
            }
        }

        // 2. HIGH-MBPS 5G & 4G BANDS + DEFAULT
        GlassCard {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("High-Mbps 5G / 4G Bands", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = g.textPrimary)
                    Text("Fast speed bands + Default Auto reset", fontSize = 11.sp, color = g.textSecondary)
                }
                Icon(Icons.Rounded.CellTower, null, tint = g.accent)
            }

            Spacer(Modifier.height(10.dp))

            // Default All Bands button on top full-width
            val defaultBand = HIGH_MBPS_BANDS.first()
            val isDefBandSel = selectedBandId == defaultBand.id
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        selectedBandId = defaultBand.id
                        openBandSelectionMenu(context, defaultBand)
                    },
                shape = RoundedCornerShape(14.dp),
                color = if (isDefBandSel) g.success.copy(alpha = 0.2f) else Color.Transparent,
                border = BorderStroke(1.2.dp, if (isDefBandSel) g.success else g.cardBorder)
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            defaultBand.code,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isDefBandSel) g.success else g.textPrimary
                        )
                        Text("${defaultBand.freq} • Carrier Aggregation", fontSize = 11.sp, color = g.textSecondary)
                    }
                    Text("RESET", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, color = g.success)
                }
            }

            Spacer(Modifier.height(10.dp))
            Text("5G NR Bands (High Mbps)", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = g.accent)
            Spacer(Modifier.height(6.dp))

            HIGH_MBPS_BANDS.filter { it.is5G && !it.isDefault }.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { band ->
                        BandTile(
                            band = band,
                            selected = selectedBandId == band.id,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                selectedBandId = band.id
                                openBandSelectionMenu(context, band)
                            }
                        )
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }

            Spacer(Modifier.height(4.dp))
            Text("4G LTE Bands (High Mbps)", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = g.warning)
            Spacer(Modifier.height(6.dp))

            HIGH_MBPS_BANDS.filter { !it.is5G }.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { band ->
                        BandTile(
                            band = band,
                            selected = selectedBandId == band.id,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                selectedBandId = band.id
                                openBandSelectionMenu(context, band)
                            }
                        )
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }

        // 3. LIVE SIGNAL & NETWORK DIAGNOSTICS
        GlassCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Text("Live Signal & Network", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = g.textPrimary)
                    Text("${info.operatorName} • ${info.transportLabel}", fontSize = 12.sp, color = g.textSecondary)
                }
                Text(
                    if (info.signalDbm != null) "${info.signalDbm} dBm" else "${info.signalLevel}/4",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = g.textPrimary
                )
            }

            Spacer(Modifier.height(10.dp))
            val qualityText = when (info.signalLevel) {
                4 -> "Excellent"
                3 -> "Good"
                2 -> "Moderate"
                1 -> "Weak"
                else -> "Unknown"
            }
            val sigColor = when (info.signalLevel) {
                4, 3 -> g.success
                2 -> g.warning
                else -> g.danger
            }

            Text("Signal Quality: $qualityText", fontSize = 12.sp, color = sigColor, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { (info.signalLevel / 4f).coerceIn(0.1f, 1f) },
                modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(50)),
                color = sigColor,
                trackColor = g.cardBorder
            )

            Spacer(Modifier.height(10.dp))
            Text("Link Bandwidth: ${info.linkDownMbps} Mbps • IPv4: ${info.ipv4}", fontSize = 11.sp, color = g.textSecondary)
            Text("IPv6: ${info.ipv6}", fontSize = 10.sp, color = g.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)

            if (!info.hasPhonePermission) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { phonePermLauncher.launch(Manifest.permission.READ_PHONE_STATE) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, g.accent)
                ) {
                    Text("Allow Phone State (Exact 5G NR / LTE)", fontSize = 12.sp, color = g.accent)
                }
            }
        }

        // 4. QUICK SHORTCUTS
        GlassCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { openRadioInfoSafe(context) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = g.accent)
                ) {
                    Text("RadioInfo", fontSize = 12.sp, color = Color(0xFF070B14), fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = {
                        try { context.startActivity(Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS)) }
                        catch (_: Exception) { context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, g.accent)
                ) { Text("SIM Settings", fontSize = 12.sp, color = g.accent) }
                OutlinedButton(
                    onClick = {
                        try { context.startActivity(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)) }
                        catch (_: Exception) { context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, g.accent)
                ) { Text("Reset", fontSize = 12.sp, color = g.accent) }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun BandTile(
    band: BandOption,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val g = LocalGlass.current
    val highlight = if (band.is5G) g.accent else g.warning
    Surface(
        modifier = modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = if (selected) highlight.copy(alpha = 0.2f) else Color.Transparent,
        border = BorderStroke(1.dp, if (selected) highlight else g.cardBorder)
    ) {
        Column(Modifier.padding(horizontal = 11.dp, vertical = 9.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    band.code,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (selected) highlight else g.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(band.freq, fontSize = 10.sp, color = g.textSecondary)
            }
            Spacer(Modifier.height(2.dp))
            Text(band.speedTag, fontSize = 10.sp, color = highlight, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

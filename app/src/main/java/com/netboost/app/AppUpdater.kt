package com.netboost.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class UpdateUiState(
    val currentVersion: String = "2.2",
    val latestVersion: String? = null,
    val releaseNotes: String? = null,
    val apkDownloadUrl: String? = null,
    val releasePageUrl: String = "https://github.com/zalavanraj716-dot/NetBoost/releases",
    val isChecking: Boolean = false,
    val hasUpdate: Boolean = false,
    val isDownloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val statusMessage: String = "Update check karva button dabavo",
    val error: String? = null
)

object AppUpdater {
    private const val REPO_OWNER = "zalavanraj716-dot"
    private const val REPO_NAME = "NetBoost"
    private const val API_LATEST = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    private const val RELEASES_URL = "https://github.com/$REPO_OWNER/$REPO_NAME/releases"
    private const val ACTIONS_URL = "https://github.com/$REPO_OWNER/$REPO_NAME/actions"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _state = MutableStateFlow(UpdateUiState())
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()
    private var downloadJob: Job? = null

    fun getInstalledVersion(context: Context): String {
        return try {
            val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            pi.versionName ?: "2.2"
        } catch (_: Exception) {
            "2.2"
        }
    }

    fun checkForUpdate(context: Context, silent: Boolean = false) {
        if (_state.value.isChecking || _state.value.isDownloading) return
        val curVer = getInstalledVersion(context)
        _state.value = _state.value.copy(
            currentVersion = curVer,
            isChecking = true,
            error = null,
            statusMessage = "GitHub par navu update check thay che..."
        )

        scope.launch {
            try {
                val req = Request.Builder()
                    .url(API_LATEST)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "NetBoost-Pro-App")
                    .build()

                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val msg = if (resp.code == 404) {
                            "Haji koi public GitHub Release nathi (Actions mathi download kari sako)"
                        } else {
                            "GitHub check fail (HTTP ${resp.code})"
                        }
                        _state.value = _state.value.copy(
                            isChecking = false,
                            statusMessage = if (silent) "Ready" else msg,
                            error = if (silent) null else msg
                        )
                        return@launch
                    }

                    val body = resp.body?.string() ?: throw RuntimeException("Empty response")
                    val json = JSONObject(body)
                    val tag = json.optString("tag_name", "").ifBlank { json.optString("name", "") }
                    val htmlUrl = json.optString("html_url", RELEASES_URL)
                    val notes = json.optString("body", "").ifBlank { "Navu NetBoost Pro update available che." }

                    var apkUrl: String? = null
                    val assets = json.optJSONArray("assets")
                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val asset = assets.optJSONObject(i) ?: continue
                            val name = asset.optString("name", "")
                            if (name.endsWith(".apk", ignoreCase = true)) {
                                apkUrl = asset.optString("browser_download_url", "")
                                break
                            }
                        }
                    }

                    val newer = isNewerVersion(curVer, tag)
                    _state.value = _state.value.copy(
                        currentVersion = curVer,
                        latestVersion = tag.ifBlank { curVer },
                        releaseNotes = notes,
                        apkDownloadUrl = apkUrl,
                        releasePageUrl = htmlUrl,
                        isChecking = false,
                        hasUpdate = newer,
                        error = null,
                        statusMessage = if (newer) {
                            "Navu update available che: $tag!"
                        } else {
                            "Tamari app latest version (v$curVer) par j che."
                        }
                    )
                }
            } catch (e: Exception) {
                val err = e.message ?: "Internet connection check karo"
                _state.value = _state.value.copy(
                    isChecking = false,
                    statusMessage = if (silent) "Ready" else "Check fail thayu",
                    error = if (silent) null else err
                )
            }
        }
    }

    fun downloadAndInstall(context: Context) {
        val url = _state.value.apkDownloadUrl
        if (url.isNullOrBlank()) {
            openUrl(context, _state.value.releasePageUrl)
            return
        }
        if (_state.value.isDownloading) return

        val appCtx = context.applicationContext
        _state.value = _state.value.copy(
            isDownloading = true,
            downloadProgress = 0f,
            downloadedBytes = 0L,
            totalBytes = -1L,
            error = null,
            statusMessage = "Update APK download thay che..."
        )

        downloadJob = scope.launch {
            try {
                val req = Request.Builder().url(url).header("User-Agent", "NetBoost-Pro-App").build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw RuntimeException("Download HTTP ${resp.code}")
                    val body = resp.body ?: throw RuntimeException("Empty APK body")
                    val total = body.contentLength()
                    val apkFile = File(appCtx.cacheDir, "NetBoost_update.apk")
                    if (apkFile.exists()) apkFile.delete()

                    body.byteStream().use { input ->
                        FileOutputStream(apkFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            var sum = 0L
                            var lastUi = 0L
                            while (isActive) {
                                val r = input.read(buf)
                                if (r == -1) break
                                output.write(buf, 0, r)
                                sum += r
                                val now = System.currentTimeMillis()
                                if (now - lastUi > 150) {
                                    lastUi = now
                                    val prog = if (total > 0) (sum.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                                    _state.value = _state.value.copy(
                                        downloadedBytes = sum,
                                        totalBytes = total,
                                        downloadProgress = prog
                                    )
                                }
                            }
                            _state.value = _state.value.copy(
                                downloadedBytes = sum,
                                totalBytes = if (total > 0) total else sum,
                                downloadProgress = 1f
                            )
                        }
                    }

                    _state.value = _state.value.copy(
                        isDownloading = false,
                        statusMessage = "Download puru! Installer khuli rahyu che..."
                    )

                    withContext(Dispatchers.Main) {
                        installApk(appCtx, apkFile)
                    }
                }
            } catch (ce: CancellationException) {
                _state.value = _state.value.copy(isDownloading = false, statusMessage = "Download cancel karyu")
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    isDownloading = false,
                    error = e.message ?: "Download error",
                    statusMessage = "Download fail thayu"
                )
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
    }

    fun openGitHubReleases(context: Context) = openUrl(context, _state.value.releasePageUrl.ifBlank { RELEASES_URL })
    fun openGitHubActions(context: Context) = openUrl(context, ACTIONS_URL)

    private fun installApk(context: Context, apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(context, "Pahela 'Install unknown apps' allow karo ane pachi install dabavo", Toast.LENGTH_LONG).show()
            try {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(permIntent)
            } catch (_: Exception) {
            }
            return
        }

        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(context, "Install start na thayu: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun openUrl(context: Context, url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            Toast.makeText(context, "Browser khulvama taklif aavi", Toast.LENGTH_SHORT).show()
        }
    }

    private fun isNewerVersion(current: String, latest: String): Boolean {
        val cur = current.trim().removePrefix("v").removePrefix("V").split(".").mapNotNull { it.toIntOrNull() }
        val lat = latest.trim().removePrefix("v").removePrefix("V").split(".").mapNotNull { it.toIntOrNull() }
        if (lat.isEmpty()) return false
        val max = maxOf(cur.size, lat.size)
        for (i in 0 until max) {
            val c = cur.getOrElse(i) { 0 }
            val l = lat.getOrElse(i) { 0 }
            if (l > c) return true
            if (l < c) return false
        }
        return false
    }
}

@Composable
fun TopUpdateButton(onClick: () -> Unit) {
    val g = LocalGlass.current
    val state by AppUpdater.state.collectAsState()

    Box {
        IconButton(
            onClick = onClick,
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(if (state.hasUpdate) g.success.copy(alpha = 0.22f) else g.cardBg)
        ) {
            Icon(
                Icons.Rounded.SystemUpdate,
                contentDescription = "Check Update",
                tint = if (state.hasUpdate) g.success else g.accent,
                modifier = Modifier.size(20.dp)
            )
        }
        if (state.hasUpdate) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp)
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(g.success)
            )
        }
    }
}

@Composable
fun UpdateDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val g = LocalGlass.current
    val state by AppUpdater.state.collectAsState()

    LaunchedEffect(Unit) {
        if (!state.isDownloading && state.latestVersion == null) {
            AppUpdater.checkForUpdate(context, silent = false)
        }
    }

    AlertDialog(
        onDismissRequest = { if (!state.isDownloading) onDismiss() },
        containerColor = if (g.isDark) Color(0xFF0F172A) else Color.White,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.SystemUpdate, null, tint = if (state.hasUpdate) g.success else g.accent)
                Spacer(Modifier.width(8.dp))
                Text("App Update", fontWeight = FontWeight.Bold, color = g.textPrimary)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Installed: v${state.currentVersion}", fontSize = 12.sp, color = g.textSecondary)
                    Text(
                        "Latest: ${state.latestVersion ?: "--"}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (state.hasUpdate) g.success else g.accent
                    )
                }

                Text(
                    state.statusMessage,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (state.hasUpdate) g.success else g.textPrimary
                )

                if (!state.releaseNotes.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = g.cardBg,
                        border = BorderStroke(1.dp, g.cardBorder)
                    ) {
                        Text(
                            state.releaseNotes!!,
                            modifier = Modifier.padding(10.dp),
                            fontSize = 11.sp,
                            color = g.textSecondary
                        )
                    }
                }

                if (state.isChecking) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = g.accent)
                }

                if (state.isDownloading) {
                    LinearProgressIndicator(
                        progress = { state.downloadProgress },
                        modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(50)),
                        color = g.success
                    )
                    val pct = (state.downloadProgress * 100).toInt()
                    Text(
                        "${formatBytes(state.downloadedBytes)} / ${formatBytes(state.totalBytes)} ($pct%)",
                        fontSize = 11.sp,
                        color = g.textSecondary
                    )
                }

                if (!state.error.isNullOrBlank()) {
                    Text(state.error!!, fontSize = 11.sp, color = g.danger)
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { AppUpdater.openGitHubReleases(context) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, g.accent)
                    ) { Text("Releases", fontSize = 11.sp, color = g.accent) }
                    OutlinedButton(
                        onClick = { AppUpdater.openGitHubActions(context) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, g.accent)
                    ) { Text("Actions", fontSize = 11.sp, color = g.accent) }
                }
            }
        },
        confirmButton = {
            if (state.isDownloading) {
                Button(
                    onClick = { AppUpdater.cancelDownload() },
                    colors = ButtonDefaults.buttonColors(containerColor = g.danger)
                ) { Text("Cancel", color = Color.White, fontWeight = FontWeight.Bold) }
            } else if (!state.apkDownloadUrl.isNullOrBlank()) {
                Button(
                    onClick = { AppUpdater.downloadAndInstall(context) },
                    colors = ButtonDefaults.buttonColors(containerColor = if (state.hasUpdate) g.success else g.accent)
                ) {
                    Text(
                        if (state.hasUpdate) "Update Install Karo" else "Re-Install APK",
                        color = Color(0xFF070B14),
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                Button(
                    onClick = { AppUpdater.checkForUpdate(context, silent = false) },
                    enabled = !state.isChecking,
                    colors = ButtonDefaults.buttonColors(containerColor = g.accent)
                ) { Text("Check Karo", color = Color(0xFF070B14), fontWeight = FontWeight.Bold) }
            }
        },
        dismissButton = {
            if (!state.isDownloading) {
                Row {
                    if (!state.apkDownloadUrl.isNullOrBlank()) {
                        TextButton(onClick = { AppUpdater.checkForUpdate(context, silent = false) }) {
                            Text("Re-Check", color = g.accent)
                        }
                    }
                    TextButton(onClick = onDismiss) {
                        Text("Bandh", color = g.textSecondary)
                    }
                }
            }
        }
    )
}

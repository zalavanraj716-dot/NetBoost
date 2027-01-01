package com.netboost.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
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
    val currentVersion: String = "2.5",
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
    val savedApkPath: String? = null,
    val awaitingInstallPermission: Boolean = false,
    val statusMessage: String = "Update check karva button dabavo",
    val error: String? = null
)

object AppUpdater {
    private const val REPO_OWNER = "zalavanraj716-dot"
    private const val REPO_NAME = "NetBoost"
    private const val PREFS_NAME = "netboost_updater_prefs"
    private const val KEY_SAVED_APK = "saved_apk_path"
    private const val KEY_SAVED_TAG = "saved_apk_tag"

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

    fun syncSavedApk(context: Context) {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedPath = sp.getString(KEY_SAVED_APK, null)
        val savedTag = sp.getString(KEY_SAVED_TAG, null)
        val curVer = getInstalledVersion(context)

        val file = savedPath?.let { File(it) }
        val valid = file != null && file.exists() && file.length() > 100_000L
        if (!valid) {
            sp.edit().remove(KEY_SAVED_APK).remove(KEY_SAVED_TAG).apply()
            _state.value = _state.value.copy(
                currentVersion = curVer,
                savedApkPath = null,
                awaitingInstallPermission = false
            )
            return
        }

        val validFile = file ?: return
        val canInstall = canInstallPackages(context)
        val tagLabel = savedTag ?: "latest"
        _state.value = _state.value.copy(
            currentVersion = curVer,
            savedApkPath = validFile.absolutePath,
            awaitingInstallPermission = !canInstall,
            downloadProgress = 1f,
            downloadedBytes = validFile.length(),
            totalBytes = validFile.length(),
            error = null,
            statusMessage = if (canInstall) {
                "APK ($tagLabel) ડાઉનલોડ થયેલી છે — સીધું Install દબાવો!"
            } else {
                "APK ($tagLabel) સેવ છે — 'Install Permission' આપીને Install દબાવો."
            }
        )
    }

    fun canInstallPackages(context: Context): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()
    }

    fun getInstalledVersion(context: Context): String {
        return try {
            val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            pi.versionName ?: "2.5"
        } catch (_: Exception) {
            "2.5"
        }
    }

    private fun resolveUpdateApkFile(context: Context, tag: String): File {
        val cleanTag = tag.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "latest" }
        val publicDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "NetBoost/updates"
        )
        val targetDir = if (publicDir.exists() || publicDir.mkdirs()) {
            publicDir
        } else {
            File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.cacheDir, "updates").apply {
                mkdirs()
            }
        }
        return File(targetDir, "NetBoost-Pro-$cleanTag.apk")
    }

    fun checkForUpdate(context: Context, silent: Boolean = false) {
        syncSavedApk(context)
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
                            statusMessage = if (silent && _state.value.savedApkPath == null) "Ready" else _state.value.statusMessage.ifBlank { msg },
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
                    val existingPath = _state.value.savedApkPath
                    val statusMsg = when {
                        existingPath != null && File(existingPath).exists() && !canInstallPackages(context) ->
                            "APK ($tag) ડાઉનલોડ થયેલી છે — પરવાનગી આપીને Install દબાવો."
                        existingPath != null && File(existingPath).exists() ->
                            "APK ($tag) તૈયાર છે — સીધું Install દબાવો!"
                        newer -> "Navu update available che: $tag!"
                        else -> "Tamari app latest version (v$curVer) par j che."
                    }

                    _state.value = _state.value.copy(
                        currentVersion = curVer,
                        latestVersion = tag.ifBlank { curVer },
                        releaseNotes = notes,
                        apkDownloadUrl = apkUrl,
                        releasePageUrl = htmlUrl,
                        isChecking = false,
                        hasUpdate = newer,
                        error = null,
                        statusMessage = statusMsg
                    )
                }
            } catch (e: Exception) {
                val err = e.message ?: "Internet connection check karo"
                _state.value = _state.value.copy(
                    isChecking = false,
                    statusMessage = if (silent) _state.value.statusMessage else "Check fail thayu",
                    error = if (silent) null else err
                )
            }
        }
    }

    fun downloadAndInstall(context: Context) {
        val savedPath = _state.value.savedApkPath
        if (!savedPath.isNullOrBlank()) {
            val existing = File(savedPath)
            if (existing.exists() && existing.length() > 100_000L) {
                installSavedApk(context, existing)
                return
            }
        }

        val url = _state.value.apkDownloadUrl
        if (url.isNullOrBlank()) {
            openUrl(context, _state.value.releasePageUrl)
            return
        }
        if (_state.value.isDownloading) return

        val appCtx = context.applicationContext
        val tag = _state.value.latestVersion ?: "latest"
        _state.value = _state.value.copy(
            isDownloading = true,
            downloadProgress = 0f,
            downloadedBytes = 0L,
            totalBytes = -1L,
            error = null,
            awaitingInstallPermission = false,
            statusMessage = "Update APK download thay che..."
        )

        downloadJob = scope.launch {
            try {
                val req = Request.Builder().url(url).header("User-Agent", "NetBoost-Pro-App").build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw RuntimeException("Download HTTP ${resp.code}")
                    val body = resp.body ?: throw RuntimeException("Empty APK body")
                    val total = body.contentLength()
                    val apkFile = resolveUpdateApkFile(appCtx, tag)
                    val partFile = File(apkFile.parentFile, "${apkFile.name}.part")
                    if (partFile.exists()) partFile.delete()

                    body.byteStream().use { input ->
                        FileOutputStream(partFile).use { output ->
                            val buf = ByteArray(32 * 1024)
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
                        }
                    }

                    if (apkFile.exists()) apkFile.delete()
                    if (!partFile.renameTo(apkFile)) {
                        partFile.copyTo(apkFile, overwrite = true)
                        partFile.delete()
                    }

                    appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putString(KEY_SAVED_APK, apkFile.absolutePath)
                        .putString(KEY_SAVED_TAG, tag)
                        .apply()

                    val canInstall = canInstallPackages(appCtx)
                    _state.value = _state.value.copy(
                        isDownloading = false,
                        savedApkPath = apkFile.absolutePath,
                        awaitingInstallPermission = !canInstall,
                        downloadedBytes = apkFile.length(),
                        totalBytes = if (total > 0) total else apkFile.length(),
                        downloadProgress = 1f,
                        statusMessage = if (canInstall) {
                            "Download puru! Installer khuli rahyu che..."
                        } else {
                            "APK સેવ થઈ ગઈ! 'Install Permission' આપીને Install દબાવો."
                        }
                    )

                    withContext(Dispatchers.Main) {
                        installSavedApk(appCtx, apkFile)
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

    fun openInstallPermissionSettings(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        try {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(permIntent)
            Toast.makeText(context, "Allow from this source ON કરો — APK સેવ જ છે!", Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
            Toast.makeText(context, "Settings માંથી Install unknown apps ON કરો", Toast.LENGTH_LONG).show()
        }
    }

    fun deleteSavedApk(context: Context) {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val path = sp.getString(KEY_SAVED_APK, null)
        if (!path.isNullOrBlank()) {
            try { File(path).delete() } catch (_: Exception) {}
        }
        sp.edit().remove(KEY_SAVED_APK).remove(KEY_SAVED_TAG).apply()
        _state.value = _state.value.copy(
            savedApkPath = null,
            awaitingInstallPermission = false,
            downloadProgress = 0f,
            downloadedBytes = 0L,
            totalBytes = -1L,
            statusMessage = "Saved APK ડિલીટ થઈ ગઈ"
        )
    }

    fun cancelDownload() {
        downloadJob?.cancel()
    }

    fun openGitHubReleases(context: Context) = openUrl(context, _state.value.releasePageUrl.ifBlank { RELEASES_URL })
    fun openGitHubActions(context: Context) = openUrl(context, ACTIONS_URL)

    fun installSavedApk(context: Context, apkFile: File) {
        if (!canInstallPackages(context)) {
            _state.value = _state.value.copy(
                savedApkPath = apkFile.absolutePath,
                awaitingInstallPermission = true,
                statusMessage = "APK ડાઉનલોડ થયેલી છે — પહેલા 'Install Permission' આપો."
            )
            openInstallPermissionSettings(context)
            return
        }

        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
            _state.value = _state.value.copy(
                awaitingInstallPermission = false,
                statusMessage = "Installer ખૂલ્યું — APK સેવ જ છે."
            )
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
    val highlight = state.hasUpdate || state.awaitingInstallPermission

    Box {
        IconButton(
            onClick = onClick,
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(if (highlight) g.success.copy(alpha = 0.22f) else g.cardBg)
        ) {
            Icon(
                Icons.Rounded.SystemUpdate,
                contentDescription = "Check Update",
                tint = if (highlight) g.success else g.accent,
                modifier = Modifier.size(20.dp)
            )
        }
        if (highlight) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp)
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(if (state.awaitingInstallPermission) g.warning else g.success)
            )
        }
    }
}

@Composable
fun UpdateDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val g = LocalGlass.current
    val state by AppUpdater.state.collectAsState()
    val canInstall = AppUpdater.canInstallPackages(context)

    LaunchedEffect(Unit) {
        AppUpdater.syncSavedApk(context)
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
                    color = if (state.awaitingInstallPermission) g.warning else if (state.hasUpdate) g.success else g.textPrimary
                )

                if (!state.savedApkPath.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = g.success.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, g.success.copy(alpha = 0.45f))
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "સેવ APK: ${File(state.savedApkPath!!).name}",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = g.success
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    if (canInstall) "Permission OK" else "Permission Pending",
                                    fontSize = 10.sp,
                                    color = g.textSecondary
                                )
                                TextButton(
                                    onClick = { AppUpdater.deleteSavedApk(context) },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                ) {
                                    Text("Delete APK", fontSize = 10.sp, color = g.danger)
                                }
                            }
                        }
                    }
                }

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
            val hasSaved = !state.savedApkPath.isNullOrBlank() && File(state.savedApkPath!!).exists()
            if (state.isDownloading) {
                Button(
                    onClick = { AppUpdater.cancelDownload() },
                    colors = ButtonDefaults.buttonColors(containerColor = g.danger)
                ) { Text("Cancel", color = Color.White, fontWeight = FontWeight.Bold) }
            } else if (hasSaved && !canInstall) {
                Button(
                    onClick = { AppUpdater.openInstallPermissionSettings(context) },
                    colors = ButtonDefaults.buttonColors(containerColor = g.warning)
                ) { Text("Permission Aapo", color = Color(0xFF070B14), fontWeight = FontWeight.Bold) }
            } else if (hasSaved) {
                Button(
                    onClick = { AppUpdater.installSavedApk(context, File(state.savedApkPath!!)) },
                    colors = ButtonDefaults.buttonColors(containerColor = g.success)
                ) { Text("Install APK", color = Color(0xFF070B14), fontWeight = FontWeight.Bold) }
            } else if (!state.apkDownloadUrl.isNullOrBlank()) {
                Button(
                    onClick = { AppUpdater.downloadAndInstall(context) },
                    colors = ButtonDefaults.buttonColors(containerColor = if (state.hasUpdate) g.success else g.accent)
                ) {
                    Text(
                        if (state.hasUpdate) "Download Update" else "Download APK",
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

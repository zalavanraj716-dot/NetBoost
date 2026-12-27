package com.netboost.app

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.URLUtil
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

enum class DownloadStatus {
    CONNECTING, DOWNLOADING, PAUSED, COMPLETED, ERROR
}

data class DownloadItem(
    val id: String,
    val url: String,
    val fileName: String,
    val totalBytes: Long = -1L,
    val downloadedBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val threads: Int = 8,
    val supportsRange: Boolean = false,
    val status: DownloadStatus = DownloadStatus.CONNECTING,
    val errorMessage: String? = null,
    val savedPath: String? = null
)

private data class ProbeResult(
    val finalUrl: String,
    val fileName: String,
    val totalBytes: Long,
    val supportsRange: Boolean
)

object DownloadManagerEngine {
    private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val _downloads = MutableStateFlow<List<DownloadItem>>(emptyList())
    val downloads: StateFlow<List<DownloadItem>> = _downloads.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Job>()
    private val chunkProgress = ConcurrentHashMap<String, LongArray>()
    private val tempFiles = ConcurrentHashMap<String, File>()

    fun startDownload(context: Context, rawUrl: String, requestedThreads: Int) {
        val url = rawUrl.trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) return

        val appContext = context.applicationContext
        val id = UUID.randomUUID().toString()
        val initialName = sanitizeFileName(URLUtil.guessFileName(url, null, null))

        val newItem = DownloadItem(
            id = id,
            url = url,
            fileName = initialName,
            threads = requestedThreads.coerceIn(1, 16),
            status = DownloadStatus.CONNECTING
        )
        _downloads.update { listOf(newItem) + it }

        val job = scope.launch {
            try {
                val probe = probeUrl(url)
                val actualThreads = if (probe.supportsRange && probe.totalBytes > 256 * 1024L) {
                    requestedThreads.coerceIn(1, 16)
                } else {
                    1
                }

                val workDir = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: appContext.filesDir
                if (!workDir.exists()) workDir.mkdirs()
                val tempFile = File(workDir, "nb_${id.take(8)}_${probe.fileName}")
                if (tempFile.exists()) tempFile.delete()
                if (probe.totalBytes > 0 && actualThreads > 1) {
                    RandomAccessFile(tempFile, "rw").use { it.setLength(probe.totalBytes) }
                }

                tempFiles[id] = tempFile
                chunkProgress[id] = LongArray(actualThreads) { 0L }

                updateItem(id) {
                    it.copy(
                        url = probe.finalUrl,
                        fileName = probe.fileName,
                        totalBytes = probe.totalBytes,
                        threads = actualThreads,
                        supportsRange = probe.supportsRange,
                        status = DownloadStatus.DOWNLOADING,
                        errorMessage = null
                    )
                }

                runDownloadWorkers(
                    appContext = appContext,
                    id = id,
                    url = probe.finalUrl,
                    fileName = probe.fileName,
                    totalBytes = probe.totalBytes,
                    threads = actualThreads,
                    tempFile = tempFile
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                updateItem(id) {
                    it.copy(
                        status = DownloadStatus.ERROR,
                        speedBytesPerSec = 0L,
                        errorMessage = e.message ?: "ડાઉનલોડ ફેલ થયું"
                    )
                }
            }
        }
        jobs[id] = job
    }

    fun pauseDownload(id: String) {
        jobs.remove(id)?.cancel()
        updateItem(id) {
            if (it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.CONNECTING) {
                it.copy(status = DownloadStatus.PAUSED, speedBytesPerSec = 0L)
            } else it
        }
    }

    fun resumeDownload(context: Context, id: String) {
        val item = _downloads.value.find { it.id == id } ?: return
        if (item.status == DownloadStatus.DOWNLOADING || item.status == DownloadStatus.COMPLETED) return

        val appContext = context.applicationContext
        val tempFile = tempFiles[id]
        val offsets = chunkProgress[id]

        if (!item.supportsRange || item.totalBytes <= 0 || tempFile == null || !tempFile.exists() || offsets == null) {
            removeDownload(id)
            startDownload(appContext, item.url, item.threads)
            return
        }

        updateItem(id) { it.copy(status = DownloadStatus.DOWNLOADING, errorMessage = null) }
        val job = scope.launch {
            try {
                runDownloadWorkers(
                    appContext = appContext,
                    id = id,
                    url = item.url,
                    fileName = item.fileName,
                    totalBytes = item.totalBytes,
                    threads = item.threads,
                    tempFile = tempFile
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                updateItem(id) {
                    it.copy(
                        status = DownloadStatus.ERROR,
                        speedBytesPerSec = 0L,
                        errorMessage = e.message ?: "રીઝ્યુમ ફેલ થયું"
                    )
                }
            }
        }
        jobs[id] = job
    }

    fun removeDownload(id: String) {
        jobs.remove(id)?.cancel()
        tempFiles.remove(id)?.delete()
        chunkProgress.remove(id)
        _downloads.update { list -> list.filterNot { it.id == id } }
    }

    private suspend fun runDownloadWorkers(
        appContext: Context,
        id: String,
        url: String,
        fileName: String,
        totalBytes: Long,
        threads: Int,
        tempFile: File
    ) = coroutineScope {
        val offsets = chunkProgress[id] ?: LongArray(threads) { 0L }.also { chunkProgress[id] = it }
        val downloadedAtomic = AtomicLong(offsets.sum())

        val monitorJob = launch {
            var lastBytes = downloadedAtomic.get()
            var lastTime = System.currentTimeMillis()
            while (isActive) {
                delay(400)
                val nowBytes = downloadedAtomic.get()
                val nowTime = System.currentTimeMillis()
                val dt = (nowTime - lastTime).coerceAtLeast(1L)
                val speed = ((nowBytes - lastBytes) * 1000L / dt).coerceAtLeast(0L)
                lastBytes = nowBytes
                lastTime = nowTime
                updateItem(id) {
                    if (it.status == DownloadStatus.DOWNLOADING) {
                        it.copy(downloadedBytes = nowBytes, speedBytesPerSec = speed)
                    } else it
                }
            }
        }

        try {
            if (threads > 1 && totalBytes > 0) {
                val chunkSize = totalBytes / threads
                val tasks = (0 until threads).map { idx ->
                    async(Dispatchers.IO) {
                        val start = idx * chunkSize
                        val end = if (idx == threads - 1) totalBytes - 1 else (idx + 1) * chunkSize - 1
                        val resumeFrom = start + offsets[idx]
                        if (resumeFrom > end) return@async

                        val req = Request.Builder()
                            .url(url)
                            .header("User-Agent", UA)
                            .header("Range", "bytes=$resumeFrom-$end")
                            .build()

                        client.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) {
                                throw RuntimeException("HTTP ${resp.code}")
                            }
                            val body = resp.body ?: throw RuntimeException("Empty body")
                            val input = body.byteStream()
                            RandomAccessFile(tempFile, "rw").use { raf ->
                                raf.seek(resumeFrom)
                                val buf = ByteArray(16 * 1024)
                                while (isActive) {
                                    val read = input.read(buf)
                                    if (read == -1) break
                                    raf.write(buf, 0, read)
                                    offsets[idx] += read.toLong()
                                    downloadedAtomic.addAndGet(read.toLong())
                                }
                            }
                        }
                    }
                }
                tasks.awaitAll()
            } else {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", UA)
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
                    val body = resp.body ?: throw RuntimeException("Empty body")
                    val input = body.byteStream()
                    FileOutputStream(tempFile).use { fos ->
                        val buf = ByteArray(16 * 1024)
                        while (isActive) {
                            val read = input.read(buf)
                            if (read == -1) break
                            fos.write(buf, 0, read)
                            offsets[0] += read.toLong()
                            downloadedAtomic.addAndGet(read.toLong())
                        }
                    }
                }
            }

            monitorJob.cancel()
            ensureActive()

            val savedPath = exportToPublicDownloads(appContext, tempFile, fileName)
            tempFiles.remove(id)?.delete()
            chunkProgress.remove(id)
            jobs.remove(id)

            val finalBytes = if (totalBytes > 0) totalBytes else downloadedAtomic.get()
            updateItem(id) {
                it.copy(
                    downloadedBytes = finalBytes,
                    totalBytes = finalBytes,
                    speedBytesPerSec = 0L,
                    status = DownloadStatus.COMPLETED,
                    savedPath = savedPath
                )
            }
        } finally {
            monitorJob.cancel()
        }
    }

    private fun probeUrl(url: String): ProbeResult {
        try {
            val rangeReq = Request.Builder()
                .url(url)
                .header("User-Agent", UA)
                .header("Range", "bytes=0-0")
                .build()
            client.newCall(rangeReq).execute().use { resp ->
                val finalUrl = resp.request.url.toString()
                val disp = resp.header("Content-Disposition")
                val mime = resp.header("Content-Type")
                val name = sanitizeFileName(URLUtil.guessFileName(finalUrl, disp, mime))

                if (resp.code == 206) {
                    val contentRange = resp.header("Content-Range")
                    val total = contentRange?.substringAfterLast("/")?.toLongOrNull() ?: -1L
                    return ProbeResult(finalUrl, name, total, total > 0)
                }
                if (resp.isSuccessful) {
                    val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    val accepts = resp.header("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true
                    return ProbeResult(finalUrl, name, len, accepts && len > 0)
                }
            }
        } catch (_: Exception) {
        }

        val headReq = Request.Builder().url(url).head().header("User-Agent", UA).build()
        client.newCall(headReq).execute().use { resp ->
            val finalUrl = resp.request.url.toString()
            val disp = resp.header("Content-Disposition")
            val mime = resp.header("Content-Type")
            val name = sanitizeFileName(URLUtil.guessFileName(finalUrl, disp, mime))
            val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
            val accepts = resp.header("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true
            return ProbeResult(finalUrl, name, len, accepts && len > 0)
        }
    }

    private fun exportToPublicDownloads(context: Context, source: File, fileName: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/NetBoost")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(source).use { inp -> inp.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                return "Downloads/NetBoost/$fileName"
            }
        }
        val destDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "NetBoost")
        if (!destDir.exists()) destDir.mkdirs()
        val destFile = File(destDir, fileName)
        FileInputStream(source).use { inp ->
            FileOutputStream(destFile).use { out -> inp.copyTo(out) }
        }
        return "Downloads/NetBoost/$fileName"
    }

    private fun sanitizeFileName(name: String): String {
        val clean = name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return if (clean.isBlank() || clean == ".") "download_${System.currentTimeMillis()}.bin" else clean
    }

    private fun updateItem(id: String, transform: (DownloadItem) -> DownloadItem) {
        _downloads.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "?"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format("%.2f GB", bytes / gb)
        bytes >= mb -> String.format("%.2f MB", bytes / mb)
        bytes >= kb -> String.format("%.1f KB", bytes / kb)
        else -> "$bytes B"
    }
}

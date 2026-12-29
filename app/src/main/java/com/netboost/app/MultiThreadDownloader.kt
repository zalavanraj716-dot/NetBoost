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
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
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
import java.util.concurrent.atomic.AtomicLongArray

enum class DownloadStatus {
    SCHEDULED, CONNECTING, DOWNLOADING, PAUSED, COMPLETED, ERROR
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
    val savedPath: String? = null,
    val savedUriString: String? = null,
    val scheduledAtMillis: Long = 0L
)

private data class ProbeResult(
    val finalUrl: String,
    val fileName: String,
    val totalBytes: Long,
    val supportsRange: Boolean
)

private data class ExportResult(
    val displayPath: String,
    val uriString: String?
)

object DownloadManagerEngine {
    private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dispatcher = Dispatcher().apply {
        maxRequests = 64
        maxRequestsPerHost = 32
    }
    private val client = OkHttpClient.Builder()
        .dispatcher(dispatcher)
        .connectionPool(ConnectionPool(24, 5, TimeUnit.MINUTES))
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val _downloads = MutableStateFlow<List<DownloadItem>>(emptyList())
    val downloads: StateFlow<List<DownloadItem>> = _downloads.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Job>()
    private val chunkProgress = ConcurrentHashMap<String, AtomicLongArray>()
    private val tempFiles = ConcurrentHashMap<String, File>()

    fun startDownload(context: Context, rawUrl: String, requestedThreads: Int, delayMillis: Long = 0L) {
        val url = rawUrl.trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) return

        val appContext = context.applicationContext
        val id = UUID.randomUUID().toString()
        val initialName = sanitizeFileName(URLUtil.guessFileName(url, null, null))
        val targetTime = if (delayMillis > 0L) System.currentTimeMillis() + delayMillis else 0L

        val newItem = DownloadItem(
            id = id,
            url = url,
            fileName = initialName,
            threads = requestedThreads.coerceIn(1, 16),
            status = if (delayMillis > 0L) DownloadStatus.SCHEDULED else DownloadStatus.CONNECTING,
            scheduledAtMillis = targetTime
        )
        _downloads.update { listOf(newItem) + it }
        DownloadForegroundService.start(appContext)

        val job = scope.launch {
            try {
                if (delayMillis > 0L) {
                    delay(delayMillis)
                    ensureActive()
                    updateItem(id) { it.copy(status = DownloadStatus.CONNECTING, scheduledAtMillis = 0L) }
                }

                val probe = probeUrl(url)
                val actualThreads = if (probe.supportsRange && probe.totalBytes > 256 * 1024L) {
                    requestedThreads.coerceIn(1, 16)
                } else 1

                val workDir = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: appContext.filesDir
                if (!workDir.exists()) workDir.mkdirs()
                val tempFile = File(workDir, "nb_${id.take(8)}_${probe.fileName}")
                if (tempFile.exists()) tempFile.delete()
                if (probe.totalBytes > 0 && actualThreads > 1) {
                    RandomAccessFile(tempFile, "rw").use { it.setLength(probe.totalBytes) }
                }

                tempFiles[id] = tempFile
                chunkProgress[id] = AtomicLongArray(actualThreads)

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

                runDownloadWorkers(appContext, id, probe.finalUrl, probe.fileName, probe.totalBytes, actualThreads, tempFile)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                updateItem(id) {
                    it.copy(status = DownloadStatus.ERROR, speedBytesPerSec = 0L, errorMessage = e.message ?: "Download fail thayu")
                }
            }
        }
        jobs[id] = job
    }

    fun startNow(context: Context, id: String) {
        val item = _downloads.value.find { it.id == id } ?: return
        if (item.status != DownloadStatus.SCHEDULED) return
        removeDownload(id)
        startDownload(context, item.url, item.threads, 0L)
    }

    fun pauseDownload(id: String) {
        jobs.remove(id)?.cancel()
        updateItem(id) {
            if (it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.CONNECTING || it.status == DownloadStatus.SCHEDULED) {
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
        DownloadForegroundService.start(appContext)
        val job = scope.launch {
            try {
                runDownloadWorkers(appContext, id, item.url, item.fileName, item.totalBytes, item.threads, tempFile)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                updateItem(id) {
                    it.copy(status = DownloadStatus.ERROR, speedBytesPerSec = 0L, errorMessage = e.message ?: "Resume fail thayu")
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
        val offsets = chunkProgress[id] ?: AtomicLongArray(threads).also { chunkProgress[id] = it }
        var initialSum = 0L
        for (i in 0 until offsets.length()) initialSum += offsets.get(i)
        val downloadedAtomic = AtomicLong(initialSum)

        val monitorJob = launch {
            var lastBytes = downloadedAtomic.get()
            var lastTime = System.currentTimeMillis()
            while (isActive) {
                delay(350)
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
                (0 until threads).map { idx ->
                    async(Dispatchers.IO) {
                        val start = idx * chunkSize
                        val end = if (idx == threads - 1) totalBytes - 1 else (idx + 1) * chunkSize - 1
                        var attempt = 0
                        while (isActive) {
                            val resumeFrom = start + offsets.get(idx)
                            if (resumeFrom > end) break
                            try {
                                val req = Request.Builder()
                                    .url(url)
                                    .header("User-Agent", UA)
                                    .header("Accept-Encoding", "identity")
                                    .header("Range", "bytes=$resumeFrom-$end")
                                    .build()
                                client.newCall(req).execute().use { resp ->
                                    if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
                                    val input = resp.body?.byteStream() ?: throw RuntimeException("Empty body")
                                    RandomAccessFile(tempFile, "rw").use { raf ->
                                        raf.seek(resumeFrom)
                                        val buf = ByteArray(64 * 1024)
                                        while (isActive) {
                                            val read = input.read(buf)
                                            if (read == -1) break
                                            raf.write(buf, 0, read)
                                            offsets.addAndGet(idx, read.toLong())
                                            downloadedAtomic.addAndGet(read.toLong())
                                        }
                                    }
                                }
                                break
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (e: Exception) {
                                attempt++
                                if (attempt >= 3) throw e
                                delay(1200L)
                            }
                        }
                    }
                }.awaitAll()
            } else {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", UA)
                    .header("Accept-Encoding", "identity")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
                    val input = resp.body?.byteStream() ?: throw RuntimeException("Empty body")
                    FileOutputStream(tempFile).use { fos ->
                        val buf = ByteArray(64 * 1024)
                        while (isActive) {
                            val read = input.read(buf)
                            if (read == -1) break
                            fos.write(buf, 0, read)
                            offsets.addAndGet(0, read.toLong())
                            downloadedAtomic.addAndGet(read.toLong())
                        }
                    }
                }
            }

            monitorJob.cancel()
            ensureActive()

            val exported = exportToPublicDownloads(appContext, tempFile, fileName)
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
                    savedPath = exported.displayPath,
                    savedUriString = exported.uriString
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
                .header("Accept-Encoding", "identity")
                .header("Range", "bytes=0-0")
                .build()
            client.newCall(rangeReq).execute().use { resp ->
                val finalUrl = resp.request.url.toString()
                val name = sanitizeFileName(URLUtil.guessFileName(finalUrl, resp.header("Content-Disposition"), resp.header("Content-Type")))
                if (resp.code == 206) {
                    val total = resp.header("Content-Range")?.substringAfterLast("/")?.toLongOrNull() ?: -1L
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

        try {
            val headReq = Request.Builder()
                .url(url)
                .head()
                .header("User-Agent", UA)
                .header("Accept-Encoding", "identity")
                .build()
            client.newCall(headReq).execute().use { resp ->
                val finalUrl = resp.request.url.toString()
                val name = sanitizeFileName(URLUtil.guessFileName(finalUrl, resp.header("Content-Disposition"), resp.header("Content-Type")))
                val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                val accepts = resp.header("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true
                return ProbeResult(finalUrl, name, len, accepts && len > 0)
            }
        } catch (_: Exception) {
        }

        val fallbackName = sanitizeFileName(URLUtil.guessFileName(url, null, null))
        return ProbeResult(url, fallbackName, -1L, false)
    }

    private fun exportToPublicDownloads(context: Context, source: File, fileName: String): ExportResult {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/NetBoost")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                resolver.openOutputStream(uri)?.use { out -> FileInputStream(source).use { inp -> inp.copyTo(out) } }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                return ExportResult("Downloads/NetBoost/$fileName", uri.toString())
            }
        }
        val destDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "NetBoost")
        if (!destDir.exists()) destDir.mkdirs()
        var destFile = File(destDir, fileName)
        if (destFile.exists()) {
            destFile = File(destDir, "${System.currentTimeMillis()}_$fileName")
        }
        FileInputStream(source).use { inp -> FileOutputStream(destFile).use { out -> inp.copyTo(out) } }
        return ExportResult("Downloads/NetBoost/${destFile.name}", null)
    }

    private fun sanitizeFileName(name: String): String {
        val clean = name.substringBefore("?").replace(Regex("[^a-zA-Z0-9._-]"), "_")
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

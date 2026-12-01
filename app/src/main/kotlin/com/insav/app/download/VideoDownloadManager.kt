package com.insav.app.download

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.insav.app.InsavApp
import com.insav.app.data.LocalStore
import com.insav.data.model.PlayStream
import com.insav.data.model.VideoCard
import com.insav.data.net.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Android 原生多线程离线下载管理器：
 * - 支持设置单任务并发连接线程数（4 / 8 / 16 / 32）与同时下载任务上限（1 / 2 / 3 / 5）
 * - 支持 HLS (M3U8) 多线程分片下载、Master 清单最高画质优选、AES-128-CBC 自动解密（含 GetAV .woff2 分片）
 * - 支持 MP4 直链 Range 4MB 多线程分块并发下载
 * - 分片独立原子落盘，支持随时暂停、断网恢复、重启续传（403/410 签名过期自动回源刷新线路）
 * - 下载完成后严格按番号命名保存（如 STAR-842.mp4 / STAR-842.ts），并在 Android 10+ 自动同步到系统公共目录 Download/INSAV/
 */
class VideoDownloadManager(
    private val context: Context,
    private val store: LocalStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()
    private val runningJobs = ConcurrentHashMap<String, Job>()

    val downloadsDir: File by lazy {
        val base = context.getExternalFilesDir("downloads") ?: File(context.filesDir, "downloads")
        base.apply { mkdirs() }
    }

    private val workRootDir: File by lazy {
        File(downloadsDir, ".work").apply { mkdirs() }
    }

    init {
        recoverInterruptedTasks()
    }

    private fun recoverInterruptedTasks() {
        synchronized(stateLock) {
            val current = store.downloads.value
            var changed = false
            val updated = current.map { task ->
                if (task.isActive) {
                    changed = true
                    task.copy(
                        status = DownloadStatus.PAUSED,
                        speedBytesPerSec = 0L,
                        error = "已暂停（已保留断点缓存，点击继续即可接着下）",
                        updatedAt = System.currentTimeMillis(),
                    )
                } else {
                    task
                }
            }
            if (changed) {
                store.saveDownloads(updated)
            }
        }
    }

    fun findTaskForVideo(site: String, id: String): DownloadTask? =
        store.downloads.value.firstOrNull { it.card.site == site && it.card.id == id }

    fun notifySettingsChanged() {
        scheduleNext()
    }

    fun enqueue(card: VideoCard, stream: PlayStream): DownloadTask {
        if (stream.type == "embed" || stream.type == "webview") {
            throw IllegalArgumentException("当前为网页嗅探线路，请先嗅探或选择 HLS/MP4 线路后再下载")
        }

        synchronized(stateLock) {
            val existing = findTaskForVideo(card.site, card.id)
            if (existing != null) {
                if (existing.isActive ||
                    (existing.status == DownloadStatus.COMPLETED && existing.filePath?.let { File(it).exists() } == true)
                ) {
                    return existing
                }
                return resumeInternal(existing.id, stream) ?: existing
            }

            val id = "dl_" + UUID.randomUUID().toString().replace("-", "").take(12)
            val now = System.currentTimeMillis()
            val newTask = DownloadTask(
                id = id,
                card = card,
                stream = stream,
                status = DownloadStatus.QUEUED,
                createdAt = now,
                updatedAt = now,
            )
            store.saveDownloads(listOf(newTask) + store.downloads.value)
            scheduleNext()
            return newTask
        }
    }

    fun pause(taskId: String) {
        synchronized(stateLock) {
            runningJobs.remove(taskId)?.cancel()
            updateTask(taskId) { task ->
                if (task.isActive) {
                    task.copy(
                        status = DownloadStatus.PAUSED,
                        speedBytesPerSec = 0L,
                        error = null,
                        updatedAt = System.currentTimeMillis(),
                    )
                } else {
                    task
                }
            }
        }
        scheduleNext()
    }

    fun pauseAll() {
        synchronized(stateLock) {
            runningJobs.values.forEach { it.cancel() }
            runningJobs.clear()
            val now = System.currentTimeMillis()
            val updated = store.downloads.value.map { task ->
                if (task.isActive) {
                    task.copy(
                        status = DownloadStatus.PAUSED,
                        speedBytesPerSec = 0L,
                        error = null,
                        updatedAt = now,
                    )
                } else {
                    task
                }
            }
            store.saveDownloads(updated)
        }
    }

    fun resume(taskId: String, overrideStream: PlayStream? = null) {
        synchronized(stateLock) {
            resumeInternal(taskId, overrideStream)
        }
        scheduleNext()
    }

    private fun resumeInternal(taskId: String, overrideStream: PlayStream?): DownloadTask? {
        val cur = store.downloads.value.firstOrNull { it.id == taskId } ?: return null
        if (cur.status == DownloadStatus.DOWNLOADING || cur.status == DownloadStatus.MERGING) {
            return cur
        }
        val resumed = cur.copy(
            stream = overrideStream ?: cur.stream,
            status = DownloadStatus.QUEUED,
            speedBytesPerSec = 0L,
            error = null,
            updatedAt = System.currentTimeMillis(),
        )
        replaceTask(resumed)
        scheduleNext()
        return resumed
    }

    fun delete(taskId: String) {
        var removedTask: DownloadTask? = null
        synchronized(stateLock) {
            runningJobs.remove(taskId)?.cancel()
            val cur = store.downloads.value
            removedTask = cur.firstOrNull { it.id == taskId }
            store.saveDownloads(cur.filterNot { it.id == taskId })
        }
        scope.launch {
            File(workRootDir, taskId).deleteRecursively()
            removedTask?.filePath?.let { path ->
                runCatching { File(path).delete() }
            }
        }
        scheduleNext()
    }

    private fun scheduleNext() {
        synchronized(stateLock) {
            val maxTasks = store.downloadSettings.value.maxConcurrentTasks.coerceIn(1, 8)
            if (runningJobs.size >= maxTasks) return

            val queuedList = store.downloads.value
                .filter { it.status == DownloadStatus.QUEUED && !runningJobs.containsKey(it.id) }
                .sortedBy { it.createdAt }

            var launchedAny = false
            for (candidate in queuedList) {
                if (runningJobs.size >= maxTasks) break
                val job = scope.launch {
                    runTask(candidate.id)
                }
                runningJobs[candidate.id] = job
                launchedAny = true
            }
            if (launchedAny || runningJobs.isNotEmpty()) {
                DownloadForegroundService.ensureRunning(context)
            }
        }
    }

    private suspend fun runTask(taskId: String) {
        updateTask(taskId) {
            it.copy(
                status = DownloadStatus.DOWNLOADING,
                error = null,
                speedBytesPerSec = 0L,
                updatedAt = System.currentTimeMillis(),
            )
        }

        try {
            val task = getTask(taskId) ?: return
            val isMp4Direct = task.stream.type.equals("mp4", ignoreCase = true) &&
                !task.stream.url.contains(".m3u8", ignoreCase = true) &&
                !task.stream.url.contains("index.txt", ignoreCase = true)

            if (isMp4Direct) {
                downloadDirectMp4Resumable(taskId, refreshedOnce = false)
            } else {
                downloadHlsResumable(taskId, refreshedOnce = false)
            }
        } catch (e: CancellationException) {
            updateTask(taskId) { cur ->
                if (cur.status == DownloadStatus.COMPLETED) cur
                else cur.copy(
                    status = DownloadStatus.PAUSED,
                    speedBytesPerSec = 0L,
                    error = null,
                    updatedAt = System.currentTimeMillis(),
                )
            }
        } catch (e: Exception) {
            updateTask(taskId) { cur ->
                val hint = if (cur.hasPartialProgress) "（已保存断点进度，点继续可接着下）" else ""
                cur.copy(
                    status = DownloadStatus.FAILED,
                    speedBytesPerSec = 0L,
                    error = "${e.message ?: "网络连接中断"}$hint",
                    updatedAt = System.currentTimeMillis(),
                )
            }
        } finally {
            runningJobs.remove(taskId)
            scheduleNext()
        }
    }

    private suspend fun tryRefreshStream(taskId: String): Boolean {
        val task = getTask(taskId) ?: return false
        return try {
            val detail = InsavApp.repo.detail(task.card.site, task.card.url)
            val playRes = InsavApp.repo.resolvePlay(task.card.site, detail)
            val candidates = playRes.streams.filter { it.type != "embed" && it.type != "webview" }
            if (candidates.isEmpty()) return false
            val matched = candidates.firstOrNull {
                (task.stream.quality != null && it.quality == task.stream.quality) ||
                    it.label == task.stream.label
            } ?: candidates.first()
            updateTask(taskId) { it.copy(stream = matched, updatedAt = System.currentTimeMillis()) }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun buildStreamRequest(
        url: String,
        stream: PlayStream,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Request {
        val baseHeaders = InsavApp.repo.headersForStream(stream)
        val b = Request.Builder()
            .url(url)
            .header("User-Agent", Http.userAgent)
        for ((k, v) in baseHeaders) b.header(k, v)
        for ((k, v) in extraHeaders) b.header(k, v)
        return b.build()
    }

    private class HttpStatusException(val code: Int, message: String) : Exception(message)

    private suspend fun fetchBytesWithRetry(
        url: String,
        stream: PlayStream,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Pair<ByteArray, String> {
        var lastErr: Exception? = null
        for (attempt in 1..MAX_RETRIES) {
            coroutineScope { ensureActive() }
            try {
                val req = buildStreamRequest(url, stream, extraHeaders)
                Http.client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw HttpStatusException(resp.code, "HTTP ${resp.code}")
                    }
                    val bytes = resp.body?.bytes() ?: ByteArray(0)
                    val finalUrl = resp.request.url.toString()
                    return bytes to finalUrl
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpStatusException) {
                if (e.code == 403 || e.code == 410) throw e
                lastErr = e
            } catch (e: Exception) {
                lastErr = e
            }
            if (attempt < MAX_RETRIES) {
                val isOverload = lastErr is HttpStatusException &&
                    ((lastErr as HttpStatusException).code in listOf(429, 502, 503, 504))
                val baseDelay = if (isOverload) {
                    (1800L * attempt).coerceAtMost(10_000L)
                } else {
                    (700L * attempt).coerceAtMost(4000L)
                }
                val jitter = (0..600).random().toLong()
                delay(baseDelay + jitter)
            }
        }
        throw lastErr ?: Exception("分片请求失败")
    }

    // ==================== MP4 直链多线程分块 / Range 断点续传 ====================

    private suspend fun downloadDirectMp4Resumable(taskId: String, refreshedOnce: Boolean) {
        val task = getTask(taskId) ?: return
        val workDir = File(workRootDir, taskId).apply { mkdirs() }

        val probeReq = buildStreamRequest(task.stream.url, task.stream, mapOf("Range" to "bytes=0-0"))
        var statusCode = 0
        var totalFromRange = 0L
        Http.client.newCall(probeReq).execute().use { resp ->
            statusCode = resp.code
            val cr = resp.header("Content-Range").orEmpty()
            val m = Regex("""bytes\s+\d+-\d+/(\d+)""", RegexOption.IGNORE_CASE).find(cr)
            if (m != null) {
                totalFromRange = m.groupValues[1].toLongOrNull() ?: 0L
            }
        }

        if ((statusCode == 403 || statusCode == 410) && !refreshedOnce) {
            if (tryRefreshStream(taskId)) {
                downloadDirectMp4Resumable(taskId, refreshedOnce = true)
                return
            }
        }

        if (statusCode == 206 && totalFromRange > MP4_CHUNK_SIZE) {
            downloadMp4ParallelChunks(taskId, totalFromRange, workDir)
            return
        }

        // 回退单流 Range 追加下载
        val currentTask = getTask(taskId) ?: return
        val partFile = File(workDir, "direct.part")
        var existing = if (partFile.exists()) partFile.length() else 0L
        val extra = if (existing > 0L) mapOf("Range" to "bytes=$existing-") else emptyMap()

        Http.client.newCall(buildStreamRequest(currentTask.stream.url, currentTask.stream, extra)).execute().use { resp ->
            if (resp.code == 416 && existing > 0L) {
                finalizeCompletedFile(taskId, partFile, ".mp4", "video/mp4", workDir)
                return
            }
            if (!resp.isSuccessful) throw Exception("上游返回 HTTP ${resp.code}")

            val isPartial = resp.code == 206 && existing > 0L
            if (!isPartial) existing = 0L

            val contentLen = resp.body?.contentLength()?.takeIf { it > 0L }
            val totalLen = contentLen?.let { existing + it } ?: currentTask.totalBytes
            val input = resp.body?.byteStream() ?: throw Exception("响应体为空")

            FileOutputStream(partFile, isPartial).use { out ->
                val buf = ByteArray(64 * 1024)
                var downloaded = existing
                var windowBytes = 0L
                var lastTick = System.currentTimeMillis()

                while (true) {
                    coroutineScope { ensureActive() }
                    val read = input.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    downloaded += read
                    windowBytes += read

                    val now = System.currentTimeMillis()
                    if (now - lastTick >= 900L) {
                        val speed = (windowBytes * 1000L) / (now - lastTick).coerceAtLeast(1L)
                        windowBytes = 0L
                        lastTick = now
                        val prog = if (totalLen != null && totalLen > 0L) {
                            ((downloaded * 99L) / totalLen).toInt().coerceIn(0, 99)
                        } else 0
                        updateTask(taskId) {
                            it.copy(
                                downloadedBytes = downloaded,
                                totalBytes = totalLen,
                                speedBytesPerSec = speed,
                                progress = prog,
                                updatedAt = now,
                            )
                        }
                    }
                }
            }
        }

        finalizeCompletedFile(taskId, partFile, ".mp4", "video/mp4", workDir)
    }

    private suspend fun downloadMp4ParallelChunks(taskId: String, totalBytes: Long, workDir: File) {
        val task = getTask(taskId) ?: return
        val totalChunks = ((totalBytes + MP4_CHUNK_SIZE - 1L) / MP4_CHUNK_SIZE).toInt()

        data class ChunkSpec(val index: Int, val start: Long, val end: Long, val expected: Long)

        val completedCounter = AtomicInteger(0)
        val downloadedCounter = AtomicLong(0L)
        val missing = ArrayList<ChunkSpec>()

        for (i in 0 until totalChunks) {
            val start = i.toLong() * MP4_CHUNK_SIZE
            val end = minOf(totalBytes - 1L, start + MP4_CHUNK_SIZE - 1L)
            val expected = end - start + 1L
            val f = File(workDir, segmentFileName(i))
            if (f.exists() && f.length() == expected) {
                completedCounter.incrementAndGet()
                downloadedCounter.addAndGet(expected)
            } else {
                missing.add(ChunkSpec(i, start, end, expected))
            }
        }

        updateTask(taskId) {
            it.copy(
                totalBytes = totalBytes,
                totalSegments = totalChunks,
                completedSegments = completedCounter.get(),
                downloadedBytes = downloadedCounter.get(),
                progress = ((downloadedCounter.get() * 98L) / totalBytes).toInt().coerceIn(0, 98),
            )
        }

        if (missing.isNotEmpty()) {
            val cursor = AtomicInteger(0)
            val windowBytes = AtomicLong(0L)
            var lastTick = System.currentTimeMillis()
            val tickMutex = Mutex()
            val threadCount = store.downloadSettings.value.threadCount.coerceIn(2, 32)
            val workerCount = minOf(threadCount, missing.size)

            coroutineScope {
                val workers = (0 until workerCount).map {
                    async(Dispatchers.IO) {
                        while (isActive) {
                            val idx = cursor.getAndIncrement()
                            if (idx >= missing.size) break
                            val spec = missing[idx]
                            val (bytes, _) = fetchBytesWithRetry(
                                url = task.stream.url,
                                stream = task.stream,
                                extraHeaders = mapOf("Range" to "bytes=${spec.start}-${spec.end}"),
                            )
                            ensureActive()
                            val segFile = File(workDir, segmentFileName(spec.index))
                            val tmpFile = File(workDir, "${segmentFileName(spec.index)}.tmp")
                            tmpFile.writeBytes(bytes)
                            tmpFile.renameTo(segFile)

                            val doneSegs = completedCounter.incrementAndGet()
                            val doneBytes = downloadedCounter.addAndGet(bytes.size.toLong())
                            val win = windowBytes.addAndGet(bytes.size.toLong())

                            val now = System.currentTimeMillis()
                            if (now - lastTick >= 900L && tickMutex.tryLock()) {
                                try {
                                    val elapsed = (now - lastTick).coerceAtLeast(1L)
                                    val speed = (win * 1000L) / elapsed
                                    windowBytes.addAndGet(-win)
                                    lastTick = now
                                    updateTask(taskId) { cur ->
                                        cur.copy(
                                            completedSegments = doneSegs,
                                            downloadedBytes = doneBytes,
                                            speedBytesPerSec = speed,
                                            progress = ((doneBytes * 98L) / totalBytes).toInt().coerceIn(0, 98),
                                            updatedAt = now,
                                        )
                                    }
                                } finally {
                                    tickMutex.unlock()
                                }
                            }
                        }
                    }
                }
                workers.awaitAll()
            }
        }

        updateTask(taskId) { it.copy(status = DownloadStatus.MERGING, progress = 99, speedBytesPerSec = 0L) }
        val mergedFile = File(workDir, "merged.mp4")
        concatSegments(workDir, totalChunks, hasInit = false, destFile = mergedFile)
        finalizeCompletedFile(taskId, mergedFile, ".mp4", "video/mp4", workDir)
    }

    // ==================== HLS (M3U8) 多线程分片解密断点续传 ====================

    private data class HlsKeySpec(
        val method: String = "NONE",
        val uri: String? = null,
        val iv: ByteArray? = null,
    )

    private data class HlsSegmentSpec(
        val index: Int,
        val seq: Int,
        val url: String,
        val key: HlsKeySpec,
    )

    private data class ParsedPlaylist(
        val initMapUrl: String?,
        val initMapKey: HlsKeySpec?,
        val segments: List<HlsSegmentSpec>,
    )

    private suspend fun downloadHlsResumable(taskId: String, refreshedOnce: Boolean) {
        val task = getTask(taskId) ?: return
        val workDir = File(workRootDir, taskId).apply { mkdirs() }

        val firstPair = try {
            fetchBytesWithRetry(task.stream.url, task.stream)
        } catch (e: HttpStatusException) {
            if (!refreshedOnce && (e.code == 403 || e.code == 410) && tryRefreshStream(taskId)) {
                downloadHlsResumable(taskId, refreshedOnce = true)
                return
            }
            throw e
        }

        var playlistText = firstPair.first.toString(Charsets.UTF_8)
        var baseUrl = firstPair.second

        if (playlistText.contains("#EXT-X-STREAM-INF")) {
            val bestVariant = pickBestVariantUrl(playlistText, baseUrl)
                ?: throw Exception("未能从 Master M3U8 中解析出有效清晰度流")
            val subPair = fetchBytesWithRetry(bestVariant, task.stream)
            playlistText = subPair.first.toString(Charsets.UTF_8)
            baseUrl = subPair.second
        }

        val parsed = parseMediaPlaylist(playlistText, baseUrl)
        val total = parsed.segments.size
        if (total == 0) throw Exception("M3U8 清单中未找到视频分片")

        val completedCounter = AtomicInteger(0)
        val downloadedCounter = AtomicLong(0L)
        val initFile = File(workDir, "init.bin")
        if (initFile.exists()) {
            downloadedCounter.addAndGet(initFile.length())
        }

        val missing = ArrayList<HlsSegmentSpec>()
        for (seg in parsed.segments) {
            val f = File(workDir, segmentFileName(seg.index))
            if (f.exists() && f.length() > 0L) {
                completedCounter.incrementAndGet()
                downloadedCounter.addAndGet(f.length())
            } else {
                missing.add(seg)
            }
        }

        updateTask(taskId) {
            it.copy(
                totalSegments = total,
                completedSegments = completedCounter.get(),
                downloadedBytes = downloadedCounter.get(),
                progress = ((completedCounter.get() * 97) / total).coerceIn(0, 97),
                updatedAt = System.currentTimeMillis(),
            )
        }

        val keyCache = ConcurrentHashMap<String, Deferred<ByteArray>>()

        suspend fun fetchAndDecrypt(
            scopeForKeys: CoroutineScope,
            url: String,
            keySpec: HlsKeySpec,
            seq: Int,
        ): ByteArray {
            val currentStream = getTask(taskId)?.stream ?: task.stream
            val (rawBytes, _) = fetchBytesWithRetry(url, currentStream)
            if (keySpec.method == "AES-128" && !keySpec.uri.isNullOrBlank()) {
                val keyDeferred = keyCache.computeIfAbsent(keySpec.uri) { keyUri ->
                    scopeForKeys.async(Dispatchers.IO) {
                        val (kb, _) = fetchBytesWithRetry(keyUri, currentStream)
                        if (kb.size != 16) throw Exception("AES-128 密钥长度异常 (${kb.size})")
                        kb
                    }
                }
                val keyBytes = try {
                    keyDeferred.await()
                } catch (e: Exception) {
                    keyCache.remove(keySpec.uri)
                    throw e
                }
                val ivBytes = keySpec.iv ?: buildSequenceIv(seq)
                return decryptAes128(rawBytes, keyBytes, ivBytes)
            }
            return rawBytes
        }

        try {
            coroutineScope {
                if (parsed.initMapUrl != null && !initFile.exists()) {
                    val initBytes = fetchAndDecrypt(
                        this,
                        parsed.initMapUrl,
                        parsed.initMapKey ?: HlsKeySpec(),
                        0,
                    )
                    val tmp = File(workDir, "init.bin.tmp")
                    tmp.writeBytes(initBytes)
                    tmp.renameTo(initFile)
                    downloadedCounter.addAndGet(initBytes.size.toLong())
                }

                if (missing.isNotEmpty()) {
                    val cursor = AtomicInteger(0)
                    val windowBytes = AtomicLong(0L)
                    var lastTick = System.currentTimeMillis()
                    val tickMutex = Mutex()
                    val threadCount = store.downloadSettings.value.threadCount.coerceIn(2, 32)
                    val workerCount = minOf(threadCount, missing.size)

                    val workers = (0 until workerCount).map {
                        async(Dispatchers.IO) {
                            while (isActive) {
                                val idx = cursor.getAndIncrement()
                                if (idx >= missing.size) break
                                val seg = missing[idx]
                                val plainBytes = fetchAndDecrypt(this@coroutineScope, seg.url, seg.key, seg.seq)
                                ensureActive()

                                val segFile = File(workDir, segmentFileName(seg.index))
                                val tmpFile = File(workDir, "${segmentFileName(seg.index)}.tmp")
                                tmpFile.writeBytes(plainBytes)
                                tmpFile.renameTo(segFile)

                                val doneSegs = completedCounter.incrementAndGet()
                                val doneBytes = downloadedCounter.addAndGet(plainBytes.size.toLong())
                                val win = windowBytes.addAndGet(plainBytes.size.toLong())

                                val now = System.currentTimeMillis()
                                if (now - lastTick >= 900L && tickMutex.tryLock()) {
                                    try {
                                        val elapsed = (now - lastTick).coerceAtLeast(1L)
                                        val speed = (win * 1000L) / elapsed
                                        windowBytes.addAndGet(-win)
                                        lastTick = now
                                        updateTask(taskId) { cur ->
                                            cur.copy(
                                                completedSegments = doneSegs,
                                                downloadedBytes = doneBytes,
                                                speedBytesPerSec = speed,
                                                progress = ((doneSegs * 97) / total).coerceIn(0, 97),
                                                updatedAt = now,
                                            )
                                        }
                                    } finally {
                                        tickMutex.unlock()
                                    }
                                }
                            }
                        }
                    }
                    workers.awaitAll()
                }
            }
        } catch (e: HttpStatusException) {
            // 中途分片签名 403/410 过期时，自动刷新流地址并无缝接着已落盘分片继续下载！
            if (!refreshedOnce && (e.code == 403 || e.code == 410) && tryRefreshStream(taskId)) {
                downloadHlsResumable(taskId, refreshedOnce = true)
                return
            }
            throw e
        }

        updateTask(taskId) {
            it.copy(status = DownloadStatus.MERGING, progress = 98, speedBytesPerSec = 0L)
        }

        val mergedTemp = File(workDir, "merged.bin")
        concatSegments(workDir, total, hasInit = initFile.exists(), destFile = mergedTemp)

        // 检测容器头：若为 fMP4 (ftyp) 则保存为 .mp4，否则保存为标准 MPEG-TS (.ts)
        val header = ByteArray(12)
        FileInputStream(mergedTemp).use { it.read(header) }
        val isMp4Box = String(header, 4, 4, Charsets.US_ASCII) == "ftyp"
        val ext = if (isMp4Box) ".mp4" else ".ts"
        val mime = if (isMp4Box) "video/mp4" else "video/mp2t"

        finalizeCompletedFile(taskId, mergedTemp, ext, mime, workDir)
    }

    private suspend fun concatSegments(workDir: File, totalSegments: Int, hasInit: Boolean, destFile: File) {
        val buf = ByteArray(128 * 1024)
        BufferedOutputStream(FileOutputStream(destFile), 256 * 1024).use { out ->
            fun appendOne(src: File) {
                BufferedInputStream(FileInputStream(src), 128 * 1024).use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            if (hasInit) {
                val init = File(workDir, "init.bin")
                if (init.exists()) appendOne(init)
            }
            for (i in 0 until totalSegments) {
                coroutineScope { ensureActive() }
                appendOne(File(workDir, segmentFileName(i)))
            }
            out.flush()
        }
    }

    /** 按番号分配最终文件名并同步导出至系统公共目录 Download/INSAV/ */
    private fun finalizeCompletedFile(
        taskId: String,
        sourceTempFile: File,
        ext: String,
        mimeType: String,
        workDir: File,
    ) {
        val task = getTask(taskId) ?: return
        val baseName = DownloadNaming.resolveBaseName(task.card)
        val dotExt = if (ext.startsWith(".")) ext else ".$ext"

        var candidateName = "$baseName$dotExt"
        var index = 2
        while (File(downloadsDir, candidateName).exists() && index < 1000) {
            candidateName = "$baseName ($index)$dotExt"
            index++
        }

        val finalFile = File(downloadsDir, candidateName)
        if (!sourceTempFile.renameTo(finalFile)) {
            sourceTempFile.copyTo(finalFile, overwrite = true)
            sourceTempFile.delete()
        }

        val publicDisplayPath = exportToPublicDownloads(finalFile, candidateName, mimeType)
        val finalSize = finalFile.length()

        updateTask(taskId) {
            it.copy(
                status = DownloadStatus.COMPLETED,
                progress = 100,
                downloadedBytes = finalSize,
                totalBytes = finalSize,
                speedBytesPerSec = 0L,
                fileName = candidateName,
                filePath = finalFile.absolutePath,
                publicPath = publicDisplayPath,
                mimeType = mimeType,
                error = null,
                updatedAt = System.currentTimeMillis(),
            )
        }

        workDir.deleteRecursively()
    }

    /** Android 10+ 零权限同步写入手机公共「Download/INSAV/<番号>.mp4|ts」，方便系统文件管理直接查看 */
    fun exportToPublicDownloads(sourceFile: File, displayName: String, mimeType: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return runCatching {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/INSAV")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(out, bufferSize = 256 * 1024)
                }
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            "Download/INSAV/$displayName"
        }.getOrNull()
    }

    // ==================== M3U8 与加密辅助函数 ====================

    private fun resolveUrl(raw: String, baseUrl: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        return runCatching { URI(baseUrl).resolve(trimmed).toString() }.getOrDefault(trimmed)
    }

    private fun parseAttributeList(attrText: String): Map<String, String> {
        val map = HashMap<String, String>()
        val re = Regex("""([A-Z0-9-]+)=("([^"]*)"|([^,]*))""", RegexOption.IGNORE_CASE)
        for (m in re.findAll(attrText)) {
            val key = m.groupValues[1].uppercase()
            val quoted = m.groups[3]?.value
            val unquoted = m.groups[4]?.value
            map[key] = quoted ?: unquoted.orEmpty()
        }
        return map
    }

    private fun pickBestVariantUrl(masterText: String, baseUrl: String): String? {
        val lines = masterText.lines()
        data class Variant(val height: Int, val bandwidth: Long, val url: String)
        val variants = ArrayList<Variant>()

        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                val attrs = parseAttributeList(line.removePrefix("#EXT-X-STREAM-INF:"))
                val bw = attrs["BANDWIDTH"]?.toLongOrNull()
                    ?: attrs["AVERAGE-BANDWIDTH"]?.toLongOrNull()
                    ?: 0L
                val height = attrs["RESOLUTION"]?.let { res ->
                    Regex("""(\d+)x(\d+)""", RegexOption.IGNORE_CASE).find(res)?.groupValues?.get(2)?.toIntOrNull()
                } ?: 0

                var j = i + 1
                while (j < lines.size) {
                    val next = lines[j].trim()
                    if (next.isEmpty()) {
                        j++
                        continue
                    }
                    if (!next.startsWith("#")) {
                        variants.add(Variant(height, bw, resolveUrl(next, baseUrl)))
                        i = j
                    }
                    break
                }
            }
            i++
        }
        return variants.sortedWith(compareByDescending<Variant> { it.height }.thenByDescending { it.bandwidth })
            .firstOrNull()?.url
    }

    private fun parseMediaPlaylist(playlistText: String, baseUrl: String): ParsedPlaylist {
        var mediaSeq = 0
        var currentKey = HlsKeySpec()
        var initMapUrl: String? = null
        var initMapKey: HlsKeySpec? = null
        val segments = ArrayList<HlsSegmentSpec>()

        for (rawLine in playlistText.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                mediaSeq = line.removePrefix("#EXT-X-MEDIA-SEQUENCE:").trim().toIntOrNull() ?: 0
                continue
            }

            if (line.startsWith("#EXT-X-KEY:")) {
                val attrs = parseAttributeList(line.removePrefix("#EXT-X-KEY:"))
                val method = (attrs["METHOD"] ?: "NONE").uppercase()
                currentKey = when {
                    method == "NONE" -> HlsKeySpec("NONE")
                    method == "AES-128" && !attrs["URI"].isNullOrBlank() -> HlsKeySpec(
                        method = "AES-128",
                        uri = resolveUrl(attrs["URI"]!!, baseUrl),
                        iv = parseIvHex(attrs["IV"]),
                    )
                    else -> throw Exception("暂不支持的 HLS 加密方式: $method")
                }
                continue
            }

            if (line.startsWith("#EXT-X-MAP:")) {
                val attrs = parseAttributeList(line.removePrefix("#EXT-X-MAP:"))
                val uri = attrs["URI"]
                if (!uri.isNullOrBlank() && initMapUrl == null) {
                    initMapUrl = resolveUrl(uri, baseUrl)
                    initMapKey = currentKey
                }
                continue
            }

            if (line.startsWith("#")) continue

            val seq = mediaSeq + segments.size
            segments.add(
                HlsSegmentSpec(
                    index = segments.size,
                    seq = seq,
                    url = resolveUrl(line, baseUrl),
                    key = currentKey,
                ),
            )
        }
        return ParsedPlaylist(initMapUrl, initMapKey, segments)
    }

    private fun parseIvHex(ivStr: String?): ByteArray? {
        if (ivStr.isNullOrBlank()) return null
        val clean = ivStr.trim().removePrefix("0x").removePrefix("0X").padStart(32, '0').takeLast(32)
        if (clean.length != 32) return null
        return runCatching {
            ByteArray(16) { idx ->
                clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
            }
        }.getOrNull()
    }

    private fun buildSequenceIv(seq: Int): ByteArray {
        val buf = ByteBuffer.allocate(16)
        buf.putLong(0L)
        buf.putLong(seq.toLong().coerceAtLeast(0L))
        return buf.array()
    }

    private fun decryptAes128(encrypted: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(encrypted)
    }

    private fun segmentFileName(index: Int): String =
        String.format("seg_%06d.bin", index)

    // ==================== 状态同步辅助 ====================

    private fun getTask(taskId: String): DownloadTask? =
        store.downloads.value.firstOrNull { it.id == taskId }

    private fun replaceTask(updated: DownloadTask) {
        synchronized(stateLock) {
            val list = store.downloads.value.toMutableList()
            val idx = list.indexOfFirst { it.id == updated.id }
            if (idx >= 0) {
                list[idx] = updated
                store.saveDownloads(list)
            }
        }
    }

    private inline fun updateTask(taskId: String, transform: (DownloadTask) -> DownloadTask) {
        synchronized(stateLock) {
            val list = store.downloads.value.toMutableList()
            val idx = list.indexOfFirst { it.id == taskId }
            if (idx >= 0) {
                list[idx] = transform(list[idx])
                store.saveDownloads(list)
            }
        }
    }

    companion object {
        private const val MAX_RETRIES = 8
        private const val MP4_CHUNK_SIZE = 4L * 1024L * 1024L
    }
}

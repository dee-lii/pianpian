package com.insav.app.download

import com.insav.data.model.JavCode
import com.insav.data.model.PlayStream
import com.insav.data.model.VideoCard
import kotlinx.serialization.Serializable

/**
 * 多线程离线下载设置
 */
@Serializable
data class DownloadSettings(
    /** 单个下载任务的并发连接/线程数 */
    val threadCount: Int = 8,
    /** 同时并行运行的下载任务上限 */
    val maxConcurrentTasks: Int = 2,
) {
    companion object {
        val THREAD_OPTIONS = listOf(4, 8, 16, 32)
        val TASK_OPTIONS = listOf(1, 2, 3, 5)
    }
}

@Serializable
enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    MERGING,
    PAUSED,
    COMPLETED,
    FAILED,
}

@Serializable
data class DownloadTask(
    val id: String,
    val card: VideoCard,
    val stream: PlayStream,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val progress: Int = 0, // 0 ~ 100
    val downloadedBytes: Long = 0L,
    val totalBytes: Long? = null,
    val speedBytesPerSec: Long = 0L,
    val completedSegments: Int = 0,
    val totalSegments: Int = 0,
    /** 最终保存的文件名（优先按番号命名，如 STAR-842.mp4 / STAR-842.ts） */
    val fileName: String? = null,
    /** 应用私有目录中的完整文件路径（供离线秒播） */
    val filePath: String? = null,
    /** 同步导出到系统公共目录 Download/INSAV/ 的提示路径或 MediaStore URI */
    val publicPath: String? = null,
    val mimeType: String? = null,
    val error: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val isActive: Boolean
        get() = status == DownloadStatus.QUEUED ||
            status == DownloadStatus.DOWNLOADING ||
            status == DownloadStatus.MERGING

    val hasPartialProgress: Boolean
        get() = progress > 0 || downloadedBytes > 0L || completedSegments > 0
}

object DownloadNaming {
    /**
     * 优先提取标准番号（如 STAR-842、FC2-PPV-123456）作为保存文件名，杜绝乱码文件名。
     * 若无番号（如欧美站点），使用清理掉非法字符的标题。
     */
    fun resolveBaseName(card: VideoCard): String {
        val code = JavCode.parse(card.id)?.full
            ?: JavCode.parse(card.title)?.full
            ?: JavCode.parse(card.url)?.full
        if (!code.isNullOrBlank()) {
            return code.replace(Regex("""[\\/:*?"<>|\r\n]+"""), "-").trim()
        }

        val cleanTitle = card.title
            .replace(Regex("""[\\/:*?"<>|\r\n\t]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(55)
        if (cleanTitle.isNotBlank()) return cleanTitle

        val cleanId = card.id
            .replace(Regex("""[^A-Za-z0-9_-]+"""), "-")
            .trim('-')
        return cleanId.ifBlank { "video" }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format("%.2f GB", bytes / gb)
            bytes >= mb -> String.format("%.1f MB", bytes / mb)
            bytes >= kb -> String.format("%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }
}

package com.insav.data.model

import kotlinx.serialization.Serializable

/**
 * 通用视频卡片（列表页条目）
 */
@Serializable
data class VideoCard(
    val site: String,            // supjav / perverzija / getav / javhd
    val id: String,              // 站点内唯一 ID（番号或数字）
    val title: String,
    val url: String,             // 详情页 URL
    val cover: String? = null,   // 封面图（可能需要 wsrv 代理）
    val duration: String? = null,
    val isPremium: Boolean = false,
)

/**
 * 详情页元数据
 */
@Serializable
data class VideoDetail(
    val card: VideoCard,
    val actresses: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val studio: String? = null,
    val releaseDate: String? = null,
    val description: String? = null,
    /** 直接嵌入的播放 iframe（部分站需要再跳一层） */
    val embedUrl: String? = null,
)

/**
 * 可播放流：一个详情可能返回多条线路/清晰度
 */
@Serializable
data class PlayStream(
    val label: String,           // "1080p" / "helvid · 签名直连" / "HLS"
    val url: String,
    val type: String = "hls",    // hls / mp4 / webview / embed
    val quality: Int? = null,
    val referer: String? = null, // 动态来源页 Referer（如 https://upload18.to/）
    val headers: Map<String, String> = emptyMap(), // 扩展请求头（LocalMediaServer / ExoPlayer 透传）
)

@Serializable
data class PlayResult(
    val site: String,
    val id: String,
    val streams: List<PlayStream>,
    val subtitleHint: String? = null,
)

/**
 * 分类页（列表分页模型）
 */
@Serializable
data class Category(
    val name: String,
    val url: String,
)

@Serializable
data class VideoPage(
    val cards: List<VideoCard>,
    val nextPage: String? = null,
    val currentPage: Int = 1,
    val totalPages: Int? = null,
)

/**
 * 演员页
 */
@Serializable
data class ActorInfo(
    val name: String,
    val url: String,
    val cover: String? = null,
    val videoCount: Int? = null,
)

/**
 * 番号解析（SupJav/JavHD 用于搜索）
 */
data class JavCode(val prefix: String, val number: String) {
    val full: String get() = "$prefix-$number"
    companion object {
        /** 从任意文本提取番号，如 "AST-039"、"SSIS 123"、"FC2-PPV-123456"。要求前后有边界，避免误判普通英文词 */
        fun parse(text: String): JavCode? {
            val upper = text.trim().uppercase()
            // 优先匹配 FC2-PPV-xxxxxx
            Regex("""(?:^|[^A-Z])(FC2)[\s_\-]?PPV[\s_\-]?(\d{4,8})(?![0-9])""").find(upper)?.let { m ->
                return JavCode("FC2-PPV", m.groupValues[2])
            }
            // 番号前缀通常是发行商代码：2-6 个大写字母 + '-' + 2-5 位数字，且前面不能是字母
            val m = Regex("""(?:^|[^A-Za-z])([A-Z]{2,6})[-_ ]?(\d{2,5})(?![0-9])""").find(upper) ?: return null
            val prefix = m.groupValues[1]
            val number = m.groupValues[2]
            // 排除常见普通单词误判
            val blacklist = setOf("HERE", "THE", "AND", "FOR", "WITH", "FROM", "THIS", "THAT", "WHAT", "WHEN")
            if (prefix in blacklist) return null
            return JavCode(prefix, number)
        }
    }
}

package com.insav.data.config

import kotlinx.serialization.Serializable

/**
 * 远程配置（对齐 iOS 版 insav.json schema 1）
 */
@Serializable
data class RemoteConfig(
    val schema: Int = 1,
    val notice: String = "",
    val update: UpdateInfo? = null,
    /** 4 组备用线路，key = "1".."4"，每项是替换后的源域名 */
    val hosts: Map<String, List<String>> = emptyMap(),
    /** 可选扩展字段（iOS 二进制里有：userAgent/paths/crypto/imageHosts/txtHosts/tokenSource/wumaDiscovery） */
    val userAgent: String? = null,
    val crypto: CryptoConfig? = null,
    val imageHosts: List<String> = emptyList(),
    val txtHosts: List<String> = emptyList(),
    val tokenSource: String? = null,
    val wumaSeedPages: List<String> = emptyList(),
    val wumaDiscovery: String? = null,
)

@Serializable
data class UpdateInfo(
    val version: String,
    val build: Int,
    val url: String,
    val notes: String = "",
)

@Serializable
data class CryptoConfig(
    val aesKey: String,
    val aesIVPrefix: String = "",
    val suffix: String = "",
    val signKey: String = "",
    val imgKey: String = "",
    val imgIV: String = "",
)

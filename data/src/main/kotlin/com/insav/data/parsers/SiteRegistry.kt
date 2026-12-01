package com.insav.data.parsers

import com.insav.data.model.*

/**
 * 统一站点门面：按 site 字符串路由到对应 parser。
 */
class SiteRegistry(
    val supjav: SupJavParser = SupJavParser(),
    val perverzija: PerverzijaParser = PerverzijaParser(),
    val javhd: JavhdParser = JavhdParser(),
    val getav: GetavParser = GetavParser(),
) {
    fun parser(site: String): Any = when (site) {
        "supjav" -> supjav
        "perverzija" -> perverzija
        "javhd" -> javhd
        "getav" -> getav
        else -> throw IllegalArgumentException("未知站点: $site")
    }

    /** 聚合搜索：所有站点并发搜索（调用方在协程里 wrap） */
    fun allSites(): List<String> = listOf("supjav", "perverzija", "javhd", "getav")
}

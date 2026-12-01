package com.insav.data

import com.insav.data.net.Http
import com.insav.data.net.Sites
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

/**
 * 在线冒烟测试：默认跳过，设置环境变量 INSAV_SMOKE=1 启用。
 *   INSAV_SMOKE=1 ./gradlew :data:testDebugUnitTest --tests "*OnlineSmokeTest*"
 *
 * 验证四站真实数据链路（列表 → 详情 → 播放）。
 */
class OnlineSmokeTest {

    private val repo = InsavRepository()

    @org.junit.jupiter.api.Test
    @EnabledIfEnvironmentVariable(named = "INSAV_SMOKE", matches = "1")
    fun supjavFullChain() = runBlocking {
        val page = repo.latest("supjav")
        check(page.cards.isNotEmpty()) { "supjav 列表为空" }
        val detail = repo.detail("supjav", page.cards.first().url)
        check(detail.embedUrl != null) { "supjav 无 embed" }
        val play = repo.resolvePlay("supjav", detail)
        check(play.streams.isNotEmpty()) { "supjav 无播放线路" }
        check(play.streams.first().url.contains("m3u8")) { "supjav 非 m3u8" }
    }

    @org.junit.jupiter.api.Test
    @EnabledIfEnvironmentVariable(named = "INSAV_SMOKE", matches = "1")
    fun javhdFullChain() = runBlocking {
        val page = repo.latest("javhd")
        check(page.cards.isNotEmpty()) { "javhd 列表为空" }
        val detail = repo.detail("javhd", page.cards.first().url)
        check(detail.embedUrl != null && detail.embedUrl!!.contains("player_api")) { "javhd 无 player_api" }
        val play = repo.resolvePlay("javhd", detail)
        check(play.streams.isNotEmpty()) { "javhd 无 sources" }
    }

    @org.junit.jupiter.api.Test
    @EnabledIfEnvironmentVariable(named = "INSAV_SMOKE", matches = "1")
    fun javhdSuggestions() {
        val body = Http.get(Sites.JAVHD + "/en/api/suggestions?q=SSIS&extended=1")
        check(body.contains("suggestions")) { "javhd suggestions 异常" }
    }

    @org.junit.jupiter.api.Test
    @EnabledIfEnvironmentVariable(named = "INSAV_SMOKE", matches = "1")
    fun perverzijaListAndDetail() = runBlocking {
        val page = repo.latest("perverzija")
        check(page.cards.isNotEmpty()) { "perverzija 列表为空" }
        val detail = repo.detail("perverzija", page.cards.first().url)
        check(detail.embedUrl != null && detail.embedUrl!!.contains("data=")) { "perverzija 无 xtremestream iframe" }
    }

    @org.junit.jupiter.api.Test
    @EnabledIfEnvironmentVariable(named = "INSAV_SMOKE", matches = "1")
    fun remoteConfigLoads() = runBlocking {
        val cfg = repo.loadConfig(force = true)
        check(cfg.schema >= 1) { "远程配置 schema 异常" }
    }
}

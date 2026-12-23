package top.yogiczy.mytv.ui.screens.leanback.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.yogiczy.mytv.data.repositories.iptv.EmptyIptvSourceException
import top.yogiczy.mytv.data.utils.HttpStatusException
import top.yogiczy.mytv.data.utils.InvalidSourceUrlException

class MainViewModelTest {
    @Test
    fun `same ready snapshot applies epg failure`() {
        val ready = LeanbackMainUiState.Ready()

        assertTrue(shouldApplyEpgFailure(ready, ready))
    }

    @Test
    fun `newer ready with same content does not apply stale epg failure`() {
        // 内容相同但不是同一份对象：中途又刷新了一次，新一轮的 Ready
        // 顶掉了旧快照，过期轮次的失败不能删当前正在用的节目单地址
        val ready = LeanbackMainUiState.Ready()
        val newerReady = LeanbackMainUiState.Ready()

        assertFalse(shouldApplyEpgFailure(newerReady, ready))
    }

    @Test
    fun `loading or error state does not apply epg failure`() {
        val ready = LeanbackMainUiState.Ready()

        assertFalse(shouldApplyEpgFailure(LeanbackMainUiState.Loading(), ready))
        assertFalse(shouldApplyEpgFailure(LeanbackMainUiState.Error("fail"), ready))
    }

    @Test
    fun `format error is not retried`() {
        // 地址格式错重试多少次都一样：报错立刻显示，不用等 10 次重试跑完
        assertFalse(
            shouldRetryLoadFailure(InvalidSourceUrlException("直播源地址格式不正确，请检查地址：x"))
        )
    }

    @Test
    fun `empty source error is not retried`() {
        // 直播源里没频道：拉到的内容解析前已写进缓存，重试读到的都是
        // 同一份缓存、解析出同样的 0 个频道，报错立刻显示
        assertFalse(
            shouldRetryLoadFailure(EmptyIptvSourceException("直播源里没有频道，请检查直播源链接"))
        )
        assertFalse(
            shouldRetryLoadFailure(
                EmptyIptvSourceException("精简后没有频道：该直播源里没有央视或卫视台，请关闭精简模式或换源")
            )
        )
    }

    @Test
    fun `network and other errors are still retried`() {
        assertTrue(shouldRetryLoadFailure(Exception("获取远程直播源失败，请检查网络连接")))
        // 其他 IllegalStateException（不是空源那个）照常重试
        assertTrue(shouldRetryLoadFailure(IllegalStateException("下载响应体为空")))
    }

    @Test
    fun `http 4xx errors are not retried`() {
        // 文件没了、没权限：地址本身的问题，重试多少次都一样
        assertFalse(shouldRetryLoadFailure(HttpStatusException(404, "服务器返回 404")))
        assertFalse(shouldRetryLoadFailure(HttpStatusException(403, "服务器返回 403")))
        assertFalse(shouldRetryLoadFailure(HttpStatusException(400, "服务器返回 400")))
        // 499 是 4xx 里最大的码值：5xx 从 500 开始，499 必须是不重试——
        // 把 code >= 500 这条边界从下边钉死（500 那边在下一个用例里断重试）
        assertFalse(shouldRetryLoadFailure(HttpStatusException(499, "服务器返回 499")))
    }

    @Test
    fun `http 5xx and transient 4xx are still retried`() {
        assertTrue(shouldRetryLoadFailure(HttpStatusException(500, "服务器返回 500")))
        assertTrue(shouldRetryLoadFailure(HttpStatusException(503, "服务器返回 503")))
        // 599 是 5xx 里最大的码值：把 code >= 500 这条边界从上边钉死——
        // 整个 5xx 段都重试，不只是抽查到的 500/503
        assertTrue(shouldRetryLoadFailure(HttpStatusException(599, "服务器返回 599")))
        // 408 超时、429 限流是服务器一时的问题，照常重试
        assertTrue(shouldRetryLoadFailure(HttpStatusException(408, "服务器返回 408")))
        assertTrue(shouldRetryLoadFailure(HttpStatusException(429, "服务器返回 429")))
    }

    @Test
    fun `failed url is removed from history only on deterministic errors`() {
        // 地址本身有问题（格式错、源里没频道、404）才删
        assertTrue(
            shouldRemoveFailedUrlFromHistory(
                InvalidSourceUrlException("直播源地址格式不正确，请检查地址：x")
            )
        )
        assertTrue(
            shouldRemoveFailedUrlFromHistory(
                EmptyIptvSourceException("直播源里没有频道，请检查直播源链接")
            )
        )
        assertTrue(
            shouldRemoveFailedUrlFromHistory(HttpStatusException(404, "服务器返回 404"))
        )
        // 网络抖一下、服务器一时出错：地址本身没问题，留着，下次还能从历史里点
        assertFalse(
            shouldRemoveFailedUrlFromHistory(Exception("获取远程直播源失败，请检查网络连接"))
        )
        assertFalse(shouldRemoveFailedUrlFromHistory(IllegalStateException("下载响应体为空")))
        assertFalse(shouldRemoveFailedUrlFromHistory(HttpStatusException(500, "服务器返回 500")))
    }

    @Test
    fun `foreground refresh is skipped within 15 minutes of last fetch`() {
        // 刚拉过就切出去、几秒回来不重复拉：上次拉取在 1 分钟前，
        // 回前台不触发
        val now = System.currentTimeMillis()

        assertFalse(shouldRefreshEpgOnForeground(now - 60_000L, now))
        assertFalse(shouldRefreshEpgOnForeground(now, now))
    }

    @Test
    fun `foreground refresh triggers after 15 minutes away`() {
        // 离开超过 15 分钟再回来：服务端文件可能已更新、缓存里的
        // 节目也可能已播完，重拉一次；从没成功拉过时也触发
        val now = System.currentTimeMillis()

        assertTrue(shouldRefreshEpgOnForeground(now - 16 * 60 * 1000L, now))
        assertTrue(shouldRefreshEpgOnForeground(now - 60 * 60 * 1000L, now))
        assertTrue(shouldRefreshEpgOnForeground(0L, now))
    }

    @Test
    fun `节目单每小时定时重拉只在前台真拉`() {
        // 退后台没人看，每小时下载+解析纯耗电耗网；回前台有
        // 15 分钟间隔补拉兜底，后台跳过不误事
        assertTrue(shouldRunScheduledEpgRefresh(isForeground = true))
        assertFalse(shouldRunScheduledEpgRefresh(isForeground = false))
    }

    @Test
    fun `auto refresh interval is one hour`() {
        // 每小时重拉一次：间隔常量本身锁死，改短会多耗流量、改长
        // 会让节目单停旧更久
        assertEquals(60 * 60 * 1000L, EPG_AUTO_REFRESH_INTERVAL_MS)
        assertEquals(15 * 60 * 1000L, EPG_FOREGROUND_REFRESH_MIN_INTERVAL_MS)
    }
}

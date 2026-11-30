package top.yogiczy.mytv.ui.screens.leanback.main.components

import androidx.media3.common.PlaybackException as Media3PlaybackException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import top.yogiczy.mytv.data.entities.Iptv
import top.yogiczy.mytv.data.entities.IptvGroup
import top.yogiczy.mytv.data.entities.IptvGroupList
import top.yogiczy.mytv.data.entities.IptvGroupList.Companion.iptvIdx
import top.yogiczy.mytv.data.entities.IptvList
import top.yogiczy.mytv.ui.screens.leanback.video.player.LeanbackVideoPlayer

class MainContentAutoRetuneTest {
    @Test
    fun `2004 耗尽后自动重调`() {
        assertTrue(
            shouldAutoRetuneAfterExhaustion(
                Media3PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            ),
        )
    }

    @Test
    fun `2001 和 2002 耗尽后自动重调`() {
        assertTrue(
            shouldAutoRetuneAfterExhaustion(
                Media3PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            ),
        )
        assertTrue(
            shouldAutoRetuneAfterExhaustion(
                Media3PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            ),
        )
    }

    @Test
    fun `BEHIND_LIVE_WINDOW 耗尽后自动重调`() {
        assertTrue(
            shouldAutoRetuneAfterExhaustion(
                Media3PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,
            ),
        )
    }

    @Test
    fun `解码错不自动重调`() {
        assertFalse(
            shouldAutoRetuneAfterExhaustion(
                Media3PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            ),
        )
    }

    @Test
    fun `解析错不自动重调——PARSING_MANIFEST_MALFORMED 不在重试之列`() {
        assertFalse(
            shouldAutoRetuneAfterExhaustion(
                Media3PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            ),
        )
    }

    @Test
    fun `容器损坏 3001 耗尽后自动重调——坏窗口分片损坏、重解析拿新节目单`() {
        // 2026-11-21 青海卫视：CDN 坏窗口里分片 HTTP 200、长度完整、
        // 但 PES 层损坏，播放器一个轨道都解析不出来、报 3001；列表本身
        // 没坏，重调前重解析拿新节目单、新分片大概率已干净；重调一次
        // 还坏就显示错误，不循环。码值锁死 3001：就是平板 logcat 里
        // 那个 ERROR_CODE_PARSING_CONTAINER_MALFORMED(3001)
        assertEquals(3001, Media3PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED)
        assertTrue(
            shouldAutoRetuneAfterExhaustion(
                Media3PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            ),
        )
    }

    @Test
    fun `解析错不自动重调——PARSING_CONTAINER_UNSUPPORTED 播放器层已试过三种容器`() {
        assertFalse(
            shouldAutoRetuneAfterExhaustion(
                Media3PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            ),
        )
    }

    @Test
    fun `加载超时耗尽后自动重调——冷启动第一次拉流慢撞上看门狗`() {
        // 看门狗 30 秒一到直接上报，播放器不做内部重试；冷启动第
        // 一次拉流慢（SCF 302 可达 10 秒 + 首个分片慢）很容易撞
        // 上，不重调就挂死、用户只能退出重进。重调一次（那时网络
        // 已热）大多能播起来；同一轮失败只重调一次，再失败就报错
        assertTrue(
            shouldAutoRetuneAfterExhaustion(
                LeanbackVideoPlayer.PlaybackException.LOAD_TIMEOUT.errorCode,
            ),
        )
    }

    @Test
    fun `断流不自动重调`() {
        assertFalse(
            shouldAutoRetuneAfterExhaustion(
                LeanbackVideoPlayer.PlaybackException.CUTOFF.errorCode,
            ),
        )
    }

    @Test
    fun `没有错误码时不自动重调`() {
        assertFalse(shouldAutoRetuneAfterExhaustion(null))
    }

    @Test
    fun `自动重调等 5 秒、不超过 10 秒上限`() {
        assertEquals(5000L, LeanbackMainContentState.AUTO_RETUNE_DELAY_MS)
        assertEquals(10000L, LeanbackMainContentState.AUTO_RETUNE_MAX_WAIT_MS)
        assertTrue(
            LeanbackMainContentState.AUTO_RETUNE_DELAY_MS <=
                LeanbackMainContentState.AUTO_RETUNE_MAX_WAIT_MS,
        )
        // 重解析的等待就是总上限减去固定等待：两段都封顶，总等待才
        // 真的不超过 10 秒
        assertEquals(5000L, LeanbackMainContentState.AUTO_RETUNE_RESOLVE_TIMEOUT_MS)
        assertEquals(
            LeanbackMainContentState.AUTO_RETUNE_MAX_WAIT_MS,
            LeanbackMainContentState.AUTO_RETUNE_DELAY_MS +
                LeanbackMainContentState.AUTO_RETUNE_RESOLVE_TIMEOUT_MS,
        )
    }

    // ---- 重解析带超时：等不到就用旧地址重调，不挂两分钟 ----

    @Test
    fun `重解析超时返回 null——等不到就用旧地址重调`() = runBlocking {
        val startedAt = System.currentTimeMillis()
        val result = resolveFreshChannelUrlBounded(
            this,
            { _, _, _ ->
                delay(10_000)
                "https://scf.example/new.m3u8"
            },
            Iptv(name = "河南卫视", urlList = listOf("https://old.example/a.m3u8")),
            0,
            null,
            timeoutMs = 100L,
        )
        assertNull(result)
        // 超时就截断等待：不会等满 10 秒才返回
        assertTrue(System.currentTimeMillis() - startedAt < 5000L)
    }

    @Test
    fun `重解析正常返回新地址`() = runBlocking {
        assertEquals(
            "https://scf.example/new.m3u8",
            resolveFreshChannelUrlBounded(
                this,
                { _, _, _ -> "https://scf.example/new.m3u8" },
                Iptv(name = "河南卫视", urlList = listOf("https://old.example/a.m3u8")),
                0,
                null,
                timeoutMs = 1000L,
            ),
        )
    }

    @Test
    fun `重解析普通异常返回 null——超时外的异常也走旧地址`() = runBlocking {
        assertNull(
            resolveFreshChannelUrlBounded(
                this,
                { _, _, _ -> throw RuntimeException("拉取失败") },
                Iptv(name = "河南卫视", urlList = listOf("https://old.example/a.m3u8")),
                0,
                null,
                timeoutMs = 1000L,
            ),
        )
    }

    @Test
    fun `重解析取消原样抛出——父任务取消不吞掉`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val deferred = async {
            resolveFreshChannelUrlBounded(
                this,
                { _, _, _ ->
                    entered.complete(Unit)
                    delay(Long.MAX_VALUE)
                    "https://scf.example/new.m3u8"
                },
                Iptv(name = "河南卫视", urlList = listOf("https://old.example/a.m3u8")),
                0,
                null,
                timeoutMs = 60_000L,
            )
        }
        entered.await()
        deferred.cancel()
        try {
            deferred.await()
            fail("取消信号被吞了：应抛 CancellationException 而不是返回 null")
        } catch (_: CancellationException) {
            // 预期：原样抛出
        }
    }

    // ---- 重解析：旧链接过期 → 新列表里找同台同线的新地址 ----

    @Test
    fun `重解析命中同名频道同线的新地址`() {
        val current = Iptv(
            name = "河南卫视",
            urlList = listOf("https://scf.example/ysp/henanws.m3u8"),
        )
        val fresh = IptvGroupList(
            listOf(
                IptvGroup(
                    name = "卫视",
                    iptvList = IptvList(
                        listOf(
                            Iptv(
                                name = "河南卫视",
                                urlList = listOf("https://scf.example/ysp/henanws.m3u8?v=2"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(
            "https://scf.example/ysp/henanws.m3u8?v=2",
            resolveFreshChannelUrl(current, 0, fresh),
        )
    }

    @Test
    fun `重解析按 channelName 兜底命中`() {
        val current = Iptv(
            name = "河南卫视",
            channelName = "henanws",
            urlList = listOf("https://scf.example/old.m3u8"),
        )
        val fresh = IptvGroupList(
            listOf(
                IptvGroup(
                    name = "卫视",
                    iptvList = IptvList(
                        listOf(
                            Iptv(
                                name = "河南卫视高清",
                                channelName = "henanws",
                                urlList = listOf("https://scf.example/new.m3u8"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(
            "https://scf.example/new.m3u8",
            resolveFreshChannelUrl(current, 0, fresh),
        )
    }

    @Test
    fun `重解析同名优先于 channelName 兜底`() {
        val current = Iptv(
            name = "河南卫视",
            channelName = "henanws",
            urlList = listOf("https://old.example/henanws.m3u8"),
        )
        val fresh = IptvGroupList(
            listOf(
                IptvGroup(
                    name = "卫视",
                    iptvList = IptvList(
                        listOf(
                            // 排在前面、只对上 channelName 的台不能抢走
                            // 后面同名台的线：先按 name 找、找不到才兜底
                            Iptv(
                                name = "河南卫视高清",
                                channelName = "henanws",
                                urlList = listOf("https://x.example/hd.m3u8"),
                            ),
                            Iptv(
                                name = "河南卫视",
                                channelName = "henanws",
                                urlList = listOf("https://x.example/sd.m3u8"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(
            "https://x.example/sd.m3u8",
            resolveFreshChannelUrl(current, 0, fresh),
        )
    }

    @Test
    fun `重调新地址只覆盖播放地址——频道对象不变、分组下标还在`() {
        val current = Iptv(
            name = "河南卫视",
            channelName = "henanws",
            urlList = listOf("https://old.example/henanws.m3u8"),
        )
        val groupList = IptvGroupList(
            listOf(
                IptvGroup(
                    name = "卫视",
                    iptvList = IptvList(
                        listOf(
                            Iptv(name = "江苏卫视", urlList = listOf("https://x.example/js.m3u8")),
                            current,
                        ),
                    ),
                ),
            ),
        )
        val overrides = mapOf((current to 0) to "https://new.example/henanws.m3u8")

        // 实际播放走新地址，但当前频道仍是分组列表里那个原对象：
        // 下标/台号/上下切台都按它查，换成改过 urlList 的副本会查不到
        assertEquals(
            "https://new.example/henanws.m3u8",
            playbackUrlFor(current, 0, overrides),
        )
        assertEquals(1, groupList.iptvIdx(current))
        // 没覆盖的线路仍走原地址
        assertEquals(
            "https://old.example/henanws.m3u8",
            playbackUrlFor(current, 0, emptyMap()),
        )
    }

    @Test
    fun `重解析新地址和旧地址一样也返回——河南卫视 SCF 地址重拉不变`() {
        val current = Iptv(
            name = "河南卫视",
            urlList = listOf("https://scf.example/ysp/henanws.m3u8"),
        )
        val fresh = IptvGroupList(
            listOf(
                IptvGroup(
                    name = "卫视",
                    iptvList = IptvList(
                        listOf(
                            Iptv(
                                name = "河南卫视",
                                urlList = listOf("https://scf.example/ysp/henanws.m3u8"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(
            "https://scf.example/ysp/henanws.m3u8",
            resolveFreshChannelUrl(current, 0, fresh),
        )
    }

    @Test
    fun `重解析找不到频道返回 null——走旧地址重调`() {
        val current = Iptv(
            name = "河南卫视",
            urlList = listOf("https://scf.example/old.m3u8"),
        )
        val fresh = IptvGroupList(
            listOf(
                IptvGroup(
                    name = "卫视",
                    iptvList = IptvList(
                        listOf(
                            Iptv(name = "江苏卫视", urlList = listOf("https://x.example/a.m3u8")),
                        ),
                    ),
                ),
            ),
        )
        assertNull(resolveFreshChannelUrl(current, 0, fresh))
    }

    @Test
    fun `重解析下标越界返回 null——新列表里这台的线变少了`() {
        val current = Iptv(
            name = "河南卫视",
            urlList = listOf(
                "https://scf.example/line0.m3u8",
                "https://scf.example/line1.m3u8",
            ),
        )
        val fresh = IptvGroupList(
            listOf(
                IptvGroup(
                    name = "卫视",
                    iptvList = IptvList(
                        listOf(
                            Iptv(
                                name = "河南卫视",
                                urlList = listOf("https://scf.example/line0.m3u8"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertNull(resolveFreshChannelUrl(current, 1, fresh))
    }

    @Test
    fun `重解析同名频道先认同组——别组同名台不抢线`() {
        val current = Iptv(
            name = "CCTV-1",
            channelName = "cctv1",
            urlList = listOf("https://old.example/cctv1-a.m3u8"),
        )
        val fresh = IptvGroupList(
            listOf(
                IptvGroup(
                    name = "央视",
                    iptvList = IptvList(
                        listOf(
                            Iptv(
                                name = "CCTV-1",
                                channelName = "cctv1",
                                urlList = listOf("https://a.example/cctv1.m3u8"),
                            ),
                        ),
                    ),
                ),
                IptvGroup(
                    name = "卫视",
                    iptvList = IptvList(
                        listOf(
                            Iptv(
                                name = "CCTV-1",
                                channelName = "cctv1",
                                urlList = listOf("https://b.example/cctv1.m3u8"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        // 不传分组名是老行为：全表 firstOrNull 拿到央视那条
        assertEquals("https://a.example/cctv1.m3u8", resolveFreshChannelUrl(current, 0, fresh))
        // 传了分组名就只在同组里找，不会被别组同名台抢走
        assertEquals(
            "https://b.example/cctv1.m3u8",
            resolveFreshChannelUrl(current, 0, fresh, "卫视"),
        )
        assertEquals(
            "https://a.example/cctv1.m3u8",
            resolveFreshChannelUrl(current, 0, fresh, "央视"),
        )
    }

    @Test
    fun `重解析分组名不在新列表里回退全局`() {
        val current = Iptv(
            name = "CCTV-1",
            channelName = "cctv1",
            urlList = listOf("https://old.example/cctv1.m3u8"),
        )
        val fresh = IptvGroupList(
            listOf(
                IptvGroup(
                    name = "其他",
                    iptvList = IptvList(
                        listOf(
                            Iptv(
                                name = "CCTV-1",
                                channelName = "cctv1",
                                urlList = listOf("https://x.example/cctv1.m3u8"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(
            "https://x.example/cctv1.m3u8",
            resolveFreshChannelUrl(current, 0, fresh, "央视"),
        )
    }

    @Test
    fun `重解析组内按 channelName 兜底——不越组找同名台`() {
        val current = Iptv(
            name = "河南卫视",
            channelName = "henanws",
            urlList = listOf("https://old.example/henanws.m3u8"),
        )
        val fresh = IptvGroupList(
            listOf(
                IptvGroup(
                    name = "央视",
                    iptvList = IptvList(
                        listOf(
                            Iptv(
                                name = "河南卫视",
                                channelName = "other",
                                urlList = listOf("https://a.example/henanws.m3u8"),
                            ),
                        ),
                    ),
                ),
                IptvGroup(
                    name = "卫视",
                    iptvList = IptvList(
                        listOf(
                            Iptv(
                                name = "河南卫视高清",
                                channelName = "henanws",
                                urlList = listOf("https://b.example/henanws.m3u8"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(
            "https://b.example/henanws.m3u8",
            resolveFreshChannelUrl(current, 0, fresh, "卫视"),
        )
    }

    @Test
    fun `retuneUrl 有新地址用新地址`() {
        assertEquals(
            "https://scf.example/new.m3u8",
            retuneUrl("https://scf.example/old.m3u8", "https://scf.example/new.m3u8"),
        )
    }

    @Test
    fun `retuneUrl 解析失败用旧地址——null 和空串都回退`() {
        assertEquals(
            "https://scf.example/old.m3u8",
            retuneUrl("https://scf.example/old.m3u8", null),
        )
        assertEquals(
            "https://scf.example/old.m3u8",
            retuneUrl("https://scf.example/old.m3u8", ""),
        )
    }

    // ---- 重解析：取消信号原样抛出，不吞掉 ----

    @Test
    fun `重解析解析中取消原样抛出——不吞 CancellationException`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val deferred = async {
            defaultResolveFreshChannelUrl(
                Iptv(name = "河南卫视", urlList = listOf("https://old.example/a.m3u8")),
                0,
                fetch = {
                    entered.complete(Unit)
                    delay(Long.MAX_VALUE)
                    IptvGroupList(emptyList())
                },
            )
        }
        entered.await()
        deferred.cancel()
        try {
            deferred.await()
            fail("取消信号被吞了：应抛 CancellationException 而不是返回 null")
        } catch (_: CancellationException) {
            // 预期：原样抛出
        }
    }

    @Test
    fun `重解析普通异常返回 null——取消除外`() = runBlocking {
        assertNull(
            defaultResolveFreshChannelUrl(
                Iptv(name = "河南卫视", urlList = listOf("https://old.example/a.m3u8")),
                0,
                fetch = { throw RuntimeException("拉取失败") },
            ),
        )
    }
}

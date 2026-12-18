package top.yogiczy.mytv.data.repositories

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import top.yogiczy.mytv.AppGlobal
import java.io.File

class FileCacheRepositoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class TestCacheRepo(fileName: String) : FileCacheRepository(fileName) {
        suspend fun load(cacheTime: Long, refreshOp: suspend () -> String) =
            getOrRefresh(cacheTime, refreshOp = refreshOp)

        suspend fun loadValidated(
            cacheTime: Long,
            validate: suspend (String) -> Boolean,
            refreshOp: suspend () -> String,
        ) = getOrRefresh(cacheTime, validate, refreshOp = refreshOp)

        suspend fun cached() = getCachedData()

        suspend fun loadKeyed(cacheTime: Long, cacheKey: String, refreshOp: suspend () -> String) =
            getOrRefresh(cacheTime, cacheKey = cacheKey, refreshOp = refreshOp)

        suspend fun cachedKeyed(cacheKey: String) = getCachedData(cacheKey)
    }

    @Before
    fun setUp() {
        AppGlobal.cacheDir = tempFolder.root
    }

    @Test
    fun `refresh writes complete data that reads back`() = runBlocking {
        val repo = TestCacheRepo("test.txt")

        repo.load(0) { "hello cache" }

        assertEquals("hello cache", repo.cached())
    }

    @Test
    fun `fresh cache is returned without refreshing`() = runBlocking {
        val repo = TestCacheRepo("test.txt")
        repo.load(0) { "fresh data" }

        // 缓存刚写好、还在有效期内：不应再调刷新操作，直接用缓存；
        // 这档是直播源加载用的那条路（IptvRepository 按 SP.iptvSourceCacheTime
        // 传有效期），过期判断一坏、每次加载都会重新下载直播源
        var refreshAttempted = false
        val result = repo.load(60_000) {
            refreshAttempted = true
            "new data"
        }

        assertEquals("fresh data", result)
        assertFalse(refreshAttempted)
    }

    @Test
    fun `refresh failure reuses stale cache read at start`() = runBlocking {
        val repo = TestCacheRepo("test.txt")
        repo.load(0) { "stale but usable" }

        // 缓存已过期（cacheTime 为 0 一律过期），刷新又失败：应直接
        // 拿开头读到的那份旧缓存顶上，而不是再读一遍磁盘
        val result = repo.load(0) { throw RuntimeException("network down") }

        assertEquals("stale but usable", result)
    }

    @Test
    fun `cancelled refresh propagates cancellation instead of reusing stale cache`() = runBlocking {
        val repo = TestCacheRepo("test.txt")
        repo.load(0) { "stale but usable" }

        // 刷新中途被取消：取消异常不能被当成普通刷新失败、拿旧缓存
        // 顶上——调用方要按取消处理；没这行守卫时这里会悄悄返回
        // 旧缓存，等于把一次取消记成成功加载
        try {
            repo.load(0) { throw CancellationException("cancelled") }
            org.junit.Assert.fail("取消时应原样抛 CancellationException")
        } catch (ex: CancellationException) {
            assertEquals("cancelled", ex.message)
        }
    }

    @Test
    fun `refresh failure without cache still throws`() = runBlocking {
        val repo = TestCacheRepo("test.txt")

        try {
            repo.load(0) { throw RuntimeException("network down") }
            org.junit.Assert.fail("没有旧缓存时刷新失败应抛错")
        } catch (ex: RuntimeException) {
            assertEquals("network down", ex.message)
        }
    }

    @Test
    fun `refresh returning blank reuses stale cache and leaves it intact`() = runBlocking {
        val repo = TestCacheRepo("test.txt")
        repo.load(0) { "stale but usable" }

        // 服务器回 200 空体不抛错：空结果不算刷新成功，应按刷新失败
        // 走旧缓存顶上，而不是把好缓存盖成空
        val result = repo.load(0) { "" }

        assertEquals("stale but usable", result)
        assertEquals("stale but usable", repo.cached())
    }

    @Test
    fun `refresh returning blank without cache throws and writes nothing`() = runBlocking {
        val repo = TestCacheRepo("test.txt")

        try {
            repo.load(0) { "   " }
            org.junit.Assert.fail("没有旧缓存时刷新回空串应抛错")
        } catch (ex: Exception) {
            assertEquals("刷新结果为空", ex.message)
        }
        assertEquals(null, repo.cached())
    }

    @Test
    fun `unreadable cache file reads as no cache`() = runBlocking {
        val repo = TestCacheRepo("test.txt")
        // 缓存位置上是个目录：exists() 为真、readText() 抛错，模拟换源
        // 清缓存正好撞上另一路正在读缓存
        assertTrue(tempFolder.newFolder("test.txt").isDirectory)

        assertEquals(null, repo.cached())
    }

    @Test
    fun `unreadable cache does not block refresh attempt`() = runBlocking {
        val repo = TestCacheRepo("test.txt")
        assertTrue(tempFolder.newFolder("test.txt").isDirectory)

        var refreshAttempted = false
        try {
            // 读缓存失败不应拦住刷新：刷新操作必须跑一次；写缓存会因
            // 目录占位失败而抛错（那是另一回事），这里只断言刷新跑过
            repo.load(0) {
                refreshAttempted = true
                "fresh data"
            }
        } catch (_: Exception) {
            // 写缓存失败时抛错是预期内的，不影响本用例的断言
        }

        assertTrue(refreshAttempted)
    }

    @Test
    fun `concurrent refreshes never leave mixed content`() = runBlocking {
        val repo = TestCacheRepo("test.txt")
        // 每个刷新写 200KB 的单一字符：直接 writeText 并发写会交叉
        // 成混合内容；原子改名只会留下一份完整的
        val payloads = List(20) { i -> (('a' + i).toChar()).toString().repeat(200_000) }

        payloads.map { payload ->
            launch { repo.load(0) { payload } }
        }.forEach { it.join() }

        val cached = repo.cached()
        assertTrue(cached != null && cached in payloads)
    }

    @Test
    fun `successful write leaves no temp files`() = runBlocking {
        val repo = TestCacheRepo("test.txt")
        repo.load(0) { "hello cache" }

        assertEquals("hello cache", repo.cached())
        // 临时文件是随机名（test.txt_xxx.tmp），只断言目录里没有 .tmp 残留
        assertTrue(tempFolder.root.listFiles()?.none { it.name.endsWith(".tmp") } == true)
    }

    @Test
    fun `overwrite replaces content`() = runBlocking {
        val repo = TestCacheRepo("test.txt")
        repo.load(0) { "old" }
        repo.load(0) { "new" }

        assertEquals("new", repo.cached())
    }

    @Test
    fun `failed write leaves no temp files`() = runBlocking {
        val repo = TestCacheRepo("test.txt")
        // 缓存位置上是个目录：写临时文件能成功、改名失败走回退直接写、
        // 直接写也失败抛错；三条路都不应留下临时文件
        assertTrue(tempFolder.newFolder("test.txt").isDirectory)

        // 写缓存失败不能丢掉刚拉到的新数据：原先把写盘异常当刷新
        // 失败抛出去（或退回旧缓存），存储满时源永远更新不了还误导
        // 查网络；现在只记日志、照常返回新数据
        assertEquals("fresh data", repo.load(0) { "fresh data" })

        assertTrue(tempFolder.root.listFiles()?.none { it.name.endsWith(".tmp") } == true)
        assertTrue(java.io.File(tempFolder.root, "test.txt").isDirectory)
    }

    @Test
    fun `refresh failure picks up cache written during refresh`() = runBlocking {
        val repo = TestCacheRepo("test.txt")
        // 开头没有缓存；刷新操作里另一路并发刷新刚把新缓存写好、随后刷新失败：
        // 应捡回那份新写好的缓存，而不是抛错——没有这行再读，开头没读到
        // 东西时这里会直接把刷新失败抛出去
        val result = repo.load(0) {
            File(tempFolder.root, "test.txt").writeText("concurrent fresh data")
            throw RuntimeException("network down")
        }

        assertEquals("concurrent fresh data", result)
        assertEquals("concurrent fresh data", repo.cached())
    }

    @Test
    fun `invalid refreshed content does not poison cache and stale wins`() = runBlocking {
        val repo = TestCacheRepo("test.txt")
        repo.load(0) { "good data" }

        // 源站回 200 坏内容（校验不过）：不写缓存、旧缓存顶上，
        // 下次加载还会真去重新拉，不会 24 小时读同一份坏内容
        val result = repo.loadValidated(0, validate = { it == "good data" }) { "<html>error</html>" }

        assertEquals("good data", result)
        assertEquals("good data", repo.cached())
    }

    @Test
    fun `invalid refreshed content without stale cache throws`() = runBlocking {
        val repo = TestCacheRepo("test.txt")

        try {
            repo.loadValidated(0, validate = { false }) { "<html>error</html>" }
            org.junit.Assert.fail("无旧缓存且刷新内容不合法时应抛错")
        } catch (_: Exception) {
            // 预期内：坏内容不进缓存、也没有旧数据可顶
        }
        assertEquals(null, repo.cached())
    }

    @Test
    fun `cache with future mtime is expired`() = runBlocking {
        val repo = TestCacheRepo("test.txt")
        repo.load(0) { "old data" }
        // 电视时钟错乱时写下的缓存 mtime 在未来：原先永远判不过期，
        // 连 cacheTime 为 0 的"永远刷新"都失效
        File(tempFolder.root, "test.txt")
            .setLastModified(System.currentTimeMillis() + 3_600_000)

        assertEquals("new data", repo.load(60_000) { "new data" })
    }

    @Test
    fun `cache bound to source is not reused for another source`() = runBlocking {
        val repo = TestCacheRepo("test.txt")
        repo.loadKeyed(0, "https://a.example/list.m3u") { "source A data" }

        // 换源后缓存还在有效期内：原先直接沿用旧源数据不刷新；
        // 绑了源地址后对不上，必须重新拉新源
        var refreshAttempted = false
        val result = repo.loadKeyed(60_000, "https://b.example/list.m3u") {
            refreshAttempted = true
            "source B data"
        }

        assertEquals("source B data", result)
        assertTrue(refreshAttempted)
        assertEquals("source B data", repo.cachedKeyed("https://b.example/list.m3u"))
        assertEquals(null, repo.cachedKeyed("https://a.example/list.m3u"))
    }

    @Test
    fun `refresh failure does not fall back to another source cache`() = runBlocking {
        val repo = TestCacheRepo("test.txt")
        repo.loadKeyed(0, "https://a.example/list.m3u") { "source A data" }

        // 新源拉取失败时不能拿旧源缓存顶上：那是别的源的频道单，
        // 显示出来只会误导；没有同源旧缓存就如实抛错
        try {
            repo.loadKeyed(0, "https://b.example/list.m3u") {
                throw RuntimeException("network down")
            }
            org.junit.Assert.fail("别源缓存不能顶上，应抛错")
        } catch (ex: RuntimeException) {
            assertEquals("network down", ex.message)
        }
    }

    @Test
    fun `legacy cache without source header is accepted once`() = runBlocking {
        val repo = TestCacheRepo("test.txt")
        // 旧版本写的无头缓存认一次：升级后源临时挂了还能看旧频道单，
        // 不必第一次加载就必须联网；被刷新覆盖后就带头绑源了
        File(tempFolder.root, "test.txt").writeText("legacy data")

        assertEquals("legacy data", repo.cachedKeyed("https://a.example/list.m3u"))
        assertEquals("legacy data", repo.cached())
        repo.loadKeyed(0, "https://a.example/list.m3u") { "fresh data" }
        assertEquals(null, repo.cachedKeyed("https://b.example/list.m3u"))
    }

    @Test
    fun `encode and decode cache data round trip`() {
        val encoded = encodeCacheData("https://a.example/list.m3u?token=secret", "body\nline2")
        // 源地址只存哈希，带 token 的地址不落盘明文
        assertFalse(encoded.contains("secret"))
        assertEquals("body\nline2", decodeCacheData("https://a.example/list.m3u?token=secret", encoded))
        assertEquals(null, decodeCacheData("https://b.example/list.m3u", encoded))
        // 不绑源读法剥掉文件头，正文不带头泄出去
        assertEquals("body\nline2", decodeCacheData(null, encoded))
        assertEquals("plain", encodeCacheData(null, "plain"))
        assertEquals(null, decodeCacheData("k", null))
    }

    @Test
    fun `isCacheExpired covers zero cache time and future mtime`() {
        val now = 1_000_000L
        assertTrue(isCacheExpired(now, now, 0))
        assertTrue(isCacheExpired(now, now + 1, 60_000))
        assertTrue(isCacheExpired(now, now - 60_000, 60_000))
        assertFalse(isCacheExpired(now, now - 59_999, 60_000))
    }
}

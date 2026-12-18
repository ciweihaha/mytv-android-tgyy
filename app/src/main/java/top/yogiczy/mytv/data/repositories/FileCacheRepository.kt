package top.yogiczy.mytv.data.repositories

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yogiczy.mytv.AppGlobal
import top.yogiczy.mytv.utils.Logger
import top.yogiczy.mytv.utils.readTextLimited
import java.io.File
import java.security.MessageDigest

/**
 * 用于将数据缓存至本地
 */
abstract class FileCacheRepository(
    private val fileName: String,
) {
    companion object {
        private const val MAX_CACHE_BYTES = 64L * 1024 * 1024
    }

    private val log = Logger.create(javaClass.simpleName)
    private fun getCacheFile() = File(AppGlobal.cacheDir, fileName)

    private suspend fun getCacheData(cacheKey: String? = null): String? = withContext(Dispatchers.IO) {
        val file = getCacheFile()
        if (!file.exists()) return@withContext null
        // 读不到就按无缓存处理：换源时清缓存（删文件）可能正好撞上另一路
        // 正在读缓存，exists() 与 readText() 之间文件被删会抛错；读失败
        // 不是数据问题，不应让整次加载失败——返回 null 走刷新那条路，
        // 刷新失败的兜底里还会再读一次旧缓存
        try {
            // 封顶读：缓存被写坏/换成超大文件时按无缓存处理，
            // 不能无上限整份读进内存（节目单缓存真实量级几 MB）
            decodeCacheData(cacheKey, file.readTextLimited(MAX_CACHE_BYTES))
        } catch (ex: Exception) {
            log.w("读取缓存失败，按无缓存处理", ex)
            null
        }
    }

    /**
     * 只读本地缓存，不触发刷新：供"未到刷新时间点"等场景直接用旧数据
     */
    protected suspend fun getCachedData(cacheKey: String? = null): String? = getCacheData(cacheKey)

    /**
     * 缓存文件的最后修改时间：供调用方判断缓存是否当天有效，不用为此再读一遍文件
     */
    protected fun getCacheLastModified(): Long = getCacheFile().lastModified()

    private suspend fun setCacheData(data: String, cacheKey: String? = null) = withContext(Dispatchers.IO) {
        val stored = encodeCacheData(cacheKey, data)
        val file = getCacheFile()
        // 原子写：先写唯一临时文件再改名，写一半被杀也不会留下截断的
        // 缓存；否则下次加载读到半截数据，解析失败要等缓存过期才恢复
        // （第 67 轮只在 EPG 解码层做了容错，这里是根因，三个缓存
        // iptv.txt / epg.json / epg.xml 一起受益）。临时文件名唯一，
        // 并发刷新也不会往同一个文件里交叉写，最后改名的那个胜出，
        // 文件永远是完整的
        val tempFile = File.createTempFile("${file.name}_", ".tmp", file.parentFile)
        try {
            tempFile.writeText(stored)
            if (!tempFile.renameTo(file)) {
                // 改名失败时回退到直接写（至少新数据能落盘）
                tempFile.delete()
                file.writeText(stored)
            }
        } catch (ex: Exception) {
            tempFile.delete()
            throw ex
        }
    }

    protected suspend fun getOrRefresh(
        cacheTime: Long,
        validate: suspend (String) -> Boolean = { true },
        cacheKey: String? = null,
        refreshOp: suspend () -> String,
    ): String {
        return getOrRefresh(
            { lastModified, _ ->
                isCacheExpired(System.currentTimeMillis(), lastModified, cacheTime)
            },
            validate,
            cacheKey,
            refreshOp,
        )
    }

    open fun clearCache() {
        try {
            getCacheFile().delete()
        } catch (ex: Exception) {
            // 别只 printStackTrace：失败只进 logcat stderr，应用内的
            // 日志历史里看不到，用户反馈“清缓存没反应”时无据可查
            log.w("清除缓存失败", ex)
        }
    }

    protected suspend fun getOrRefresh(
        isExpired: (lastModified: Long, cacheData: String?) -> Boolean,
        validate: suspend (String) -> Boolean = { true },
        cacheKey: String? = null,
        refreshOp: suspend () -> String,
    ): String {
        // 开头读到的旧缓存先记下来：过期时下面要丢掉它、刷新失败时又要
        // 拿它顶上。原先失败时重新从磁盘读一整遍，节目单 epg.json /
        // epg.xml 动辄几百 KB 到几 MB，白白多一次大文件读；现在直接
        // 用开头那份。只有开头没读到东西时才再读一次——并发的另一路
        // 刷新可能刚把文件写好，那份新的完整缓存仍值得捡回来
        val cachedData = getCacheData(cacheKey)
        var data = cachedData

        if (isExpired(getCacheFile().lastModified(), data)) {
            data = null
        }

        if (data.isNullOrBlank()) {
            try {
                val refreshed = refreshOp()
                // 空结果不算刷新成功：服务器回 200 空体时不抛错，原先
                // 会把好缓存直接盖成空，旧数据再也拿不回来；现在按刷
                // 新失败走，下面的旧缓存顶上。三个调用点（直播源原文、
                // 节目单原文、节目单解析结果）里空串都不是合法数据：
                // 直播源空串解析出 0 个频道直接报错，节目单原文空串
                // 解析出空列表，解析结果最少也是 "[]"
                if (refreshed.isBlank()) throw Exception("刷新结果为空")
                // 内容校验不过也按刷新失败走：源站回 200 的错误页/停放页/
                // 截断数据时，状态码和非空都查不出来，原先直接写进缓存
                // 顶掉好数据，缓存期内每次加载（含重启、手动重试）读到
                // 的都是这份坏内容，只能等过期。现在校验不过不写缓存、
                // 拿旧缓存顶上，下次加载还会真去重新拉
                val valid = try {
                    validate(refreshed)
                } catch (ex: Exception) {
                    if (ex is CancellationException) throw ex
                    false
                }
                if (!valid) throw Exception("刷新结果内容不合法")
                data = refreshed
                // 写缓存失败不能丢掉刚拉到的新数据：存储满/IO 错时原先
                // 被当成刷新失败，有旧缓存就退回旧数据、没有就把写盘
                // 异常抛给用户，误导去查网络。写不进只记日志，数据照
                // 常用，下次加载再试着写
                try {
                    setCacheData(data, cacheKey)
                } catch (ex: Exception) {
                    if (ex is CancellationException) throw ex
                    log.w("写缓存失败，本次先用新数据", ex)
                }
            } catch (ex: Exception) {
                // 取消不算刷新失败：刷新中途被取消时，取消异常不能被
                // 当成普通失败拿旧缓存顶上——调用方要按取消处理，取消
                // 的加载也不该被记成一次成功加载；和节目单拉取那处
                // （EpgRepository）只认取消就原样抛的写法一致
                if (ex is CancellationException) throw ex
                // 刷新失败时用旧缓存顶上（若有）：源服务器临时故障也不至于
                // 无频道可看；换源时调用方已先清缓存，所以旧缓存只可能是
                // 同源的。注意不重写缓存文件：时间戳不变，下次加载仍会重试刷新
                val staleData = if (!cachedData.isNullOrBlank()) cachedData else getCacheData(cacheKey)
                if (!staleData.isNullOrBlank()) {
                    log.w("刷新失败，使用旧缓存", ex)
                    return staleData
                }
                throw ex
            }
        }

        return data
    }
}
/**
 * 缓存是否过期：cacheTime <= 0 一律过期（每次都重新拉）；文件修改时间
 * 在未来也一律过期——电视断电后时钟错乱、NTP 校正前写下的缓存，
 * mtime 比当前时间还晚，原先 now - mtime 为负、永远判不新鲜过期，
 * getOrRefresh(0) 的"永远刷新"也失效，节目单停在旧日期等时钟追上。
 * 顶层函数方便单元测试直接调用。
 */
internal fun isCacheExpired(now: Long, lastModified: Long, cacheTime: Long): Boolean =
    cacheTime <= 0 || lastModified > now || now - lastModified >= cacheTime

private const val CACHE_KEY_HEADER_PREFIX = "mytv-cache-key:"

/**
 * 缓存绑定来源标识：缓存文件只有一个（iptv.txt / epg.json），原先不记
 * 这份数据是哪个源的——换源时靠调用方先删文件，但旧源的在途刷新可能
 * 在删除之后才写回，新源随后读到的就是旧源数据、还在有效期内不刷新；
 * 节目单更隐蔽：解析结果按当时的频道过滤集存，换直播源（或开关精简
 * 模式）后节目单地址没变、没人清 epg.json，同日有正在播节目就直接
 * 沿用，新台的节目单整天缺失。写入时在文件头记来源标识的 SHA-256，
 * 读取时对不上就按无缓存处理、走刷新；刷新失败的旧缓存顶上也只认
 * 同源的那份。标识只存哈希，源地址（可能带 token）不落盘明文。
 * 顶层函数方便单元测试直接调用。
 */
internal fun encodeCacheData(cacheKey: String?, data: String): String =
    if (cacheKey == null) data
    else "$CACHE_KEY_HEADER_PREFIX${cacheKeyHash(cacheKey)}\n$data"

/**
 * 读缓存时核对来源标识：标识对上剥掉文件头返回正文，对不上返回
 * null 按无缓存处理。旧版本写的无头缓存例外认一次：它写下时用的
 * 就是当时当前源，升级后换源仍会先清缓存，不会串；若直接作废，
 * 升级后第一次加载必须联网拉，源临时挂了连旧频道单都看不了。
 * 无头缓存被刷新覆盖后就带头了，之后严格绑源。不传标识的读法
 * （只判缓存新不新鲜的预下载判断）照样剥头，正文不带头泄出去。
 * 顶层函数方便单元测试直接调用。
 */
internal fun decodeCacheData(cacheKey: String?, raw: String?): String? {
    if (raw == null) return null
    if (!raw.startsWith(CACHE_KEY_HEADER_PREFIX)) return raw
    val newline = raw.indexOf('\n')
    if (newline < 0) return null
    val storedHash = raw.substring(CACHE_KEY_HEADER_PREFIX.length, newline).trim()
    if (cacheKey != null && storedHash != cacheKeyHash(cacheKey)) return null
    return raw.substring(newline + 1)
}

private fun cacheKeyHash(cacheKey: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(cacheKey.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

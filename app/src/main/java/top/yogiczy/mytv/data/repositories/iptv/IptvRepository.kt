package top.yogiczy.mytv.data.repositories.iptv

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yogiczy.mytv.data.entities.Iptv
import top.yogiczy.mytv.data.entities.IptvGroup
import top.yogiczy.mytv.data.entities.IptvGroupList
import top.yogiczy.mytv.data.entities.IptvList
import top.yogiczy.mytv.data.repositories.FileCacheRepository
import top.yogiczy.mytv.data.repositories.iptv.parser.DefaultIptvParser
import top.yogiczy.mytv.data.repositories.iptv.parser.IptvParser
import top.yogiczy.mytv.data.utils.HttpStatusException
import top.yogiczy.mytv.data.utils.buildGetRequest
import top.yogiczy.mytv.data.utils.iptvSourceCandidates
import top.yogiczy.mytv.data.utils.migrateLegacyDomain
import top.yogiczy.mytv.data.utils.sharedHttpClient
import top.yogiczy.mytv.utils.Logger
import top.yogiczy.mytv.utils.readTextLimited

/**
 * 直播源获取
 */
class IptvRepository : FileCacheRepository("iptv.txt") {
    private val log = Logger.create(javaClass.simpleName)

    /**
     * 获取远程直播源数据
     */
    private suspend fun fetchSource(sourceUrl: String) = withContext(Dispatchers.IO) {
        log.d("获取远程直播源: $sourceUrl")

        val request = buildGetRequest(sourceUrl, "直播源地址")

        try {
            // 响应体全路径都关：原来只有成功读 body 那条路关了（string()
            // 会关流），服务器出错（404/500）或响应体为空时直接抛错、
            // 响应体根本没关，连接回不到连接池；直播源一挂就反复失败
            // 几次，占满单 host 的连接槽后后续拉取一直等连接。写法与
            // Downloader（第 180 轮）、节目单拉取（第 181 轮）一致
            sharedHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw HttpStatusException(
                        response.code,
                        "获取远程直播源失败：服务器返回 ${response.code}，请检查直播源链接"
                    )
                }

                response.body?.readTextLimited(32L * 1024 * 1024)
                    ?: throw Exception("获取远程直播源失败: 响应体为空")
            }
        } catch (ex: Exception) {
            log.e("获取远程直播源失败", ex)
            // 服务器回了明确状态码就原样抛：不是网络问题，别包成
            // “请检查网络连接”误导用户去查网络
            if (ex is HttpStatusException) throw ex
            throw Exception("获取远程直播源失败，请检查网络连接", ex)
        }
    }

    /**
     * 备用切换（2026-12-28）：自家默认源按 [workers.dev 主源, dpdns
     * 备源] 顺序拉，主源失败或内容无效（200 错误页/0 频道）自动切
     * 备源；用户自填源只有一个候选，行为不变。存量地址不改写成备源，
     * 主源恢复后下次仍先试主源。
     */
    private suspend fun fetchWithFallback(sourceUrl: String): String {
        var lastError: Exception? = null
        for (candidate in iptvSourceCandidates(sourceUrl)) {
            try {
                val data = fetchSource(candidate)
                if (isValidIptvSource(candidate, data)) return data
                lastError = Exception("直播源内容无效：$candidate")
                log.e("直播源内容无效，切备源", lastError)
            } catch (ex: Exception) {
                lastError = ex
                log.e("直播源拉取失败，切备源: $candidate", ex)
            }
        }
        throw lastError ?: Exception("获取远程直播源失败，请检查网络连接")
    }

    /**
     * 获取直播源分组列表
     */
    suspend fun getIptvGroupList(
        sourceUrl: String,
        cacheTime: Long,
        simplify: Boolean = false,
    ): IptvGroupList {
        try {
            // 拉到的内容先校验再写缓存：源站回 200 的错误页/停放页时
            // 解析出 0 个有地址的频道，原先照样写进缓存顶掉好数据，
            // 24 小时内重启和手动重试读到的都是这份坏内容。现在校验
            // 不过按刷新失败走、旧缓存顶上（见 FileCacheRepository）
            // 缓存绑源地址：换源时设置页会清缓存，但旧源的在途刷新
            // 可能在清完之后才把旧数据写回，新源读到旧频道单还在
            // 有效期内不刷新。绑上地址后对不上就按无缓存重新拉，
            // 刷新失败顶上的也只会是同源旧缓存（见 FileCacheRepository）
            val sourceData = getOrRefresh(
                cacheTime,
                validate = { isValidIptvSource(sourceUrl, it) },
                cacheKey = sourceUrl,
            ) {
                fetchWithFallback(sourceUrl)
            }

            // 解析是纯 CPU 计算：调用方在 viewModelScope（主线程），大直播源下
            // 格式判断 + 正则解析 + 精简过滤要跑上百毫秒，界面卡顿；挪到
            // Default 线程池，写法与节目单解析（EpgRepository.parseFromXml）
            // 一致。只换执行线程，返回结果、错误行为不变
            val result = withContext(Dispatchers.Default) {
                val parser = IptvParser.instances.first { it.isSupport(sourceUrl, sourceData) }
                // 缓存的旧直播源内容里频道播放地址还是旧域名：源地址
                // 本身读出时已迁移（见 SP），但缓存文件（iptv.txt，
                // 默认 24 小时）没过期就不会重新拉，刷新失败时旧缓存
                // 还会一直顶上——解析出的 54 台地址全是已过期的旧域名、
                // 全播不了。解析后把频道地址一并迁移，旧缓存也能播；
                // 新拉的内容地址已是新域名，迁移是无操作
                val groupList = migrateLegacyDomainUrls(parser.parse(sourceData))
                // 只数个数不用先拼一份全量列表：原先 flatMap 把全部频道先拷
                // 一份再数，频道上千时白白多一份大列表
                log.i("解析直播源完成：${groupList.size}个分组，${groupList.sumOf { it.iptvList.size }}个频道")

                if (simplify) {
                    IptvGroupList(groupList.map { group ->
                        IptvGroup(
                            name = group.name, iptvList = IptvList(group.iptvList.filter { iptv ->
                                simplifyTest(iptv)
                            })
                        )
                    }.filter { it.iptvList.isNotEmpty() })
                } else {
                    groupList
                }
            }

            // 空源直接报错：原来解析出 0 个频道也进 Ready，主界面黑屏、
            // 上下键也切不到台，又没有任何提示；现在走报错那条路，错误页
            // 有重试按钮和换源二维码
            checkIptvGroupListNotEmpty(result, simplify)
            return result
        } catch (ex: Exception) {
            log.e("获取直播源失败", ex)
            // 直接原样抛：再包一层 Exception(ex) 会让消息变成
            // "java.lang.Exception: 获取远程直播源失败，请检查网络连接"，
            // 错误页原样显示这条消息，用户看到的是一串类名前缀
            throw ex
        }
    }
}

/**
 * 直播源里一个频道都没有：单独成类、方便调用方认出来——和地址格式错
 * 一样，重试多少次都一样：拉到的内容在解析前已经写进缓存（时间戳随之
 * 刷新），第 2 到第 10 次重试读到的都是同一份缓存、解析出同样的
 * 0 个频道；只有缓存时间设成 0 时才会每次重新拉，且源文件要在 30 秒
 * 内恰好修好才赶得上。报错立刻显示，错误页有手动重试按钮和换源二维
 * 码，恢复的路还在。继承 IllegalStateException，老调用方按
 * IllegalStateException 接的逻辑不受影响。
 */
class EmptyIptvSourceException(message: String) : IllegalStateException(message)

/**
 * 直播源里一个频道都没有时报错：空文件、或精简模式把台全筛掉了。
 * 顶层函数方便单元测试直接调用。
 */
internal fun checkIptvGroupListNotEmpty(groupList: IptvGroupList, simplified: Boolean) {
    if (groupList.sumOf { it.iptvList.size } == 0) {
        throw EmptyIptvSourceException(
            if (simplified) "精简后没有频道：该直播源里没有央视或卫视台，请关闭精简模式或换源"
            else "直播源里没有频道，请检查直播源链接"
        )
    }
}

/**
 * 把解析出的频道播放地址里的旧域名迁到新域名：缓存的旧直播源
 * 内容（或用户自己存的旧源文件）里地址还是 ciweihaha.win 时，
 * 不迁移就全是死链。没旧域名的频道原样返回、不复制对象（新拉的
 * 内容走这条，零额外开销）；迁移后与已有新域名地址撞上的去重，
 * 免得换线路时同一条地址试两遍。顶层函数方便单元测试直接调用。
 */
internal fun migrateLegacyDomainUrls(groupList: IptvGroupList): IptvGroupList =
    IptvGroupList(groupList.map { group ->
        IptvGroup(
            name = group.name,
            iptvList = IptvList(group.iptvList.map { iptv ->
                if (iptv.urlList.none { it.contains("ciweihaha.win", ignoreCase = true) }) {
                    iptv
                } else {
                    iptv.copy(
                        urlList = iptv.urlList.map(::migrateLegacyDomain).distinct(),
                    )
                }
            }),
        )
    })

/**
 * 精简规则：只留央视（名字以 cctv 开头，不分大小写）与地方卫视
 * （名字以“卫视”结尾）。顶层函数方便单元测试直接调用。
 */
internal fun simplifyTest(iptv: Iptv): Boolean {
    return iptv.name.startsWith("cctv", ignoreCase = true) || iptv.name.endsWith("卫视")
}
/**
 * 拉到的直播源内容是否可用：能被 m3u/tvbox 解析器认出来、且至少有
 * 一个带播放地址的频道。源站回 200 的 HTML 错误页/停放页/挑战页
 * 会落到 DefaultIptvParser（两个无地址的提示条目），或解析出 0 个
 * 有地址的频道——这种内容不能写进缓存（见 getIptvGroupList）。
 * 解析是纯 CPU 计算，挪到 Default 线程池，和正式解析一致。
 * 顶层函数方便单元测试直接调用。
 */
internal suspend fun isValidIptvSource(sourceUrl: String, data: String): Boolean =
    withContext(Dispatchers.Default) {
        val parser = IptvParser.instances.firstOrNull { it.isSupport(sourceUrl, data) }
        if (parser == null || parser is DefaultIptvParser) return@withContext false
        parser.parse(data).any { group -> group.iptvList.any { it.urlList.isNotEmpty() } }
    }

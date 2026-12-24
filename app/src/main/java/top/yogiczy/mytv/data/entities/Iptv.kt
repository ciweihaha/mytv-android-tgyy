package top.yogiczy.mytv.data.entities

import androidx.compose.runtime.Immutable

/**
 * Lazy 列表里频道条目的唯一键：按全部字段做带长度前缀的编码。
 * 经典面板的收藏列表会跨分组收集频道，同一显示名、不同播放地址
 * 的频道会被同时保留；只用 name 作键会撞键并让列表崩掉。长度
 * 前缀也避免字段或地址里出现分隔符时拼出同一串键。
 */
internal fun iptvLazyKey(iptv: Iptv): String = buildString {
    fun part(value: String) {
        append(value.length)
        append(':')
        append(value)
        append('|')
    }

    part(iptv.name)
    part(iptv.channelName)
    part(iptv.tvgId)
    append(iptv.urlList.size)
    append('|')
    iptv.urlList.forEach(::part)
}

/**
 * 直播源
 */
@Immutable
data class Iptv(
    /**
     * 直播源名称
     */
    val name: String = "",

    /**
     * 频道名称，用于查询节目单
     */
    val channelName: String = "",

    /**
     * 节目单里的频道 id（m3u 的 tvg-id）：直播源里的名字和节目单里的
     * 名字写法常不一样（直播源“CCTV综合”、节目单“CCTV-1 综合”），
     * 只按名查节目单会查不到；id 是两边同一套，查不到时靠它兜底。
     * 没有 tvg-id 的源记空串，走原来的按名查。收藏仍按 channelName
     * 存，这里不动，不会丢老用户的收藏
     */
    val tvgId: String = "",

    /**
     * 播放地址
     */
    val urlList: List<String> = emptyList(),
) {
    /**
     * Lazy 列表唯一键，只拼一次记下来：key lambda 在列表每次组合时
     * 对每个条目都调用，原先每次都把全部字段重新编码拼一串，千级
     * 频道源开面板、焦点移动重组时反复拼。频道对象解析完不再改，
     * 记下来的键不会变旧；copy 出新对象会重新拼，不会串。放在类体
     * 里不进构造参数，equals/hashCode 仍只看四个字段，和原来一致
     */
    val lazyKey: String by lazy { iptvLazyKey(this) }

    /**
     * 搜索用的归一化文本（名字/频道名/tvg-id），第一次搜索时算好
     * 记下来：原先每敲一个字搜索就把全量频道三个字段重新归一化
     * 一遍（lowercase + 过滤各建一份新串），千级源下每字几千次
     * 分配。归一化规则在 normalizeChannelText，这里只缓存结果
     */
    val searchTexts: List<String> by lazy {
        listOf(name, channelName, tvgId).map(::normalizeChannelText)
    }

    companion object {
        val EXAMPLE = Iptv(
            name = "CCTV-1",
            channelName = "cctv1",
            urlList = listOf(
                "http://dbiptv.sn.chinamobile.com/PLTV/88888890/224/3221226231/index.m3u8",
                "http://[2409:8087:5e01:34::20]:6610/ZTE_CMS/00000001000000060000000000000131/index.m3u8?IAS",
            ),
        )
    }
}